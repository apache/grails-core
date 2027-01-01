/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */

package grails.boot

import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.stream.Stream
import java.util.zip.CRC32

import javax.tools.Diagnostic
import javax.tools.JavaFileObject

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.codehaus.groovy.control.CompilationFailedException
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.codehaus.groovy.control.messages.SyntaxErrorMessage

import org.springframework.boot.SpringApplication
import org.springframework.boot.context.ApplicationPidFileWriter
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.io.ResourceLoader
import org.springframework.core.io.UrlResource

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.compiler.ast.ClassInjector
import grails.config.Settings
import grails.core.GrailsApplication
import grails.core.GrailsApplicationClass
import grails.io.IOUtils
import grails.io.ResourceUtils
import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import grails.util.BuildSettings
import grails.util.Environment
import org.grails.boot.internal.JavaCompiler
import org.grails.boot.internal.RedefinedClassWatch
import org.grails.compiler.injection.AbstractGrailsArtefactTransformer
import org.grails.compiler.injection.GrailsAwareInjectionOperation
import org.grails.compiler.injection.ProjectCompilerConfiguration
import org.grails.core.util.BeanCreationProfilingPostProcessor
import org.grails.io.watch.DirectoryWatcher
import org.grails.io.watch.FileExtensionFileChangeListener
import org.grails.plugins.BinaryGrailsPlugin
import org.grails.plugins.support.WatchPattern

/**
 * Extends the {@link SpringApplication} with reloading behavior and other Grails features
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@Slf4j
@CompileStatic
class GrailsApp extends SpringApplication {

    private static final String SPRING_PROFILES = 'spring.profiles.active'

    /**
     * System property holding the path of the PID file the application should write on startup.
     * It is set by {@code GrailsGradlePlugin} on the {@code bootRun} task as
     * {@code grails.cli.pid.file}. When present, the PID file lets the CLI {@code stop-app} command
     * terminate this process. It is never set for a normally deployed application, so production
     * runs are unaffected.
     */
    private static final String CLI_PID_FILE_PROPERTY = 'grails.cli.pid.file'
    private static final List<String> SOURCE_DIRECTORIES = ['grails-app', 'src/main/groovy', 'src/main/java'].asImmutable()

    private static boolean developmentModeActive = false
    private static DirectoryWatcher directoryWatcher
    private static volatile AtomicBoolean activeWatcher
    private static final Object RECOMPILE_LOCK = new Object()

    /**
     * The exploded plugins whose sources are watched: the directory of the project of each, and the directory its
     * classes were loaded from.
     */
    private final Map<File, File> watchedPlugins = [:]

    boolean enableBeanCreationProfiler = false
    ConfigurableEnvironment configuredEnvironment

    /**
     * Whether this application is one context of a parent/child hierarchy, as {@link GrailsAppBuilder}
     * builds with {@code child()}, {@code parent()} and {@code sibling()}.
     *
     * <p>A standalone {@code GrailsApp} runs the Grails plugin lifecycle whatever its sources are. A
     * hierarchy member runs it only when one of its sources is a Grails application class, that is a
     * {@link GrailsApplicationClass} such as a {@code GrailsAutoConfiguration} subclass, so the
     * other contexts of the hierarchy stay plain Spring contexts and share the Grails beans through
     * their parent rather than each starting a plugin manager of its own. A member that skips the
     * lifecycle says so in its log. The builder sets this on every application it places in a
     * hierarchy; an application assembling a hierarchy by hand sets it itself.</p>
     *
     * @since 8.1
     */
    boolean contextHierarchyMember = false

    /**
     * Create a new {@link GrailsApp} instance. The application context will load
     * beans from the specified sources (see {@link SpringApplication class-level}
     * documentation for details. The instance can be customized before calling
     * {@link #run(String...)}.
     * @param sources the bean sources
     * @see #run(Object, String[])
     * @see #GrailsApp(org.springframework.core.io.ResourceLoader, Class<?>...)
     */
    GrailsApp(Class<?>... sources) {
        this(null, sources)
    }

    /**
     * Create a new {@link GrailsApp} instance. The application context will load
     * beans from the specified sources (see {@link SpringApplication class-level}
     * documentation for details. The instance can be customized before calling
     * {@link #run(String...)}.
     * @param resourceLoader the resource loader to use
     * @param sources the bean sources
     * @see #run(Object, String[])
     * @see #GrailsApp(org.springframework.core.io.ResourceLoader, Class<?>...)
     */
    GrailsApp(ResourceLoader resourceLoader, Class<?>... sources) {
        super(resourceLoader, sources)
        banner = new GrailsBanner()
    }

    @Override
    ConfigurableApplicationContext run(String... args) {
        configureCliPidFileWriter()
        ConfigurableApplicationContext applicationContext = super.run(args)
        Environment environment = Environment.getCurrent()

        log.info('Application starting in environment: {}', environment.getName())
        log.debug('Application directory discovered as: {}', IOUtils.findApplicationDirectory())
        log.debug('Current base directory is [{}]. Reloading base directory is [{}]', new File('.'), BuildSettings.BASE_DIR)

        // the watch recompiles into the context that owns the plugin manager; in a hierarchy that is
        // the one Grails application, and the plain contexts around it have nothing to watch
        if (environment.isReloadEnabled() && applicationContext.containsLocalBean(GrailsPluginManager.BEAN_NAME)) {
            log.debug('Reloading status: {}', environment.isReloadEnabled())
            enableDevelopmentModeWatch(environment, applicationContext)
            environment.isDevtoolsRestart()
        }

        printRunStatus(applicationContext)
        return applicationContext
    }

    /**
     * Registers a Spring Boot {@link ApplicationPidFileWriter} when the CLI has supplied a PID file
     * path through the {@code grails.cli.pid.file} system property, so the forked development
     * application writes its own process id to the location the {@code stop-app} command reads.
     *
     * <p>The writer is registered before {@code super.run()} so it receives the early
     * {@code ApplicationPreparedEvent} that triggers the write. The property is only present on the
     * CLI/Gradle {@code run-app} path, so a normally deployed application is unaffected.</p>
     */
    protected void configureCliPidFileWriter() {
        String pidFilePath = System.getProperty(CLI_PID_FILE_PROPERTY)
        if (pidFilePath) {
            addListeners(new ApplicationPidFileWriter(pidFilePath))
        }
    }

    /**
     * Stashes the application source classes as a well-known singleton so that
     * {@code GrailsEarlyPluginRegistrationPostProcessor} can perform artefact discovery before
     * Spring Boot auto-configuration is processed. Runs before the context initializers are
     * applied, so the singleton is available by the time the early registration phase executes.
     *
     * <p>The stash is also what marks the context as launched by Grails, which is what selects the
     * plugin lifecycle for a context whose sources are plain configuration classes. A
     * {@link #isContextHierarchyMember() hierarchy member} stashes its sources only when one of them
     * is a Grails application class, leaving the plain contexts of the hierarchy without the
     * lifecycle, and logs that it did so.</p>
     */
    @Override
    protected void postProcessApplicationContext(ConfigurableApplicationContext applicationContext) {
        super.postProcessApplicationContext(applicationContext)
        ClassLoader loader = getClassLoader() ?: Thread.currentThread().contextClassLoader
        List<Class<?>> sourceClasses = []
        for (Object source in getAllSources()) {
            if (source instanceof Class) {
                sourceClasses.add((Class<?>) source)
            }
            else if (source instanceof String) {
                try {
                    // sources may be supplied as class names (spring.main.sources); resolve them so a
                    // String-specified application class is still available for early artefact discovery
                    sourceClasses.add(Class.forName((String) source, false, loader))
                }
                catch (ClassNotFoundException | LinkageError ignored) {
                    // a String source that is not a resolvable class (e.g. a resource location) is not
                    // an application class, so there is nothing to stash for it
                }
            }
        }
        if (contextHierarchyMember && !containsApplicationClass(sourceClasses)) {
            // said out loud, because the same sources standing alone would run the lifecycle, and a
            // context missing its plugin beans is otherwise hard to trace back to this decision
            log.info('Context hierarchy member with sources {} has no Grails application class, so it starts as a plain ' +
                    'Spring context and leaves the plugin lifecycle to the context of the hierarchy that has one',
                    sourceClasses*.name)
            return
        }
        if (!sourceClasses.isEmpty()) {
            applicationContext.beanFactory.registerSingleton(
                    GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                    sourceClasses.toArray(new Class<?>[0]))
        }
    }

    private static boolean containsApplicationClass(Collection<Class<?>> sources) {
        return sources.any { Class<?> source -> GrailsApplicationClass.isAssignableFrom(source) }
    }

    @Override
    protected ConfigurableApplicationContext createApplicationContext() {
        setAllowBeanDefinitionOverriding(configuredEnvironment.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, Boolean, Boolean.TRUE))
        setAllowCircularReferences(configuredEnvironment.getProperty(Settings.SPRING_MAIN_ALLOW_CIRCULAR_REFERENCES, Boolean, Boolean.TRUE))
        ConfigurableApplicationContext applicationContext = super.createApplicationContext()

        if (enableBeanCreationProfiler) {
            def processor = new BeanCreationProfilingPostProcessor()
            applicationContext.getBeanFactory().addBeanPostProcessor(processor)
            applicationContext.addApplicationListener(processor)
        }
        return applicationContext
    }

    @Override
    protected void configureEnvironment(ConfigurableEnvironment environment, String[] args) {
        // Delegating to super installs the ApplicationConversionService so relaxed property
        // resolution (e.g. lowercase enum values) works via environment.getProperty(). The same
        // conversion service is propagated into PropertySourcesConfig, so typed access through
        // grailsApplication.config.getProperty(name, type) is equally lenient.
        // NOTE: GrailsApplicationPostProcessor mutates this service via addConverter(), which
        // relies on Boot installing a new mutable instance here rather than the unmodifiable
        // ApplicationConversionService.getSharedInstance() - verify on Spring Boot upgrades.
        super.configureEnvironment(environment, args)

        String[] springProfile = environment.getProperty(SPRING_PROFILES, String[])
        if (springProfile) {
            environment.setActiveProfiles(springProfile)
        }

        def env = Environment.current
        environment.addActiveProfile(env.name)
        configuredEnvironment = environment
    }

    protected void enableDevelopmentModeWatch(Environment environment, ConfigurableApplicationContext applicationContext, String... args) {
        def location = environment.getReloadLocation()

        if (location) {
            // retire any previous watcher so a fast DevTools restart cannot leave an old thread running
            activeWatcher?.set(false)
            if (directoryWatcher != null) {
                directoryWatcher.active = false
            }
            AtomicBoolean watcherActive = new AtomicBoolean(true)
            activeWatcher = watcherActive
            DirectoryWatcher currentWatcher = new DirectoryWatcher()
            directoryWatcher = currentWatcher

            Queue<File> changedFiles = new ConcurrentLinkedQueue<>()

            currentWatcher.addListener(new FileExtensionFileChangeListener(['groovy', 'java']) {
                @Override
                void onChange(File file, List<String> extensions) {
                    changedFiles << file.canonicalFile
                }

                @Override
                void onNew(File file, List<String> extensions) {
                    changedFiles << file.canonicalFile
                }
            })

            def pluginManager = applicationContext.getBean(GrailsPluginManager)
            def pluginManagerListener = createPluginManagerListener(applicationContext)
            currentWatcher.addListener(pluginManagerListener)

            File baseDir = new File(location).canonicalFile
            File buildDir = resolveBuildDirectory(baseDir)
            File classesDir = resolveClassesDirectory(baseDir)
            PendingRecompilations pendingRecompilations = new PendingRecompilations(baseDir, buildDir, classesDir)
            pendingRecompilations.pruneMissing()
            String baseDirPath = baseDir.canonicalPath
            List<File> watchBaseDirectories = [baseDir]
            for (GrailsPlugin plugin in pluginManager.allPlugins) {
                if (plugin instanceof BinaryGrailsPlugin) {
                    BinaryGrailsPlugin binaryGrailsPlugin = (BinaryGrailsPlugin) plugin
                    File loadedFrom = explodedPluginClassesDirectory(binaryGrailsPlugin)
                    if (loadedFrom != null) {
                        // the plugin infers projectDirectory from the directory above its classes, which can be null
                        // when built outside the project or point to another project when nested inside its build
                        File pluginDirectory = ProjectCompilerConfiguration.projectCompiledTo(loadedFrom) ?:
                                binaryGrailsPlugin.projectDirectory?.canonicalFile
                        if (pluginDirectory != null) {
                            if (!(pluginDirectory in watchBaseDirectories)) {
                                watchBaseDirectories << pluginDirectory
                            }
                            watchedPlugins[pluginDirectory] = loadedFrom
                        }
                    }
                }
            }

            for (dir in watchBaseDirectories) {
                configureDirectoryWatcher(currentWatcher, dir.absolutePath)
            }

            for (GrailsPlugin plugin in pluginManager.allPlugins) {
                def watchedResourcePatterns = plugin.getWatchedResourcePatterns()
                if (watchedResourcePatterns != null) {

                    for (WatchPattern wp in new ArrayList<WatchPattern>(watchedResourcePatterns)) {
                        boolean first = true
                        for (watchBase in watchBaseDirectories) {
                            if (!first) {
                                if (wp.file != null) {
                                    String relativePath = wp.file.canonicalPath - baseDirPath
                                    File watchFile = new File(watchBase, relativePath)
                                    // the base project will already been in the list of watch patterns, but we add any subprojects here
                                    plugin.watchedResourcePatterns.add(new WatchPattern(file: watchFile, extension: wp.extension))
                                } else if (wp.directory != null) {
                                    String relativePath = wp.directory.canonicalPath - baseDirPath
                                    File watchDir = new File(watchBase, relativePath)
                                    // the base project will already been in the list of watch patterns, but we add any subprojects here
                                    plugin.watchedResourcePatterns.add(new WatchPattern(directory: watchDir, extension: wp.extension))
                                }
                            }
                            first = false
                            if (wp.file) {
                                String relativePath = wp.file.canonicalPath - baseDirPath
                                def resolvedPath = new File(watchBase, relativePath)
                                currentWatcher.addWatchFile(resolvedPath)
                            } else if (wp.directory && wp.extension) {
                                String relativePath = wp.directory.canonicalPath - baseDirPath
                                def resolvedPath = new File(watchBase, relativePath)
                                currentWatcher.addWatchDirectory(resolvedPath, wp.extension)
                            }
                        }
                    }
                }
            }

            // an agent that redefines classes in place does so after the plugins are told of a recompiled class
            def redefinedClasses = new RedefinedClassWatch(applicationContext.getBean(GrailsApplication).classLoader)
            developmentModeActive = true
            Thread.start {
                CompilerConfiguration compilerConfig = new CompilerConfiguration()
                compilerConfig.setTargetDirectory(classesDir)

                while (isDevelopmentModeActive() && watcherActive.get()) {
                    try {
                        for (File redefined in redefinedClasses.redefined()) {
                            if (!watcherActive.get()) {
                                break
                            }
                            log.debug('The class compiled from [{}] was redefined after the plugins were told of it, telling them again', redefined)
                            pluginManager.informOfFileChange(redefined)
                        }

                        // Workaround for some IDE / OS combos - 2 events (new + update) for the same file
                        Set<File> uniqueChangedFiles = new LinkedHashSet<>()
                        File polled
                        while ((polled = changedFiles.poll()) != null) {
                            uniqueChangedFiles.add(polled)
                        }

                        if (uniqueChangedFiles && watcherActive.get()) {
                            // Groovy files within the 'conf' directory are not compiled
                            String confPath = "${File.separator}grails-app${File.separator}conf${File.separator}"
                            List<File> changed = uniqueChangedFiles.findAll { File file -> !file.path.contains(confPath) }.toList()
                            List<File> retried = []
                            List<File> refused = []
                            if (changed) {
                                synchronized (RECOMPILE_LOCK) {
                                    // what was refused may compile now that another class has changed
                                    retried = pendingRecompilations.pendingExcluding(changed)
                                    try {
                                        refused = recompile(changed, retried, compilerConfig, location)
                                    }
                                    catch (IOException | RuntimeException | LinkageError e) {
                                        log.error('Development recompilation failed unexpectedly: {}', e.message, e)
                                        refused = (changed + retried).findAll { File file -> file.exists() }
                                    }
                                    pendingRecompilations.record(changed + retried, refused)
                                }
                            }
                            List<File> reloaded = (uniqueChangedFiles + retried - refused).toList()
                            for (File file in reloaded) {
                                if (!watcherActive.get()) {
                                    break
                                }
                                redefinedClasses.tell(file) { pluginManager.informOfFileChange(file) }
                                if (reloaded.size() > 1 && watcherActive.get()) {
                                    sleep(1000)
                                }
                            }
                        }
                    }
                    catch (Throwable t) {
                        if (t instanceof Error && !(t instanceof LinkageError)) {
                            throw (Error) t
                        }
                        log.error('Development reloading encountered an unexpected error and will continue watching: {}', t.message, t)
                    }

                    if (watcherActive.get()) {
                        sleep(1000)
                    }
                }

            }
            currentWatcher.start()
        }
    }

    private static File explodedPluginClassesDirectory(BinaryGrailsPlugin plugin) {
        URL rootResource
        try {
            rootResource = IOUtils.findRootResource(plugin.pluginClass)
        }
        catch (IllegalStateException ignored) {
            return null
        }
        if (rootResource == null || rootResource.protocol != 'file' || ResourceUtils.isJarURL(rootResource)) {
            return null
        }
        try {
            File file = new UrlResource(rootResource).getFile().canonicalFile
            return file.directory ? file : null
        }
        catch (IOException ignored) {
            return null
        }
    }

    private static File resolveBuildDirectory(File applicationDir) {
        String targetDirectory = System.getProperty('project.target.dir') ?: System.getProperty(BuildSettings.PROJECT_TARGET_DIR)
        if (targetDirectory) {
            File directory = new File(targetDirectory)
            return (directory.absolute ? directory : new File(applicationDir, targetDirectory)).canonicalFile
        }
        new File(applicationDir, 'build').canonicalFile
    }

    private static File resolveClassesDirectory(File applicationDir) {
        File classes = new File(BuildSettings.BUILD_CLASSES_PATH)
        (classes.absolute ? classes : new File(applicationDir, BuildSettings.BUILD_CLASSES_PATH)).canonicalFile
    }

    static boolean isDevelopmentModeActive() {
        return developmentModeActive
    }

    static void setDevelopmentModeActive(boolean active) {
        developmentModeActive = active
        if (!active) {
            activeWatcher?.set(false)
        }
        if (directoryWatcher != null) {
            directoryWatcher.active = active
        }
    }

    /**
     * Compiles files that changed, whichever order they were saved in. The Groovy files of one project are compiled
     * together, and the plugins before the application that uses them. Files that do not compile are left out, so that
     * they do not hold back the others, and are tried again as long as others that they may need did compile.
     *
     * @param changedFiles the files that changed
     * @param refusedBefore files that did not compile when they changed, which was logged then
     * @return the files that do not compile
     */
    private List<File> recompile(List<File> changedFiles, List<File> refusedBefore, CompilerConfiguration compilerConfig, String location) {
        File application = new File(location).canonicalFile
        changedFiles.each { File changedFile -> println("File $changedFile changed, recompiling...") }
        List<File> pending = changedFiles + refusedBefore
        while (pending) {
            Map<File, Object> refused = new LinkedHashMap<>()
            Map<File, List<File>> projects = pending.groupBy { File file -> findProject(file, application) }
            projects.sort { Map.Entry<File, List<File>> project -> project.key == application ? 1 : 0 }.each { File project, List<File> files ->
                refused.putAll(recompile(files, compilerConfig, project, application))
            }
            if (refused.size() == pending.size()) {
                logCompilationFailures(refused.subMap(changedFiles.intersect(pending)).values())
                return pending
            }
            pending = refused.keySet().toList()
        }
        pending
    }

    private static void logCompilationFailures(Collection<Object> failures) {
        failures.toSet().each { Object failure ->
            if (failure instanceof CompilationFailedException) {
                CompilationFailedException e = (CompilationFailedException) failure
                log.error("Compilation Error: $e.message", e)
            } else if (failure != null) {
                log.error("Compilation Error: $failure")
            }
        }
    }

    protected void recompile(File changedFile, CompilerConfiguration compilerConfig, String location) {
        File canonical = changedFile.canonicalFile
        File application = new File(location).canonicalFile
        println("File $canonical changed, recompiling...")
        Map<File, Object> refused = recompile([canonical], compilerConfig, findProject(canonical, application), application)
        if (refused) {
            Object failure = refused[canonical]
            if (failure instanceof CompilationFailedException) {
                throw (CompilationFailedException) failure
            }
            if (failure != null) {
                log.error("Compilation Error: $failure")
            }
        }
    }

    private File resolveTargetDirectory(File project, File application, File loadedFrom) {
        // the classes path is that of the application: a plugin built elsewhere is written to where its build put it
        boolean compiledThere = loadedFrom != null && ProjectCompilerConfiguration.projectCompiledTo(loadedFrom) == project
        if (compiledThere) {
            return loadedFrom
        }
        if (project == application) {
            return resolveClassesDirectory(project)
        }
        File configured = new File(BuildSettings.BUILD_CLASSES_PATH)
        configured.absolute ? new File(project, 'build/classes/groovy/main') : new File(project, BuildSettings.BUILD_CLASSES_PATH)
    }

    private Map<File, Object> recompile(List<File> changedFiles, CompilerConfiguration compilerConfig, File project, File application) {
        File loadedFrom = watchedPlugins[project]
        Properties options = ProjectCompilerConfiguration.recordedOptions(project, loadedFrom)
        File targetDirectory = resolveTargetDirectory(project, application, loadedFrom)
        compilerConfig.setTargetDirectory(targetDirectory)

        Map<Boolean, List<File>> byLanguage = changedFiles.groupBy { File changedFile -> changedFile.name.endsWith('.java') }
        List<File> javaFiles = byLanguage[true] ?: []
        List<File> groovyFiles = byLanguage[false] ?: []
        Map<File, Object> refused = new LinkedHashMap<>()

        if (javaFiles && !JavaCompiler.isAvailable()) {
            String message = "Cannot recompile ${javaFiles*.name}, the current JVM is not a JDK (recompilation will not work on a JRE missing the compiler APIs)."
            javaFiles.each { File javaFile -> refused[javaFile] = message }
            javaFiles = []
        }

        List<File> extraClasspathDirs = watchedPlugins.values().findAll { File dir -> dir != null && dir != targetDirectory }.toList()
        CompilerConfiguration javaBaseConfig = javaConfig(compilerConfig, targetDirectory, extraClasspathDirs)

        if (!groovyFiles) {
            refused.putAll(compileJavaTogether(javaFiles, javaBaseConfig))
            return refused
        }

        if (!javaFiles) {
            refused.putAll(compileTogether(groovyFiles, new ProjectCompilerConfiguration(compilerConfig, options), [targetDirectory]))
            return refused
        }

        // Stage both languages into temporary directories and revalidate until accepted sets converge,
        // so only mutually compatible bytecode is published to the live target directory.
        Path stagingRoot = Files.createTempDirectory('grails-recompile')
        try {
            int pass = 0
            File stagedJava = Files.createDirectories(stagingRoot.resolve("java-${pass++}")).toFile()
            File stagedGroovy = Files.createDirectories(stagingRoot.resolve("groovy-${pass++}")).toFile()

            Map<File, Object> observedFailures = new LinkedHashMap<>()
            Map<File, String> previousJavaRefused = compileJavaTogether(
                    javaFiles, javaConfig(compilerConfig, stagedJava, [targetDirectory] + extraClasspathDirs))
            observedFailures.putAll(previousJavaRefused)

            Map<File, CompilationFailedException> groovyRefused = compileTogether(
                    groovyFiles, groovyConfig(compilerConfig, options, stagedGroovy), [stagedJava, targetDirectory])
            observedFailures.putAll(groovyRefused)

            stagedJava = Files.createDirectories(stagingRoot.resolve("java-${pass++}")).toFile()
            Map<File, String> javaRefused = compileJavaTogether(
                    javaFiles, javaConfig(compilerConfig, stagedJava, [stagedGroovy, targetDirectory] + extraClasspathDirs))
            observedFailures.putAll(javaRefused)

            if (javaRefused.keySet() != previousJavaRefused.keySet()) {
                List<Set<File>> currentState = [
                        new LinkedHashSet<>(groovyRefused.keySet()),
                        new LinkedHashSet<>(javaRefused.keySet())
                ]
                Set<List<Set<File>>> seenStates = new LinkedHashSet<>()
                seenStates.add(currentState)

                while (true) {
                    stagedGroovy = Files.createDirectories(stagingRoot.resolve("groovy-${pass++}")).toFile()
                    groovyRefused = compileTogether(
                            groovyFiles, groovyConfig(compilerConfig, options, stagedGroovy), [stagedJava, targetDirectory])
                    observedFailures.putAll(groovyRefused)

                    stagedJava = Files.createDirectories(stagingRoot.resolve("java-${pass++}")).toFile()
                    javaRefused = compileJavaTogether(
                            javaFiles, javaConfig(compilerConfig, stagedJava, [stagedGroovy, targetDirectory] + extraClasspathDirs))
                    observedFailures.putAll(javaRefused)

                    List<Set<File>> nextState = [
                            new LinkedHashSet<>(groovyRefused.keySet()),
                            new LinkedHashSet<>(javaRefused.keySet())
                    ]
                    if (nextState == currentState) {
                        break
                    }
                    if (!seenStates.add(nextState)) {
                        // Oscillating mutual dependency cycle: drop every file that failed during validation
                        // and recompile only the stable subset until it converges.
                        List<File> stableGroovy = groovyFiles.findAll { File f -> !observedFailures.containsKey(f) }
                        List<File> stableJava = javaFiles.findAll { File f -> !observedFailures.containsKey(f) }
                        stagedGroovy = Files.createDirectories(stagingRoot.resolve("groovy-${pass++}")).toFile()
                        stagedJava = Files.createDirectories(stagingRoot.resolve("java-${pass++}")).toFile()
                        groovyRefused = new LinkedHashMap<>()
                        javaRefused = new LinkedHashMap<>()
                        groovyFiles.findAll { File f -> observedFailures.containsKey(f) }.each { File f ->
                            groovyRefused[f] = (CompilationFailedException) observedFailures[f]
                        }
                        javaFiles.findAll { File f -> observedFailures.containsKey(f) }.each { File f ->
                            javaRefused[f] = observedFailures[f].toString()
                        }
                        if (stableGroovy || stableJava) {
                            Map<File, String> stableJavaPass1 = compileJavaTogether(
                                    stableJava, javaConfig(compilerConfig, stagedJava, [targetDirectory] + extraClasspathDirs))
                            Map<File, CompilationFailedException> stableGroovyRefused = compileTogether(
                                    stableGroovy, groovyConfig(compilerConfig, options, stagedGroovy), [stagedJava, targetDirectory])
                            stagedJava = Files.createDirectories(stagingRoot.resolve("java-${pass++}")).toFile()
                            Map<File, String> stableJavaFinal = compileJavaTogether(
                                    stableJava, javaConfig(compilerConfig, stagedJava, [stagedGroovy, targetDirectory] + extraClasspathDirs))
                            if (stableJavaPass1.keySet() != stableJavaFinal.keySet() || stableGroovyRefused || stableJavaFinal) {
                                // Conservative fallback: do not publish partially incompatible classes from a cyclic batch
                                stagedGroovy = Files.createDirectories(stagingRoot.resolve("groovy-${pass++}")).toFile()
                                stagedJava = Files.createDirectories(stagingRoot.resolve("java-${pass++}")).toFile()
                                groovyRefused.putAll(stableGroovyRefused)
                                javaRefused.putAll(stableJavaFinal)
                                stableGroovy.findAll { File f -> !groovyRefused.containsKey(f) }.each { File f ->
                                    groovyRefused.putAll(compileTogether([f], groovyConfig(compilerConfig, options, stagedGroovy), [targetDirectory]))
                                }
                                stableJava.findAll { File f -> !javaRefused.containsKey(f) }.each { File f ->
                                    javaRefused.putAll(compileJavaTogether([f], javaConfig(compilerConfig, stagedJava, [stagedGroovy, targetDirectory] + extraClasspathDirs)))
                                }
                            }
                        }
                        break
                    }
                    currentState = nextState
                }
            }

            copyDirectory(stagedGroovy.toPath(), targetDirectory.toPath())
            copyDirectory(stagedJava.toPath(), targetDirectory.toPath())

            refused.putAll(groovyRefused)
            refused.putAll(javaRefused)
        }
        finally {
            deleteRecursively(stagingRoot)
        }
        refused
    }

    private static CompilerConfiguration javaConfig(CompilerConfiguration base, File targetDirectory, List<File> extraClasspath) {
        CompilerConfiguration copy = new CompilerConfiguration(base)
        copy.setTargetDirectory(targetDirectory)
        List<String> classpath = extraClasspath.findAll { File dir -> dir != null }.collect { File dir -> dir.absolutePath }
        if (base.classpath) {
            classpath.addAll(base.classpath)
        }
        copy.setClasspathList(classpath)
        copy
    }

    private static CompilerConfiguration groovyConfig(CompilerConfiguration base, Properties options, File targetDirectory) {
        CompilerConfiguration copy = new ProjectCompilerConfiguration(base, options)
        copy.setTargetDirectory(targetDirectory)
        copy
    }

    private static void copyDirectory(Path source, Path target) {
        if (source == null || !Files.exists(source)) {
            return
        }
        Files.walk(source).withCloseable { Stream<Path> paths ->
            paths.filter { Path path -> Files.isRegularFile(path) }.forEach { Path file ->
                Path destination = target.resolve(source.relativize(file))
                Files.createDirectories(destination.parent)
                Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    /**
     * Compiles Java files together, isolating any that have errors so they do not hold back valid ones.
     * Each compilation attempt writes to an isolated temporary directory and only successful outputs are
     * copied into {@code compilerConfig.targetDirectory}, preventing failed attempts from leaking partial
     * class files.
     *
     * @return the Java files that did not compile, with their formatted diagnostics
     */
    private Map<File, String> compileJavaTogether(List<File> files, CompilerConfiguration compilerConfig) {
        Map<File, String> refused = new LinkedHashMap<>()
        if (!files) {
            return refused
        }
        JavaCompiler.CompilationResult result
        Path attemptDir = Files.createTempDirectory('grails-java-attempt')
        try {
            CompilerConfiguration attemptConfig = javaConfig(compilerConfig, attemptDir.toFile(), [compilerConfig.targetDirectory])
            result = JavaCompiler.compile(attemptConfig, files as File[])
            if (result.success) {
                if (compilerConfig.targetDirectory != null) {
                    copyDirectory(attemptDir, compilerConfig.targetDirectory.toPath())
                }
                return refused
            }
        }
        finally {
            deleteRecursively(attemptDir)
        }
        String fallbackMessage = formatJavaErrors(result.diagnostics)
        if (files.size() == 1) {
            refused[files[0]] = fallbackMessage
            return refused
        }
        Map<File, List<Diagnostic<? extends JavaFileObject>>> errorsByFile = [:].withDefault { [] }
        for (Diagnostic<? extends JavaFileObject> diagnostic : result.diagnostics) {
            if (diagnostic.kind == Diagnostic.Kind.ERROR && diagnostic.source?.toUri()?.scheme == 'file') {
                File sourceFile = new File(diagnostic.source.toUri()).canonicalFile
                errorsByFile[sourceFile].add(diagnostic)
            }
        }
        files.findAll { File file -> errorsByFile.containsKey(file.canonicalFile) }.each { File file ->
            refused[file] = formatJavaErrors(errorsByFile[file.canonicalFile])
        }
        if (!refused) {
            files.each { File file -> refused.putAll(compileJavaTogether([file], compilerConfig)) }
        }
        if (refused) {
            refused.putAll(compileJavaTogether(files - refused.keySet(), compilerConfig))
        }
        refused
    }

    private static String formatJavaErrors(List<Diagnostic<? extends JavaFileObject>> diagnostics) {
        List<Diagnostic<? extends JavaFileObject>> errors = diagnostics.findAll { Diagnostic<? extends JavaFileObject> d ->
            d.kind == Diagnostic.Kind.ERROR
        }
        List<Diagnostic<? extends JavaFileObject>> relevant = errors ?: diagnostics
        if (!relevant) {
            return 'Java compilation failed'
        }
        relevant.collect { Diagnostic<? extends JavaFileObject> d ->
            String source = d.source != null ? "${d.source.name}:${d.lineNumber}: " : ''
            "${source}${d.getMessage(Locale.default)}".toString()
        }.join('\n')
    }

    private static void deleteRecursively(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return
        }
        try {
            Files.walk(directory).withCloseable { Stream<Path> paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Path path -> Files.deleteIfExists(path) }
            }
        }
        catch (IOException e) {
            log.debug('Could not delete temporary Java compilation directory [{}]: {}', directory, e.message)
        }
    }

    /**
     * Compiles Groovy files together, without those that have errors.
     *
     * @return the files that do not compile, with the reason
     */
    private Map<File, CompilationFailedException> compileTogether(List<File> files, CompilerConfiguration compilerConfig,
            List<File> classDirectories = []) {
        Map<File, CompilationFailedException> refused = [:]
        if (!files) {
            return refused
        }
        try {
            compileGroovyFiles(compilerConfig, classDirectories, files as File[])
        } catch (CompilationFailedException e) {
            if (files.size() == 1) {
                refused[files[0]] = e
                return refused
            }
            files.findAll { File file -> hasError(e, file) }.each { File file -> refused[file] = e }
            if (!refused) {
                // not every error says which file it is in
                files.each { File file -> refused.putAll(compileTogether([file], compilerConfig, classDirectories)) }
            }
            if (refused) {
                refused.putAll(compileTogether(files - refused.keySet(), compilerConfig, classDirectories))
            }
        }
        refused
    }

    private static boolean hasError(CompilationFailedException failure, File file) {
        failure instanceof MultipleCompilationErrorsException && failure.errorCollector.errors.any { Object error ->
            error instanceof SyntaxErrorMessage && error.cause.sourceLocator && new File(error.cause.sourceLocator).canonicalFile == file.canonicalFile
        }
    }

    /**
     * The directory of the project a changed file belongs to. The application and the plugins it loaded from a directory
     * are known, so the names in the path of the file do not matter for them. The watched directories can also have
     * sources of another project, as a plugin below {@code plugins} that is loaded from its JAR, which is then found by
     * the name of the source directory.
     */
    private File findProject(File changedFile, File application) {
        Path changed = changedFile.canonicalFile.toPath()
        List<File> projects = [application]
        projects.addAll(watchedPlugins.keySet())
        File known = projects.findAll { File project ->
            SOURCE_DIRECTORIES.any { String directory -> changed.startsWith(project.toPath().resolve(directory)) }
        }.max { File project -> project.toPath().nameCount }
        if (known != null) {
            return known
        }
        for (String directory in ['grails-app', 'src/main/groovy']) {
            String segment = "/${directory}/".replace('/', File.separator)
            int index = changed.toString().indexOf(segment)
            if (index > 0) {
                return new File(changed.toString().substring(0, index))
            }
        }
        application
    }

    protected void compileGroovyFile(CompilerConfiguration compilerConfig, File changedFile) {
        List<File> classDirectories = compilerConfig.targetDirectory != null ? [compilerConfig.targetDirectory] : []
        compileGroovyFiles(compilerConfig, classDirectories, changedFile)
    }

    private void compileGroovyFiles(CompilerConfiguration compilerConfig, List<File> classDirectories, File... changedFiles) {
        ClassInjector[] classInjectors = GrailsAwareInjectionOperation.getClassInjectors()
        for (ClassInjector classInjector in classInjectors) {
            if (classInjector instanceof AbstractGrailsArtefactTransformer) {
                ((AbstractGrailsArtefactTransformer) classInjector).clearCachedState()
            }
        }
        def classLoader = new ReloadingGroovyClassLoader(Thread.currentThread().contextClassLoader, compilerConfig, classDirectories)
        def unit = new CompilationUnit(compilerConfig, null, classLoader)
        unit.addSources(changedFiles)
        unit.compile()
    }

    /**
     * Creates and returns a file change listener for notifying the plugin manager of changes.
     * @param applicationContext - The running {@link org.springframework.context.ApplicationContext}
     * @return {@link DirectoryWatcher.FileChangeListener}
     */
    protected static DirectoryWatcher.FileChangeListener createPluginManagerListener(ConfigurableApplicationContext applicationContext) {
        def pluginManager = applicationContext.getBean(GrailsPluginManager)
        return new DirectoryWatcher.FileChangeListener() {
            @Override
            void onChange(File file) {
                if (!file.name.endsWith('.groovy') && !file.name.endsWith('.java')) {
                    pluginManager.informOfFileChange(file)
                }
            }

            @Override
            void onNew(File file) {
                if (!file.name.endsWith('.groovy') && !file.name.endsWith('.java')) {
                    pluginManager.informOfFileChange(file)
                }
            }
        }
    }

    protected void configureDirectoryWatcher(DirectoryWatcher directoryWatcher, String location) {
        directoryWatcher.addWatchDirectory(new File(location, 'grails-app'), ['groovy', 'java'])
        directoryWatcher.addWatchDirectory(new File(location, 'src/main/groovy'), ['groovy', 'java'])
        directoryWatcher.addWatchDirectory(new File(location, 'src/main/java'), ['groovy', 'java'])
    }

    protected printRunStatus(ConfigurableApplicationContext applicationContext) {
        if (!(applicationContext instanceof WebServerApplicationContext)) {
            // nothing is listening: a context without a web server, such as the parent of a hierarchy
            return
        }
        try {
            GrailsApplication app = applicationContext.getBean(GrailsApplication)
            String protocol = app.config.getProperty('server.ssl.key-store') ? 'https' : 'http'
            String contextPath = app.config.getProperty('server.servlet.context-path', '')
            String hostName = app.config.getProperty('server.address', 'localhost')
            int port = ((WebServerApplicationContext) applicationContext).webServer.port
            println("Grails application running at ${protocol}://${hostName}:${port}${contextPath} in environment: ${Environment.current.name}")

        } catch (ignore) {
        }
    }

    /**
     * Static helper that can be used to run a {@link GrailsApp} from the
     * specified source using default settings.
     * @param source the source to load
     * @param args the application arguments (usually passed from a Java main method)
     * @return the running {@link org.springframework.context.ApplicationContext}
     */
    static ConfigurableApplicationContext run(Class<?> source, String... args) {
        return run([source] as Class[], args)
    }

    /**
     * Static helper that can be used to run a {@link GrailsApp} from the
     * specified sources using default settings and user supplied arguments.
     * @param sources the sources to load
     * @param args the application arguments (usually passed from a Java main method)
     * @return the running {@link org.springframework.context.ApplicationContext}
     */
    static ConfigurableApplicationContext run(Class<?>[] sources, String[] args) {
        new GrailsApp(sources).run(args)
    }

    /**
     * Retains canonical source paths of files that failed to compile so they are retried after
     * a Spring Boot DevTools context replacement, scoped to the running application and its build
     * directory. Stores only plain path strings so no objects from a replaced application class
     * loader are retained, and mirrors them to a JVM-scoped file in the build directory so they
     * also survive when {@code GrailsApp} itself is reloaded by a new class loader.
     */
    @CompileStatic
    private static final class PendingRecompilations {

        private static final String FILE_PREFIX = '.grails-pending-recompile-'
        private static final long CURRENT_PID = ProcessHandle.current().pid()
        private static final String JVM_ID = "${ManagementFactory.runtimeMXBean.name}:${ManagementFactory.runtimeMXBean.startTime}".toString()
        private static final Map<String, Set<String>> IN_MEMORY = new ConcurrentHashMap<>()
        private static final Object LOCK = new Object()

        private final String applicationPath
        private final String classesPath
        private final String scopeKey
        private final File buildDirectory
        private final File storageFile

        PendingRecompilations(File applicationDir, File buildDir, File classesDir) {
            this.applicationPath = applicationDir.canonicalPath
            this.classesPath = classesDir.canonicalPath
            this.scopeKey = "${applicationPath}\n${classesPath}".toString()
            this.buildDirectory = buildDir.canonicalFile
            this.storageFile = new File(this.buildDirectory, "${FILE_PREFIX}${CURRENT_PID}-${scopeDigest(this.scopeKey)}")
        }

        void pruneMissing() {
            synchronized (LOCK) {
                cleanDeadJvmFilesLocked()
                Set<String> paths = loadLocked()
                if (paths.removeIf { String path -> !new File(path).exists() }) {
                    saveLocked(paths)
                }
            }
        }

        List<File> pendingExcluding(Collection<File> excluded) {
            Set<String> excludedPaths = excluded.collect { File file -> file.canonicalPath } as Set<String>
            synchronized (LOCK) {
                Set<String> paths = loadLocked()
                if (paths.removeIf { String path -> !new File(path).exists() }) {
                    saveLocked(paths)
                }
                paths.findAll { String path -> !(path in excludedPaths) }.collect { String path -> new File(path) }
            }
        }

        void record(Collection<File> attempted, Collection<File> stillRefused) {
            Set<String> attemptedPaths = attempted.collect { File file -> file.canonicalPath } as Set<String>
            Set<String> refusedPaths = stillRefused.findAll { File file -> file.exists() }
                    .collect { File file -> file.canonicalPath } as Set<String>
            synchronized (LOCK) {
                Set<String> paths = loadLocked()
                paths.removeAll(attemptedPaths)
                paths.removeIf { String path -> !new File(path).exists() }
                paths.addAll(refusedPaths)
                saveLocked(paths)
            }
        }

        private Set<String> loadLocked() {
            Set<String> existing = IN_MEMORY.get(scopeKey)
            if (existing != null) {
                return new LinkedHashSet<>(existing)
            }
            Set<String> fromFile = readFromStorage()
            if (fromFile) {
                IN_MEMORY.put(scopeKey, new LinkedHashSet<>(fromFile))
            }
            fromFile
        }

        private Set<String> readFromStorage() {
            Set<String> paths = new LinkedHashSet<>()
            if (!storageFile.file) {
                return paths
            }
            try {
                List<String> lines = Files.readAllLines(storageFile.toPath(), StandardCharsets.UTF_8)
                if (lines.size() < 3 || lines[0] != JVM_ID || lines[1] != applicationPath || lines[2] != classesPath) {
                    if (lines && lines[0] != JVM_ID) {
                        Files.deleteIfExists(storageFile.toPath())
                    }
                    return paths
                }
                for (int i = 3; i < lines.size(); i++) {
                    String path = lines[i]
                    if (path) {
                        paths.add(path)
                    }
                }
            }
            catch (IOException e) {
                log.debug('Could not read pending recompilations from [{}]: {}', storageFile, e.message)
            }
            paths
        }

        private void saveLocked(Set<String> paths) {
            if (paths.isEmpty()) {
                IN_MEMORY.remove(scopeKey)
                deleteStorage()
                return
            }
            IN_MEMORY.put(scopeKey, new LinkedHashSet<>(paths))
            Path tempFile = null
            try {
                File parent = storageFile.parentFile
                if (parent != null && !parent.exists()) {
                    parent.mkdirs()
                }
                List<String> lines = [JVM_ID, applicationPath, classesPath]
                lines.addAll(paths)
                tempFile = Files.createTempFile(parent.toPath(), FILE_PREFIX, '.tmp')
                Files.write(tempFile, lines, StandardCharsets.UTF_8)
                try {
                    Files.move(tempFile, storageFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
                catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(tempFile, storageFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                tempFile = null
            }
            catch (IOException e) {
                log.debug('Could not persist pending recompilations to [{}]: {}', storageFile, e.message)
            }
            finally {
                if (tempFile != null) {
                    try {
                        Files.deleteIfExists(tempFile)
                    }
                    catch (IOException ignored) {
                    }
                }
            }
        }

        private void deleteStorage() {
            try {
                Files.deleteIfExists(storageFile.toPath())
            }
            catch (IOException e) {
                log.debug('Could not delete pending recompilations file [{}]: {}', storageFile, e.message)
            }
        }

        private void cleanDeadJvmFilesLocked() {
            if (!buildDirectory.directory) {
                return
            }
            File[] candidates = buildDirectory.listFiles({ File dir, String name ->
                name.startsWith(FILE_PREFIX) && !name.endsWith('.tmp')
            } as FilenameFilter)
            if (!candidates) {
                return
            }
            for (File candidate : candidates) {
                Long pid = parsePid(candidate.name)
                if (pid != null && pid != CURRENT_PID && ProcessHandle.of(pid).isEmpty()) {
                    try {
                        Files.deleteIfExists(candidate.toPath())
                    }
                    catch (IOException ignored) {
                    }
                }
            }
        }

        private static Long parsePid(String fileName) {
            String remainder = fileName.substring(FILE_PREFIX.length())
            int dash = remainder.indexOf('-')
            if (dash <= 0) {
                return null
            }
            try {
                return Long.valueOf(remainder.substring(0, dash))
            }
            catch (NumberFormatException ignored) {
                return null
            }
        }

        private static String scopeDigest(String scopeKey) {
            byte[] hash = MessageDigest.getInstance('SHA-256').digest(scopeKey.getBytes(StandardCharsets.UTF_8))
            StringBuilder hex = new StringBuilder(16)
            for (int i = 0; i < 8; i++) {
                hex.append(String.format(Locale.ROOT, '%02x', hash[i] & 0xff))
            }
            hex.toString()
        }
    }

    /**
     * Has the compiler read the class files of an application as they are now. Groovy keeps what it read of a class file
     * by its URL for as long as the JVM runs, and the class loader of the application keeps the class it loaded, so a
     * class would be checked against its collaborators as they were before they changed.
     */
    @CompileStatic
    private static class ReloadingGroovyClassLoader extends GroovyClassLoader {

        private final List<File> classDirectories

        ReloadingGroovyClassLoader(ClassLoader parent, CompilerConfiguration compilerConfig, List<File> classDirectories = []) {
            super(parent, compilerConfig)
            this.classDirectories = classDirectories
        }

        @Override
        URL getResource(String name) {
            if (name != null && name.endsWith('.class')) {
                String relative = name.startsWith('/') ? name.substring(1) : name
                for (File directory in classDirectories) {
                    if (directory == null) {
                        continue
                    }
                    Path base = directory.toPath().normalize()
                    Path candidate = base.resolve(relative).normalize()
                    if (candidate.startsWith(base) && Files.isRegularFile(candidate)) {
                        return versionedFileUrl(candidate.toFile())
                    }
                }
            }
            URL resource = super.getResource(name)
            if (resource?.protocol != 'file' || name == null || !name.endsWith('.class')) {
                return resource
            }
            versionedFileUrl(new File(resource.toURI()))
        }

        private static URL versionedFileUrl(File file) {
            CRC32 crc = new CRC32()
            try {
                crc.update(Files.readAllBytes(file.toPath()))
            }
            catch (IOException ignored) {
                return new URL(file.toURI().toURL(), "#${file.lastModified()}")
            }
            // a fragment makes it another URL, of the same file
            new URL(file.toURI().toURL(), "#${crc.value}-${file.length()}")
        }
    }
}
