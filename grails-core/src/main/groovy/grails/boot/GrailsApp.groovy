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

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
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
            directoryWatcher = new DirectoryWatcher()

            Queue<File> changedFiles = new ConcurrentLinkedQueue<>()

            directoryWatcher.addListener(new FileExtensionFileChangeListener(['groovy', 'java']) {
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
            directoryWatcher.addListener(pluginManagerListener)

            File baseDir = new File(location).canonicalFile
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
                configureDirectoryWatcher(directoryWatcher, dir.absolutePath)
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
                                directoryWatcher.addWatchFile(resolvedPath)
                            } else if (wp.directory && wp.extension) {
                                String relativePath = wp.directory.canonicalPath - baseDirPath
                                def resolvedPath = new File(watchBase, relativePath)
                                directoryWatcher.addWatchDirectory(resolvedPath, wp.extension)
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
                compilerConfig.setTargetDirectory(new File(location, BuildSettings.BUILD_CLASSES_PATH))
                List<File> refused = []

                while (isDevelopmentModeActive()) {
                    for (File redefined in redefinedClasses.redefined()) {
                        log.debug('The class compiled from [{}] was redefined after the plugins were told of it, telling them again', redefined)
                        pluginManager.informOfFileChange(redefined)
                    }

                    // Workaround for some IDE / OS combos - 2 events (new + update) for the same file
                    def uniqueChangedFiles = changedFiles as Set<File>

                    if (uniqueChangedFiles) {
                        changedFiles.clear()
                        // Groovy files within the 'conf' directory are not compiled
                        String confPath = "${File.separator}grails-app${File.separator}conf${File.separator}"
                        List<File> changed = uniqueChangedFiles.findAll { File file -> !file.path.contains(confPath) }.toList()
                        List<File> retried = []
                        if (changed) {
                            // what was refused may compile now that another class has changed
                            retried = refused.findAll { File file -> !(file in changed) && file.exists() }
                            refused = recompile(changed, retried, compilerConfig, location)
                        }
                        List<File> reloaded = (uniqueChangedFiles + retried - refused).toList()
                        for (File file in reloaded) {
                            redefinedClasses.tell(file) { pluginManager.informOfFileChange(file) }
                            if (reloaded.size() > 1) {
                                sleep(1000)
                            }
                        }
                    }

                    sleep(1000)
                }

            }
            directoryWatcher.start()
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

    static boolean isDevelopmentModeActive() {
        return developmentModeActive
    }

    static void setDevelopmentModeActive(boolean active) {
        developmentModeActive = active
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
                refused.putAll(recompile(files, compilerConfig, project))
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
        println("File $canonical changed, recompiling...")
        Map<File, Object> refused = recompile([canonical], compilerConfig, findProject(canonical, new File(location).canonicalFile))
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

    private Map<File, Object> recompile(List<File> changedFiles, CompilerConfiguration compilerConfig, File project) {
        File loadedFrom = watchedPlugins[project]
        Properties options = ProjectCompilerConfiguration.recordedOptions(project, loadedFrom)
        // the classes path is that of the application: a plugin built elsewhere is written to where its build put it
        boolean compiledThere = loadedFrom != null && ProjectCompilerConfiguration.projectCompiledTo(loadedFrom) == project
        File targetDirectory = compiledThere ? loadedFrom : new File(project, BuildSettings.BUILD_CLASSES_PATH)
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

        if (!groovyFiles) {
            refused.putAll(compileJavaTogether(javaFiles, compilerConfig))
            return refused
        }

        if (!javaFiles) {
            refused.putAll(compileTogether(groovyFiles, new ProjectCompilerConfiguration(compilerConfig, options), [targetDirectory]))
            return refused
        }

        // Stage the preliminary Java pass in a temporary directory so Groovy sees new or changed Java signatures
        // without leaving stale Java bytecode in the real target directory, then recompile every Java file against
        // the final Groovy class files.
        Path stagedJavaDir = Files.createTempDirectory('grails-java-recompile')
        try {
            CompilerConfiguration stagedJavaConfig = new CompilerConfiguration(compilerConfig)
            stagedJavaConfig.setTargetDirectory(stagedJavaDir.toFile())
            List<String> stagedClasspath = [targetDirectory.absolutePath]
            if (compilerConfig.classpath) {
                stagedClasspath.addAll(compilerConfig.classpath)
            }
            stagedJavaConfig.setClasspathList(stagedClasspath)

            Map<File, String> pass1JavaRefused = compileJavaTogether(javaFiles, stagedJavaConfig)
            Map<File, CompilationFailedException> groovyRefused = compileTogether(
                    groovyFiles, new ProjectCompilerConfiguration(compilerConfig, options), [stagedJavaDir.toFile(), targetDirectory])
            Map<File, String> finalJavaRefused = compileJavaTogether(javaFiles, compilerConfig)

            boolean javaNewlyCompiled = pass1JavaRefused.keySet().any { File javaFile -> !finalJavaRefused.containsKey(javaFile) }
            if (javaNewlyCompiled) {
                List<File> compiledGroovy = groovyFiles.findAll { File file -> !groovyRefused.containsKey(file) }
                if (compiledGroovy) {
                    groovyRefused.putAll(compileTogether(
                            compiledGroovy, new ProjectCompilerConfiguration(compilerConfig, options), [targetDirectory]))
                }
            }

            refused.putAll(groovyRefused)
            refused.putAll(finalJavaRefused)
        }
        finally {
            deleteRecursively(stagedJavaDir)
        }
        refused
    }

    /**
     * Compiles Java files together, isolating any that have errors so they do not hold back valid ones.
     *
     * @return the Java files that did not compile, with their formatted diagnostics
     */
    private Map<File, String> compileJavaTogether(List<File> files, CompilerConfiguration compilerConfig) {
        Map<File, String> refused = new LinkedHashMap<>()
        if (!files) {
            return refused
        }
        JavaCompiler.CompilationResult result = JavaCompiler.compile(compilerConfig, files as File[])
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
