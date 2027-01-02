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

import javax.inject.Inject

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.selection.ChangedFile
import org.apache.grails.gradle.testselection.selection.ProjectGroups
import org.apache.grails.gradle.testselection.selection.SelectionSettings
import org.apache.grails.gradle.testselection.selection.TestSelection
import org.apache.grails.gradle.testselection.selection.TestSelector
import org.gradle.api.Action
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.process.ExecOperations

/**
 * Chooses the tests a change should run (the {@code selectTests} of an aggregator project) and writes the selection to
 * {@link #getSelectionJson()}, a Markdown summary to {@link #getSelectionMarkdown()}, and the {@link BuildLayout} of the
 * aggregator's group to {@link #getLayoutJson()}, for a step that reviews the selection before the tests run.
 *
 * <p>The selection is for the projects of the aggregator's group and covers their test tasks. The changes of the
 * projects of other groups are left out and listed (see {@link ProjectGroups}).</p>
 *
 * <p>It never fails the build over the selection: whatever goes wrong (no git, no index, a corrupt file), the
 * selection runs everything and says why. The selection is applied by a later Gradle invocation with
 * {@code -Pgrails.test.selection=<file>}; a step in between may rewrite the file (see {@link TestSelection}).</p>
 *
 * <p>The output properties are providers, so a build can act on the result in the same invocation, for example to
 * print CI service messages from a {@code doLast} action or a finalizer task:</p>
 * <pre>
 * tasks.named('selectTests', SelectTestsTask) {
 *     doLast { SelectTestsTask task -&gt;
 *         TestSelection selection = TestSelection.load(task.selectionJson.get().asFile)
 *         println "##teamcity[setParameter name='test.selection.mode' value='${selection.mode}']"
 *     }
 * }
 * </pre>
 * <p>{@link TestSelectionExtension#onSelection} does the same without reading the file.</p>
 */
@CompileStatic
@UntrackedTask(because = 'the selection depends on the state of the git checkout, which is not a declared input')
abstract class SelectTestsTask extends DefaultTask {

    /** The per-project layout files of the projects of the aggregator's group. */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    abstract ConfigurableFileCollection getProjectLayouts()

    /** The per-project layout files of the other projects that apply the plugin, which tell the other groups apart. */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    abstract ConfigurableFileCollection getOtherProjectLayouts()

    /** The path of the aggregator project, whose group the selection is for. */
    @Input
    abstract Property<String> getAggregatorPath()

    /** The directory of every project of the build, relative to the root directory, by project path. */
    @Input
    abstract MapProperty<String, String> getProjectDirectories()

    /** The build's root directory, which every path is relative to; git runs there. */
    @Internal
    abstract DirectoryProperty getRootDirectory()

    /**
     * The test index; may name a file that does not exist, which runs everything, or a directory, whose index files
     * ({@code *.json}) are the shards of one indexing run and are merged (see {@link TestIndex#merge}).
     */
    @Internal
    abstract RegularFileProperty getIndexFile()

    /** A list of changed files that replaces git. */
    @Internal
    abstract RegularFileProperty getChangedFiles()

    @Input
    @Optional
    abstract Property<String> getBaseRef()

    @Input
    abstract ListProperty<String> getCandidateBaseRefs()

    @Input
    @Optional
    abstract Property<String> getBranch()

    @Input
    abstract ListProperty<String> getAlwaysFullBranches()

    @Input
    abstract Property<SelectionSettings> getSettings()

    /** Whether the tasks the projects' layouts report as browser tasks are added to the browser tasks. */
    @Input
    abstract Property<Boolean> getDetectBrowserTasks()

    @Input
    abstract Property<Boolean> getGithubActions()

    /** The selection, {@code build/test-selection.json} of the aggregator project. */
    @OutputFile
    abstract RegularFileProperty getSelectionJson()

    /** The selection's Markdown summary, {@code build/test-selection.md}. */
    @OutputFile
    abstract RegularFileProperty getSelectionMarkdown()

    /** The layout of the group's projects the selection was made with, {@code build/test-selection-layout.json}. */
    @OutputFile
    abstract RegularFileProperty getLayoutJson()

    /** The reporting hooks, run with a copy of the selection once it is written. */
    @Internal
    List<Action<? super TestSelection>> hooks = []

    @Inject
    abstract ExecOperations getExecOperations()

    @TaskAction
    void selectTests() {
        File root = rootDirectory.get().asFile
        SelectionSettings selectionSettings = settings.get()
        BuildLayout layout = new BuildLayout()
        TestSelection selection
        try {
            Set<String> browserTaskPaths = new TreeSet<>()
            layout = LayoutCapture.merge(projectLayouts.files, browserTaskPaths)
            if (detectBrowserTasks.get()) {
                selectionSettings.browserTaskNames = new LinkedHashSet<String>(selectionSettings.browserTaskNames +
                        browserTaskPaths.collect { String path -> BuildLayout.taskName(path) })
            }
            ProjectGroups groups = LayoutCapture.groups(aggregatorPath.get(), projectDirectories.get(), layout, otherProjectLayouts.files)
            selection = plan(root, layout, groups, selectionSettings)
        } catch (Exception e) {
            // selection must never break the build: whatever went wrong, running everything is always correct
            logger.warn("Test selection failed, running everything: ${e}")
            logger.info('Test selection failure', e)
            String firstLine = (e.message ?: e.class.name).readLines().find() ?: e.class.name
            selection = TestSelector.fullRun("selection failed: ${firstLine}".toString(), layout, selectionSettings, aggregatorPath.getOrNull())
        }

        String json = selection.toJson()
        String markdown = selection.toMarkdown()
        write(selectionJson.get().asFile, json)
        write(selectionMarkdown.get().asFile, markdown)
        write(layoutJson.get().asFile, layout.toJson())
        logger.lifecycle(markdown)
        if (githubActions.get()) {
            GitHubActions.summary(System.getenv(), markdown)
            GitHubActions.outputs(System.getenv(), selection)
        }
        Hooks.run(hooks, { TestSelection.fromJson(json) }, logger, 'onSelection')
    }

    private TestSelection plan(File root, BuildLayout layout, ProjectGroups groups, SelectionSettings selectionSettings) {
        SelectionPlanner planner = new SelectionPlanner(new ExecGitCommands(execOperations, root), root, layout, selectionSettings)
        planner.groups = groups
        planner.baseRef = baseRef.getOrNull()
        planner.candidateBaseRefs = candidateBaseRefs.get()
        planner.branch = branch.getOrNull()
        planner.alwaysFullBranches = alwaysFullBranches.get()
        File index = indexFile.asFile.getOrNull()
        if (index == null) {
            planner.missingIndexReason = 'no test index given (testSelection.indexFile or -Pgrails.test.index.file)'
        } else if (index.directory) {
            List<File> shards = (index.listFiles({ File f -> f.file && f.name.endsWith('.json') } as FileFilter) ?: new File[0]).toList().sort()
            if (shards) {
                planner.index = TestIndex.merge(shards.collect { File shard -> TestIndex.load(shard) })
            } else {
                planner.missingIndexReason = "no test index in ${index}".toString()
            }
        } else if (!index.file) {
            planner.missingIndexReason = "test index ${index} not found".toString()
        } else {
            planner.index = TestIndex.load(index)
        }
        File changes = changedFiles.asFile.getOrNull()
        if (changes != null) {
            if (!changes.file) {
                throw new IllegalArgumentException("the list of changed files ${changes} does not exist")
            }
            planner.changes = ChangedFile.parseList(changes.getText('UTF-8'))
            planner.changesSource = changes.toString()
        }
        planner.plan()
    }

    private static void write(File file, String text) {
        file.parentFile.mkdirs()
        file.setText(text, 'UTF-8')
    }
}
