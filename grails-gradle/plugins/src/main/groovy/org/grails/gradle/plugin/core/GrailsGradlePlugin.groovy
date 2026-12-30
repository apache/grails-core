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
package org.grails.gradle.plugin.core

import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

import grails.util.BuildSettings
import grails.util.Environment
import grails.util.Metadata
import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import org.apache.grails.gradle.common.PropertyFileUtils
import org.apache.tools.ant.filters.EscapeUnicode
import org.apache.tools.ant.filters.ReplaceTokens
import org.gradle.api.DefaultTask
import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.ArtifactView
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ConsumableConfiguration
import org.gradle.api.artifacts.Dependency
import org.gradle.api.artifacts.DependencyResolveDetails
import org.gradle.api.artifacts.DependencyScopeConfiguration
import org.gradle.api.artifacts.DependencySet
import org.gradle.api.artifacts.ModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.ResolvableConfiguration
import org.gradle.api.artifacts.dsl.DependencyHandler
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.AttributeMatchingStrategy
import org.gradle.api.attributes.Category
import org.gradle.api.execution.TaskExecutionGraph
import org.gradle.api.file.CopySpec
import org.gradle.api.file.Directory
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.file.FileCollection
import org.gradle.api.file.FileCopyDetails
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.plugins.BasePlugin
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.plugins.ExtraPropertiesExtension
import org.gradle.api.plugins.GroovyPlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.AbstractCopyTask
import org.gradle.api.tasks.GroovySourceDirectorySet
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.GroovyCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.language.jvm.tasks.ProcessResources
import org.gradle.process.JavaForkOptions
import org.gradle.tooling.provider.model.ToolingModelBuilderRegistry
import org.grails.gradle.plugin.bom.BomPropertyOverridesExtension
import org.grails.gradle.plugin.bom.BomPropertyOverridesPlugin
import org.grails.gradle.plugin.commands.GrailsCliGradlePlugin
import org.grails.gradle.plugin.exploded.ExplodedCompatibilityRule
import org.grails.gradle.plugin.exploded.ExplodedDisambiguationRule
import org.grails.gradle.plugin.exploded.GrailsExplodedPlugin
import org.grails.gradle.plugin.i18n.GenerateI18nDescriptorTask
import org.apache.grails.gradle.plugin.aot.AotCacheExtension
import org.apache.grails.gradle.plugin.aot.ExtractApplicationTask
import org.apache.grails.gradle.plugin.aot.GenerateNativeMetadataTask
import org.apache.grails.gradle.plugin.aot.NativeMetadataExtension
import org.apache.grails.gradle.plugin.aot.TraceNativeMetadataTask
import org.apache.grails.gradle.plugin.aot.TrainAotCacheTask
import org.grails.gradle.plugin.model.GrailsClasspathToolingModelBuilder
import org.grails.gradle.plugin.run.FindMainClassTask
import org.grails.gradle.plugin.util.SourceSets
import org.springframework.boot.gradle.dsl.SpringBootExtension
import org.springframework.boot.gradle.plugin.ResolveMainClassName
import org.springframework.boot.gradle.plugin.SpringBootPlugin
import org.springframework.boot.gradle.tasks.bundling.BootArchive
import org.springframework.boot.gradle.tasks.run.BootRun
import javax.inject.Inject

/**
 * The main Grails gradle plugin implementation
 *
 * @since 3.0
 */
@CompileStatic
class GrailsGradlePlugin implements Plugin<Project> {

    private static final String NATIVE_IMAGE_PLUGIN = 'org.graalvm.buildtools.native'
    private static final String NATIVE_IMAGE_NEEDS_INDY = 'A native image needs every Groovy class compiled with ' +
            'invokedynamic: a classic call site defines a class at run time, which a native image cannot do. '

    /** The plugin that compiles the pages, which are half of what a native image has to be told about. */
    private static final String GSP_PLUGIN = 'org.apache.grails.gradle.grails-gsp'

    private static final String SPRING_BOOT_PLUGIN = 'org.springframework.boot'

    private static final String ASSET_PIPELINE_PLUGIN = 'cloud.wondrify.asset-pipeline'

    private static final String WAR_PLUGIN = 'war'

    private static final int TRAINING_PORT = 18080

    /** Not the training port: a trace and a training run are both a started application. */
    private static final int TRACING_PORT = 18081

    private static final int TRAINING_START_TIMEOUT_SECONDS = 180

    private static final String CLI_PID_FILE_PROPERTY = 'grails.cli.pid.file'
    private static final String RUN_APP_PID_FILE_NAME = 'run-app.pid'

    /** The Gradle property prefix of the query-tail capture settings handed to forked JVMs, {@code -Pgrails.gorm.queryTail.enabled}. */
    private static final String QUERY_TAIL_PROPERTY_PREFIX = 'grails.gorm.queryTail.'

    /** The switch that turns query-tail capture on, which a Gradle property given without a value sets. */
    private static final String QUERY_TAIL_ENABLED = QUERY_TAIL_PROPERTY_PREFIX + 'enabled'

    private static final List<String> COMPILE_STATIC_ARTEFACT_PROPERTIES = [
            BuildSettings.COMPILE_STATIC_CONTROLLERS,
            BuildSettings.COMPILE_STATIC_SERVICES,
            BuildSettings.COMPILE_STATIC_TAGLIBS,
            BuildSettings.COMPILE_STATIC_INTERCEPTORS
    ].asImmutable()

    private static final String GENERATE_COMPILE_STATIC_OPTIONS_TASK = 'generateCompileStaticOptions'
    private static final String COMPILE_STATIC_OPTIONS_CATEGORY = 'grails-compile-static-options'
    private static final String COMPILE_STATIC_OPTIONS_DEPENDENCIES_CONFIGURATION = 'grailsCompileStaticOptionsDependencies'
    private static final String COMPILE_STATIC_OPTIONS_ELEMENTS_CONFIGURATION = 'grailsCompileStaticOptionsElements'
    private static final String COMPILE_STATIC_OPTIONS_CONFIGURATION = 'grailsCompileStaticOptions'
    private static final List<String> COMPILE_STATIC_PROJECT_DEPENDENCY_BUCKETS = [
            'api',
            'implementation',
            'runtimeOnly',
            'developmentOnly'
    ].asImmutable()

    /**
     * A {@code configurationScript} configured on a GroovyCompile task, keyed by compile task name
     * and captured when the task graph is ready, for the generator task to fold into the combined
     * script it writes. An instance field rather than a static one so it is scoped to this project
     * and this build, and cannot leak a stale script into a later build in the same daemon.
     */
    private final Map<String, File> userGroovyCompilerConfigScripts = new ConcurrentHashMap<>()

    /**
     * The Grails half of the compiler configuration script, keyed by compile task name. Built while
     * the compile task is configured so subclasses can declare inputs on it, and evaluated when the
     * generator task builds its content.
     */
    private final Map<String, Closure<String>> grailsCompilerConfigScripts = new ConcurrentHashMap<>()

    List<Class<Plugin>> basePluginClasses = [IntegrationTestGradlePlugin] as List<Class<Plugin>>
    List<String> excludedGrailsAppSourceDirs = ['migrations', 'assets']
    List<String> grailsAppResourceDirs = ['views', 'i18n', 'conf', 'migrations']
    private final ToolingModelBuilderRegistry registry

    @Inject
    GrailsGradlePlugin(ToolingModelBuilderRegistry registry) {
        this.registry = registry
    }

    void apply(Project project) {

        project.pluginManager.apply(GroovyPlugin)

        // validate that only an app or a plugin is registered, and never both
        OnlyOneGrailsPlugin marker = (OnlyOneGrailsPlugin) project.getExtensions().findByName(OnlyOneGrailsPlugin.name)
        if (marker) {
            throw new GradleException("Project ${project.name} cannot be both a Grails application and a Grails plugin. Previously applied plugin: ${marker.pluginClassname}. Cannot apply: ${getClass().name}")
        }
        project.getExtensions().add(OnlyOneGrailsPlugin.name, new OnlyOneGrailsPlugin(pluginClassname: getClass().name))

        // reset the environment to ensure it is resolved again for each invocation
        Environment.reset()

        excludeDependencies(project)

        configureProfile(project)

        registerGrailsExtension(project)

        applyDefaultPlugins(project)

        configureGroovy(project)

        configureMicronaut(project)

        registerToolingModelBuilder(project, registry)

        applyBasePlugins(project)

        registerFindMainClassTask(project)

        String grailsVersion = resolveGrailsVersion(project)

        enableNative2Ascii(project, grailsVersion)

        configureI18nDescriptor(project)
        configureNativeMetadata(project)
        configureAotCache(project)

        configureTemplateResources(project)

        configureAssetCompilation(project)

        // the CLI tier — the grailsCli configurations, command/console/shell/script tasks, and
        // cli companion discovery — lives in its own plugin
        project.pluginManager.apply(GrailsCliGradlePlugin)

        configureCompileStaticOptionsFile(project)

        configureForkSettings(project, grailsVersion)

        configureBootRunPidFile(project)

        configureAheadOfTimeProcessing(project)

        configureNativeImage(project)

        configureJavaCompatibilityArgs(project)

        configureGrailsSourceDirs(project)

        project.gradle.projectsEvaluated {
            createBuildPropertiesTask(project)
        }

        configureGroovyCompiler(project)

        configureMatchingExplodedRules(project)
    }

    private void configureMatchingExplodedRules(Project project) {
        /**
         * the exploded plugin may or may not be configured for the given project, these rules ensure tasks that are considered "development"
         * running tasks (like bootRun) will prefer the exploded variant of a plugin if it is available but still match the non-exploded variant if not.
         */
        project.dependencies.attributesSchema { schema ->
            schema.attribute(GrailsExplodedPlugin.EXPLODED_ATTRIBUTE).with { AttributeMatchingStrategy details ->
                details.compatibilityRules.add(ExplodedCompatibilityRule)
                details.disambiguationRules.add(ExplodedDisambiguationRule)
            }
        }
    }

    /**
     * The main class the {@code findMainClass} task found. The value is read from the task's output when it is
     * queried, so the configuration cache keeps it lazy instead of storing whatever the file held before the task ran.
     */
    protected static Provider<String> getMainClassProvider(Project project) {
        project.tasks.named('findMainClass', FindMainClassTask)
                .flatMap { FindMainClassTask task -> task.mainClassCacheFile }
                .map { RegularFile cacheFile -> cacheFile.asFile.exists() ? cacheFile.asFile.text : null }
    }

    private void configureGroovyCompiler(Project project) {
        project.tasks.withType(GroovyCompile).configureEach { GroovyCompile c ->
            if (c.name == 'compileGroovy') {
                // Resource-only changes do not ordinarily invalidate compilation. These files change
                // what the compiler generates: whether it owns the imports resource, and what it
                // merges into the factories files, so adding, editing or deleting one must run the
                // transforms even when no Groovy source changed.
                AutoConfigurationImportsCompileInput.register(project, c)
                FactoriesCompileInput.registerGrailsFactories(project, c)
                FactoriesCompileInput.registerCliFactories(project, c)
                // Under incremental Groovy compilation, which a build opts into with
                // options.incremental = true, a deleted class that nothing depends on compiles nothing,
                // so the factories files the compiler generated are reconciled with what the compilation
                // produced once it is done. The default full recompilation cleans the destination
                // directory first and leaves nothing to prune.
                PruneGeneratedFactories.register(project, c, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                        [FactoriesCompileInput.GRAILS_FACTORIES_PATH])
                PruneGeneratedFactories.register(project, c, PruneGeneratedFactories.CLI_FACTORIES_LOCATION,
                        FactoriesCompileInput.CLI_FACTORIES_PATHS)
            }
            // Publish the project base directory to the Groovy compiler's worker daemon JVM so the
            // GlobalGrailsClassInjectorTransformation AST transform can locate
            // src/main/resources/META-INF/grails.factories without relying on hardcoded
            // "build"/"target" output-directory names. Reuses the same CommandLineArgumentProvider
            // pattern as forked test/run tasks (see configureForkSettings).
            c.groovyOptions.forkOptions.jvmArgumentProviders.add(new GrailsAppBaseDirProvider(project.projectDir))

            // Publish the grails { compileStatic { controllers / services / tagLibs / interceptors } } opt-ins
            // to the compiler worker JVM as system properties so CompileStaticArtefactInjector can stamp
            // @GrailsCompileStatic onto the matching artefacts. Read lazily (asArguments) so the value
            // reflects the user's grails { } block regardless of configuration ordering.
            GrailsExtension grailsExtension = project.extensions.findByType(GrailsExtension)
            if (grailsExtension != null) {
                c.groovyOptions.forkOptions.jvmArgumentProviders.add(new GrailsCompileStaticArtefactsProvider(grailsExtension.compileStatic))

                // Publish grails { gorm { defaultIdType } } the same way, so GORM's entity
                // transformation knows what type of id to add to a domain class that declares none.
                c.groovyOptions.forkOptions.jvmArgumentProviders.add(new GrailsGormIdTypeProvider(grailsExtension.gorm))
            }
        }

        configureGroovyCompilerConfigScript(project)

        // Configure indy and log status after evaluation so user's grails { } block has been applied
        GrailsExtension grailsExtension = project.extensions.findByType(GrailsExtension)
        project.afterEvaluate {
            Boolean indy = grailsExtension.indy.getOrNull()
            Boolean preserveParameterNames = grailsExtension.preserveParameterNames.getOrNull()

            project.tasks.withType(GroovyCompile).configureEach { GroovyCompile c ->
                // unset leaves the task at the Groovy compiler's own default, invokedynamic
                if (indy != null) {
                    c.groovyOptions.optimizationOptions.indy = indy
                }

                if (preserveParameterNames != null) {
                    project.logger.info('Grails: Configuring Groovy compilation to preserve parameter names: {}', preserveParameterNames)
                    c.groovyOptions.parameters = preserveParameterNames
                }
            }

            if (indy == null) {
                project.logger.info("Grails: Groovy invokedynamic (indy) is left at the Groovy compiler's default.")
                project.logger.info('        To compile classic call sites: grails { indy = false } in build.gradle')
            } else if (indy) {
                project.logger.info('Grails: Groovy invokedynamic (indy) is enabled.')
            } else {
                project.logger.info('Grails: Groovy invokedynamic (indy) is disabled.')
                project.logger.info('        Non-indy Groovy 6 builds need org.apache.groovy:groovy-callsite on the classpath: declare it as a dependency.')
            }
        }
    }

    /**
     * Wires each {@link GroovyCompile} task to a combined Groovy compiler configuration script
     * produced by a dedicated generator task.
     *
     * <p>The script cannot be written from a {@code doFirst} on the compile task: Gradle finalizes
     * task properties before any task action runs, so assigning {@code groovyOptions.configurationScript}
     * from {@code doFirst} fails from Gradle 9.7 on, where {@code GroovyCompileOptions} became a lazy
     * property — "The value for task ':compileGroovy' property 'groovyOptions.configurationScriptFile'
     * is final and cannot be changed any further." Once the property is assigned during configuration,
     * Gradle also treats the script as an input file that has to exist before the compile task runs,
     * which a producing task guarantees across a {@code clean build} and a {@code doFirst} cannot.</p>
     */
    private void configureGroovyCompilerConfigScript(Project project) {
        // Generators for the source-set compile tasks are registered up front, from the source-set
        // container: the hook is live, so a source set added after the project is evaluated is
        // covered, and the tasks are there to be listed. Registering from a GroovyCompile
        // configuration action instead is not an option — the task container is not mutable while
        // one of its tasks is being configured, and the attempt throws TaskCreationException.
        SourceSetContainer sourceSets = project.extensions.findByType(SourceSetContainer)
        sourceSets?.configureEach { SourceSet sourceSet ->
            groovyCompilerConfigGenerator(project, sourceSet.getCompileTaskName('groovy'))
        }

        project.tasks.withType(GroovyCompile).configureEach { GroovyCompile c ->
            // Built while the compile task is being configured, which is what lets subclasses
            // declare their own inputs on it (GrailsPluginGradlePlugin registers the project
            // version and name that it bakes into compiled classes as AST metadata). The script
            // no longer reads the compile classpath, so there is nothing here that must be
            // deferred out of configuration.
            grailsCompilerConfigScripts.put(c.name, getGroovyCompilerScript(c, project))

            // Resolved while the task graph is built, after configuration — a point where the
            // container is mutable again. That is what lets a GroovyCompile no source set owns,
            // one a build registers directly, get its generator here rather than go without.
            c.dependsOn({ groovyCompilerConfigGenerator(project, c.name) } as Callable)
        }

        // The combined script is assigned once the task graph is ready — the last point before
        // execution and after every configuration callback has run. Assigning earlier (during
        // afterEvaluate) loses a configurationScript that a later callback assigns, because that
        // assignment simply overwrites ours and the Grails imports vanish silently. Only the
        // compile tasks about to run are touched: nothing else consumes the script.
        project.gradle.taskGraph.whenReady { TaskExecutionGraph graph ->
            for (Task task : graph.allTasks) {
                if (task instanceof GroovyCompile && task.project == project) {
                    captureGroovyCompilerConfigScript(project, (GroovyCompile) task)
                }
            }
        }
    }

    private void captureGroovyCompilerConfigScript(Project project, GroovyCompile c) {
        def combinedFile = groovyCompilerConfigFile(project, c.name).get().asFile
        // configurationScriptFile is the lazy property that supersedes the configurationScript
        // File accessor (@ReplacedBy since Gradle 9.7); the eager setter delegates to it, so
        // a script assigned either way is picked up here.
        def configurationScriptFile = c.groovyOptions.configurationScriptFile
        def configured = configurationScriptFile.asFile.getOrNull()
        if (configured != null && configured != combinedFile) {
            userGroovyCompilerConfigScripts.put(c.name, configured)
        } else {
            userGroovyCompilerConfigScripts.remove(c.name)
        }
        configurationScriptFile.set(combinedFile)
    }

    /**
     * Has {@code compileGroovy} leave the artefact opt-ins of the project in its build directory,
     * and exposes that file through a dedicated Gradle variant so dependent Grails projects can
     * discover plugin options without reaching across projects. Development reloading compiles a
     * changed class in the JVM running the application, whether it is one of the application or of
     * an exploded plugin, and finds there what the project of that class is compiled with.
     */
    private static void configureCompileStaticOptionsFile(Project project) {
        GrailsExtension grailsExtension = project.extensions.findByType(GrailsExtension)
        if (grailsExtension == null) {
            return
        }
        TaskProvider<GrailsCompileStaticOptionsTask> optionsTask = project.tasks.register(GENERATE_COMPILE_STATIC_OPTIONS_TASK,
                GrailsCompileStaticOptionsTask) { GrailsCompileStaticOptionsTask t ->
            t.description = 'Records the compileStatic options of the project for development reloading'
            t.artefacts.set(new GrailsCompileStaticArtefactsProvider(grailsExtension.compileStatic))
            t.compilerOptIns.set(project.providers.provider {
                GroovyCompile compile = (GroovyCompile) project.tasks.findByName('compileGroovy')
                compile?.groovyOptions?.fork
                        ? extractCompileStaticJvmArgs(compile.groovyOptions.forkOptions?.jvmArgs)
                        : Collections.<String, Boolean> emptyMap()
            })
            t.projectDirectory.set(project.projectDir.absolutePath.replace(File.separator, '/'))
            t.classesDirectory.set(project.providers.provider {
                mainGroovyClassesDir(project).get().asFile.absolutePath.replace(File.separator, '/')
            })
            t.outputFile.set(project.layout.buildDirectory.file(BuildSettings.COMPILE_STATIC_OPTIONS_FILE))
        }
        project.tasks.withType(GroovyCompile).configureEach { GroovyCompile c ->
            if (c.name == 'compileGroovy') {
                c.dependsOn(optionsTask)
            }
        }

        Category optionsCategory = project.objects.named(Category, COMPILE_STATIC_OPTIONS_CATEGORY)
        NamedDomainObjectProvider<DependencyScopeConfiguration> optionsDependencies =
                project.configurations.dependencyScope(COMPILE_STATIC_OPTIONS_DEPENDENCIES_CONFIGURATION) { DependencyScopeConfiguration c ->
                    c.description = 'Project dependencies whose compileStatic options files are propagated for development reloading'
                    c.withDependencies { DependencySet targetDeps ->
                        collectCompileStaticProjectDependencies(project, targetDeps)
                    }
                }

        project.configurations.consumable(COMPILE_STATIC_OPTIONS_ELEMENTS_CONFIGURATION) { ConsumableConfiguration c ->
            c.description = 'Exposes this project\'s compileStatic options file to dependent projects for development reloading'
            c.extendsFrom(optionsDependencies.get())
            c.attributes { AttributeContainer attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, optionsCategory)
            }
            c.outgoing.artifact(optionsTask.flatMap { GrailsCompileStaticOptionsTask t -> t.outputFile })
        }

        project.configurations.resolvable(COMPILE_STATIC_OPTIONS_CONFIGURATION) { ResolvableConfiguration c ->
            c.description = 'Resolves compileStatic options files from dependent Grails project plugins for development reloading'
            c.extendsFrom(optionsDependencies.get())
            c.attributes { AttributeContainer attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, optionsCategory)
            }
        }
    }

    private static void collectCompileStaticProjectDependencies(Project project, DependencySet targetDeps) {
        Set<String> seenPaths = new LinkedHashSet<>()
        for (Dependency existing : targetDeps) {
            if (existing instanceof ProjectDependency) {
                seenPaths.add(((ProjectDependency) existing).path)
            }
        }
        for (String bucket : COMPILE_STATIC_PROJECT_DEPENDENCY_BUCKETS) {
            Configuration source = project.configurations.findByName(bucket)
            if (source == null) {
                continue
            }
            for (Dependency dep : source.allDependencies) {
                if (dep instanceof ProjectDependency) {
                    ProjectDependency projectDep = (ProjectDependency) dep
                    if (projectDep.targetConfiguration != null || !projectDep.requestedCapabilities.isEmpty()) {
                        continue
                    }
                    String path = projectDep.path
                    if (seenPaths.add(path)) {
                        targetDeps.add(project.dependencies.project([path: path]))
                    }
                }
            }
        }
    }

    private static Map<String, Boolean> extractCompileStaticJvmArgs(List<String> jvmArgs) {
        Map<String, Boolean> optIns = new LinkedHashMap<>()
        if (!jvmArgs) {
            return optIns
        }
        for (String arg : jvmArgs) {
            if (arg == null || !arg.startsWith('-D')) {
                continue
            }
            for (String property : COMPILE_STATIC_ARTEFACT_PROPERTIES) {
                if (arg == "-D${property}") {
                    optIns.put(property, Boolean.FALSE)
                } else if (arg.startsWith("-D${property}=")) {
                    optIns.put(property, Boolean.valueOf(Boolean.parseBoolean(arg.substring(property.length() + 3))))
                }
            }
        }
        optIns
    }

    private TaskProvider<GrailsCompilerConfigScriptTask> groovyCompilerConfigGenerator(Project project, String compileTaskName) {
        String generatorName = groovyCompilerConfigGeneratorName(compileTaskName)
        if (project.tasks.names.contains(generatorName)) {
            return project.tasks.named(generatorName, GrailsCompilerConfigScriptTask)
        }
        project.tasks.register(generatorName, GrailsCompilerConfigScriptTask) { GrailsCompilerConfigScriptTask t ->
            t.description = "Generates the Grails Groovy compiler configuration script for $compileTaskName"
            // Read when the generator runs. The compile task has been realized by then — resolving
            // the producer dependency below realizes it — so its script closure is registered.
            t.grailsScript.set(project.provider { grailsCompilerConfigScripts.get(compileTaskName)?.call() })
            t.configurationScript.fileProvider(project.provider { userGroovyCompilerConfigScripts.get(compileTaskName) })
            // Use a task-specific config file to avoid overlapping outputs when multiple
            // GroovyCompile tasks exist in the same project (e.g. compileGroovy, compileTestGroovy).
            t.outputFile.set(groovyCompilerConfigFile(project, compileTaskName))
            // A build may point configurationScript at a file another task produces. Task graph
            // construction happens before the property is taken over above, so at this point it
            // still carries whatever the build set, and with it that producer. Wrapping it in a
            // FileCollection asks Gradle for that producer without resolving the value: depending
            // on the property directly tries to convert the file itself into a task, and building a
            // collection from a property with no value fails while dependencies are resolved.
            t.dependsOn({
                GroovyCompile compile = project.tasks.named(compileTaskName, GroovyCompile).get()
                RegularFileProperty configured = compile.groovyOptions.configurationScriptFile
                if (!configured.present) {
                    return []
                }
                FileCollection scriptFiles = project.files(configured)
                List<Object> dependencies = [scriptFiles]
                if (scriptFiles.buildDependencies.getDependencies(t).isEmpty()) {
                    // A plain file has no producer metadata. Preserve the older file + dependsOn
                    // wiring by matching only direct compile dependencies that declare this exact
                    // output. Inheriting unrelated dependencies could introduce a cycle, and
                    // reading the compile or runtime classpath would restore the original bug.
                    File scriptFile = configured.asFile.get()
                    dependencies.addAll(compile.taskDependencies.getDependencies(compile).findAll { Task dependency ->
                        dependency != t && dependency.outputs.files.contains(scriptFile)
                    })
                }
                dependencies
            } as Callable)
        }
    }

    private static String groovyCompilerConfigGeneratorName(String compileTaskName) {
        "generate${compileTaskName.capitalize()}GrailsCompilerConfig"
    }

    private static Provider<RegularFile> groovyCompilerConfigFile(Project project, String compileTaskName) {
        project.layout.buildDirectory.file("grailsGroovyCompilerConfig-${compileTaskName}.groovy")
    }

    protected Closure<String> getGroovyCompilerScript(GroovyCompile compile, Project project) {
        GrailsExtension grails = project.extensions.findByType(GrailsExtension)

        // Evaluated lazily so it reflects the grails { } block regardless of configuration ordering,
        // but it reads only extension state — never the compile classpath.
        return { ->
            // Start with user-configured imports
            Set<String> starImports = new LinkedHashSet<>(grails.starImports)

            // Add Grails annotation packages and common validation annotations if enabled.
            // These are added whether or not the packages are present: a star import of a package
            // that is not on the classpath contributes no classes and is not an error in Groovy, so
            // probing the classpath to decide bought nothing and forced the whole script to be
            // computed at execution time. jakarta.validation.constraints was already unconditional.
            if (grails.importGrailsCommonAnnotations) {
                starImports.add('jakarta.validation.constraints')
                starImports.add('grails.gorm.annotation')
                starImports.add('grails.plugin.scaffolding.annotation')
            }

            // Return null if no imports are needed
            if (starImports.isEmpty()) {
                return null
            }

            // Build the import statements
            def importStatements = starImports.collect { pkg -> "                        star '$pkg'" }.join('\n')
            """withConfig(configuration) {
                    imports {
${importStatements}
                    }
                }
            """ as String
        }
    }

    protected void excludeDependencies(Project project) {
        // Perhaps change to check that if this is a Grails plugin, don't exclude?
        // Adding an exclusion to every dependency in a pom is very verbose and
        // greatly increases the size of the pom.
        // It would be nice to have documented in a comment why this global exclude is in here
        String slf4jPreventExclusion = project.findProperty('slf4jPreventExclusion')
        if (!slf4jPreventExclusion || slf4jPreventExclusion != 'true') {
            project.configurations.configureEach { Configuration configuration ->
                configuration.exclude(group: 'org.slf4j', module: 'slf4j-simple')
            }
        }
    }

    protected void configureProfile(Project project) {
        if (!project.configurations.names.contains(GrailsClasspathToolingModelBuilder.PROFILE_CONFIGURATION_NAME)) {
            project.configurations.register(GrailsClasspathToolingModelBuilder.PROFILE_CONFIGURATION_NAME).configure { Configuration profileConfiguration ->
                profileConfiguration.description = 'Configuration that allows for finding profile artifacts so commands, scripts, and other helpers can be found by the Grails Shell'
                profileConfiguration.canBeConsumed = false
                profileConfiguration.canBeResolved = true
                profileConfiguration.transitive = true

                profileConfiguration.defaultDependencies { DependencySet deps ->
                    String defaultProfileCoordinates = "org.apache.grails.profiles:${System.getProperty('grails.profile') ?: getDefaultProfile()}:${project.findProperty('grailsVersion') ?: BuildSettings.grailsVersion}" as String
                    project.logger.info('No Grails profile is defined for project {}, defaulting to: {}', project.name, defaultProfileCoordinates)
                    deps.add(
                            project.dependencies.create(defaultProfileCoordinates)
                    )
                }

                profileConfiguration.resolutionStrategy.eachDependency { details ->
                    if (details.requested.group == 'org.apache.grails.profiles' && !details.requested.version) {
                        String grailsVersion = (project.findProperty('grailsVersion') ?: BuildSettings.grailsVersion) as String
                        project.logger.info('Dependency: {}:{} did not define a version, defaulting to grails version {}', details.requested.group, details.requested.name, grailsVersion)

                        details.useVersion(grailsVersion)
                        details.because('Grails Profile defined without a version, defaulting to configured Grails Version')
                    }
                }
            }
        }
    }

    protected void applyDefaultPlugins(Project project) {
        applySpringBootPlugin(project)
        applyGrailsBom(project)
    }

    /**
     * Applies a single Grails BOM as a Gradle platform and enables property-based
     * version overrides via the standalone
     * {@code org.apache.grails.gradle.bom-property-overrides} plugin.
     *
     * <p>This replaces the Spring Dependency Management plugin with two
     * orthogonal pieces:</p>
     * <ol>
     *   <li><strong>BOM import</strong>: the BOM selected by {@code grails.bom}
     *       (default {@code grails-bom}) is contributed as a Gradle {@code platform()}
     *       dependency - or an {@code enforcedPlatform()} for the Micronaut variants -
     *       to every eligible declarable configuration, mirroring the global behaviour Spring
     *       DM provided via {@code configurations.all() + resolutionStrategy.eachDependency()}.
     *       The platform is contributed lazily, through {@link Configuration#withDependencies},
     *       when a configuration's dependencies are first observed. It therefore never counts
     *       against the {@link Configuration#defaultDependencies} that other plugins use to
     *       populate an otherwise empty configuration on demand (such as this plugin's
     *       {@code profile} configuration). Dedicated tool and annotation-processor
     *       classpaths, including {@code jacocoAgent} and {@code jacocoAnt}, are excluded.
     *       Exactly one Grails BOM is ever applied; the BOMs are split by integration
     *       (default / hibernate / micronaut), so the plugin never layers two of them.</li>
     *   <li><strong>Property overrides</strong>: the BOM-agnostic
     *       {@link BomPropertyOverridesPlugin} reads the BOM's
     *       {@code <properties>} block and applies any project-level
     *       overrides via Gradle's
     *       {@code ResolutionStrategy.eachDependency()}.</li>
     * </ol>
     *
     * <p>Set {@code grails { bom = null }} (or the deprecated
     * {@code grails { springDependencyManagement = false }}) to suppress the automatic BOM
     * application entirely and declare the {@code platform()}/{@code enforcedPlatform()} by hand.</p>
     *
     * <p>Usage: to override a version managed by the Grails or Spring Boot BOM, set the
     * corresponding property in {@code gradle.properties} or {@code build.gradle}:</p>
     * <pre>
     * // gradle.properties
     * slf4j.version=1.7.36
     *
     * // or build.gradle
     * ext['slf4j.version'] = '1.7.36'
     * </pre>
     *
     * @see BomPropertyOverridesPlugin
     * @since 8.0
     */
    protected void applyGrailsBom(Project project) {
        // Ensure the developmentOnly configuration exists. Spring Boot's plugin
        // normally creates this, but using maybeCreate guarantees it is available
        // even if plugin ordering changes or Spring Boot is not applied. We do
        // this outside afterEvaluate so that other plugins applied during the
        // same configuration phase can rely on the configuration existing.
        project.configurations.maybeCreate('developmentOnly')

        // The BOM selection `grails { bom = ... }` is set in the user's build.gradle,
        // which runs AFTER plugin apply. We therefore wait until afterEvaluate to read
        // it, together with any Grails BOM the build declares by hand, and decide which
        // single BOM to apply.
        project.afterEvaluate {
            String effectiveBom = effectiveGrailsBom(project)
            if (!effectiveBom) {
                project.logger.info(
                    'grails.bom is null; skipping automatic application of the Grails platform BOM and bom-property-overrides plugin for project {}',
                    project.path
                )
                return
            }

            String grailsVersion = (project.findProperty('grailsVersion') ?: BuildSettings.grailsVersion) as String
            String bomCoordinates = "org.apache.grails:${effectiveBom}:${grailsVersion}" as String

            // The Micronaut BOM variants must be applied as an enforcedPlatform: they layer
            // Micronaut-specific overrides (javaparser-core, etc.) on top of grails-base-bom,
            // and Micronaut's own platform would otherwise win those versions via conflict
            // resolution. All other Grails BOMs are applied as a regular platform.
            boolean enforced = ENFORCED_PLATFORM_BOMS.contains(effectiveBom)

            // Contribute the single BOM to every declarable project configuration that does not
            // already declare a Grails BOM by hand, matching the behavior of the Spring Dependency
            // Management plugin which applied version constraints globally via configurations.all()
            // + resolutionStrategy.eachDependency(). Configurations that already declare the BOM
            // (e.g. 'implementation' in a generated app) are left untouched so a second BOM is
            // never layered on them, while sibling declarable configurations (such as 'console')
            // still receive BOM coverage. Non-declarable configurations (e.g. apiElements,
            // runtimeElements) inherit constraints through their parent configurations.
            // Tool/annotation-processor configurations are excluded because they hold independent
            // classpaths that already use their own platforms (e.g. Micronaut's annotation
            // processors import io.micronaut.platform:micronaut-platform). Adding a Grails BOM as a
            // second non-enforced platform on those configurations causes version conflict
            // resolution to upgrade transitives and break the tools/processors - unlike
            // resolutionStrategy hooks, platform() constraints participate in version conflict
            // resolution.
            //
            // The platform is contributed through withDependencies rather than added eagerly here.
            // Gradle runs a configuration's dependency actions once, when its dependencies are
            // first observed (resolution, publication, incoming.dependencies): the
            // defaultDependencies actions first - and only while the configuration holds no
            // dependencies at all - then the withDependencies actions. A platform added eagerly
            // counts as a declared dependency and silently disables the defaults other plugins
            // rely on, such as this plugin's own profile configuration (#16335).
            // Registering through configureEach also covers configurations that plugins create
            // after this callback has run.
            DependencyHandler dependencyHandler = project.dependencies
            project.configurations.configureEach { Configuration configuration ->
                if (!configuration.canBeDeclared || isExcludedFromBomPlatform(configuration.name)) {
                    return
                }
                configuration.withDependencies { DependencySet dependencies ->
                    // A create() configuration can change role after configureEach runs.
                    if (!configuration.canBeDeclared || declaresGrailsBom(dependencies)) {
                        return
                    }
                    dependencies.add(enforced ?
                            dependencyHandler.enforcedPlatform(bomCoordinates) :
                            dependencyHandler.platform(bomCoordinates))
                }
            }

            // bom-property-overrides auto-detects BOMs by scanning the dependencies declared on the
            // configurations when its own afterEvaluate callback runs (registered below, so after
            // this one). The platform contributed lazily above is not declared yet at that point,
            // so register the applied BOM with the plugin explicitly. autoDetect = false is
            // honoured: the auto-applied BOM is part of what a build opts out of when it disables
            // detection and lists the BOMs to process by hand.
            BomPropertyOverridesExtension overrides = project.extensions.getByType(BomPropertyOverridesExtension)
            if (overrides.autoDetect.get()) {
                overrides.bom(bomCoordinates)
            }
        }

        // Delegate property-based version overrides to the bundled plugin. Auto-detect picks up
        // any platform()/enforcedPlatform() declared by hand, and the afterEvaluate above registers
        // the auto-applied BOM explicitly, so users can extend the override surface simply by
        // declaring their own platforms - no extra configuration is required here.
        //
        // Applied unconditionally, as its own top-level statement here - NOT nested inside the
        // afterEvaluate{} above, and NOT gated on grails.bom being set. Two things depend on that:
        //
        // 1. Ordering: BomPropertyOverridesPlugin.apply() registers its own project.afterEvaluate{}
        //    for the actual override-application logic. Gradle appends a newly-registered
        //    afterEvaluate listener to the END of the notification queue it's currently
        //    processing - so calling project.plugins.apply(BomPropertyOverridesPlugin) from INSIDE
        //    the afterEvaluate{} above (as this method used to) pushes that registration behind
        //    every afterEvaluate callback other plugins registered synchronously during apply() -
        //    including GrailsCliGradlePlugin's CLI companion probe (configureApplicationCommands),
        //    which eagerly resolves the api/implementation/runtimeOnly buckets via grailsCliDetect
        //    and locks them against further mutation. In a multi-project build, resolving one
        //    project's probe can force a dependency project to finish configuring mid-resolution,
        //    landing squarely in that window - causing BomManagedVersions.applyTo() to throw
        //    "Cannot mutate the dependencies of configuration ... after ... was resolved". Applying
        //    the plugin here, synchronously and before GrailsCliGradlePlugin is applied further
        //    down in this method, keeps both registrations in the same, race-free, apply()-time
        //    queue position. project.plugins.apply() is also idempotent, so this stays safe even
        //    if the build separately applies org.apache.grails.gradle.bom-property-overrides itself.
        //
        // 2. Unconditional application: whether grails.bom ends up null is only known once the
        //    afterEvaluate{} above runs, which - per point 1 - is too late to gate this call
        //    without reintroducing the same race. This is safe: when there's no BOM (grails.bom
        //    null and no platform() declared by hand), BomPropertyOverridesPlugin's own
        //    auto-detection finds no declared platform and applyOverrides() is a no-op - so
        //    opting out of the BOM still results in zero constraints being added, only
        //    project.plugins.findPlugin(...) now reports it as applied.
        project.plugins.apply(BomPropertyOverridesPlugin)
    }

    /**
     * Grails BOM artifact names that must be applied as an {@code enforcedPlatform} rather than
     * a regular {@code platform}, because they layer Micronaut-specific overrides on top of
     * grails-base-bom that the Micronaut platform would otherwise override via conflict resolution.
     */
    private static final Set<String> ENFORCED_PLATFORM_BOMS = [
            'grails-micronaut-bom',
            'grails-hibernate5-micronaut-bom',
            'grails-hibernate7-micronaut-bom',
    ] as Set<String>

    /**
     * Known Grails BOM artifact names (group {@code org.apache.grails}). Used to detect whether a
     * project already declares a Grails BOM by hand so the plugin does not inject a second one,
     * preserving the guarantee that exactly one Grails BOM is applied.
     */
    private static final Set<String> GRAILS_BOM_NAMES = [
            'grails-bom',
            'grails-base-bom',
            'grails-hibernate5-bom',
            'grails-hibernate7-bom',
            'grails-neo4j-bom',
            'grails-micronaut-bom',
            'grails-hibernate5-micronaut-bom',
            'grails-hibernate7-micronaut-bom',
    ] as Set<String>

    /**
     * Returns the artifact name of the single Grails BOM the plugin applies to the project: the
     * BOM the build declares by hand as a {@code platform()} / {@code enforcedPlatform()} when
     * there is one, otherwise the {@code grails.bom} selection. Returns {@code null} when
     * {@code grails.bom} is {@code null}, i.e. the build opted out of automatic BOM application.
     * Fails the build when more than one distinct Grails BOM is declared by hand.
     */
    private static String effectiveGrailsBom(Project project) {
        GrailsExtension grailsExtension = project.extensions.findByType(GrailsExtension)
        String bomName = grailsExtension == null ? GrailsExtension.DEFAULT_BOM : grailsExtension.bom.getOrNull()
        if (!bomName) {
            return null
        }

        // Exactly one Grails BOM may be applied. The BOMs are split by integration
        // (default / hibernate / micronaut), so a project must select a single variant.
        // If the build declares a Grails BOM by hand - for example a Micronaut application
        // declaring enforcedPlatform(grails-micronaut-bom), or an application generated by
        // Grails Forge / a profile that declares platform(grails-bom) directly - honor that
        // selection instead of the configured default, and fail fast if more than one distinct
        // Grails BOM is declared.
        Set<String> declaredBoms = declaredGrailsBoms(project)
        if (declaredBoms.size() > 1) {
            throw new GradleException(
                "Project '${project.name}' declares more than one Grails BOM (${declaredBoms.join(', ')}). " +
                    'Exactly one Grails BOM may be applied; the BOMs are split by integration ' +
                    '(default / hibernate / micronaut), so a project must select a single variant.'
            )
        }
        declaredBoms.isEmpty() ? bomName : declaredBoms.first()
    }

    /**
     * Returns the distinct known Grails BOM artifact names declared by hand as a {@code platform()}
     * or {@code enforcedPlatform()} on the project's declarable configurations.
     */
    private static Set<String> declaredGrailsBoms(Project project) {
        Set<String> names = new LinkedHashSet<>()
        for (Configuration configuration : project.configurations) {
            if (!configuration.canBeDeclared) {
                continue
            }
            for (Dependency dependency : configuration.dependencies) {
                if (isGrailsBomPlatform(dependency)) {
                    names.add(dependency.name)
                }
            }
        }
        names
    }

    /**
     * Returns whether the given declared dependencies already contain a known Grails BOM declared
     * as a {@code platform()} / {@code enforcedPlatform()}, so the plugin can avoid layering a
     * second BOM on top of it.
     */
    private static boolean declaresGrailsBom(DependencySet dependencies) {
        for (Dependency dependency : dependencies) {
            if (isGrailsBomPlatform(dependency)) {
                return true
            }
        }
        false
    }

    /**
     * Returns whether the dependency is a known Grails BOM declared with platform semantics, i.e. a
     * {@code platform()} or {@code enforcedPlatform()} declaration (carrying the {@code Category}
     * attribute). A plain {@code org.apache.grails:*-bom} dependency does not import constraints and
     * is therefore not treated as a declared BOM.
     */
    private static boolean isGrailsBomPlatform(Dependency dependency) {
        if (dependency.group != 'org.apache.grails' || !GRAILS_BOM_NAMES.contains(dependency.name)) {
            return false
        }
        if (!(dependency instanceof ModuleDependency)) {
            return false
        }
        Category category = ((ModuleDependency) dependency).attributes.getAttribute(Category.CATEGORY_ATTRIBUTE)
        category != null && (category.name == Category.REGULAR_PLATFORM || category.name == Category.ENFORCED_PLATFORM)
    }

    private static boolean isExcludedFromBomPlatform(String name) {
        name == 'checkstyle' || name == 'codenarc' || name == 'pmd' ||
                name == 'spotbugs' || name == 'spotbugsPlugins' ||
                name == 'jacocoAgent' || name == 'jacocoAnt' ||
                name == 'annotationProcessor' || name.endsWith('AnnotationProcessor') ||
                name == COMPILE_STATIC_OPTIONS_DEPENDENCIES_CONFIGURATION
    }

    protected void applySpringBootPlugin(Project project) {
        def springBoot = project.extensions.findByType(SpringBootExtension)
        if (!springBoot) {
            project.plugins.apply(SpringBootPlugin)
        }
    }

    protected String getDefaultProfile() {
        'web'
    }

    @CompileDynamic
    protected void createBuildPropertiesTask(Project project) {
        if (project.tasks.findByName('buildProperties') == null) {
            File resourcesDir = SourceSets.findMainSourceSet(project).output.resourcesDir
            File buildInfoFile = new File(resourcesDir, 'META-INF/grails.build.info')

            Map<String, Object> buildPropertiesContents = [
                    'grails.env': Environment.isSystemSet() ? Environment.getCurrent().getName() : Environment.PRODUCTION.getName(),
                    (BuildSettings.GORM_DEFAULT_ID_TYPE): project.extensions.getByType(GrailsExtension).gorm.defaultIdType.get(),
                    'info.app.name': project.name,
                    'info.app.version': project.version instanceof Serializable ? project.version : project.version.toString(),
                    'info.app.grailsVersion': project.findProperty('grailsVersion')
            ]

            // Capture build directory at configuration time to avoid Task.project access at execution time
            def buildDir = project.layout.buildDirectory.asFile.get()

            TaskProvider<Task> buildPropertiesTask = project.tasks.register('buildProperties') { Task task ->
                task.inputs.properties(buildPropertiesContents)
                task.outputs.file(buildInfoFile)

                task.doLast {
                    buildDir.mkdirs()
                    buildInfoFile.parentFile.mkdirs()
                    Properties props = new Properties()
                    task.inputs.properties.each { key, value ->
                        props.setProperty(key as String, value as String)
                    }
                    buildInfoFile.withOutputStream { out ->
                        props.store(out, null)
                    }
                    PropertyFileUtils.makePropertiesFileReproducible(buildInfoFile)
                }
            }

            TaskContainer tasks = project.tasks
            tasks.findByName('processResources')?.dependsOn(buildPropertiesTask)
        }
    }

    @CompileStatic
    protected void configureMicronaut(Project project) {
        project.afterEvaluate {
            boolean micronautEnabled = project.getConfigurations().getByName('runtimeClasspath').getAllDependencies().any { Dependency dep -> dep.group == 'org.apache.grails' && dep.name == 'grails-micronaut' }
            if (!micronautEnabled) {
                return
            }

            GrailsExtension ge = project.extensions.getByType(GrailsExtension)
            if (!ge.micronautAutoSetup) {
                return
            }

            project.logger.lifecycle('Micronaut Support Detected for {}', project.name)

            // Validate that a Micronaut-compatible Grails BOM is applied as enforcedPlatform. The
            // selected BOM is the single source of truth for the Micronaut platform version:
            // applying it as enforcedPlatform pins io.micronaut.platform:micronaut-platform with a
            // strict constraint that no transitive can override.
            validateMicronautBom(project)

        }
    }

    /**
     * Validates that a Micronaut-compatible BOM is applied as an enforcedPlatform when micronaut is used.
     * The grails-micronaut-bom (and its hibernate-specific variants) layers Micronaut-specific overrides
     * (e.g. javaparser-core) on top of grails-base-bom; without enforcedPlatform, Micronaut's platform would
     * override these versions via Gradle's conflict resolution. Regular Grails projects (without Micronaut)
     * should continue to use the spring-managed versions via plain platform(:grails-bom).
     */
    @CompileStatic
    protected static void validateMicronautBom(Project project) {
        Configuration implConfig = project.configurations.findByName('implementation')
        if (implConfig == null) {
            return
        }

        // Exactly one Grails BOM is ever applied (the BOMs are split by integration:
        // default / hibernate / micronaut). A Micronaut project selects the Micronaut
        // variant either by setting grails { bom = 'grails-micronaut-bom' } (contributed
        // as an enforcedPlatform by applyGrailsBom) or by opting out via grails { bom = null }
        // and declaring enforcedPlatform(grails-micronaut-bom) by hand. Either way the
        // Micronaut BOM must be an enforcedPlatform so the Micronaut platform cannot override
        // its versions via conflict resolution. A hand-declared BOM is visible on the
        // 'implementation' configuration right away: accept it when at least one Micronaut
        // BOM declared there is an enforcedPlatform.
        for (Dependency dep : implConfig.dependencies) {
            if (ENFORCED_PLATFORM_BOMS.contains(dep.name) && dep instanceof ModuleDependency) {
                Category category = ((ModuleDependency) dep).attributes.getAttribute(Category.CATEGORY_ATTRIBUTE)
                if (category != null && category.name == Category.ENFORCED_PLATFORM) {
                    return // correctly configured
                }
            }
        }

        // The auto-applied BOM is contributed lazily (see applyGrailsBom), so it is not declared
        // yet when this afterEvaluate callback runs. When 'implementation' declares no Grails BOM
        // by hand, the BOM applyGrailsBom selected is the one that will land on it - and the
        // Micronaut variants are always contributed as an enforcedPlatform.
        if (!declaresGrailsBom(implConfig.dependencies) && ENFORCED_PLATFORM_BOMS.contains(effectiveGrailsBom(project))) {
            return
        }

        throw new GradleException(
                "Project '${project.name}' uses Micronaut but does not apply a Micronaut BOM as an enforcedPlatform. " +
                        "Micronaut's platform declares higher versions of javaparser-core and other libraries that would " +
                        'override the grails-bom versions via conflict resolution. Change to one of:\n\n' +
                        '    implementation enforcedPlatform("org.apache.grails:grails-micronaut-bom:$grailsVersion")\n' +
                        '    implementation enforcedPlatform("org.apache.grails:grails-hibernate5-micronaut-bom:$grailsVersion")\n' +
                        '    implementation enforcedPlatform("org.apache.grails:grails-hibernate7-micronaut-bom:$grailsVersion")\n'
        )
    }

    @CompileStatic
    protected void configureGroovy(Project project) {
        final String groovyVersion = project.findProperty('groovy.version')
        if (groovyVersion) {
            project.logger.lifecycle('Warning: groovy.version is defined, Grails Gradle Plugin will force all groovy dependencies to version {}.', groovyVersion)
            project.configurations.configureEach { Configuration configuration ->
                configuration.resolutionStrategy.eachDependency { DependencyResolveDetails details ->
                    String group = details.requested.group
                    if (group == 'org.apache.groovy') {
                        details.useVersion(groovyVersion)
                    }
                }
            }
        }
    }

    @CompileStatic
    protected void registerToolingModelBuilder(Project project, ToolingModelBuilderRegistry registry) {
        registry.register(new GrailsClasspathToolingModelBuilder())
    }

    @CompileStatic
    protected void applyBasePlugins(Project project) {
        for (Class<Plugin> cls in basePluginClasses) {
            project.plugins.apply(cls)
        }
    }

    protected GrailsExtension registerGrailsExtension(Project project) {
        if (project.extensions.findByName('grails') == null) {
            project.extensions.create('grails', GrailsExtension, project)
        }
    }

    @CompileDynamic
    protected void configureGrailsSourceDirs(Project project) {
        project.sourceSets {
            main {
                groovy {
                    srcDirs = resolveGrailsSourceDirs(project)
                }
                resources {
                    srcDirs = resolveGrailsResourceDirs(project)
                }
            }
        }
    }

    @CompileStatic
    protected List<File> resolveGrailsResourceDirs(Project project) {
        (['src/main/resources'] + grailsAppResourceDirs.collect { 'grails-app/' + it })
                .collect { project.file(it) }
                .sort { it.name } // sort for build reproducibility
    }

    @CompileStatic
    protected List<File> resolveGrailsSourceDirs(Project project) {
        List<File> grailsSourceDirs = []
        File grailsApp = project.file('grails-app')
        if (grailsApp.exists()) {
            grailsApp.eachDir { File subdir ->
                if (isGrailsSourceDirectory(subdir)) {
                    grailsSourceDirs.add(subdir)
                }
            }
        }

        grailsSourceDirs
                .tap { add(project.file('src/main/groovy')) }
                .sort { it.name } // sort for build reproducibility
    }

    @CompileStatic
    protected boolean isGrailsSourceDirectory(File subdir) {
        def dirName = subdir.name
        !subdir.hidden && !dirName.startsWith('.') && !excludedGrailsAppSourceDirs.contains(dirName) && !grailsAppResourceDirs.contains(dirName)
    }

    protected String resolveGrailsVersion(Project project) {
        def grailsVersion = project.property('grailsVersion')

        if (!grailsVersion) {
            def grailsCoreDep = project.configurations.getByName('compileClasspath').dependencies.find { Dependency d -> d.name == 'grails-core' }
            grailsVersion = grailsCoreDep.version
        }
        grailsVersion
    }

    protected void configureAssetCompilation(Project project) {
        // Whenever the asset pipeline is applied, not only if it already has been: an application
        // applies this plugin first, before the pipeline has created its extension.
        project.pluginManager.withPlugin(ASSET_PIPELINE_PLUGIN) {
            configureAssetPipelineLayout(project)
        }
    }

    /**
     * Only the asset pipeline's own extension needs dynamic dispatch, as the plugin is not a
     * compile-time dependency. Calls to this plugin's own private methods stay out of here: on a
     * reused daemon Gradle replaces the meta class of the applied plugin class with one that
     * dispatches on the runtime class alone, so under Gradle 8 a private method of this class is
     * not found when the applied plugin is a subclass.
     *
     * <p>The pipeline only defaults to {@code grails-app/assets} if this plugin was applied before
     * it. Its compiled assets keep the pipeline's own location, {@code build/assets}.</p>
     */
    @CompileDynamic
    private static void configureAssetPipelineLayout(Project project) {
        project.assets {
            assetsPath = project.layout.projectDirectory.dir('grails-app/assets')
        }
    }

    protected <T extends JavaForkOptions & DefaultTask> void configureForkSettings(Project project, String grailsVersion) {
        FileCollection compileStaticOptionsFiles = compileStaticOptionsFiles(project)
        def systemPropertyConfigurer = { String defaultGrailsEnv, T task ->
            // Obtained only so that the configuration cache is not reused when a grails. property is added: Gradle
            // tracks the properties read from System.properties below, not one that the next build adds. The values
            // still come from System.properties.
            project.providers.of(GrailsSystemPropertiesValueSource) {}.get()
            def map = System.properties.findAll { entry ->
                entry.key?.toString()?.startsWith('grails.')
            }
            for (key in map.keySet()) {
                def value = map.get(key)
                if (value) {
                    def sysPropName = key.toString().substring(7)
                    task.systemProperty(sysPropName, value.toString())
                }
            }

            task.systemProperty(Metadata.APPLICATION_NAME, project.name)
            task.systemProperty(Metadata.APPLICATION_VERSION, (project.version instanceof Serializable ? project.version : project.version.toString()))
            task.systemProperty(Metadata.APPLICATION_GRAILS_VERSION, grailsVersion)
            // Use a CommandLineArgumentProvider so that the absolute project directory path
            // is normalized for build cache relocatability (PathSensitivity.RELATIVE).
            task.jvmArgumentProviders.add(new GrailsAppBaseDirProvider(project.projectDir))
            // Where development reloading compiles a changed class and copies a changed message bundle, and where
            // the application reads resources from: the build's own directories, wherever the build directory is, not
            // the build/classes/groovy/main and build/resources/main BuildSettings falls back to
            task.jvmArgumentProviders.add(new GrailsProjectOutputDirProvider(BuildSettings.PROJECT_CLASSES_DIR,
                    project.projectDir, mainGroovyClassesDir(project), task.systemProperties))
            task.jvmArgumentProviders.add(new GrailsProjectOutputDirProvider(BuildSettings.PROJECT_RESOURCES_DIR,
                    project.projectDir, mainResourcesDir(project), task.systemProperties))
            // The application compiles a page again when it changes, so the page opt-in has to reach
            // the JVM running it as well as the one the build compiles pages in.
            task.jvmArgumentProviders.add(new GrailsGspCompileStaticProvider(
                    project.extensions.getByType(GrailsExtension).compileStatic))
            // The build directory itself, where development keeps its restart marker (.grailspid): passed as a
            // path relative to the project, not its name, so that two instances of one checkout have one each
            task.jvmArgumentProviders.add(new GrailsProjectOutputDirProvider(BuildSettings.PROJECT_TARGET_DIR,
                    project.projectDir, project.layout.buildDirectory, task.systemProperties))
            // Where this project and each dependent Grails project plugin record their compileStatic options,
            // so development reloading finds an exploded plugin's options even when its layout.buildDirectory
            // differs from the application's
            task.jvmArgumentProviders.add(new GrailsCompileStaticOptionsFilesProvider(
                    project.projectDir, compileStaticOptionsFiles, task.systemProperties))
            // query-tail capture settings given as Gradle properties reach every forked application and test
            // JVM under their own names: ./gradlew bootRun -Pgrails.gorm.queryTail.enabled
            task.jvmArgumentProviders.add(new GrailsPropertyArgumentProvider(
                    project.providers.gradlePropertiesPrefixedBy(QUERY_TAIL_PROPERTY_PREFIX), [QUERY_TAIL_ENABLED]))
            task.systemProperty(Environment.KEY, defaultGrailsEnv)
            task.systemProperty(Environment.FULL_STACKTRACE, System.getProperty(Environment.FULL_STACKTRACE) ?: '')
            if (task.minHeapSize == null) {
                task.minHeapSize = '768m'
            }
            if (task.maxHeapSize == null) {
                task.maxHeapSize = '768m'
            }

            // Copy GRAILS_FORK_OPTS into the fork. Or use GRAILS_OPTS if no fork options provided
            // This allows run-app etc. to run using appropriate settings and allows users to provided
            // different FORK JVM options to the build options.
            def envMap = System.getenv()
            String opts = envMap.GRAILS_FORK_OPTS ?: envMap.GRAILS_OPTS
            if (opts) {
                task.jvmArgs(opts.split(' '))
            }
        }

        TaskContainer tasks = project.tasks

        String grailsEnvSystemProperty = System.getProperty(Environment.KEY)
        tasks.withType(Test).configureEach(systemPropertyConfigurer.curry(grailsEnvSystemProperty ?: Environment.TEST.getName()))
        // the test JVMs of one build capture to one query-tail run, however capture is enabled: a later one appends
        // rather than truncates
        Provider<GrailsQueryTailRun> queryTailRun = project.gradle.sharedServices.registerIfAbsent('grailsQueryTailRun', GrailsQueryTailRun) { }
        Provider<Map<String, String>> queryTailSettings = project.providers.gradlePropertiesPrefixedBy(QUERY_TAIL_PROPERTY_PREFIX)
        // a bare flag is passed as true; any other value is read as the application binds it
        Provider<Boolean> queryTailCapturing = queryTailSettings.map { Map<String, String> settings ->
            String enabled = settings.get(QUERY_TAIL_ENABLED)?.trim()?.toLowerCase(Locale.ROOT)
            enabled != null && (enabled.isEmpty() || enabled in ['true', 'on', 'yes', '1'])
        }
        tasks.withType(Test).configureEach { Test task ->
            task.usesService(queryTailRun)
            task.jvmArgumentProviders.add(new GrailsQueryTailRunProvider(queryTailSettings, queryTailRun))
            // what the tests capture is written only as they run, so a result taken from the build cache, or kept from
            // an earlier build, would leave the capture without them
            task.outputs.cacheIf('query-tail capture is not requested') { !queryTailCapturing.get() }
            task.outputs.upToDateWhen { !queryTailCapturing.get() }
        }
        tasks.withType(JavaExec).configureEach(systemPropertyConfigurer.curry(grailsEnvSystemProperty ?: Environment.DEVELOPMENT.getName()))

        configureToolchainForForkTasks(project)
    }

    /**
     * The main source set's Groovy classes directory, which the application's development reloading compiles a
     * changed class into (see {@link GrailsProjectOutputDirProvider}). The plugin applies the {@code groovy} plugin,
     * so the main source set and its Groovy classes directory are always there.
     */
    private static Provider<Directory> mainGroovyClassesDir(Project project) {
        project.extensions.getByType(SourceSetContainer).named(SourceSet.MAIN_SOURCE_SET_NAME).flatMap { SourceSet main ->
            main.extensions.getByType(GroovySourceDirectorySet).classesDirectory
        }
    }

    /**
     * The main source set's resources directory, which the application reads resources from in development and the
     * i18n plugin copies a changed message bundle into (see {@link GrailsProjectOutputDirProvider}).
     */
    private static Provider<Directory> mainResourcesDir(Project project) {
        project.layout.dir(project.extensions.getByType(SourceSetContainer).named(SourceSet.MAIN_SOURCE_SET_NAME)
                .map { SourceSet main -> main.output.resourcesDir })
    }

    /**
     * Collects the {@link BuildSettings#COMPILE_STATIC_OPTIONS_FILE} locations of this project and
     * dependent Grails project plugins through Gradle's variant resolution (compatible with
     * Isolated Projects), carrying producer task dependencies lazily without resolving at
     * configuration time.
     */
    private static FileCollection compileStaticOptionsFiles(Project project) {
        List<Object> sources = []
        if (project.tasks.names.contains(GENERATE_COMPILE_STATIC_OPTIONS_TASK)) {
            sources.add(project.tasks.named(GENERATE_COMPILE_STATIC_OPTIONS_TASK, GrailsCompileStaticOptionsTask)
                    .flatMap { GrailsCompileStaticOptionsTask task -> task.outputFile })
        }
        if (project.configurations.names.contains(COMPILE_STATIC_OPTIONS_CONFIGURATION)) {
            sources.add(project.configurations.getByName(COMPILE_STATIC_OPTIONS_CONFIGURATION)
                    .incoming
                    .artifactView { ArtifactView.ViewConfiguration view ->
                        view.lenient(true)
                    }.files)
        }
        project.files(sources)
    }

    /**
     * Generates the application's bean definitions for the environment it will be run in.
     *
     * <p>Generation reads the definitions to write them out as code, and an application declares
     * different ones in different environments -- development declares reloadable beans, which
     * cannot be expressed as generated code. Left at the default the definitions written out are
     * development's, and an application built from them is not the application that was asked
     * for.</p>
     *
     * <p>Nothing here runs unless the application applies Spring Boot's AOT plugin, which is what
     * asks for generated definitions in the first place.</p>
     */
    protected void configureAheadOfTimeProcessing(Project project) {
        project.pluginManager.withPlugin('org.springframework.boot.aot') {
            project.tasks.named('processAot', JavaExec) { JavaExec task ->
                task.systemProperty(Environment.KEY, Environment.PRODUCTION.name)
            }
        }
    }

    /**
     * What a Grails application needs of a native image that an image cannot work out for itself.
     *
     * <p>Applications resolve calls through invokedynamic here, because the classic call site
     * defines a class as it runs and an image has no way to define one. The framework is built the
     * same way. This is a convention, which the plugin applies to every Groovy compile task after
     * the build script has run; an application that sets {@code grails { indy = false }} itself
     * fails the build as soon as it is evaluated, with the reason, rather than building an image
     * that fails on its first dynamic call. A build script can still reach a compile task after
     * the plugin does, for example from its own {@code afterEvaluate}, so each compile task also
     * checks its own option as it starts.</p>
     *
     * <p>Nothing here runs unless the application applies GraalVM's plugin, which is what asks for
     * an image in the first place. An application that never builds one is untouched.</p>
     */
    /**
     * Refuses to compile classic call sites in a project that builds a native image. Reads the
     * live {@code indy} optimization option directly from {@code task} whenever it is a
     * {@link GroovyCompile} (including under the configuration cache and when forwarded to another
     * {@link GroovyCompile}), and falls back to the captured {@code Provider<Boolean>} and source
     * task path when forwarded to a non-{@link GroovyCompile} wrapper task.
     */
    @CompileStatic
    private static class VerifyNativeImageIndy implements Action<Task> {

        private final Provider<Boolean> indyDisabled
        private final String sourceTaskPath

        VerifyNativeImageIndy(Provider<Boolean> indyDisabled, String sourceTaskPath) {
            this.indyDisabled = indyDisabled
            this.sourceTaskPath = sourceTaskPath
        }

        @Override
        void execute(Task task) {
            boolean classicCallSites = task instanceof GroovyCompile
                    ? ((GroovyCompile) task).groovyOptions.optimizationOptions.get('indy') == Boolean.FALSE
                    : Boolean.TRUE == indyDisabled?.getOrNull()
            if (classicCallSites) {
                String offendingTaskPath = task instanceof GroovyCompile ? task.path : (sourceTaskPath ?: task.path)
                throw new GradleException(GrailsGradlePlugin.NATIVE_IMAGE_NEEDS_INDY +
                        "${offendingTaskPath} is configured to compile classic call sites; remove the indy = false " +
                        "compiler option set on it in a project that applies ${GrailsGradlePlugin.NATIVE_IMAGE_PLUGIN}.")
            }
        }
    }

    protected void configureNativeImage(Project project) {
        project.pluginManager.withPlugin(NATIVE_IMAGE_PLUGIN) {
            GrailsExtension grailsExt = project.extensions.getByType(GrailsExtension)
            grailsExt.indy.convention(true)
            project.afterEvaluate {
                if (!grailsExt.indy.get()) {
                    throw new GradleException(NATIVE_IMAGE_NEEDS_INDY +
                            "Remove grails { indy = false } from a project that applies ${NATIVE_IMAGE_PLUGIN}.")
                }
            }
            project.tasks.withType(GroovyCompile).configureEach { GroovyCompile compile ->
                // The task's own option, read as it runs: the last word of whatever configured it.
                Provider<Boolean> indyDisabled = project.provider {
                    compile.groovyOptions.optimizationOptions.get('indy') == Boolean.FALSE
                }
                compile.doFirst('verifyNativeImageIndy', new VerifyNativeImageIndy(indyDisabled, compile.path))
            }
        }
        configureNativeMetadataTrace(project)
    }

    /**
     * Records the reflection a running application does, which is the half of an image's metadata
     * that reading the build output cannot supply.
     *
     * <p>{@code generateNativeMetadata} writes down the application's own artefacts without running
     * anything. What it cannot see is the framework reflecting along a request path -- a controller
     * method reached through Groovy's dispatch, a conversion asked for while binding a form -- and an
     * image built without those starts, serves its home page, and fails on the first request that
     * needs one.</p>
     *
     * <p>Run deliberately rather than as part of a build: it starts the application, and what it
     * writes belongs in the sources beside the code, where the next person can see which paths an
     * image was built to cover.</p>
     */
    protected void configureNativeMetadataTrace(Project project) {
        NativeMetadataExtension extension = ((ExtensionAware) project.extensions.getByName('grails'))
                .extensions.create('nativeMetadata', NativeMetadataExtension)
        extension.paths.convention(['/'])
        extension.forms.convention([])
        extension.requests.convention([])
        extension.jvmArguments.convention(['-Dgrails.env=production'])
        extension.port.convention(TRACING_PORT)
        extension.startTimeoutSeconds.convention(TRAINING_START_TIMEOUT_SECONDS)
        extension.outputDirectory.convention(project.layout.projectDirectory
                .dir('src/native/resources/META-INF/native-image'))
        project.pluginManager.withPlugin(NATIVE_IMAGE_PLUGIN) {
            addTracedMetadataToNativeImageClasspath(project, extension)
        }

        project.pluginManager.withPlugin(SPRING_BOOT_PLUGIN) {
            TaskProvider<?> bootJar = project.tasks.named('bootJar')
            Provider<JavaLauncher> launcher = trainingLauncher(project)

            project.tasks.register('traceNativeMetadata', TraceNativeMetadataTask) { TraceNativeMetadataTask task ->
                task.group = BasePlugin.BUILD_GROUP
                task.description = 'Runs the application under the tracing agent and records the reflection it does'
                task.dependsOn(bootJar)
                task.archiveFile.set(archiveFileOf(bootJar))
                // The project's toolchain unless told otherwise, which for a project that builds an
                // image is the GraalVM the image is built with -- and the agent is only there.
                task.javaExecutable.set(extension.javaExecutable
                        .orElse(launcher.map { JavaLauncher java -> java.executablePath.asFile.absolutePath }))
                task.jvmArguments.set(extension.jvmArguments)
                task.paths.set(extension.paths)
                task.forms.set(extension.forms)
                task.requests.set(extension.requests)
                task.port.set(extension.port)
                task.startTimeoutSeconds.set(extension.startTimeoutSeconds)
                task.outputDirectory.set(extension.outputDirectory)
            }
        }
    }

    /**
     * Puts what {@code traceNativeMetadata} recorded on the classpath the image is built from, without which
     * recording it changes nothing: the image is built, starts, and fails on the first request that needs it.
     *
     * <p>Dynamically, for the reason {@link #addToNativeImageClasspath} is.</p>
     */
    @CompileDynamic
    private static void addTracedMetadataToNativeImageClasspath(Project project, NativeMetadataExtension extension) {
        def graalvm = project.extensions.findByName('graalvmNative')
        graalvm?.binaries?.configureEach { binary ->
            binary.classpath(extension.outputDirectory.map { Directory directory -> nativeMetadataRoot(directory.asFile) })
        }
    }

    /**
     * The classpath entry the metadata in a directory is read from: {@code native-image} looks for it under
     * {@code META-INF/native-image} of each entry, so a directory anywhere else would never be read.
     */
    private static File nativeMetadataRoot(File directory) {
        File metaInf = directory
        while (metaInf != null && metaInf.name != 'META-INF') {
            metaInf = metaInf.parentFile
        }
        if (metaInf?.parentFile == null) {
            throw new GradleException("grails.nativeMetadata.outputDirectory is ${directory}, which an image cannot " +
                    'read metadata from. Use a directory under META-INF/native-image, as the default ' +
                    'src/native/resources/META-INF/native-image is.')
        }
        metaInf.parentFile
    }

    protected void configureBootRunPidFile(Project project) {
        // Producer side of the run-app PID contract: the forked app writes its PID to 'run-app.pid'
        // under the Gradle build directory. The CLI stop-app command resolves the PID file
        // independently of Gradle, via BuildSettings.TARGET_DIR (the conventional <projectDir>/build).
        // These two locations coincide only for the DEFAULT Gradle build directory; because this uses
        // project.layout.buildDirectory, customizing it (layout.buildDirectory) would write the PID
        // file where stop-app does not look, so that customization is not supported for stop-app.
        Provider<RegularFile> pidFile = project.layout.buildDirectory.file(RUN_APP_PID_FILE_NAME)
        project.pluginManager.withPlugin('org.springframework.boot') {
            project.tasks.withType(BootRun).configureEach { BootRun task ->
                // The path is resolved lazily at execution time via a CommandLineArgumentProvider
                // (see GrailsAppBaseDirProvider) so it stays configuration-cache safe and does not
                // force the build directory provider during configuration. The forked application
                // reads this location so stop-app can locate and terminate it.
                task.jvmArgumentProviders.add(new RunAppPidFileProvider(CLI_PID_FILE_PROPERTY, pidFile))

                // Report a deliberate stop as a successful build (see BootRunExitCodeVerifier).
                task.ignoreExitValue = true
                task.doLast(new BootRunExitCodeVerifier())
            }
        }
    }

    /**
     * Configures {@link JavaExec} tasks to inherit the project's Java toolchain.
     *
     * <p>Gradle's {@code JavaPlugin} already sets toolchain conventions on
     * {@code JavaCompile}, {@code Javadoc}, and {@code Test} tasks, but does
     * <strong>not</strong> set them on {@code JavaExec} tasks. This means forked
     * JVM processes (dbm-* migration tasks, console, shell, and application
     * context commands) use the JDK running Gradle instead of the project's
     * configured toolchain. When the project targets a different JDK version
     * than the one running Gradle, this causes {@code UnsupportedClassVersionError}
     * or silent runtime failures.</p>
     *
     * <p>This method only acts when the user has explicitly configured a toolchain
     * via {@code java.toolchain.languageVersion}. When no toolchain is configured,
     * behavior is unchanged - tasks use the JDK running Gradle as before.</p>
     *
     * <p>Uses {@code convention()} so that individual tasks can still override
     * the launcher via {@code javaLauncher.set(...)} if needed.</p>
     *
     * @param project the Gradle project
     * @since 7.0.8
     */
    protected void configureToolchainForForkTasks(Project project) {
        project.plugins.withId('java') {
            project.tasks.withType(JavaExec).configureEach { JavaExec task ->
                def javaExtension = project.extensions.findByType(JavaPluginExtension)
                if (javaExtension?.toolchain?.languageVersion?.isPresent()) {
                    def toolchainService = project.extensions.getByType(JavaToolchainService)
                    def launcher = toolchainService.launcherFor(javaExtension.toolchain)
                    task.javaLauncher.convention(launcher)
                }
            }
        }
    }

    /**
     * Configures JVM arguments required for compatibility with Java 23+.
     *
     * <p>Java 24 introduced restrictions on native access ({@code JEP 472}) that cause
     * warnings from libraries such as hawtjni (used by JLine) and Netty that call
     * {@code System.loadLibrary} or declare native methods. The
     * {@code --enable-native-access=ALL-UNNAMED} flag suppresses these warnings and
     * will become mandatory in a future JDK release when the default changes to deny.</p>
     *
     * <p>Java 23 began terminal deprecation of {@code sun.misc.Unsafe} memory-access
     * methods ({@code JEP 471/498}). Netty 4.1.x uses {@code Unsafe.allocateMemory}
     * for off-heap buffers. The {@code --sun-misc-unsafe-memory-access=allow} flag
     * suppresses the resulting warnings until Netty migrates to {@code MemorySegment}
     * APIs (Netty 4.2+).</p>
     *
     * <p>Both flags are only added when the target JVM version (from the configured
     * toolchain, or the JVM running Gradle if no toolchain is set) is high enough to
     * recognize them, avoiding {@code Unrecognized option} errors on older JDKs.</p>
     *
     * @param project the Gradle project
     * @see <a href="https://github.com/apache/grails-core/issues/15216">#15216 - Java 25 native access warnings</a>
     * @see <a href="https://github.com/apache/grails-core/issues/15343">#15343 - sun.misc.Unsafe deprecation warnings</a>
     * @since 7.0.8
     */
    protected void configureJavaCompatibilityArgs(Project project) {
        project.plugins.withId('java') {
            project.tasks.withType(Test).configureEach { Test task ->
                applyCompatArgs(project, task, task.name)
            }
            project.tasks.withType(JavaExec).configureEach { JavaExec task ->
                applyCompatArgs(project, task, task.name)
            }
        }
    }

    private void applyCompatArgs(Project project, JavaForkOptions task, String taskName) {
        int targetVersion = resolveTargetJavaVersion(project)

        if (targetVersion >= 24) {
            task.jvmArgs('--enable-native-access=ALL-UNNAMED')
            project.logger.info("Grails: adding --enable-native-access=ALL-UNNAMED to ${taskName} for Java ${targetVersion} compatibility")
        }

        if (targetVersion >= 23) {
            task.jvmArgs('--sun-misc-unsafe-memory-access=allow')
            project.logger.info("Grails: adding --sun-misc-unsafe-memory-access=allow to ${taskName} for Java ${targetVersion} compatibility")
        }
    }

    /**
     * Resolves the Java version that forked tasks will use. Checks the project's
     * toolchain configuration first, falling back to the JVM running Gradle.
     *
     * @param project the Gradle project
     * @return the major Java version number (e.g. 17, 21, 24, 25)
     */
    private int resolveTargetJavaVersion(Project project) {
        JavaPluginExtension javaExtension = project.extensions.findByType(JavaPluginExtension)
        if (javaExtension?.toolchain?.languageVersion?.isPresent()) {
            return javaExtension.toolchain.languageVersion.get().asInt()
        }
        return JavaVersion.current().majorVersion.toInteger()
    }

    @CompileDynamic
    protected void registerFindMainClassTask(Project project) {
        TaskContainer taskContainer = project.tasks

        def existingTask = taskContainer.findByName('findMainClass')
        if (existingTask == null) {
            def mainClassFileContainer = project.layout.buildDirectory.file('resolvedMainClassName')
            TaskProvider<FindMainClassTask> findMainClassTask = project.tasks.register('findMainClass', FindMainClassTask)
            findMainClassTask.configure {
                it.dependsOn(project.tasks.named('compileGroovy', GroovyCompile), project.tasks.named('classes'))
                it.mustRunAfter(project.tasks.named('classes'))
                it.mainClassCacheFile.set(mainClassFileContainer)
            }

            project.afterEvaluate {
                // Support overrides - via mainClass property
                def propertyMainClassName = project.findProperty('mainClass')
                if (propertyMainClassName) {
                    findMainClassTask.configure {
                        it.mainClassName.set(propertyMainClassName)
                    }
                }

                // Support overrides - via mainClass springboot extension
                def springBootExtension = project.extensions.getByType(SpringBootExtension)
                String springBootMainClassName = springBootExtension.mainClass.getOrNull()
                if (springBootMainClassName) {
                    findMainClassTask.configure {
                        it.mainClassName.set(springBootMainClassName)
                    }
                }

                if (springBootMainClassName && propertyMainClassName) {
                    if (springBootMainClassName != propertyMainClassName) {
                        throw new GradleException(/If overriding the mainClass, the property 'mainClass' and the springboot.mainClass must be set to the same value/)
                    }
                }

                def extraProperties = project.extensions.getByType(ExtraPropertiesExtension)
                def overriddenMainClass = propertyMainClassName ?: springBootMainClassName
                if (!overriddenMainClass) {
                    // A mapped task output rejects configuration-time reads. Each flatMap query instead creates
                    // a fresh value source: an early read cannot memoize null (or an earlier build's class) for
                    // execution, and the configuration cache stores an unread source for the task to query later.
                    ProviderFactory providers = project.providers
                    Provider<String> foundMainClass = findMainClassTask
                            .flatMap { FindMainClassTask task -> task.mainClassCacheFile }
                            .flatMap { RegularFile cacheFile ->
                                providers.of(FoundMainClassValueSource) {
                                    it.parameters.mainClassCacheFile.set(cacheFile)
                                }
                            }
                    extraProperties.set('mainClassName', foundMainClass)
                    springBootExtension.mainClass.set(foundMainClass)
                } else {
                    // we need to set the overridden value on both
                    extraProperties.set('mainClass', overriddenMainClass)
                    springBootExtension.mainClass.set(overriddenMainClass)
                }
            }

            project.tasks.withType(BootArchive).configureEach { BootArchive bootTask ->
                bootTask.dependsOn(findMainClassTask)
                bootTask.mainClass.convention(GrailsGradlePlugin.getMainClassProvider(project))
            }

            project.tasks.withType(BootRun).configureEach { BootRun it ->
                it.dependsOn(findMainClassTask)
                it.mainClass.convention(GrailsGradlePlugin.getMainClassProvider(project))
                // Tell Spring Boot's AnsiOutput a console is available under bootRun (System.console()
                // is null there, so DETECT mode would otherwise emit no colors). This is set on every
                // OS on purpose: it is not a force-on. AnsiOutput's DETECT mode still gates Windows out
                // internally (return !OS_NAME.contains("win")), so legacy Windows consoles never receive
                // raw ANSI escapes, while macOS/Linux and modern terminals get colored bootRun output.
                it.systemProperty('spring.output.ansi.console-available', 'true')
                // startup progress settings a developer keeps as Gradle properties, such as opening a browser,
                // reach the application under their own names
                it.jvmArgumentProviders.add(new GrailsStartupProgressProvider(
                        project.providers.gradlePropertiesPrefixedBy(GrailsStartupProgressProvider.PREFIX)))
            }

            project.tasks.withType(ResolveMainClassName).configureEach {
                it.dependsOn(findMainClassTask)
                it.configuredMainClassName.convention(GrailsGradlePlugin.getMainClassProvider(project))
            }
        } else if (!FindMainClassTask.isAssignableFrom(existingTask.class)) {
            project.logger.warn('Grails Projects typically register a findMainClass task to force the MainClass resolution for Spring Boot. This task already exists so this will not occur.')
        }
    }

    /**
     * Packages {@code src/main/templates} into the main resources as {@code META-INF/templates}.
     *
     * <p>Grails plugins override this: they stage templates through the {@code copyTemplates} task
     * into a directory of their own so that a plugin's templates are not subject to the resource
     * filters {@code processResources} applies to {@code grails-app} resource directories.</p>
     */
    protected void configureTemplateResources(Project project) {
        SourceSet sourceSet = SourceSets.findMainSourceSet(project)
        project.tasks.named(sourceSet.processResourcesTaskName, ProcessResources).configure { ProcessResources task ->
            task.from(project.layout.projectDirectory.dir('src/main/templates')) { CopySpec spec ->
                spec.into('META-INF/templates')
            }
        }
    }

    /**
     * Records the message bundles this artifact ships into {@code META-INF/grails/i18n.properties}.
     *
     * <p>Spring Boot's message source is configured with an explicit base-name list, which nothing at
     * runtime can discover without scanning the classpath. Writing the answer here lets the runtime
     * read it back through an exact-name resource lookup instead — no {@code classpath*:*.properties}
     * scan, and therefore no wildcard resource metadata needed for a native image.</p>
     *
     * <p>The task reads the bundle <em>sources</em>, not the processed resources: {@code native2ascii}
     * and {@code EscapeUnicode} rewrite bundle contents but never file names, so there is no need to
     * order this after them and no risk of a {@code processResources} dependency cycle.</p>
     */
    protected void configureI18nDescriptor(Project project) {
        SourceSet sourceSet = SourceSets.findMainSourceSet(project)
        GrailsExtension grailsExt = project.extensions.getByType(GrailsExtension)

        TaskProvider<GenerateI18nDescriptorTask> descriptorTask = project.tasks.register(
                'generateI18nDescriptor', GenerateI18nDescriptorTask) { GenerateI18nDescriptorTask task ->
            task.group = BasePlugin.BUILD_GROUP
            task.description = 'Records the message bundle base names and locales this artifact contributes'
            task.bundleDirectory.set(project.layout.projectDirectory.dir('grails-app/i18n'))
            task.artifactType.set(grailsArtifactType())
            task.artifactName.set(grailsArtifactName(project))
            task.artifactVersion.set(project.provider { project.version?.toString() })
            task.declaredBasenames.set(grailsExt.i18n.basenames)
            task.outputDirectory.set(project.layout.buildDirectory.dir('generated-resources/grails-i18n'))
        }

        project.tasks.named(sourceSet.processResourcesTaskName, ProcessResources).configure { ProcessResources task ->
            task.from(descriptorTask)
        }
    }

    /**
     * Wires up the cache the JDK can write for an application, so the next start reads what a
     * training run worked out rather than working it out again.
     *
     * <p>Three steps, because the cache is only usable against the layout it was trained on: the
     * archive is extracted, the extracted application is run and asked for its pages, and what the
     * run recorded is left beside it. An application asks for this with
     * {@code grails.aotCache.enabled}, and says which of its pages matter.</p>
     *
     * <p>The archive is the executable war where the application applies the war plugin, as a
     * generated application does, and the executable jar otherwise.</p>
     */
    protected void configureAotCache(Project project) {
        AotCacheExtension extension = ((ExtensionAware) project.extensions.getByName('grails'))
                .extensions.create('aotCache', AotCacheExtension)
        extension.enabled.convention(false)
        extension.paths.convention([])
        extension.jvmArguments.convention(['-Dspring.aot.enabled=true', '-Dgrails.env=production'])
        extension.port.convention(TRAINING_PORT)
        extension.startTimeoutSeconds.convention(TRAINING_START_TIMEOUT_SECONDS)

        project.pluginManager.withPlugin(SPRING_BOOT_PLUGIN) {
            Provider<Directory> application = project.layout.buildDirectory.dir('aot-cache/application')
            Provider<JavaLauncher> launcher = trainingLauncher(project)

            TaskProvider<ExtractApplicationTask> extract = project.tasks.register(
                    'extractAotCacheApplication', ExtractApplicationTask) { ExtractApplicationTask task ->
                task.group = BasePlugin.BUILD_GROUP
                task.description = 'Extracts the application, which is the form the cache is read against'
                task.onlyIf { extension.enabled.get() }
                task.archiveFile.set(archiveFileOf(executableArchive(project)))
                // The launcher rather than its path: this task is cacheable, and a path is where a
                // JDK happens to live on the machine that ran the build. Set as the provider it is,
                // so the toolchain is not resolved -- and a JDK not provisioned -- by every build
                // that merely reads this project.
                task.javaLauncher.set(launcher)
                task.destination.set(application)
            }

            project.tasks.register('trainAotCache', TrainAotCacheTask) { TrainAotCacheTask task ->
                task.group = BasePlugin.BUILD_GROUP
                task.description = 'Runs the application once so the JDK can write down what starting it needs'
                task.onlyIf { extension.enabled.get() }
                task.dependsOn(extract)
                task.applicationDirectory.set(application)
                task.archiveFileName.set(archiveFileNameOf(executableArchive(project))
                        .map { String name -> ExtractApplicationTask.applicationFileName(name) })
                // Beside the extracted application rather than inside it. Inside, the cache and its
                // metadata land in the directory this task declares as its input, so writing them
                // changes that input and the task can never be up to date -- every build would run
                // the application again to record what the last one already recorded.
                Provider<Directory> beside = project.layout.buildDirectory.dir('aot-cache')
                // Read here rather than inside the closure below. A provider is queried when the
                // property is finalized or the task runs, so a closure that reaches through
                // project carries the project into the task's state -- which the configuration
                // cache refuses. The name is a string by then, which it does not mind.
                String cacheName = project.name
                task.cacheFile.set(beside.map { Directory dir -> dir.file("${cacheName}.aot") })
                task.metadataFile.set(beside.map { Directory dir -> dir.file('aot-cache.properties') })
                task.javaExecutable.set(launcher.map { JavaLauncher java -> java.executablePath.asFile.absolutePath })
                // Recorded from the JDK that will run the training, not the one running the build.
                // A cache is read only by the JDK build that wrote it, and this is what a deployment
                // checks that against -- so naming the wrong one is worse than naming none.
                task.javaVersion.set(launcher.map { JavaLauncher java -> java.metadata.jvmVersion })
                task.javaVendor.set(launcher.map { JavaLauncher java -> java.metadata.vendor })
                task.jvmArguments.set(extension.jvmArguments)
                task.paths.set(extension.paths)
                task.port.set(extension.port)
                task.startTimeoutSeconds.set(extension.startTimeoutSeconds)
            }
        }
    }

    /**
     * The archive a task should consume, as something to be resolved when it runs.
     *
     * <p>A provider rather than a file: asking the task for its archive resolves the task, and a
     * task resolved while the build is configured is one every build pays for whether or not it
     * asked for an archive.</p>
     */
    private static Provider<RegularFile> archiveFileOf(TaskProvider<?> archive) {
        archive.flatMap { Task task -> (Provider<RegularFile>) task.property('archiveFile') }
    }

    /** The name of the archive a task builds, which is known before the task has run, unlike its file. */
    private static Provider<String> archiveFileNameOf(TaskProvider<?> archive) {
        archive.flatMap { Task task -> (Provider<String>) task.property('archiveFileName') }
    }

    /**
     * The executable archive the application ships: the war where it applies the war plugin, as a
     * generated application does, and the jar otherwise.
     *
     * <p>Spring Boot extracts a war as of 4.2: its provided libraries, the embedded container among
     * them, beside its own, and what sits outside {@code WEB-INF}, {@code src/main/webapp} included,
     * in the extracted jar's {@code META-INF/resources}. The jar leaves {@code src/main/webapp} out,
     * so a cache trained against the jar of an application that ships its war was trained against
     * an application missing what the war serves. An application that switches its war off ships
     * the jar.</p>
     *
     * <p>Read as a task that consumes the archive is configured, by which time the build has applied
     * its plugins and configured its archives.</p>
     */
    private static TaskProvider<?> executableArchive(Project project) {
        if (project.pluginManager.hasPlugin(WAR_PLUGIN)) {
            TaskProvider<?> bootWar = project.tasks.named('bootWar')
            if (bootWar.get().enabled) {
                return bootWar
            }
        }
        project.tasks.named('bootJar')
    }

    /**
     * The JDK the cache will be trained on, which is the project's toolchain where it declares one.
     *
     * <p>A cache is read only by the JDK build that wrote it, so training has to happen on the JDK
     * the application is compiled for rather than whichever one happens to be running Gradle. A
     * project on the Java 21 baseline with a Java 25 toolchain compiles with 25 and would otherwise
     * have trained with 21, where the cache options do not exist -- and the failure it reported was
     * that the training run ended before it started serving.</p>
     *
     * <p>Where no toolchain is declared this resolves to the JDK running the build, which is also
     * the one that compiled the application.</p>
     */
    private static Provider<JavaLauncher> trainingLauncher(Project project) {
        JavaToolchainService toolchains = project.extensions.getByType(JavaToolchainService)
        JavaPluginExtension java = project.extensions.getByType(JavaPluginExtension)
        toolchains.launcherFor(java.toolchain)
    }

    /**
     * Records the application's own classes and pages so a native image keeps them usable. The build
     * output already names both, so an application does not have to be traced to be buildable.
     */
    protected void configureNativeMetadata(Project project) {
        // Only where an image is actually being built. The metadata is read by nothing else, and
        // generating it means reading the compiled classes and the pages compiled into every
        // dependency -- so wiring it into processResources unconditionally made a build that only
        // wanted to write a resource compile its sources and resolve its whole runtime classpath
        // first, which a project that had declared no repositories could not do.
        project.pluginManager.withPlugin(NATIVE_IMAGE_PLUGIN) {
            configureNativeMetadataTask(project)
        }
    }

    private void configureNativeMetadataTask(Project project) {
        SourceSet sourceSet = SourceSets.findMainSourceSet(project)

        TaskProvider<GenerateNativeMetadataTask> metadataTask = project.tasks.register(
                'generateNativeMetadata', GenerateNativeMetadataTask) { GenerateNativeMetadataTask task ->
            task.group = BasePlugin.BUILD_GROUP
            task.description = 'Records the application classes and pages a native image must keep'
            // The classes directory is written by more than one task, so the dependency has to be
            // stated. Against the compilations rather than the classes task, because what reads
            // this task's output has to run after the pages are compiled, and compiling the pages
            // runs the classes task -- see where the output is consumed, below.
            task.dependsOn(project.tasks.named(sourceSet.compileJavaTaskName))
            // Asked of the names rather than of the tasks: findByName creates the task in order to
            // answer whether it exists, so a build pays for one it may not have depended on.
            ['compileGroovy', 'copyAstClasses'].each { String name ->
                if (project.tasks.names.contains(name)) {
                    task.dependsOn(project.tasks.named(name))
                }
            }
            task.classesDirs.from(sourceSet.output.classesDirs)
            task.pageClassesDirs.from(project.layout.buildDirectory.dir('gsp-classes/main'))
            // Leniently: the pages compiled into dependencies are worth finding, but not at the
            // price of making every build that writes a resource resolve the whole runtime
            // classpath first. A dependency that cannot be resolved contributes no pages rather
            // than failing a build that never asked for a native image.
            task.pageClasspath.from(project.configurations.named('runtimeClasspath').map { conf ->
                conf.incoming.artifactView { view -> view.lenient(true) }.files
            })
            task.outputDirectory.set(project.layout.buildDirectory.dir('generated-resources/grails-native'))
        }

        // The pages are half of what this records, and they are compiled by compileGroovyPages.
        project.pluginManager.withPlugin(GSP_PLUGIN) {
            metadataTask.configure { GenerateNativeMetadataTask task ->
                task.dependsOn(project.tasks.named('compileGroovyPages'))
            }
        }

        // Consumed after the classes exist rather than through processResources.
        //
        // processResources looks like the natural home for a generated resource, and it was the
        // home until it turned out to invert the order this task needs: compileGroovyPages depends
        // on classes, classes runs processResources, and processResources consuming this task put
        // it ahead of all three. The pages were therefore compiled after the task that reads them
        // had already run -- so the page half of the metadata was empty on a clean build and stale
        // on any other, and an image built from it was missing every page. Nothing failed; the
        // pages were simply not found at runtime.
        //
        // No ordering satisfies both directions, so the output goes to what runs after the pages
        // are compiled: the archive, and the image being built from it. Adding it to the source
        // set output instead would put the cycle back, because the classes task builds those.
        project.tasks.withType(Jar).configureEach { Jar jar ->
            if (jar.name == 'bootJar') {
                jar.from(metadataTask) { CopySpec spec -> spec.into('BOOT-INF/classes') }
            }
        }
        addToNativeImageClasspath(project, metadataTask)
    }

    /**
     * Puts the recorded metadata on the classpath the image is built from.
     *
     * <p>Dynamically, because the plugin that defines the extension is not on this plugin's compile
     * classpath -- and it is only asked for inside {@code withPlugin}, so an application that never
     * builds an image never reaches it.</p>
     */
    @CompileDynamic
    private static void addToNativeImageClasspath(Project project,
                                                  TaskProvider<GenerateNativeMetadataTask> metadataTask) {
        def graalvm = project.extensions.findByName('graalvmNative')
        graalvm?.binaries?.configureEach { binary ->
            binary.classpath(metadataTask)
        }
    }

    /**
     * The {@code artifact.type} recorded in the i18n descriptor. Applications and plugins are
     * distinguished so that message precedence can put the application's own bundles ahead of every
     * plugin's, which classloader enumeration order can never express.
     */
    protected String grailsArtifactType() {
        GenerateI18nDescriptorTask.TYPE_APPLICATION
    }

    /**
     * The {@code artifact.name} recorded in the i18n descriptor. For an application this is only
     * diagnostic; {@link GrailsPluginGradlePlugin} overrides it with the Grails plugin name, which
     * both namespaces the plugin's base names and links the descriptor to the plugin the runtime
     * discovers.
     */
    protected Provider<String> grailsArtifactName(Project project) {
        project.provider { project.name }
    }

    /**
     * Enables native2ascii processing of resource bundles
     **/
    @CompileDynamic
    protected void enableNative2Ascii(Project project, String grailsVersion) {
        SourceSet sourceSet = SourceSets.findMainSourceSet(project)

        TaskContainer tasks = project.tasks
        tasks.named(sourceSet.processResourcesTaskName).configure { AbstractCopyTask task ->
            GrailsExtension grailsExt = project.extensions.getByType(GrailsExtension)
            boolean native2ascii = grailsExt.native2ascii
            task.setDuplicatesStrategy(DuplicatesStrategy.INCLUDE)
            if (native2ascii && grailsExt.native2asciiAnt && !tasks.findByName('native2ascii')) {
                File destinationDir = ((ProcessResources) task).destinationDir
                TaskProvider<Task> native2asciiTask = createNative2AsciiTask(tasks, project.file('grails-app/i18n'), destinationDir)
                task.configure {
                    it.dependsOn(native2asciiTask)
                }
            }

            // Read when the task runs, not when it is configured, so that the tokens get the version that the
            // build script sets, even if the build realized the task before it set the version.
            Provider<Map<String, String>> replaceTokens = project.provider {
                [
                        'info.app.name': project.name,
                        'info.app.version': project.version?.toString(),
                        'info.app.grailsVersion': grailsVersion
                ] as Map<String, String>
            }

            // Filter parameters are not part of Gradle's up-to-date checks (gradle/gradle#1191),
            // so the token values must be declared as inputs — otherwise bumping grailsVersion or
            // the app version leaves processResources UP-TO-DATE and stale substituted values
            // (e.g. info.app.grailsVersion in application.yml) are repackaged into every build.
            ['info.app.name', 'info.app.version', 'info.app.grailsVersion'].each { String token ->
                task.inputs.property(token, replaceTokens.map { Map<String, String> tokens -> tokens[token] })
            }

            if (!native2ascii) {
                task.from(sourceSet.resources) { spec ->
                    spec.include('**/*.properties')
                    spec.eachFile { FileCopyDetails details ->
                        details.filter([tokens: replaceTokens.get()], ReplaceTokens)
                    }
                }
            } else if (!grailsExt.native2asciiAnt) {
                task.from(sourceSet.resources) { spec ->
                    spec.include('**/*.properties')
                    spec.eachFile { FileCopyDetails details ->
                        details.filter([tokens: replaceTokens.get()], ReplaceTokens)
                    }
                    spec.filter(EscapeUnicode)
                }
            }

            task.from(sourceSet.resources) { spec ->
                spec.eachFile { FileCopyDetails details ->
                    details.filter([tokens: replaceTokens.get()], ReplaceTokens)
                }
                spec.include('**/*.groovy')
                spec.include('**/*.yml')
                spec.include('**/*.xml')
            }

            task.from(sourceSet.resources) { spec ->
                spec.exclude('**/*.properties')
                spec.exclude('**/*.groovy')
                spec.exclude('**/*.yml')
                spec.exclude('**/*.xml')
            }
        }
    }

    @CompileDynamic
    protected TaskProvider<Task> createNative2AsciiTask(TaskContainer tasks, src, dest) {
        TaskProvider<Task> native2asciiTask = tasks.register('native2ascii').configure {
            it.inputs.dir(src)
            it.outputs.dir(dest)

            it.doLast { Task task ->
                task.ant.native2ascii(src: src, dest: dest,
                        includes: '**/*.properties', encoding: 'UTF-8')
            }
        }

        native2asciiTask
    }

    @CompileStatic
    private static final class OnlyOneGrailsPlugin {

        String pluginClassname
    }
}
