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
import groovy.transform.PackageScope
import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.selection.SelectionConventions
import org.apache.grails.gradle.testselection.selection.SelectionSettings
import org.apache.grails.gradle.testselection.selection.TestSelection
import org.apache.grails.gradle.testselection.selection.TestTaskSelection
import org.apache.grails.gradle.testselection.selection.UnmappedFiles
import org.apache.grails.gradle.testselection.shadow.ShadowReport
import org.gradle.api.Action
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty

/**
 * The {@code testSelection} extension of the {@code org.apache.grails.gradle.test-selection} plugin, which the Grails
 * plugin {@code org.apache.grails.gradle.grails-test-selection} applies too.
 *
 * <p>Where a setting is read:</p>
 * <ul>
 *   <li><b>Selection policy</b> (everything {@code selectTests} uses: the index file, the base ref, the branch rules,
 *   the path patterns, the task kinds, the unmapped-file policy, the frameworks' conventions) and the
 *   {@code onSelection}, {@code onIndex} and {@code onShadowReport} hooks are read from the <b>aggregator's</b>
 *   extension only: the extension of the project that applies {@code org.apache.grails.gradle.test-selection-aggregate}
 *   (or the Grails aggregate plugin, which applies it), the root project in a build that is one group.</li>
 *   <li><b>Membership, recording and applying</b> ({@link #getAggregator()}, {@link #getIncludes()},
 *   {@link #getRecorder()}, {@link #getSelectionFile()}, {@link #getShadow()}), the {@code onTestTask} hooks and the
 *   layout contributions are read from <b>each project's</b> own extension; set them in a convention plugin or a
 *   {@code subprojects} block to apply them everywhere.</li>
 * </ul>
 *
 * <p>The {@code -P} properties set the conventions of every project's extension, so they apply build-wide. The index
 * and the selection default to the files in the build directory of each project's aggregator.</p>
 *
 * <p>The {@code on*} hooks report results the moment they are known, inside the task that produced them, also when
 * the configuration cache is reused; each gets a copy it cannot change the result through, and a hook that throws is
 * logged as a warning. A hook is serialized into the configuration cache, so it must not call methods or read
 * properties of the build script around it. For example, TeamCity service messages:</p>
 * <pre>
 * testSelection {
 *     onSelection { selection -&gt;
 *         println "##teamcity[setParameter name='test.selection.mode' value='${selection.mode}']"
 *         println "##teamcity[buildStatisticValue key='testSelectionTestClasses' value='${selection.selective ? selection.selectedCount() : -1}']"
 *         println "##teamcity[message text='Test selection: ${selection.mode} - ${selection.reason.replace("'", "|'")}']"
 *     }
 *     onIndex { index -&gt;
 *         println "##teamcity[buildStatisticValue key='testIndexTestClasses' value='${index.tests.size()}']"
 *         println "##teamcity[buildStatisticValue key='testIndexClasses' value='${index.classes.size()}']"
 *     }
 * }
 * subprojects {
 *     pluginManager.withPlugin('org.apache.grails.gradle.test-selection') {
 *         testSelection {
 *             onTestTask { task -&gt; println "##teamcity[message text='${task.describe()}']" }
 *         }
 *     }
 * }
 * </pre>
 */
@CompileStatic
abstract class TestSelectionExtension {

    static final String NAME = 'testSelection'

    /** For the DSL: {@code unmappedFiles = FULL_RUN}. */
    final UnmappedFiles FULL_RUN = UnmappedFiles.FULL_RUN
    /** For the DSL: {@code unmappedFiles = REPORT}. */
    final UnmappedFiles REPORT = UnmappedFiles.REPORT

    @PackageScope
    final List<Action<? super TestSelection>> selectionHooks = []

    @PackageScope
    final List<Action<? super TestIndex>> indexHooks = []

    @PackageScope
    final List<Action<? super TestTaskSelection>> testTaskHooks = []

    @PackageScope
    final List<Action<? super ShadowReport>> shadowReportHooks = []

    @PackageScope
    final List<Action<? super ProjectLayoutCapture>> layoutContributions = []

    /**
     * The path of the aggregator of this project's group: a project that applies
     * {@code org.apache.grails.gradle.test-selection-aggregate}, whose {@code testIndex} indexes this project's
     * tests and whose {@code selectTests} selects them. Convention: the nearest project at or above this one (itself,
     * its parent, ... the root project) that applies the aggregate plugin, or the root project's path when none does.
     * Set it to group projects that are not below their aggregator, such as siblings in a flat build:
     * {@code aggregator = ':app'}. A project whose aggregator does not apply the aggregate plugin is in no group: it
     * still records and applies a selection, but nothing aggregates it.
     */
    abstract Property<String> getAggregator()

    /**
     * The JaCoCo include patterns of an indexing run ({@code -Pgrails.test.index}), the classes whose execution the
     * index records. Empty (the default) means the package roots of this project's source directories, cut to two
     * segments ({@code com/acme/store} gives {@code com.acme.*}), and, when a test task runs, those of the build's own
     * classes on its classpath (class directories and jars below the build's root directory), so that a test records
     * the classes of every project of the build it runs; every class when the project has no sources. {@code ['*']} is
     * every class. Set it to record classes outside those roots, or to keep third-party classes that share them out.
     */
    abstract ListProperty<String> getIncludes()

    /**
     * The test-index recorder put on the runtime classpath of every test task of an indexing run: any dependency
     * notation. Convention: {@code org.apache.grails.testing:grails-testing-support-test-index} at this plugin's
     * version.
     */
    abstract Property<Object> getRecorder()

    /**
     * The test index {@code selectTests} selects with. Convention: {@code -Pgrails.test.index.file}, relative to the root
     * directory; without it, or with no value or {@code true}, {@code build/test-index.json} of the aggregator.
     */
    abstract RegularFileProperty getIndexFile()

    /**
     * The ref a branch is compared with. Convention: {@code -Pgrails.test.base}; without it the target of
     * {@code origin/HEAD}, or {@code origin/main} when the checkout has none.
     */
    abstract Property<String> getBaseRef()

    /**
     * {@code git for-each-ref} patterns of further refs a branch may have been cut from, such as
     * {@code refs/remotes/origin/release} or {@code refs/remotes/origin/hotfix/*}. Of these and the base ref, the one
     * whose merge base with HEAD is fewest commits behind it is the base. Empty by default.
     */
    abstract ListProperty<String> getCandidateBaseRefs()

    /** The branch being built. Convention: {@code -Pgrails.test.branch}; without it the checkout's current branch. */
    abstract Property<String> getBranch()

    /** Patterns of the branch names that always run everything, such as {@code release/**}. Empty by default. */
    abstract ListProperty<String> getAlwaysFullBranches()

    /**
     * A file listing the changed files, which makes {@code selectTests} use no git at all: one change per line, a
     * {@code git diff --name-status} line or a bare path (modified), relative to the root directory. Convention:
     * {@code -Pgrails.test.changedFiles}.
     */
    abstract RegularFileProperty getChangedFiles()

    /**
     * Path patterns of changes that select nothing, added to {@link SelectionSettings#DEFAULT_IGNORABLE_PATHS} and the
     * {@link #getConventions() conventions'} patterns, after them, so that a pattern starting with {@code !} takes a
     * path out of those again.
     */
    abstract ListProperty<String> getIgnorablePaths()

    /**
     * Path patterns of changes that run everything, added to {@link SelectionSettings#DEFAULT_FULL_RUN_PATHS} and the
     * {@link #getConventions() conventions'} patterns, after them, so that a pattern starting with {@code !} takes a
     * path out of those again.
     */
    abstract ListProperty<String> getFullRunPaths()

    /**
     * The names of the defaults this build turns off: those of the generic selection
     * ({@link SelectionSettings#DEFAULTS}) and those of the {@link #getConventions() conventions} (with the Grails
     * plugins, {@code grails-full-run-paths}, {@code grails-added-interceptors}, {@code grails-views},
     * {@code grails-browser-resources} and {@code grails-templates}). A change a default that is off would have decided
     * for goes on to the next rule, so the build's own patterns and rules decide. Empty by default. A name that is no
     * default fails the build. Read from the aggregator.
     */
    abstract SetProperty<String> getDefaultsOff()

    /** Whether the unit test tasks are narrowed too. Convention: {@code true}, or {@code -Pgrails.test.selection.units=false}. */
    abstract Property<Boolean> getSelectUnitTests()

    /** The names of the unit test tasks. Convention: {@code ['test']}. */
    abstract SetProperty<String> getUnitTaskNames()

    /**
     * The names of the test tasks that drive a browser, which a change to a view, an asset or a message bundle
     * selects. Empty by default; with {@link #getDetectBrowserTasks()} the tasks the projects' layouts report as
     * browser tasks are added.
     */
    abstract SetProperty<String> getBrowserTaskNames()

    /**
     * Whether to also count the tasks the projects' layouts report as browser tasks (see
     * {@link #layoutContribution}), by name across the group. Convention: {@code true}.
     */
    abstract Property<Boolean> getDetectBrowserTasks()

    /** The names of the test tasks that are never selected, only recommended. Empty by default. */
    abstract SetProperty<String> getAdvisoryTaskNames()

    /** How many modified source files may have no class in the index before everything runs. Convention: 10. */
    abstract Property<Integer> getUnindexedLimit()

    /** The simple-name suffixes of a runnable test class. Convention: {@code Spec}, {@code Test}, {@code Tests}. */
    abstract ListProperty<String> getTestClassSuffixes()

    /** The simple-name prefixes of a test base class. Convention: {@code Abstract}, {@code Base}. */
    abstract ListProperty<String> getNonRunnablePrefixes()

    /** The extensions of the source files the rules match to the classes compiled from them. Convention: {@code groovy}, {@code java}. */
    abstract ListProperty<String> getSourceExtensions()

    /**
     * What the frameworks the build uses contribute to a selection: path patterns, rules, and a way to widen the change
     * (see {@link SelectionConventions}). Empty by default; the Grails plugin adds the Grails conventions. Read from
     * the aggregator. The objects must be serializable: they are part of an input of {@code selectTests}.
     */
    abstract ListProperty<SelectionConventions> getConventions()

    /**
     * What a changed file no rule maps does: {@link UnmappedFiles#FULL_RUN} (the convention) runs everything,
     * {@link UnmappedFiles#REPORT} keeps the selection selective and lists the file for a later step to review.
     */
    abstract Property<UnmappedFiles> getUnmappedFiles()

    /**
     * The selection the test tasks apply, written by {@code selectTests} in an earlier Gradle invocation. Convention:
     * {@code -Pgrails.test.selection}, relative to the root directory; with no value or {@code true},
     * {@code build/test-selection.json} of this project's aggregator; without it, or {@code false}, none. A test task
     * the selection does not cover runs every test class.
     */
    abstract RegularFileProperty getSelectionFile()

    /**
     * Shadow mode: with a selection, every test still runs and the test classes outside the selection, and the
     * failures among them, are recorded. Convention: {@code -Pgrails.test.selection.shadow}.
     */
    abstract Property<Boolean> getShadow()

    /**
     * Whether results go to the GitHub Actions job summary and step outputs when the job provides them. Convention:
     * {@code true}, or {@code false} with {@code -Pgrails.test.githubActions=false}.
     */
    abstract Property<Boolean> getGithubActions()

    /**
     * Runs the action with a copy of the selection right after {@code selectTests} has written it, inside the task
     * action, also when the configuration cache is reused. For reporting, such as CI service messages; the copy cannot
     * change the selection. Read from the aggregator.
     */
    void onSelection(Action<? super TestSelection> action) {
        selectionHooks.add(action)
    }

    /** Runs the action with a copy of the index right after {@code testIndex} has written it. Read from the aggregator. */
    void onIndex(Action<? super TestIndex> action) {
        indexHooks.add(action)
    }

    /**
     * Runs the action with what the applied selection does to a test task (narrowed, skipped, run whole, or shadowed),
     * when the task is about to run or be skipped, also when it is up to date. Read from the task's project.
     */
    void onTestTask(Action<? super TestTaskSelection> action) {
        testTaskHooks.add(action)
    }

    /** Runs the action with a copy of the shadow report right after {@code testSelectionShadowReport} has written it. Read from the aggregator. */
    void onShadowReport(Action<? super ShadowReport> action) {
        shadowReportHooks.add(action)
    }

    /**
     * Adds to what this project's layout says, while the task graph is built: the action gets the project, its layout
     * as read from its source sets and test tasks, and its test tasks, and may add directories of a framework's kinds
     * to the layout and report browser tasks (see {@link ProjectLayoutCapture}). Read from this project. The Grails
     * plugin adds the Grails directories and the browser tasks this way.
     */
    void layoutContribution(Action<? super ProjectLayoutCapture> action) {
        layoutContributions.add(action)
    }
}
