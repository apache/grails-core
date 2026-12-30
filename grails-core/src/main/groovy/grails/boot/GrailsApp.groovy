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

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.codehaus.groovy.control.CompilationFailedException
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration

import org.springframework.boot.SpringApplication
import org.springframework.boot.context.ApplicationPidFileWriter
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.io.ResourceLoader

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.compiler.ast.ClassInjector
import grails.config.Settings
import grails.core.GrailsApplication
import grails.core.GrailsApplicationClass
import grails.io.IOUtils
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
    private static final List<String> PROJECT_SOURCE_ROOTS = ['grails-app', 'src/main/groovy', 'src/main/java'].asImmutable()

    private static boolean developmentModeActive = false
    private static DirectoryWatcher directoryWatcher

    private final Set<Path> watchedProjectDirectories = ConcurrentHashMap.newKeySet()
    private final Map<Path, File> watchedProjectClassesDirectories = new ConcurrentHashMap<>()
    private final ThreadLocal<Path> activeReloadLocation = new ThreadLocal<>()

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
            Queue<File> newFiles = new ConcurrentLinkedQueue<>()

            directoryWatcher.addListener(new FileExtensionFileChangeListener(['groovy', 'java']) {
                @Override
                void onChange(File file, List<String> extensions) {
                    changedFiles << file.canonicalFile
                }

                @Override
                void onNew(File file, List<String> extensions) {
                    changedFiles << file.canonicalFile
                    // For some bizarre reason Windows fires onNew events even for files that have
                    // just been modified and not created
                    if (System.getProperty('os.name').toLowerCase().indexOf('windows') != -1) {
                        return
                    }
                    newFiles << file.canonicalFile
                }
            })

            def pluginManager = applicationContext.getBean(GrailsPluginManager)
            def pluginManagerListener = createPluginManagerListener(applicationContext)
            directoryWatcher.addListener(pluginManagerListener)

            File baseDir = new File(location).canonicalFile
            String baseDirPath = baseDir.canonicalPath
            List<File> watchBaseDirectories = [baseDir]
            watchedProjectDirectories.clear()
            watchedProjectClassesDirectories.clear()
            for (GrailsPlugin plugin in pluginManager.allPlugins) {
                if (plugin instanceof BinaryGrailsPlugin) {
                    BinaryGrailsPlugin binaryGrailsPlugin = (BinaryGrailsPlugin) plugin
                    def pluginDirectory = binaryGrailsPlugin.projectDirectory
                    if (pluginDirectory != null) {
                        watchBaseDirectories << pluginDirectory
                        File pluginClassesDirectory = binaryGrailsPlugin.classesDirectory
                        if (pluginClassesDirectory != null) {
                            watchedProjectClassesDirectories.put(normalizePath(pluginDirectory), pluginClassesDirectory)
                        }
                    }
                }
            }

            for (dir in watchBaseDirectories) {
                registerWatchedProjectDirectory(dir)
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

                while (isDevelopmentModeActive()) {
                    for (File redefined in redefinedClasses.redefined()) {
                        log.debug('The class compiled from [{}] was redefined after the plugins were told of it, telling them again', redefined)
                        pluginManager.informOfFileChange(redefined)
                    }

                    // Workaround for some IDE / OS combos - 2 events (new + update) for the same file
                    def uniqueChangedFiles = changedFiles as Set<File>

                    def i = uniqueChangedFiles.size()
                    try {
                        if (i > 1) {
                            changedFiles.clear()
                            for (f in uniqueChangedFiles) {
                                recompile(f, compilerConfig, location)
                                if (newFiles.contains(f)) {
                                    newFiles.remove(f)
                                }
                                redefinedClasses.tell(f) { pluginManager.informOfFileChange(f) }
                                sleep(1000)
                            }
                        } else if (i == 1) {
                            changedFiles.clear()
                            def changedFile = uniqueChangedFiles[0]
                            changedFile = changedFile.canonicalFile
                            // Groovy files within the 'conf' directory are not compiled
                            String confPath = "${File.separator}grails-app${File.separator}conf${File.separator}"
                            if (changedFile.path.contains(confPath)) {
                                pluginManager.informOfFileChange(changedFile)
                            } else {
                                recompile(changedFile, compilerConfig, location)
                                if (newFiles.contains(changedFile)) {
                                    newFiles.remove(changedFile)
                                }
                                redefinedClasses.tell(changedFile) { pluginManager.informOfFileChange(changedFile) }
                            }
                        }

                        newFiles.clear()
                    } catch (CompilationFailedException cfe) {
                        log.error("Compilation Error: $cfe.message", cfe)
                    }

                    sleep(1000)
                }

            }
            directoryWatcher.start()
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

    protected void recompile(File changedFile, CompilerConfiguration compilerConfig, String location) {
        Path previousLocation = activeReloadLocation.get()
        if (location) {
            activeReloadLocation.set(normalizePath(new File(location)))
        } else {
            activeReloadLocation.remove()
        }
        try {
            File appDir = findProjectDirectory(changedFile)
            compilerConfig.setTargetDirectory(resolveClassesDirectory(appDir, location))
            println("File $changedFile changed, recompiling...")
            if (changedFile.name.endsWith('.java')) {
                if (JavaCompiler.isAvailable()) {
                    JavaCompiler.recompile(compilerConfig, changedFile)
                } else {
                    log.error('Cannot recompile [{}], the current JVM is not a JDK (recompilation will not work on a JRE missing the compiler APIs).', changedFile.name)
                }
            } else {
                compileGroovyFile(compilerConfig, changedFile)
            }
        } finally {
            if (previousLocation == null) {
                activeReloadLocation.remove()
            } else {
                activeReloadLocation.set(previousLocation)
            }
        }
    }

    private void registerWatchedProjectDirectory(File projectDirectory) {
        if (projectDirectory != null) {
            watchedProjectDirectories.add(normalizePath(projectDirectory))
        }
    }

    private File resolveClassesDirectory(File projectDirectory, String location) {
        if (projectDirectory != null) {
            File watchedClasses = watchedProjectClassesDirectories.get(normalizePath(projectDirectory))
            if (watchedClasses != null) {
                return watchedClasses
            }
            File configuredBuildDir = ProjectCompilerConfiguration.findConfiguredBuildDirectory(projectDirectory)
            if (configuredBuildDir != null) {
                File defaultBuildDir = resolveProjectBuildDirectory(projectDirectory)
                if (configuredBuildDir.canonicalFile != defaultBuildDir.canonicalFile) {
                    return new File(configuredBuildDir, 'classes/groovy/main')
                }
            }
        }
        String baseFileLocation = projectDirectory?.absolutePath ?: location
        new File(baseFileLocation, BuildSettings.BUILD_CLASSES_PATH)
    }

    private static File resolveProjectBuildDirectory(File projectDirectory) {
        String targetDir = System.getProperty(BuildSettings.PROJECT_TARGET_DIR) ?: 'build'
        File dir = new File(targetDir)
        dir.absolute ? dir : new File(projectDirectory, targetDir)
    }

    /**
     * The directory of the project, the application or an exploded plugin, a source file belongs to, or null.
     * Prefers known watched project source roots so nested package directories matching source-root names
     * (such as {@code package demo.src.main.groovy} under {@code grails-app/services}) do not shadow the
     * owning project, and otherwise walks ancestor directories matching complete {@code grails-app} or
     * {@code src/main/groovy} segments.
     */
    private File findProjectDirectory(File sourceFile) {
        if (sourceFile == null) {
            return null
        }
        Path normalizedFile = normalizePath(sourceFile)
        File knownProject = findKnownProjectDirectory(normalizedFile)
        if (knownProject != null) {
            return knownProject
        }

        List<SourceRootCandidate> candidates = findSourceRootCandidates(normalizedFile)
        if (candidates.isEmpty()) {
            return null
        }
        if (candidates.size() == 1) {
            return candidates.get(0).projectDir.toFile()
        }

        SourceRootCandidate corroborated = candidates.find { SourceRootCandidate candidate ->
            isCorroboratedProjectDirectory(candidate)
        }
        if (corroborated != null) {
            return corroborated.projectDir.toFile()
        }

        SourceRootCandidate nearestGrailsApp = candidates.find { SourceRootCandidate candidate ->
            candidate.grailsAppRoot
        }
        if (nearestGrailsApp != null) {
            return nearestGrailsApp.projectDir.toFile()
        }

        candidates.get(candidates.size() - 1).projectDir.toFile()
    }

    private File findKnownProjectDirectory(Path normalizedFile) {
        Path bestProjectDir = null
        int bestSourceRootDepth = -1

        List<Path> knownProjects = new ArrayList<>(watchedProjectDirectories)
        Path reloadLocation = activeReloadLocation.get()
        if (reloadLocation != null) {
            knownProjects.add(reloadLocation)
        }

        for (Path projectDir in knownProjects) {
            for (String relativeRoot in PROJECT_SOURCE_ROOTS) {
                Path sourceRoot = projectDir.resolve(relativeRoot).normalize()
                if (normalizedFile.startsWith(sourceRoot) && normalizedFile != sourceRoot) {
                    int depth = sourceRoot.nameCount
                    if (depth > bestSourceRootDepth) {
                        bestSourceRootDepth = depth
                        bestProjectDir = projectDir
                    }
                }
            }
        }
        bestProjectDir?.toFile()
    }

    private static List<SourceRootCandidate> findSourceRootCandidates(Path normalizedFile) {
        List<SourceRootCandidate> candidates = []
        Path dir = normalizedFile.parent
        while (dir != null) {
            String name = dir.fileName?.toString()
            if (name == 'grails-app' && dir.parent != null) {
                candidates.add(new SourceRootCandidate(dir.parent, true))
            } else if (name == 'groovy') {
                Path mainDir = dir.parent
                Path srcDir = mainDir?.parent
                if (mainDir?.fileName?.toString() == 'main' && srcDir?.fileName?.toString() == 'src' && srcDir.parent != null) {
                    candidates.add(new SourceRootCandidate(srcDir.parent, false))
                }
            }
            dir = dir.parent
        }
        candidates
    }

    private static boolean isCorroboratedProjectDirectory(SourceRootCandidate candidate) {
        File dir = candidate.projectDir.toFile()
        if (ProjectCompilerConfiguration.hasRecordedOptions(dir)) {
            return true
        }
        if (new File(dir, 'build.gradle').file || new File(dir, 'build.gradle.kts').file) {
            return true
        }
        !candidate.grailsAppRoot && new File(dir, 'grails-app').directory
    }

    private static Path normalizePath(File file) {
        try {
            return file.canonicalFile.toPath()
        } catch (IOException ignored) {
            return file.toPath().toAbsolutePath().normalize()
        }
    }

    protected void compileGroovyFile(CompilerConfiguration compilerConfig, File changedFile) {
        ClassInjector[] classInjectors = GrailsAwareInjectionOperation.getClassInjectors()
        for (ClassInjector classInjector in classInjectors) {
            if (classInjector instanceof AbstractGrailsArtefactTransformer) {
                ((AbstractGrailsArtefactTransformer) classInjector).clearCachedState()
            }
        }
        // only one change, just to a simple recompile and propagate the change
        File projectDirectory = findProjectDirectory(changedFile)
        CompilerConfiguration effectiveConfig = compilerConfig
        if (projectDirectory != null) {
            File classesDirectory = watchedProjectClassesDirectories.get(normalizePath(projectDirectory))
            effectiveConfig = ProjectCompilerConfiguration.forProject(compilerConfig, projectDirectory, classesDirectory)
        }
        def unit = new CompilationUnit(effectiveConfig)
        unit.addSource(changedFile)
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
        if (location) {
            registerWatchedProjectDirectory(new File(location))
        }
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

    @CompileStatic
    private static final class SourceRootCandidate {

        final Path projectDir
        final boolean grailsAppRoot

        SourceRootCandidate(Path projectDir, boolean grailsAppRoot) {
            this.projectDir = projectDir
            this.grailsAppRoot = grailsAppRoot
        }
    }
}
