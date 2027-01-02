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

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.selection.SelectionConventions
import org.apache.grails.gradle.testselection.selection.SelectionSettings
import org.gradle.api.InvalidUserDataException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ArtifactView
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Usage
import org.gradle.api.provider.Provider

/**
 * Makes a project the aggregator of a group of projects: it registers {@code selectTests}, {@code testIndex} and
 * {@code testSelectionShadowReport}, which write to this project's build directory, and applies
 * {@link TestSelectionPlugin} ({@value TestSelectionPlugin#ID}) too.
 *
 * <p>The group is every project that names this one in {@link TestSelectionExtension#getAggregator()}; by default a
 * project names the nearest project at or above it that applies this plugin. Applied to the root project only, the
 * whole build is one group; applied to a project below, that project and the projects under it form a group of their
 * own, and a change to them does not reach the selection of any other group. It may be applied to any number of
 * projects. A framework's aggregate plugin applies this one, so a project that applies such a plugin is an aggregator
 * too.</p>
 *
 * <p>The aggregator resolves the variants of every project of the build (see {@link TestSelectionPlugin}) and keeps
 * those of its group by their {@link TestSelectionPlugin#AGGREGATOR_ATTRIBUTE}: {@code testIndex} and
 * {@code testSelectionShadowReport} read only the group's recordings, and {@code selectTests} selects with the group's
 * layout and learns the projects of the other groups from theirs. The selection policy and the {@code onSelection},
 * {@code onIndex} and {@code onShadowReport} hooks are read from this project's {@code testSelection} extension.</p>
 */
@CompileStatic
class TestSelectionAggregatePlugin implements Plugin<Project> {

    static final String ID = 'org.apache.grails.gradle.test-selection-aggregate'

    @Override
    void apply(Project project) {
        project.pluginManager.apply(TestSelectionPlugin)
        registerAggregateTasks(project, project.extensions.getByType(TestSelectionExtension))
    }

    private static void registerAggregateTasks(Project aggregator, TestSelectionExtension extension) {
        Project root = aggregator.rootProject
        String group = aggregator.path
        Configuration projects = aggregator.configurations.dependencyScope('testSelectionProjects').get()
        projects.description = 'Every project of the build, whose test selection variants this aggregator resolves'
        // project directories are set by the settings, so they are final here, unlike anything a build script configures
        Map<String, String> projectDirs = new TreeMap<>()
        for (Project project : root.allprojects) {
            projects.dependencies.add(aggregator.dependencies.project([path: project.path]))
            projectDirs.put(project.path, LayoutCapture.relative(root.rootDir, project.projectDir))
        }
        Provider<Set<ResolvedArtifactResult>> layouts = projectVariants(aggregator, projects, 'testSelectionLayouts', TestSelectionPlugin.LAYOUT_USAGE)
        Provider<Set<ResolvedArtifactResult>> recordings = projectVariants(aggregator, projects, 'testSelectionIndexData', TestSelectionPlugin.INDEX_USAGE)
        Provider<Set<ResolvedArtifactResult>> shadowResults = projectVariants(aggregator, projects, 'testSelectionShadowResults', TestSelectionPlugin.SHADOW_USAGE)

        aggregator.tasks.register(TestSelectionPlugin.SELECT_TESTS_TASK, SelectTestsTask) { SelectTestsTask task ->
            task.group = 'verification'
            task.description = 'Chooses the tests of this group that the change in the checkout should run, from the test index.'
            task.projectLayouts.from(files(inGroup(layouts, group, true)))
            task.otherProjectLayouts.from(files(inGroup(layouts, group, false)))
            task.aggregatorPath.set(group)
            task.projectDirectories.set(projectDirs)
            task.rootDirectory.set(root.layout.projectDirectory)
            task.indexFile.set(extension.indexFile)
            task.changedFiles.set(extension.changedFiles)
            task.baseRef.set(extension.baseRef)
            task.candidateBaseRefs.set(extension.candidateBaseRefs)
            task.branch.set(extension.branch)
            task.alwaysFullBranches.set(extension.alwaysFullBranches)
            task.settings.set(aggregator.provider { settings(aggregator, extension) })
            task.detectBrowserTasks.set(extension.detectBrowserTasks)
            task.githubActions.set(extension.githubActions)
            task.selectionJson.set(aggregator.layout.buildDirectory.file(TestSelectionPlugin.SELECTION_FILE))
            task.selectionMarkdown.set(aggregator.layout.buildDirectory.file('test-selection.md'))
            task.layoutJson.set(aggregator.layout.buildDirectory.file('test-selection-layout.json'))
            task.hooks = extension.selectionHooks
        }
        aggregator.tasks.register(TestSelectionPlugin.TEST_INDEX_TASK, TestIndexTask) { TestIndexTask task ->
            task.group = 'verification'
            task.description = 'Builds the test index of this group from the per-test execution data the test tasks recorded with -Pgrails.test.index.'
            task.recordings.set(inGroup(recordings, group, true))
            task.rootDirectory.set(root.layout.projectDirectory)
            task.indexJson.set(aggregator.layout.buildDirectory.file(TestSelectionPlugin.INDEX_FILE))
            task.hooks = extension.indexHooks
        }
        aggregator.tasks.register(TestSelectionPlugin.SHADOW_REPORT_TASK, TestSelectionShadowReportTask) { TestSelectionShadowReportTask task ->
            task.group = 'verification'
            task.description = 'Reports what the test tasks of this group run with -Pgrails.test.selection.shadow found outside the selection.'
            task.shadowResults.from(files(inGroup(shadowResults, group, true)))
            task.reportJson.set(aggregator.layout.buildDirectory.file('test-selection-shadow.json'))
            task.reportMarkdown.set(aggregator.layout.buildDirectory.file('test-selection-shadow.md'))
            task.githubActions.set(extension.githubActions)
            task.hooks = extension.shadowReportHooks
        }
    }

    /**
     * The artifacts of the given usage that the projects of the build publish. A project that does not apply the plugin
     * has no such variant and is left out (the view is lenient); only the projects themselves are resolved, not what
     * they depend on, and an artifact of a variant without the usage (one that declares no usage and no category, and
     * so matched anyway) is dropped.
     */
    private static Provider<Set<ResolvedArtifactResult>> projectVariants(Project aggregator, Configuration projects, String name, String usage) {
        Configuration configuration = aggregator.configurations.resolvable(name) { Configuration resolvable ->
            resolvable.extendsFrom(projects)
            resolvable.transitive = false
            TestSelectionPlugin.variantAttributes(aggregator, resolvable, usage)
        }.get()
        ArtifactView view = configuration.incoming.artifactView { ArtifactView.ViewConfiguration lenient -> lenient.lenient(true) }
        view.artifacts.resolvedArtifacts.map { Set<ResolvedArtifactResult> artifacts ->
            artifacts.findAll { ResolvedArtifactResult artifact -> attribute(artifact, Usage.USAGE_ATTRIBUTE.name) == usage } as Set<ResolvedArtifactResult>
        }
    }

    /** The artifacts of the projects of the group (those that name the aggregator), or with {@code member} false of the others. */
    private static Provider<Set<ResolvedArtifactResult>> inGroup(Provider<Set<ResolvedArtifactResult>> artifacts, String aggregator, boolean member) {
        artifacts.map { Set<ResolvedArtifactResult> results ->
            results.findAll { ResolvedArtifactResult result ->
                (attribute(result, TestSelectionPlugin.AGGREGATOR_ATTRIBUTE.name) == aggregator) == member
            } as Set<ResolvedArtifactResult>
        }
    }

    private static String attribute(ResolvedArtifactResult artifact, String name) {
        AttributeContainer attributes = artifact.variant.attributes
        Attribute<?> attribute = attributes.keySet().find { Attribute<?> candidate -> candidate.name == name }
        attribute == null ? null : String.valueOf(attributes.getAttribute(attribute))
    }

    private static Provider<List<File>> files(Provider<Set<ResolvedArtifactResult>> artifacts) {
        artifacts.map { Set<ResolvedArtifactResult> results -> results.collect { ResolvedArtifactResult result -> result.file } }
    }

    private static SelectionSettings settings(Project aggregator, TestSelectionExtension extension) {
        SelectionSettings settings = new SelectionSettings()
        settings.ignorablePaths = new ArrayList<String>(extension.ignorablePaths.get())
        settings.fullRunPaths = new ArrayList<String>(extension.fullRunPaths.get())
        settings.defaultsOff = new LinkedHashSet<String>(extension.defaultsOff.get())
        settings.selectUnitTests = extension.selectUnitTests.get()
        settings.unitTaskNames = new LinkedHashSet<String>(extension.unitTaskNames.get())
        settings.browserTaskNames = new LinkedHashSet<String>(extension.browserTaskNames.get())
        settings.advisoryTaskNames = new LinkedHashSet<String>(extension.advisoryTaskNames.get())
        settings.unindexedLimit = extension.unindexedLimit.get()
        settings.testClassSuffixes = new ArrayList<String>(extension.testClassSuffixes.get())
        settings.nonRunnablePrefixes = new ArrayList<String>(extension.nonRunnablePrefixes.get())
        settings.sourceExtensions = new ArrayList<String>(extension.sourceExtensions.get())
        settings.unmappedFiles = extension.unmappedFiles.get()
        settings.conventions = new ArrayList<SelectionConventions>(extension.conventions.get())
        Set<String> unknown = settings.unknownDefaultsOff()
        if (unknown) {
            throw new InvalidUserDataException("testSelection.defaultsOff of project '${aggregator.path}' names no default: ${unknown.join(', ')}. " +
                    "The defaults are: ${settings.knownDefaults().join(', ')}".toString())
        }
        settings
    }
}
