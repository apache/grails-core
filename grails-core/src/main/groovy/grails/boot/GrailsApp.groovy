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
    private static final String PLUGIN_DESCRIPTOR_PATH = 'META-INF/grails-plugin.xml'
    private static final String GRAILS_FACTORIES_PATH = 'META-INF/grails.factories'
    private static final String AUTO_CONFIGURATION_IMPORTS_PATH =
            'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports'
    private static final Set<String> MANAGED_METADATA_PATHS = [
            PLUGIN_DESCRIPTOR_PATH,
            GRAILS_FACTORIES_PATH,
            AUTO_CONFIGURATION_IMPORTS_PATH
    ].toSet().asImmutable()

    private static boolean developmentModeActive = false
    private static DirectoryWatcher directoryWatcher
    private static volatile AtomicBoolean activeWatcher
    private static final Object RECOMPILE_LOCK = new Object()

    /**
     * The exploded plugins whose sources are watched: the directory of the project of each, and the directory its
     * classes were loaded from.
     */
    private final Map<File, File> watchedPlugins = [:]
    private volatile ClassLoader watchedClassLoader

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
            ClassLoader applicationClassLoader = applicationContext.getBean(GrailsApplication).classLoader
            watchedClassLoader = applicationClassLoader
            def redefinedClasses = new RedefinedClassWatch(applicationClassLoader)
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
                        drainChangedFiles(changedFiles, uniqueChangedFiles, watcherActive)

                        if (uniqueChangedFiles && watcherActive.get()) {
                            // Groovy files within the 'conf' directory are not compiled
                            String confPath = "${File.separator}grails-app${File.separator}conf${File.separator}"
                            List<File> changed = uniqueChangedFiles.findAll { File file -> !file.path.contains(confPath) }.toList()
                            List<File> retried = []
                            List<File> refused = []
                            if (changed) {
                                synchronized (RECOMPILE_LOCK) {
                                    if (!watcherActive.get()) {
                                        break
                                    }
                                    // what was refused may compile now that another class has changed
                                    retried = pendingRecompilations.pendingExcluding(changed)
                                    try {
                                        refused = recompile(changed, retried, compilerConfig, location, applicationClassLoader, watcherActive)
                                    }
                                    catch (IOException | RuntimeException | LinkageError e) {
                                        log.error('Development recompilation failed unexpectedly: {}', e.message, e)
                                        refused = (changed + retried).findAll { File file -> file.exists() }
                                    }
                                    if (watcherActive.get()) {
                                        pendingRecompilations.record(changed + retried, refused)
                                    }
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

    private static void drainChangedFiles(Queue<File> changedFiles, Set<File> target, AtomicBoolean watcherActive) {
        File polled
        while ((polled = changedFiles.poll()) != null) {
            target.add(polled)
        }
        if (!target || !watcherActive.get()) {
            return
        }
        // Allow a brief settle window so multi-file saves delivered across a single WatchService burst
        // coalesce into one compilation batch rather than splitting mid-save.
        long deadline = System.nanoTime() + 150_000_000L
        while (watcherActive.get() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(30L)
            }
            catch (InterruptedException ignored) {
                Thread.currentThread().interrupt()
                break
            }
            boolean receivedMore = false
            while ((polled = changedFiles.poll()) != null) {
                target.add(polled)
                receivedMore = true
            }
            if (!receivedMore) {
                break
            }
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
     * Compiles files that changed, whichever order they were saved in. Every compilation unit across
     * projects and languages is staged in isolation against the runtime classpath order and revalidated
     * until accepted outputs converge, so callers bind to the exact collaborator bytecode the runtime
     * will load and rejected sources never publish classes or plugin metadata.
     *
     * @param changedFiles the files that changed
     * @param refusedBefore files that did not compile when they changed, which was logged then
     * @return the files that do not compile
     */
    private List<File> recompile(List<File> changedFiles, List<File> refusedBefore, CompilerConfiguration compilerConfig,
            String location, ClassLoader applicationClassLoader = null, AtomicBoolean activeGuard = null) {
        File application = new File(location).canonicalFile
        changedFiles.each { File changedFile -> println("File $changedFile changed, recompiling...") }
        List<File> pending = new ArrayList<>(new LinkedHashSet<>(changedFiles + refusedBefore))
                .findAll { File file -> file.exists() }
        if (!pending) {
            return []
        }
        Map<File, Object> refused = compileBatch(pending, compilerConfig, application, applicationClassLoader, activeGuard)
        if (refused) {
            logCompilationFailures(refused.subMap(changedFiles.intersect(refused.keySet())).values())
        }
        new ArrayList<>(refused.keySet())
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
        Map<File, Object> refused = compileBatch([canonical], compilerConfig, application,
                watchedClassLoader ?: Thread.currentThread().contextClassLoader, null)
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

    private File resolveTargetDirectory(File project, File application, File loadedFrom, Properties options) {
        // the classes path is that of the application: a plugin built elsewhere is written to where its build put it
        File canonicalLoaded = loadedFrom?.canonicalFile
        boolean compiledThere = canonicalLoaded != null && (
                ProjectCompilerConfiguration.projectCompiledTo(canonicalLoaded) == project ||
                ProjectCompilerConfiguration.classesDirectory(options) == canonicalLoaded
        )
        if (compiledThere) {
            return canonicalLoaded
        }
        if (project == application) {
            return resolveClassesDirectory(project)
        }
        File configured = new File(BuildSettings.BUILD_CLASSES_PATH)
        (configured.absolute ? new File(project, 'build/classes/groovy/main') : new File(project, BuildSettings.BUILD_CLASSES_PATH)).canonicalFile
    }

    private static File resolveJavaTargetDirectory(File groovyTargetDirectory, Properties options, Set<File> runtimeClasspathSet) {
        File canonicalGroovy = groovyTargetDirectory.canonicalFile
        File recordedGroovy = ProjectCompilerConfiguration.classesDirectory(options)
        File recordedJava = ProjectCompilerConfiguration.javaClassesDirectory(options)
        boolean groovyOnRuntimeClasspath = canonicalGroovy in runtimeClasspathSet

        if (recordedJava != null && recordedGroovy == canonicalGroovy) {
            if (recordedJava in runtimeClasspathSet || !groovyOnRuntimeClasspath) {
                return recordedJava
            }
        }

        File siblingJava = siblingJavaClassesDirectory(canonicalGroovy)
        if (siblingJava != null && (siblingJava in runtimeClasspathSet || (!groovyOnRuntimeClasspath && siblingJava.directory))) {
            return siblingJava
        }

        canonicalGroovy
    }

    private static File siblingJavaClassesDirectory(File groovyTargetDirectory) {
        File languageDir = groovyTargetDirectory?.parentFile
        File classesDir = languageDir?.parentFile
        if (languageDir?.name == 'groovy' && classesDir?.name == 'classes') {
            return new File(new File(classesDir, 'java'), groovyTargetDirectory.name).canonicalFile
        }
        null
    }

    private static boolean isJavaMainSource(File file, File project) {
        file.name.endsWith('.java') && file.canonicalFile.toPath().startsWith(project.canonicalFile.toPath().resolve('src/main/java'))
    }

    private Map<File, Object> compileBatch(List<File> pendingFiles, CompilerConfiguration compilerConfig,
            File application, ClassLoader applicationClassLoader, AtomicBoolean activeGuard = null) {
        ClassLoader parentLoader = applicationClassLoader ?: watchedClassLoader ?: Thread.currentThread().contextClassLoader
        List<File> runtimeEntries = JavaCompiler.runtimeClasspathEntries(parentLoader, Thread.currentThread().contextClassLoader)
        Set<File> runtimeClasspathSet = new LinkedHashSet<>(runtimeEntries)

        Map<File, List<File>> byProject = pendingFiles.groupBy { File file -> findProject(file, application) }
        List<File> pluginOrder = new ArrayList<>(watchedPlugins.keySet())
        List<Map.Entry<File, List<File>>> orderedProjects = new ArrayList<>(byProject.entrySet())
        orderedProjects.sort { Map.Entry<File, List<File>> a, Map.Entry<File, List<File>> b ->
            int rankA = a.key == application ? 1 : 0
            int rankB = b.key == application ? 1 : 0
            if (rankA != rankB) {
                return rankA <=> rankB
            }
            int idxA = pluginOrder.indexOf(a.key)
            int idxB = pluginOrder.indexOf(b.key)
            if (idxA >= 0 && idxB >= 0) {
                return idxA <=> idxB
            }
            if (idxA >= 0) {
                return -1
            }
            if (idxB >= 0) {
                return 1
            }
            a.key.canonicalPath <=> b.key.canonicalPath
        }

        Map<File, Object> preRefused = new LinkedHashMap<>()
        List<CompilationSlot> slots = []
        Set<File> extraLiveDirs = new LinkedHashSet<>()

        // Register all watched plugin directories (Groovy and Java) as fallback live dirs when not on runtimeEntries
        for (Map.Entry<File, File> watched : watchedPlugins.entrySet()) {
            File pluginDir = watched.key
            File loadedFrom = watched.value
            if (loadedFrom != null) {
                File canonicalLoaded = loadedFrom.canonicalFile
                Properties pluginOptions = ProjectCompilerConfiguration.recordedOptions(pluginDir, canonicalLoaded)
                File pluginJavaDir = resolveJavaTargetDirectory(canonicalLoaded, pluginOptions, runtimeClasspathSet)
                if (pluginJavaDir != canonicalLoaded) {
                    extraLiveDirs.add(pluginJavaDir)
                }
                extraLiveDirs.add(canonicalLoaded)
            }
        }

        boolean javaAvailable = JavaCompiler.isAvailable()
        for (Map.Entry<File, List<File>> entry : orderedProjects) {
            File project = entry.key
            List<File> files = entry.value
            File loadedFrom = watchedPlugins[project]
            Properties options = ProjectCompilerConfiguration.recordedOptions(project, loadedFrom)
            File groovyTargetDir = resolveTargetDirectory(project, application, loadedFrom, options)
            File javaTargetDir = resolveJavaTargetDirectory(groovyTargetDir, options, runtimeClasspathSet)
            if (javaTargetDir != groovyTargetDir) {
                extraLiveDirs.add(javaTargetDir)
            }
            extraLiveDirs.add(groovyTargetDir)
            compilerConfig.setTargetDirectory(groovyTargetDir)

            List<File> javaMainFiles = []
            List<File> groovyJointJavaFiles = []
            List<File> groovyFiles = []
            for (File file : files) {
                if (file.name.endsWith('.java')) {
                    if (javaTargetDir != groovyTargetDir && isJavaMainSource(file, project)) {
                        javaMainFiles.add(file)
                    } else {
                        groovyJointJavaFiles.add(file)
                    }
                } else {
                    groovyFiles.add(file)
                }
            }

            if ((javaMainFiles || groovyJointJavaFiles) && !javaAvailable) {
                List<File> allJava = javaMainFiles + groovyJointJavaFiles
                String message = "Cannot recompile ${allJava*.name}, the current JVM is not a JDK (recompilation will not work on a JRE missing the compiler APIs)."
                allJava.each { File javaFile -> preRefused[javaFile] = message }
                javaMainFiles = []
                groovyJointJavaFiles = []
            }

            if (javaMainFiles) {
                slots.add(new CompilationSlot(project, SlotKind.JAVA_MAIN, javaTargetDir, javaTargetDir, options, javaMainFiles))
            }
            if (groovyJointJavaFiles) {
                slots.add(new CompilationSlot(project, SlotKind.GROOVY_JOINT_JAVA, groovyTargetDir, javaTargetDir, options, groovyJointJavaFiles))
            }
            if (groovyFiles) {
                slots.add(new CompilationSlot(project, SlotKind.GROOVY, groovyTargetDir, javaTargetDir, options, groovyFiles))
            }
        }

        if (slots.isEmpty()) {
            return preRefused
        }

        Path stagingRoot = Files.createTempDirectory('grails-recompile')
        try {
            convergeSlots(slots, runtimeEntries, extraLiveDirs, compilerConfig, parentLoader, stagingRoot)
            if (activeGuard != null && !activeGuard.get()) {
                return preRefused
            }
            publishSlots(slots)

            Map<File, Object> finalRefused = new LinkedHashMap<>(preRefused)
            for (CompilationSlot slot : slots) {
                finalRefused.putAll(slot.refused)
            }
            return finalRefused
        }
        finally {
            deleteRecursively(stagingRoot)
        }
    }

    private void convergeSlots(List<CompilationSlot> slots, List<File> runtimeEntries, Set<File> extraLiveDirs,
            CompilerConfiguration baseConfig, ClassLoader parentLoader, Path stagingRoot) {
        int[] passCounter = [0] as int[]
        if (slots.size() == 1) {
            runSlot(slots[0], slots, 0, runtimeEntries, extraLiveDirs, baseConfig, parentLoader, stagingRoot, passCounter)
            return
        }

        Map<File, Object> observedFailures = new LinkedHashMap<>()
        Set<List<Object>> seenStates = new LinkedHashSet<>()
        int maxRounds = Math.max(16, slots.size() * 4)

        for (int round = 0; round < maxRounds; round++) {
            boolean anyRan = false
            for (int i = 0; i < slots.size(); i++) {
                CompilationSlot slot = slots[i]
                Map<Integer, String> otherDigests = otherSlotDigests(slots, i)
                if (slot.lastSeenOtherDigests != null && slot.lastSeenOtherDigests == otherDigests) {
                    continue
                }
                anyRan = true
                runSlot(slot, slots, i, runtimeEntries, extraLiveDirs, baseConfig, parentLoader, stagingRoot, passCounter)
                slot.lastSeenOtherDigests = otherDigests
                observedFailures.putAll(slot.refused)
            }

            if (!anyRan || allSlotsUpToDate(slots)) {
                return
            }

            List<Set<File>> currentRefusedSets = slots.collect { CompilationSlot s ->
                (Set<File>) new LinkedHashSet<File>(s.refused.keySet())
            }
            List<String> currentDigests = slots.collect { CompilationSlot s -> s.outputDigest }
            List<Object> stateKey = [currentRefusedSets, currentDigests] as List<Object>

            if (!seenStates.add(stateKey)) {
                breakCycle(slots, observedFailures, runtimeEntries, extraLiveDirs, baseConfig, parentLoader, stagingRoot, passCounter)
                return
            }
        }

        // Unconditional iteration cap exhausted without digest convergence: refuse unconverged outputs
        // rather than publishing incompatible bytecode.
        breakCycle(slots, observedFailures, runtimeEntries, extraLiveDirs, baseConfig, parentLoader, stagingRoot, passCounter)
    }

    private void breakCycle(List<CompilationSlot> slots, Map<File, Object> observedFailures,
            List<File> runtimeEntries, Set<File> extraLiveDirs, CompilerConfiguration baseConfig,
            ClassLoader parentLoader, Path stagingRoot, int[] passCounter) {
        Map<CompilationSlot, Map<File, Object>> droppedBySlot = new LinkedHashMap<>()
        boolean droppedAny = false
        for (int i = 0; i < slots.size(); i++) {
            CompilationSlot slot = slots[i]
            boolean slotOutOfDate = slot.lastSeenOtherDigests == null || slot.lastSeenOtherDigests != otherSlotDigests(slots, i)
            Map<File, Object> dropped = new LinkedHashMap<>()
            List<File> stable = []
            for (File file : slot.activeFiles) {
                if (observedFailures.containsKey(file)) {
                    dropped[file] = observedFailures[file]
                    droppedAny = true
                } else if (observedFailures.isEmpty() && slotOutOfDate) {
                    dropped[file] = 'Compilation did not converge across changed files'
                    droppedAny = true
                } else {
                    stable.add(file)
                }
            }
            droppedBySlot[slot] = dropped
            slot.activeFiles = stable
            slot.stagedDir = null
            slot.outputDigest = ''
            slot.deletedFactories = false
            slot.refused = new LinkedHashMap<>(dropped)
            slot.lastSeenOtherDigests = null
        }

        List<CompilationSlot> activeSlots = slots.findAll { CompilationSlot s -> !s.activeFiles.isEmpty() }
        if (activeSlots.isEmpty()) {
            return
        }

        boolean converged = droppedAny && convergeStableSubset(activeSlots, runtimeEntries, extraLiveDirs, baseConfig, parentLoader, stagingRoot, passCounter)
        if (!converged) {
            for (CompilationSlot slot : activeSlots) {
                slot.stagedDir = null
                slot.outputDigest = ''
                slot.deletedFactories = false
                for (File file : slot.activeFiles) {
                    if (!slot.refused.containsKey(file)) {
                        slot.refused[file] = 'Compilation failed due to cyclic dependency between changed files'
                    }
                }
            }
        }

        for (CompilationSlot slot : slots) {
            Map<File, Object> merged = new LinkedHashMap<>(droppedBySlot[slot])
            merged.putAll(slot.refused)
            slot.refused = merged
        }
    }

    private boolean convergeStableSubset(List<CompilationSlot> activeSlots, List<File> runtimeEntries,
            Set<File> extraLiveDirs, CompilerConfiguration baseConfig, ClassLoader parentLoader,
            Path stagingRoot, int[] passCounter) {
        if (activeSlots.size() == 1) {
            runSlot(activeSlots[0], activeSlots, 0, runtimeEntries, extraLiveDirs, baseConfig, parentLoader, stagingRoot, passCounter)
            return true
        }
        Set<List<Object>> seenStates = new LinkedHashSet<>()
        int maxRounds = activeSlots.size() * 2 + 2
        for (int round = 0; round < maxRounds; round++) {
            boolean anyRan = false
            for (int i = 0; i < activeSlots.size(); i++) {
                CompilationSlot slot = activeSlots[i]
                Map<Integer, String> otherDigests = otherSlotDigests(activeSlots, i)
                if (slot.lastSeenOtherDigests != null && slot.lastSeenOtherDigests == otherDigests) {
                    continue
                }
                anyRan = true
                runSlot(slot, activeSlots, i, runtimeEntries, extraLiveDirs, baseConfig, parentLoader, stagingRoot, passCounter)
                slot.lastSeenOtherDigests = otherDigests
            }
            if (!anyRan || allSlotsUpToDate(activeSlots)) {
                return true
            }
            List<Set<File>> currentRefusedSets = activeSlots.collect { CompilationSlot s ->
                (Set<File>) new LinkedHashSet<File>(s.refused.keySet())
            }
            List<String> currentDigests = activeSlots.collect { CompilationSlot s -> s.outputDigest }
            if (!seenStates.add([currentRefusedSets, currentDigests] as List<Object>)) {
                return false
            }
        }
        false
    }

    private void runSlot(CompilationSlot slot, List<CompilationSlot> allSlots, int slotIndex,
            List<File> runtimeEntries, Set<File> extraLiveDirs, CompilerConfiguration baseConfig,
            ClassLoader parentLoader, Path stagingRoot, int[] passCounter) {
        File stageDir = Files.createDirectories(stagingRoot.resolve("slot-${slotIndex}-pass-${passCounter[0]++}")).toFile()
        List<File> effectiveClasspath = buildEffectiveClasspath(runtimeEntries, allSlots, slotIndex, extraLiveDirs)
        slot.stagedDir = stageDir
        slot.deletedFactories = false

        if (slot.kind == SlotKind.GROOVY) {
            boolean[] deletedFactoriesOut = [false] as boolean[]
            Map<File, CompilationFailedException> groovyRefused = compileGroovySlot(
                    slot.activeFiles, stageDir, slot.liveTargetDir, baseConfig, slot.options,
                    effectiveClasspath, parentLoader, deletedFactoriesOut)
            slot.refused = new LinkedHashMap<File, Object>(groovyRefused)
            slot.deletedFactories = deletedFactoriesOut[0]
        } else {
            Map<File, String> javaRefused = compileJavaSlot(
                    slot.activeFiles, stageDir, slot.liveTargetDir, baseConfig, effectiveClasspath)
            slot.refused = new LinkedHashMap<File, Object>(javaRefused)
        }
        slot.outputDigest = computeClassOutputDigest(stageDir)
    }

    private static Map<Integer, String> otherSlotDigests(List<CompilationSlot> slots, int currentIndex) {
        Map<Integer, String> digests = new LinkedHashMap<>()
        for (int j = 0; j < slots.size(); j++) {
            if (j != currentIndex) {
                digests[j] = slots[j].outputDigest
            }
        }
        digests
    }

    private static boolean allSlotsUpToDate(List<CompilationSlot> slots) {
        for (int i = 0; i < slots.size(); i++) {
            CompilationSlot slot = slots[i]
            if (slot.lastSeenOtherDigests == null || slot.lastSeenOtherDigests != otherSlotDigests(slots, i)) {
                return false
            }
        }
        true
    }

    private static List<File> buildEffectiveClasspath(List<File> runtimeEntries, List<CompilationSlot> slots,
            int currentSlotIndex, Set<File> extraLiveDirs) {
        Map<File, List<File>> overlaysByLiveDir = new LinkedHashMap<>()
        for (int j = 0; j < slots.size(); j++) {
            if (j == currentSlotIndex) {
                continue
            }
            CompilationSlot other = slots[j]
            if (other.stagedDir != null) {
                overlaysByLiveDir.computeIfAbsent(other.liveTargetDir) { [] }.add(other.stagedDir)
            }
        }

        List<File> result = []
        Set<File> added = new LinkedHashSet<>()
        for (File runtimeEntry : runtimeEntries) {
            List<File> overlays = overlaysByLiveDir.get(runtimeEntry)
            if (overlays) {
                for (File overlay : overlays) {
                    if (added.add(overlay)) {
                        result.add(overlay)
                    }
                }
            }
            if (added.add(runtimeEntry)) {
                result.add(runtimeEntry)
            }
        }
        for (File extraLive : extraLiveDirs) {
            if (extraLive == null) {
                continue
            }
            File canonicalExtra = extraLive.canonicalFile
            List<File> overlays = overlaysByLiveDir.get(canonicalExtra)
            if (overlays) {
                for (File overlay : overlays) {
                    if (added.add(overlay)) {
                        result.add(overlay)
                    }
                }
            }
            if (added.add(canonicalExtra)) {
                result.add(canonicalExtra)
            }
        }
        result
    }

    private static List<File> insertOverlayBeforeLiveDir(List<File> classpath, File overlayDir, File liveTargetDir) {
        List<File> result = []
        boolean inserted = false
        for (File entry : classpath) {
            if (!inserted && entry == liveTargetDir) {
                result.add(overlayDir)
                inserted = true
            }
            result.add(entry)
        }
        if (!inserted) {
            result.add(overlayDir)
        }
        result
    }

    private static void publishSlots(List<CompilationSlot> slots) {
        // First publish all non-metadata outputs (.class files) atomically so concurrent class loaders
        // never observe partially written classes and descriptors never reference missing classes.
        for (CompilationSlot slot : slots) {
            if (slot.stagedDir != null && slot.stagedDir.directory) {
                publishDirectoryAtomicallyExcluding(slot.stagedDir.toPath(), slot.liveTargetDir.toPath(), MANAGED_METADATA_PATHS)
            }
        }
        // Then publish updated metadata atomically.
        for (CompilationSlot slot : slots) {
            if (slot.kind == SlotKind.GROOVY && slot.stagedDir != null && slot.stagedDir.directory) {
                publishGroovyMetadata(slot.stagedDir.toPath(), slot.liveTargetDir.toPath(),
                        slot.companionJavaTargetDir?.toPath(), slot.deletedFactories)
            }
        }
    }

    private static void publishGroovyMetadata(Path stagedDir, Path liveTargetDir, Path javaTargetDir, boolean deletedFactories) {
        publishMetadataFileIfChanged(stagedDir.resolve(PLUGIN_DESCRIPTOR_PATH), liveTargetDir.resolve(PLUGIN_DESCRIPTOR_PATH))

        Path stagedFactories = stagedDir.resolve(GRAILS_FACTORIES_PATH)
        Path liveFactories = liveTargetDir.resolve(GRAILS_FACTORIES_PATH)
        if (Files.isRegularFile(stagedFactories)) {
            publishMetadataFileIfChanged(stagedFactories, liveFactories)
        } else if (deletedFactories && Files.isRegularFile(liveFactories)) {
            Files.deleteIfExists(liveFactories)
        }

        Path stagedImports = stagedDir.resolve(AUTO_CONFIGURATION_IMPORTS_PATH)
        if (Files.isRegularFile(stagedImports)) {
            publishAutoConfigurationImports(stagedImports, liveTargetDir, javaTargetDir)
        }
    }

    private static void publishMetadataFileIfChanged(Path stagedFile, Path liveFile) {
        if (!Files.isRegularFile(stagedFile)) {
            return
        }
        byte[] stagedBytes = Files.readAllBytes(stagedFile)
        if (Files.isRegularFile(liveFile) && Arrays.equals(stagedBytes, Files.readAllBytes(liveFile))) {
            return
        }
        writeAtomically(liveFile, stagedBytes)
    }

    private static void publishAutoConfigurationImports(Path stagedImports, Path liveTargetDir, Path javaTargetDir) {
        Set<String> merged = new TreeSet<>()
        Path liveImports = liveTargetDir.resolve(AUTO_CONFIGURATION_IMPORTS_PATH)
        if (Files.isRegularFile(liveImports)) {
            for (String line : Files.readAllLines(liveImports, StandardCharsets.UTF_8)) {
                String trimmed = line.trim()
                if (trimmed && !trimmed.startsWith('#')) {
                    String relativeClass = trimmed.replace('.', File.separator) + '.class'
                    boolean existsInGroovy = Files.isRegularFile(liveTargetDir.resolve(relativeClass))
                    boolean existsInJava = javaTargetDir != null && Files.isRegularFile(javaTargetDir.resolve(relativeClass))
                    if (existsInGroovy || existsInJava) {
                        merged.add(trimmed)
                    }
                }
            }
        }
        for (String line : Files.readAllLines(stagedImports, StandardCharsets.UTF_8)) {
            String trimmed = line.trim()
            if (trimmed && !trimmed.startsWith('#')) {
                merged.add(trimmed)
            }
        }
        if (merged) {
            byte[] content = (merged.join('\n') + '\n').getBytes(StandardCharsets.UTF_8)
            if (!Files.isRegularFile(liveImports) || !Arrays.equals(content, Files.readAllBytes(liveImports))) {
                writeAtomically(liveImports, content)
            }
        }
    }

    private static void writeAtomically(Path target, byte[] bytes) {
        Files.createDirectories(target.parent)
        Path tempFile = Files.createTempFile(target.parent, ".${target.fileName}-", '.tmp')
        try {
            Files.write(tempFile, bytes)
            try {
                Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
            catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING)
            }
            tempFile = null
        }
        finally {
            if (tempFile != null) {
                Files.deleteIfExists(tempFile)
            }
        }
    }

    private static void seedGroovyMetadata(File liveGroovyTargetDir, Path attemptDir) {
        if (liveGroovyTargetDir == null || !liveGroovyTargetDir.directory) {
            return
        }
        Path liveRoot = liveGroovyTargetDir.toPath()
        for (String relativePath : [PLUGIN_DESCRIPTOR_PATH, GRAILS_FACTORIES_PATH]) {
            Path source = liveRoot.resolve(relativePath)
            if (Files.isRegularFile(source)) {
                Path destination = attemptDir.resolve(relativePath)
                Files.createDirectories(destination.parent)
                Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private static CompilerConfiguration javaConfig(CompilerConfiguration base, File targetDirectory, List<File> effectiveClasspath) {
        CompilerConfiguration copy = new CompilerConfiguration(base)
        copy.setTargetDirectory(targetDirectory)
        Set<String> classpath = new LinkedHashSet<>()
        for (File dir : effectiveClasspath) {
            if (dir != null) {
                classpath.add(dir.absolutePath)
            }
        }
        if (base.classpath) {
            for (String entry : base.classpath) {
                if (entry) {
                    File file = new File(entry)
                    try {
                        classpath.add(file.canonicalPath)
                    }
                    catch (IOException ignored) {
                        classpath.add(file.absolutePath)
                    }
                }
            }
        }
        copy.setClasspathList(new ArrayList<>(classpath))
        copy
    }

    private static CompilerConfiguration groovyConfig(CompilerConfiguration base, Properties options, File targetDirectory) {
        CompilerConfiguration copy = new ProjectCompilerConfiguration(base, options)
        copy.setTargetDirectory(targetDirectory)
        copy
    }

    private static void copyDirectory(Path source, Path target) {
        copyDirectoryExcluding(source, target, Collections.<String>emptySet())
    }

    private static void copyDirectoryExcluding(Path source, Path target, Set<String> excludedRelativePaths) {
        if (source == null || !Files.exists(source)) {
            return
        }
        Files.walk(source).withCloseable { Stream<Path> paths ->
            paths.filter { Path path -> Files.isRegularFile(path) }.forEach { Path file ->
                Path relative = source.relativize(file)
                String normalized = relative.toString().replace(File.separator, '/')
                if (normalized in excludedRelativePaths) {
                    return
                }
                Path destination = target.resolve(relative)
                Files.createDirectories(destination.parent)
                Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private static void publishDirectoryAtomicallyExcluding(Path source, Path target, Set<String> excludedRelativePaths) {
        if (source == null || !Files.exists(source)) {
            return
        }
        Files.walk(source).withCloseable { Stream<Path> paths ->
            paths.filter { Path path -> Files.isRegularFile(path) }.forEach { Path file ->
                Path relative = source.relativize(file)
                String normalized = relative.toString().replace(File.separator, '/')
                if (normalized in excludedRelativePaths) {
                    return
                }
                Path destination = target.resolve(relative)
                writeAtomically(destination, Files.readAllBytes(file))
            }
        }
    }

    private static String computeClassOutputDigest(File directory) {
        if (directory == null || !directory.directory) {
            return ''
        }
        Path root = directory.toPath()
        List<Path> classFiles = []
        Files.walk(root).withCloseable { Stream<Path> paths ->
            paths.filter { Path p -> Files.isRegularFile(p) && p.fileName.toString().endsWith('.class') }
                    .sorted()
                    .forEach { Path p -> classFiles.add(p) }
        }
        if (classFiles.isEmpty()) {
            return ''
        }
        MessageDigest digest = MessageDigest.getInstance('SHA-256')
        for (Path classFile : classFiles) {
            String relative = root.relativize(classFile).toString().replace(File.separator, '/')
            digest.update(relative.getBytes(StandardCharsets.UTF_8))
            digest.update((byte) 0)
            digest.update(Files.readAllBytes(classFile))
            digest.update((byte) 0)
        }
        byte[] bytes = digest.digest()
        StringBuilder hex = new StringBuilder(bytes.length * 2)
        for (byte b : bytes) {
            hex.append(String.format(Locale.ROOT, '%02x', b & 0xff))
        }
        hex.toString()
    }

    /**
     * Compiles Java files together into an isolated stage directory, isolating any that have errors
     * so they do not hold back valid ones or leak partial class files.
     *
     * @return the Java files that did not compile, with their formatted diagnostics
     */
    private Map<File, String> compileJavaSlot(List<File> files, File stageDir, File liveTargetDir,
            CompilerConfiguration baseConfig, List<File> effectiveClasspath) {
        Map<File, String> refused = new LinkedHashMap<>()
        if (!files) {
            return refused
        }
        JavaCompiler.CompilationResult result = compileJavaAttempt(files, stageDir, baseConfig, effectiveClasspath)
        if (result.success) {
            return refused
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
            return probeJavaUnlocated(files, stageDir, liveTargetDir, baseConfig, effectiveClasspath, fallbackMessage)
        }
        refused.putAll(compileJavaSlot(files - refused.keySet(), stageDir, liveTargetDir, baseConfig, effectiveClasspath))
        refused
    }

    private Map<File, String> probeJavaUnlocated(List<File> files, File stageDir, File liveTargetDir,
            CompilerConfiguration baseConfig, List<File> effectiveClasspath, String fallbackMessage) {
        List<File> accepted = []
        Map<File, String> refused = new LinkedHashMap<>()
        for (File file : files) {
            JavaCompiler.CompilationResult single = compileJavaAttempt([file], null, baseConfig, effectiveClasspath)
            if (single.success) {
                accepted.add(file)
            } else {
                refused[file] = formatJavaErrors(single.diagnostics)
            }
        }
        if (accepted.isEmpty()) {
            return refused
        }
        if (refused.isEmpty()) {
            files.each { File file -> refused[file] = fallbackMessage }
            return refused
        }
        Path probeOverlay = Files.createTempDirectory('grails-java-probe')
        try {
            boolean grew = true
            while (grew && refused) {
                grew = false
                Path passOverlay = Files.createTempDirectory(probeOverlay, 'ok-')
                JavaCompiler.CompilationResult okResult = compileJavaAttempt(accepted, passOverlay.toFile(), baseConfig, effectiveClasspath)
                if (!okResult.success) {
                    break
                }
                List<File> probeClasspath = insertOverlayBeforeLiveDir(effectiveClasspath, passOverlay.toFile(), liveTargetDir)
                List<File> promoted = []
                for (File candidate : new ArrayList<File>(refused.keySet())) {
                    JavaCompiler.CompilationResult retry = compileJavaAttempt([candidate], null, baseConfig, probeClasspath)
                    if (retry.success) {
                        promoted.add(candidate)
                    }
                }
                if (promoted) {
                    promoted.each { File file ->
                        refused.remove(file)
                        accepted.add(file)
                    }
                    grew = true
                }
            }
        }
        finally {
            deleteRecursively(probeOverlay)
        }
        if (accepted.size() >= files.size()) {
            files.each { File file -> refused[file] = fallbackMessage }
            return refused
        }
        refused.putAll(compileJavaSlot(accepted, stageDir, liveTargetDir, baseConfig, effectiveClasspath))
        refused
    }

    private JavaCompiler.CompilationResult compileJavaAttempt(List<File> files, File destinationDir,
            CompilerConfiguration baseConfig, List<File> effectiveClasspath) {
        Path attemptDir = Files.createTempDirectory('grails-java-attempt')
        try {
            CompilerConfiguration attemptConfig = javaConfig(baseConfig, attemptDir.toFile(), effectiveClasspath)
            JavaCompiler.CompilationResult result = JavaCompiler.compile(attemptConfig, files as File[])
            if (result.success && destinationDir != null) {
                copyDirectory(attemptDir, destinationDir.toPath())
            }
            return result
        }
        finally {
            deleteRecursively(attemptDir)
        }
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
            log.debug('Could not delete temporary compilation directory [{}]: {}', directory, e.message)
        }
    }

    /**
     * Compiles Groovy files together into an isolated stage directory, seeded with existing live
     * plugin metadata so failed attempts never register refused classes and accepted subsets preserve
     * untouched registrations.
     *
     * @return the files that do not compile, with the reason
     */
    private Map<File, CompilationFailedException> compileGroovySlot(List<File> files, File stageDir,
            File liveGroovyTargetDir, CompilerConfiguration baseConfig, Properties options,
            List<File> classDirectories, ClassLoader parentLoader, boolean[] deletedFactoriesOut) {
        Map<File, CompilationFailedException> refused = new LinkedHashMap<>()
        if (!files) {
            return refused
        }
        try {
            compileGroovyAttempt(files, stageDir, liveGroovyTargetDir, baseConfig, options, classDirectories, parentLoader, deletedFactoriesOut)
        }
        catch (CompilationFailedException e) {
            if (files.size() == 1) {
                refused[files[0]] = e
                return refused
            }
            files.findAll { File file -> hasError(e, file) }.each { File file -> refused[file] = e }
            if (!refused) {
                return probeGroovyUnlocated(files, stageDir, liveGroovyTargetDir, baseConfig, options,
                        classDirectories, parentLoader, deletedFactoriesOut, e)
            }
            refused.putAll(compileGroovySlot(files - refused.keySet(), stageDir, liveGroovyTargetDir, baseConfig,
                    options, classDirectories, parentLoader, deletedFactoriesOut))
        }
        refused
    }

    private Map<File, CompilationFailedException> probeGroovyUnlocated(List<File> files, File stageDir,
            File liveGroovyTargetDir, CompilerConfiguration baseConfig, Properties options,
            List<File> classDirectories, ClassLoader parentLoader, boolean[] deletedFactoriesOut,
            CompilationFailedException batchFailure) {
        List<File> accepted = []
        Map<File, CompilationFailedException> refused = new LinkedHashMap<>()
        for (File file : files) {
            try {
                compileGroovyAttempt([file], null, liveGroovyTargetDir, baseConfig, options, classDirectories, parentLoader, null)
                accepted.add(file)
            }
            catch (CompilationFailedException e) {
                refused[file] = e
            }
        }
        if (accepted.isEmpty()) {
            return refused
        }
        if (refused.isEmpty()) {
            files.each { File file -> refused[file] = batchFailure }
            return refused
        }
        Path probeOverlay = Files.createTempDirectory('grails-groovy-probe')
        try {
            boolean grew = true
            while (grew && refused) {
                grew = false
                Path passOverlay = Files.createTempDirectory(probeOverlay, 'ok-')
                try {
                    compileGroovyAttempt(accepted, passOverlay.toFile(), liveGroovyTargetDir, baseConfig, options,
                            classDirectories, parentLoader, null)
                }
                catch (CompilationFailedException ignored) {
                    break
                }
                List<File> probeClassDirs = insertOverlayBeforeLiveDir(classDirectories, passOverlay.toFile(), liveGroovyTargetDir)
                List<File> promoted = []
                for (File candidate : new ArrayList<File>(refused.keySet())) {
                    try {
                        compileGroovyAttempt([candidate], null, liveGroovyTargetDir, baseConfig, options,
                                probeClassDirs, parentLoader, null)
                        promoted.add(candidate)
                    }
                    catch (CompilationFailedException ignored) {
                    }
                }
                if (promoted) {
                    promoted.each { File file ->
                        refused.remove(file)
                        accepted.add(file)
                    }
                    grew = true
                }
            }
        }
        finally {
            deleteRecursively(probeOverlay)
        }
        if (accepted.size() >= files.size()) {
            files.each { File file -> refused[file] = batchFailure }
            return refused
        }
        refused.putAll(compileGroovySlot(accepted, stageDir, liveGroovyTargetDir, baseConfig, options,
                classDirectories, parentLoader, deletedFactoriesOut))
        refused
    }

    private void compileGroovyAttempt(List<File> files, File destinationDir, File liveGroovyTargetDir,
            CompilerConfiguration baseConfig, Properties options, List<File> classDirectories,
            ClassLoader parentLoader, boolean[] deletedFactoriesOut) {
        Path attemptDir = Files.createTempDirectory('grails-groovy-attempt')
        try {
            seedGroovyMetadata(liveGroovyTargetDir, attemptDir)
            boolean hadFactories = Files.isRegularFile(attemptDir.resolve(GRAILS_FACTORIES_PATH))
            CompilerConfiguration attemptConfig = groovyConfig(baseConfig, options, attemptDir.toFile())
            compileGroovyFiles(attemptConfig, classDirectories, parentLoader, files as File[])
            if (destinationDir != null) {
                copyDirectory(attemptDir, destinationDir.toPath())
                if (deletedFactoriesOut != null && hadFactories && !Files.isRegularFile(attemptDir.resolve(GRAILS_FACTORIES_PATH))) {
                    deletedFactoriesOut[0] = true
                }
            }
        }
        finally {
            deleteRecursively(attemptDir)
        }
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
        for (String directory in SOURCE_DIRECTORIES) {
            String segment = "/${directory}/".replace('/', File.separator)
            int index = changed.toString().indexOf(segment)
            if (index > 0) {
                return new File(changed.toString().substring(0, index))
            }
        }
        application
    }

    protected void compileGroovyFile(CompilerConfiguration compilerConfig, File changedFile) {
        File liveTargetDir = compilerConfig.targetDirectory
        ClassLoader parentLoader = watchedClassLoader ?: Thread.currentThread().contextClassLoader
        List<File> runtimeEntries = JavaCompiler.runtimeClasspathEntries(parentLoader, Thread.currentThread().contextClassLoader)
        List<File> classpathEntries = new ArrayList<>(runtimeEntries)
        if (liveTargetDir != null) {
            File canonicalTarget = liveTargetDir.canonicalFile
            if (!(canonicalTarget in classpathEntries)) {
                classpathEntries.add(canonicalTarget)
            }
            Path stageDir = Files.createTempDirectory('grails-groovy-single')
            try {
                boolean deletedFactories = false
                Path attemptDir = Files.createTempDirectory(stageDir, 'attempt-')
                seedGroovyMetadata(canonicalTarget, attemptDir)
                boolean hadFactories = Files.isRegularFile(attemptDir.resolve(GRAILS_FACTORIES_PATH))
                CompilerConfiguration attemptConfig
                if (compilerConfig instanceof ProjectCompilerConfiguration) {
                    attemptConfig = ((ProjectCompilerConfiguration) compilerConfig).withTargetDirectory(attemptDir.toFile())
                } else {
                    attemptConfig = new CompilerConfiguration(compilerConfig)
                    attemptConfig.setTargetDirectory(attemptDir.toFile())
                }
                compileGroovyFiles(attemptConfig, classpathEntries, parentLoader, changedFile)
                publishDirectoryAtomicallyExcluding(attemptDir, canonicalTarget.toPath(), MANAGED_METADATA_PATHS)
                if (hadFactories && !Files.isRegularFile(attemptDir.resolve(GRAILS_FACTORIES_PATH))) {
                    deletedFactories = true
                }
                publishGroovyMetadata(attemptDir, canonicalTarget.toPath(), siblingJavaClassesDirectory(canonicalTarget)?.toPath(), deletedFactories)
            }
            finally {
                deleteRecursively(stageDir)
            }
            return
        }
        compileGroovyFiles(compilerConfig, classpathEntries, parentLoader, changedFile)
    }

    private void compileGroovyFiles(CompilerConfiguration compilerConfig, List<File> classDirectories,
            ClassLoader parentLoader, File... changedFiles) {
        ClassInjector[] classInjectors = GrailsAwareInjectionOperation.getClassInjectors()
        for (ClassInjector classInjector in classInjectors) {
            if (classInjector instanceof AbstractGrailsArtefactTransformer) {
                ((AbstractGrailsArtefactTransformer) classInjector).clearCachedState()
            }
        }
        def classLoader = new ReloadingGroovyClassLoader(parentLoader ?: Thread.currentThread().contextClassLoader, compilerConfig, classDirectories)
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
     * Has the compiler read the class files of an application as they are now, preserving the exact
     * runtime classpath order across both directories and JARs while letting staged overlays win
     * ahead of their owning live directories. Groovy keeps what it read of a class file by its URL
     * for as long as the JVM runs, and the class loader of the application keeps the class it
     * loaded, so a class would otherwise be checked against its collaborators as they were before
     * they changed.
     */
    @CompileStatic
    private static class ReloadingGroovyClassLoader extends GroovyClassLoader {

        private final Map<File, Integer> entryPositions = new LinkedHashMap<>()
        private final List<IndexedDirectory> indexedDirectories = []

        ReloadingGroovyClassLoader(ClassLoader parent, CompilerConfiguration compilerConfig, List<File> classpathEntries = []) {
            super(parent, compilerConfig)
            int index = 0
            for (File entry : classpathEntries) {
                if (entry == null) {
                    continue
                }
                File normalized = normalizeEntry(entry)
                if (!entryPositions.containsKey(normalized)) {
                    entryPositions.put(normalized, index)
                }
                if (normalized.directory) {
                    indexedDirectories.add(new IndexedDirectory(index, normalized))
                }
                index++
            }
        }

        @Override
        URL getResource(String name) {
            if (name == null || !name.endsWith('.class')) {
                return super.getResource(name)
            }
            String relative = name.startsWith('/') ? name.substring(1) : name
            URL parentResource = super.getResource(name)
            int maxDirectoryRank = Integer.MAX_VALUE
            if (parentResource != null) {
                File backingEntry = backingClasspathEntry(parentResource, relative)
                Integer rank = backingEntry != null ? entryPositions.get(backingEntry) : null
                if (rank != null) {
                    // For a JAR resource, only directories strictly before the JAR can shadow it;
                    // for a directory resource, include its own rank so we return a versioned file URL.
                    maxDirectoryRank = parentResource.protocol == 'jar' ? rank - 1 : rank
                }
            }
            for (IndexedDirectory indexed : indexedDirectories) {
                if (indexed.rank > maxDirectoryRank) {
                    break
                }
                Path base = indexed.directory.toPath().normalize()
                Path candidate = base.resolve(relative).normalize()
                if (candidate.startsWith(base) && Files.isRegularFile(candidate)) {
                    return versionedFileUrl(candidate.toFile())
                }
            }
            if (parentResource?.protocol != 'file') {
                return parentResource
            }
            versionedFileUrl(new File(parentResource.toURI()))
        }

        private static File backingClasspathEntry(URL resource, String relativePath) {
            try {
                if (resource.protocol == 'file') {
                    File classFile = new File(resource.toURI())
                    int segments = relativePath.split('/').length
                    File root = classFile
                    for (int i = 0; i < segments && root != null; i++) {
                        root = root.parentFile
                    }
                    return root != null ? normalizeEntry(root) : null
                }
                if (resource.protocol == 'jar') {
                    String spec = resource.path
                    int separator = spec.indexOf('!/')
                    if (separator > 0) {
                        URL jarUrl = URI.create(spec.substring(0, separator)).toURL()
                        if (jarUrl.protocol == 'file') {
                            return normalizeEntry(new File(jarUrl.toURI()))
                        }
                    }
                }
            }
            catch (URISyntaxException | IllegalArgumentException | IOException ignored) {
            }
            null
        }

        private static File normalizeEntry(File entry) {
            try {
                return entry.canonicalFile
            }
            catch (IOException ignored) {
                return entry.absoluteFile
            }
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

        @CompileStatic
        private static final class IndexedDirectory {

            final int rank
            final File directory

            IndexedDirectory(int rank, File directory) {
                this.rank = rank
                this.directory = directory
            }
        }
    }

    @CompileStatic
    private enum SlotKind {
        JAVA_MAIN,
        GROOVY_JOINT_JAVA,
        GROOVY
    }

    @CompileStatic
    private static final class CompilationSlot {

        final File project
        final SlotKind kind
        final File liveTargetDir
        final File companionJavaTargetDir
        final Properties options
        List<File> activeFiles
        File stagedDir
        Map<File, Object> refused = new LinkedHashMap<>()
        String outputDigest = ''
        Map<Integer, String> lastSeenOtherDigests
        boolean deletedFactories

        CompilationSlot(File project, SlotKind kind, File liveTargetDir, File companionJavaTargetDir,
                Properties options, List<File> activeFiles) {
            this.project = project
            this.kind = kind
            this.liveTargetDir = liveTargetDir
            this.companionJavaTargetDir = companionJavaTargetDir
            this.options = options
            this.activeFiles = new ArrayList<>(activeFiles)
        }
    }
}
