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
package org.apache.grails.gradle.testselection.plugin

import java.util.concurrent.Callable
import java.util.function.Predicate
import java.util.regex.Pattern

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.selection.SelectionSettings
import org.apache.grails.gradle.testselection.selection.TestSelection
import org.apache.grails.gradle.testselection.selection.TestTaskSelection
import org.apache.grails.gradle.testselection.selection.UnmappedFiles
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ConfigurablePublishArtifact
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.plugins.JacocoPlugin
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

/**
 * Test selection for any Gradle JVM build: records which test classes execute which classes, and runs only the tests
 * a change can affect. This is the per-project plugin; {@link TestSelectionAggregatePlugin}
 * ({@value TestSelectionAggregatePlugin#ID}) applies it too and adds the aggregate tasks. It knows no framework: a
 * framework's plugin applies it and adds its conventions through {@link TestSelectionExtension#getConventions()} and
 * {@link TestSelectionExtension#layoutContribution}, as the Grails plugins do.
 *
 * <p>Apply {@value #ID} to every project with tests, and the aggregate plugin to the project that aggregates them: the
 * root project when the whole build is one group, or one project per group of projects that are unrelated to the rest.
 * Each project names the aggregator of its group with {@link TestSelectionExtension#getAggregator()}, by default the
 * nearest project at or above it that applies the aggregate plugin. A single-project build applies the aggregate plugin
 * once.</p>
 *
 * <p>Each project publishes what it knows (its layout, its recorded data, its shadow results) as variants of consumable
 * configurations (usage {@code grails-test-selection-*}, category {@value #CATEGORY}), which carry the path of its
 * aggregator ({@link #AGGREGATOR_ATTRIBUTE}). An aggregator resolves them from every project of the build, leniently and
 * without the projects' dependencies, so a project without the plugin is left out, and keeps those of its group. No
 * project changes another project's model; a project reads its aggregator's plugins and build directory, and an
 * aggregator the directory of every project.</p>
 *
 * <ul>
 *   <li><b>Recording</b>, {@code -P}{@value #INDEX_PROPERTY}: every test task runs under the JaCoCo agent with the
 *   test-index recorder on its classpath, which writes {@code build/test-index/<task>/<test class>.exec}; the
 *   aggregator's {@code testIndex} (which finalizes the test tasks) folds them into {@code build/test-index.json}.</li>
 *   <li><b>Selecting</b>, {@code selectTests}: writes {@code build/test-selection.json} of the aggregator, its Markdown
 *   summary and the group's layout, from {@code -P}{@value #INDEX_FILE_PROPERTY}{@code =<index>} or else the
 *   aggregator's {@code build/test-index.json}. See {@link SelectTestsTask}.</li>
 *   <li><b>Applying</b>, {@code -P}{@value #SELECTION_PROPERTY}{@code =<selection>}, or with no value the selection of
 *   each project's aggregator, in a later Gradle invocation: every test task the selection covers is narrowed to its
 *   selected test classes, or skipped when it has none, and any other runs whole; with {@code -P}{@value #SHADOW_PROPERTY}
 *   every test still runs and the aggregator's {@code testSelectionShadowReport} reports what the selection would have
 *   missed.</li>
 * </ul>
 *
 * <p>The selection is read while the build is configured, so it must exist before the Gradle invocation that applies
 * it: selecting and running the selected tests in one invocation is not supported.</p>
 */
@CompileStatic
class TestSelectionPlugin implements Plugin<Project> {

    static final String ID = 'org.apache.grails.gradle.test-selection'

    /** Records per-test execution data in every test task. Present (and not {@code false}) to enable. */
    static final String INDEX_PROPERTY = 'grails.test.index'
    /** The test index {@code selectTests} uses: a file, or with no value the aggregator's {@value #INDEX_FILE}. */
    static final String INDEX_FILE_PROPERTY = 'grails.test.index.file'
    /** The ref a change is compared with. */
    static final String BASE_PROPERTY = 'grails.test.base'
    /** The name of the branch being built. */
    static final String BRANCH_PROPERTY = 'grails.test.branch'
    /** A list of changed files that replaces git. */
    static final String CHANGED_FILES_PROPERTY = 'grails.test.changedFiles'
    /** The selection the test tasks apply: a file, or with no value the {@value #SELECTION_FILE} of each project's aggregator. */
    static final String SELECTION_PROPERTY = 'grails.test.selection'
    /** {@code false} leaves the unit test tasks whole. */
    static final String UNITS_PROPERTY = 'grails.test.selection.units'
    /** Runs every test and records what the selection would have missed. Present (and not {@code false}) to enable. */
    static final String SHADOW_PROPERTY = 'grails.test.selection.shadow'
    /** {@code false} writes nothing to the GitHub Actions job summary and step outputs. */
    static final String GITHUB_ACTIONS_PROPERTY = 'grails.test.githubActions'

    static final String SELECT_TESTS_TASK = 'selectTests'
    static final String TEST_INDEX_TASK = 'testIndex'
    static final String SHADOW_REPORT_TASK = 'testSelectionShadowReport'
    static final String LAYOUT_TASK = 'testSelectionLayout'

    /** The test index in the aggregator's build directory. */
    static final String INDEX_FILE = 'test-index.json'
    /** The selection in the aggregator's build directory. */
    static final String SELECTION_FILE = 'test-selection.json'

    /** The coordinates of the recorder, without the version. */
    static final String RECORDER_MODULE = 'org.apache.grails.testing:grails-testing-support-test-index'
    /** The recorder's package, which JaCoCo leaves out. */
    static final String RECORDER_PACKAGE = 'org.apache.grails.testing.testindex.*'

    static final String LAYOUT_USAGE = 'grails-test-selection-layout'
    static final String INDEX_USAGE = 'grails-test-selection-index'
    static final String SHADOW_USAGE = 'grails-test-selection-shadow'
    /**
     * The category of every variant the plugin publishes. An aggregator asks for it as well as the usage: a variant of
     * another plugin that has no usage attribute, such as the {@code mainSourceElements} variant of every JVM project
     * (category {@code verification}), would otherwise count as compatible and be selected.
     */
    static final String CATEGORY = 'grails-test-selection'
    /** The path of the aggregator the project names, on every variant the plugin publishes; an aggregator keeps its own. */
    static final Attribute<String> AGGREGATOR_ATTRIBUTE = Attribute.of('org.apache.grails.test-selection.aggregator', String)

    private static final String JUNIT_PARALLEL = 'junit.jupiter.execution.parallel.enabled'
    private static final Pattern SPOCK_PARALLEL = Pattern.compile(/parallel\s*\{[^}]*enabled\s*(=\s*)?true/)

    @Override
    void apply(Project project) {
        TestSelectionExtension extension = project.extensions.create(TestSelectionExtension.NAME, TestSelectionExtension)
        applyConventions(project, extension)
        boolean indexing = flag(project, INDEX_PROPERTY)
        Configuration recorder = null
        if (indexing) {
            project.pluginManager.apply(JacocoPlugin)
            recorder = recorderClasspath(project, extension)
        }
        registerProjectOutputs(project, extension)
        Configuration recorderClasspath = recorder
        afterEvaluation(project) { Project evaluated ->
            configureTestTasks(evaluated, extension, indexing, recorderClasspath)
        }
    }

    /**
     * The path of the nearest project at or above the given one (itself, its parent, ... the root project) that applies
     * the aggregate plugin; the root project's path when none does. The convention of
     * {@link TestSelectionExtension#getAggregator()}.
     */
    static String nearestAggregator(Project project) {
        for (Project candidate = project; candidate != null; candidate = candidate.parent) {
            if (candidate.pluginManager.hasPlugin(TestSelectionAggregatePlugin.ID)) {
                return candidate.path
            }
        }
        project.rootProject.path
    }

    /**
     * The project's aggregator when it applies the aggregate plugin; null when the project is in no group. Reliable once
     * every project has applied its plugins, as when the task graph is built.
     */
    static Project aggregatorProject(Project project, TestSelectionExtension extension) {
        String path = extension.aggregator.getOrNull()
        Project aggregator = path ? project.rootProject.findProject(path) : null
        aggregator != null && aggregator.pluginManager.hasPlugin(TestSelectionAggregatePlugin.ID) ? aggregator : null
    }

    /** The path of the task of the given name in the project: {@code :testIndex} in the root project, else {@code :tools:testIndex}. */
    static String taskPath(Project project, String taskName) {
        project.path == ':' ? ":${taskName}".toString() : "${project.path}:${taskName}".toString()
    }

    /** The version of this plugin, which the recorder's coordinates default to. */
    static String pluginVersion() {
        Properties properties = new Properties()
        InputStream input = TestSelectionPlugin.getResourceAsStream('/META-INF/grails-test-selection.properties')
        if (input != null) {
            input.withCloseable { InputStream stream -> properties.load(stream) }
        }
        properties.getProperty('version', 'unknown')
    }

    private static void applyConventions(Project project, TestSelectionExtension extension) {
        SelectionSettings defaults = new SelectionSettings()
        // read when it is used, not now: the aggregate plugin may be applied after this one, here or in a parent project
        extension.aggregator.convention(project.provider { nearestAggregator(project) })
        extension.recorder.convention("${RECORDER_MODULE}:${pluginVersion()}".toString())
        extension.indexFile.convention(propertyFile(project, extension, INDEX_FILE_PROPERTY, INDEX_FILE, true))
        extension.baseRef.convention(project.providers.gradleProperty(BASE_PROPERTY))
        extension.branch.convention(project.providers.gradleProperty(BRANCH_PROPERTY))
        extension.changedFiles.convention(rootFile(project, CHANGED_FILES_PROPERTY))
        extension.selectUnitTests.convention(project.providers.gradleProperty(UNITS_PROPERTY).map { String value -> value.trim() != 'false' }.orElse(true))
        extension.unitTaskNames.convention(defaults.unitTaskNames)
        extension.detectBrowserTasks.convention(true)
        extension.unindexedLimit.convention(defaults.unindexedLimit)
        extension.testClassSuffixes.convention(defaults.testClassSuffixes)
        extension.nonRunnablePrefixes.convention(defaults.nonRunnablePrefixes)
        extension.sourceExtensions.convention(defaults.sourceExtensions)
        extension.unmappedFiles.convention(UnmappedFiles.FULL_RUN)
        extension.selectionFile.convention(propertyFile(project, extension, SELECTION_PROPERTY, SELECTION_FILE, false))
        extension.shadow.convention(project.providers.gradleProperty(SHADOW_PROPERTY).map { String value -> value.trim() != 'false' }.orElse(false))
        extension.githubActions.convention(project.providers.gradleProperty(GITHUB_ACTIONS_PROPERTY).map { String value -> value.trim() != 'false' }.orElse(true))
    }

    /** The recorder, resolved on its own and added to the classpath of every test task of an indexing run. */
    private static Configuration recorderClasspath(Project project, TestSelectionExtension extension) {
        Configuration declared = project.configurations.dependencyScope('testSelectionRecorder').get()
        declared.description = 'The test-index recorder (testSelection.recorder)'
        declared.dependencies.addLater(extension.recorder.map { Object notation -> project.dependencies.create(notation) })
        project.configurations.resolvable('testSelectionRecorderClasspath') { Configuration configuration ->
            configuration.extendsFrom(declared)
            configuration.attributes { AttributeContainer attributes ->
                attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage, Usage.JAVA_RUNTIME))
                attributes.attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category, Category.LIBRARY))
                attributes.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, project.objects.named(LibraryElements, LibraryElements.JAR))
                attributes.attribute(Bundling.BUNDLING_ATTRIBUTE, project.objects.named(Bundling, Bundling.EXTERNAL))
            }
        }.get()
    }

    /** What this project gives its aggregator's tasks: its layout, its recorded data and its shadow results. */
    private static void registerProjectOutputs(Project project, TestSelectionExtension extension) {
        TaskProvider<ProjectLayoutTask> layoutTask = project.tasks.register(LAYOUT_TASK, ProjectLayoutTask) { ProjectLayoutTask task ->
            task.description = 'Writes the source and test directories of this project for the selectTests of the aggregators.'
            // read while the task graph is built, when every build script has configured the project and every
            // aggregator has applied its plugin
            task.layoutJson.set(LayoutCapture.captureJson(project, aggregatorProject(project, extension)?.path, extension.layoutContributions))
            task.outputFile.set(project.layout.buildDirectory.file('test-selection/project-layout.json'))
        }
        project.configurations.consumable('testSelectionLayoutElements') { Configuration configuration ->
            variantAttributes(project, configuration, LAYOUT_USAGE)
            configuration.attributes.attributeProvider(AGGREGATOR_ATTRIBUTE, extension.aggregator)
            configuration.outgoing.artifact(layoutTask.flatMap { ProjectLayoutTask task -> task.outputFile })
        }
        // directories without a task that builds them: the aggregator's tasks read what the test tasks left there
        consumableDirectory(project, extension, 'testSelectionIndexElements', INDEX_USAGE, project.layout.buildDirectory.dir('test-index'))
        consumableDirectory(project, extension, 'testSelectionShadowElements', SHADOW_USAGE, project.layout.buildDirectory.dir('test-selection-shadow'))
    }

    private static void consumableDirectory(Project project, TestSelectionExtension extension, String name, String usage, Provider<Directory> dir) {
        project.configurations.consumable(name) { Configuration configuration ->
            variantAttributes(project, configuration, usage)
            configuration.attributes.attributeProvider(AGGREGATOR_ATTRIBUTE, extension.aggregator)
            configuration.outgoing.artifact(dir) { ConfigurablePublishArtifact artifact ->
                artifact.type = 'directory'
            }
        }
    }

    /** The usage and the category of a variant of the plugin; an aggregator asks for both. */
    static void variantAttributes(Project project, Configuration configuration, String usage) {
        configuration.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage, usage))
        configuration.attributes.attribute(Category.CATEGORY_ATTRIBUTE, project.objects.named(Category, CATEGORY))
    }

    private static void configureTestTasks(Project project, TestSelectionExtension extension, boolean indexing, Configuration recorder) {
        String aggregatorPath = extension.aggregator.getOrNull()
        if (aggregatorPath && project.rootProject.findProject(aggregatorPath) == null) {
            project.logger.warn("Test selection: testSelection.aggregator of ${project.path} is ${aggregatorPath}, which is not a project of " +
                    "this build; nothing aggregates ${project.path}")
        }
        SourceSetContainer sourceSets = project.extensions.findByType(SourceSetContainer)
        List<String> configuredIncludes = indexing ? extension.includes.get() : []
        List<String> includes = configuredIncludes ?: (indexing ? derivedIncludes(sourceSets) : [])
        File selectionFile = extension.selectionFile.asFile.getOrNull()
        TestSelection selection = selectionFile ? readSelection(project, selectionFile) : null
        boolean shadow = extension.shadow.get()
        project.tasks.withType(Test).configureEach { Test test ->
            SourceSet sourceSet = LayoutCapture.sourceSetOf(test, sourceSets)
            if (indexing) {
                configureRecording(project, test, sourceSet, includes, configuredIncludes.isEmpty(), recorder, aggregatorTask(project, extension, TEST_INDEX_TASK))
            }
            if (selection != null) {
                applySelection(project, test, sourceSet, selection, selectionFile, shadow, extension.testTaskHooks,
                        aggregatorTask(project, extension, SHADOW_REPORT_TASK))
            }
        }
    }

    /**
     * The task of the given name in the project's aggregator, as a finalizer of the project's test tasks. Resolved when
     * the task graph is built, once every project has applied its plugins; none when the aggregator does not apply the
     * aggregate plugin.
     */
    private static Callable<List<String>> aggregatorTask(Project project, TestSelectionExtension extension, String taskName) {
        // not a closure: Gradle calls a closure dependency with the task as its argument
        new Callable<List<String>>() {
            @Override
            List<String> call() {
                Project aggregator = aggregatorProject(project, extension)
                aggregator == null ? Collections.<String> emptyList() : [taskPath(aggregator, taskName)]
            }
        }
    }

    private static List<String> derivedIncludes(SourceSetContainer sourceSets) {
        List<File> dirs = []
        sourceSets?.each { SourceSet sourceSet -> dirs.addAll(LayoutCapture.sourceDirs(sourceSet)) }
        PackageRoots.derive(dirs)
    }

    private static void configureRecording(Project project, Test test, SourceSet sourceSet, List<String> includes, boolean derived,
                                           Configuration recorder, Callable<List<String>> testIndex) {
        JacocoTaskExtension jacoco = test.extensions.getByType(JacocoTaskExtension)
        jacoco.enabled = true
        if (includes) {
            jacoco.includes = new ArrayList<String>(includes)
        }
        // the recorder runs inside every test JVM; what it executes says nothing about the tests
        jacoco.excludes = new ArrayList<String>((jacoco.excludes ?: []) + [RECORDER_PACKAGE])
        Provider<Directory> indexDir = project.layout.buildDirectory.dir("test-index/${test.name}".toString())
        TestIndexArgumentProvider arguments = project.objects.newInstance(TestIndexArgumentProvider)
        arguments.indexDirectory.set(indexDir)
        arguments.passthroughFile.fileProvider(project.provider { jacoco.destinationFile })
        test.jvmArgumentProviders.add(arguments)
        test.doFirst(new PrepareIndexRecording(indexDir.get().asFile, parallelWarning(test, sourceSet), derived ? jacoco : null, project.rootDir))
        test.classpath = test.classpath.plus(recorder)
        test.finalizedBy(testIndex)
    }

    private static void applySelection(Project project, Test test, SourceSet sourceSet, TestSelection selection, File selectionFile, boolean shadow,
                                       List<Action<? super TestTaskSelection>> hooks, Callable<List<String>> shadowReport) {
        Predicate<String> hasSource = null
        if (sourceSet != null) {
            Set<File> dirs = LayoutCapture.sourceDirs(sourceSet)
            hasSource = { String testClass -> hasSourceFile(dirs, testClass) } as Predicate<String>
        }
        boolean ownFilter = !test.filter.includePatterns.isEmpty()
        TestTaskSelection decision = TestTaskSelection.decide(selection, test.path, hasSource, ownFilter, shadow)
        if (decision.outcome == TestTaskSelection.Outcome.NARROWED) {
            decision.tests.each { String testClass -> test.filter.includeTestsMatching(testClass) }
            test.filter.failOnNoMatchingTests = false
        }
        test.onlyIf(TestTaskSelectionCondition.REASON, new TestTaskSelectionCondition(decision, hooks))
        if (shadow) {
            Provider<RegularFile> result = project.layout.buildDirectory.file("test-selection-shadow/${test.name}.json".toString())
            test.outputs.file(result).withPropertyName('testSelectionShadowResult')
            test.inputs.file(selectionFile).withPathSensitivity(PathSensitivity.NONE).withPropertyName('testSelectionShadowSelection')
            test.addTestListener(new ShadowTestListener(test.path, decision.narrowed, decision.tests, result.get().asFile))
            test.finalizedBy(shadowReport)
        }
    }

    private static TestSelection readSelection(Project project, File selectionFile) {
        // read through the provider API, so that the configuration cache is invalidated when the file changes
        Provider<String> text = project.providers.fileContents(project.layout.projectDirectory.file(selectionFile.absolutePath)).asText
        if (!text.present) {
            project.logger.warn("Test selection: ${selectionFile} does not exist; every test of ${project.path} runs")
            return null
        }
        try {
            return TestSelection.fromJson(text.get())
        } catch (Exception e) {
            project.logger.warn("Test selection: ${selectionFile} cannot be read (${e.message}); every test of ${project.path} runs")
            return null
        }
    }

    private static boolean hasSourceFile(Collection<File> dirs, String testClass) {
        String path = testClass.replace('.', '/')
        dirs.any { File dir -> PackageRoots.SOURCE_EXTENSIONS.any { String extension -> new File(dir, "${path}.${extension}").file } }
    }

    /** A warning when the task runs test classes in parallel inside one JVM, which the recorder cannot tell apart; else null. */
    private static String parallelWarning(Test test, SourceSet sourceSet) {
        boolean parallel = test.systemProperties.get(JUNIT_PARALLEL)?.toString()?.trim() == 'true'
        sourceSet?.resources?.srcDirs?.each { File dir ->
            File junit = new File(dir, 'junit-platform.properties')
            if (junit.file) {
                Properties properties = new Properties()
                junit.withInputStream { InputStream input -> properties.load(input) }
                parallel = parallel || properties.getProperty(JUNIT_PARALLEL)?.trim() == 'true'
            }
            File spock = new File(dir, 'SpockConfig.groovy')
            if (spock.file) {
                parallel = parallel || SPOCK_PARALLEL.matcher(spock.getText('UTF-8')).find()
            }
        }
        parallel ? "Test index: ${test.path} runs test classes in parallel inside one JVM, so the index credits each with what the " +
                'others ran at the same time and selects more tests than needed; run them one after another (and in parallel forks) for an ' +
                'exact index' : null
    }

    private static Provider<RegularFile> rootFile(Project project, String property) {
        Directory projectDir = project.layout.projectDirectory
        File rootDir = project.rootDir
        project.providers.gradleProperty(property).map { String path ->
            File file = new File(path.trim())
            projectDir.file((file.absolute ? file : new File(rootDir, path.trim())).absolutePath)
        }
    }

    /**
     * The file a {@code -P} property names, relative to the root directory. With no value, or {@code true}, the file of
     * the given name in the build directory of the project's aggregator; with {@code false}, none. When the property is
     * absent, that file of the aggregator if {@code absentIsDefault}, else none.
     */
    private static Provider<RegularFile> propertyFile(Project project, TestSelectionExtension extension, String property, String fileName,
                                                      boolean absentIsDefault) {
        Provider<RegularFile> named = rootFile(project, property)
        Provider<RegularFile> aggregators = aggregatorFile(project, extension, fileName)
        Provider<RegularFile> none = project.objects.fileProperty()
        project.providers.gradleProperty(property).orElse(absentIsDefault ? 'true' : 'false').flatMap { String value ->
            String trimmed = value.trim()
            trimmed.isEmpty() || trimmed == 'true' ? aggregators : trimmed == 'false' ? none : named
        }
    }

    /**
     * The file of the given name in the build directory of the project's aggregator, as that project has it when the file
     * is read. The aggregator need not apply the aggregate plugin yet, or at all: then the file does not exist.
     */
    private static Provider<RegularFile> aggregatorFile(Project project, TestSelectionExtension extension, String fileName) {
        Provider<RegularFile> none = project.objects.fileProperty()
        extension.aggregator.flatMap { String path ->
            Project aggregator = project.rootProject.findProject(path)
            aggregator == null ? none : aggregator.layout.buildDirectory.file(fileName)
        }
    }

    private static boolean flag(Project project, String property) {
        project.providers.gradleProperty(property).map { String value -> value.trim() != 'false' }.getOrElse(false)
    }

    private static void afterEvaluation(Project project, Action<Project> action) {
        if (project.state.executed) {
            action.execute(project)
        } else {
            project.afterEvaluate(action)
        }
    }
}
