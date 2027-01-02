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
package org.apache.grails.gradle.testselection.selection

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.layout.BuildLayout

/**
 * Maps the files a change set touches to the tests that should run, using the {@link TestIndex} of an earlier full run,
 * the {@link BuildLayout} of the build, naming conventions, and the rules of the frameworks the build uses
 * ({@link SelectionSettings#conventions}) for the files coverage cannot see. It falls back to running everything
 * whenever it cannot tell.
 *
 * <p>Each changed file goes through these rules in order, and the first that applies decides:</p>
 * <ol>
 *   <li>an ignorable file selects nothing;</li>
 *   <li>a full-run file (build logic, configuration, resources) runs everything;</li>
 *   <li>a test source runs that test, or the tests that executed it when it is test support;</li>
 *   <li>the rules of the {@link SelectionSettings#conventions}, in their order;</li>
 *   <li>a production class runs the tests that executed it and the tests named after it, or every test of their tasks
 *   when only the first test classes of test JVMs executed it; a modified file no test executed runs everything when
 *   coverage cannot record the use of one of its classes
 *   ({@link org.apache.grails.gradle.testselection.index.TestIndex#unrecordable});</li>
 *   <li>anything else is unmapped, and runs everything, or with {@link UnmappedFiles#REPORT} is left in
 *   {@link TestSelection#unmappedFiles} for a later step to review.</li>
 * </ol>
 *
 * <p>Before any rule runs, a change to a project of another group (see {@link ProjectGroups}) is taken out and listed
 * in {@link TestSelection#outsideGroupFiles}: it is that group's selection's business. The selection covers the test
 * tasks of the layout's projects, its group ({@link TestSelection#scope}).</p>
 *
 * <p>Everything also runs when no change is relevant, when more modified classes than
 * {@link SelectionSettings#unindexedLimit} are missing from the index, and when the change adds a production class but
 * selects no test and recommends no advisory task. When every change outside the ignorable ones is in another group's
 * projects, nothing of the group is selected. Unit test tasks are selected like the others unless
 * {@link SelectionSettings#selectUnitTests} is off; advisory tasks are never selected, only recommended.</p>
 *
 * <p>Each decision the build did not ask for is a default it can turn off by name ({@link SelectionSettings#defaultsOff}):
 * a file a default that is off would have decided for goes on to the next rule, and a change with nothing relevant, or
 * one that adds classes and selects nothing, then selects nothing.</p>
 *
 * <p>The selector reads no files and runs no commands: the caller lists the changes (see {@link ChangedFile#parseAll})
 * and widens them with the conventions first (see {@link SelectionConventions#expandChanges}).</p>
 */
@CompileStatic
class TestSelector {

    private static final List<SelectionRule> FIRST_RULES = [
            new IgnorableRule(),
            new FullRunPathRule(),
            new TestSourceRule(),
    ].asImmutable() as List<SelectionRule>

    private static final List<SelectionRule> LAST_RULES = [
            new ProductionClassRule(),
            new UnmappedRule(),
    ].asImmutable() as List<SelectionRule>

    private static final int LISTED_FILES = 5

    final TestIndex index
    /** The layout of the group's projects. */
    final BuildLayout layout
    final SelectionSettings settings
    /** The projects of other groups, whose changes are left out. */
    final ProjectGroups groups

    TestSelector(TestIndex index, BuildLayout layout, SelectionSettings settings = new SelectionSettings(), ProjectGroups groups = new ProjectGroups()) {
        this.index = index
        this.layout = layout
        this.settings = settings
        this.groups = groups
    }

    /**
     * @param changes the changed files, paths relative to the build's root
     * @param base the commit the changes are measured from, for the report
     * @param head the commit the changes lead to, for the report
     */
    TestSelection select(List<ChangedFile> changes, String base = null, String head = null) {
        List<ChangedFile> inside = []
        Set<String> outside = new TreeSet<>()
        for (ChangedFile change : changes) {
            if (groups.isOutside(change.path)) {
                outside.add(change.path)
            } else {
                inside.add(change)
            }
        }
        TestSelection selection = newSelection(base, head, outside)
        selection.mode = TestSelection.MODE_SELECTED
        selection.reason = 'selected from the test index'
        SelectionContext context = new SelectionContext(index, layout, settings, selection)
        List<SelectionRule> rules = FIRST_RULES + settings.conventionRules() + LAST_RULES
        for (ChangedFile change : inside) {
            for (SelectionRule rule : rules) {
                if (rule.apply(change, context)) {
                    break
                }
            }
        }

        if (context.ignored == inside.size()) {
            if (outside) {
                // the change is real, it is only not this group's: nothing of the group can observe it
                selection.reason = "no change in the projects of this group; ${outside.size()} changed files are in other groups' projects: ${listed(outside)}".toString()
                return selection
            }
            if (!settings.isOn(SelectionSettings.IRRELEVANT_CHANGES)) {
                selection.reason = 'no relevant changes against the base, nothing selected'
                return selection
            }
            return runEverything(newSelection(base, head, outside), 'no relevant changes against the base, running everything')
        }
        if (context.fullRunFiles) {
            String why = context.fullRunFiles.collect { String reason, Set<String> paths -> "${reason}: ${listed(paths)}" }.join('; ')
            return runEverything(newSelection(base, head, outside), why)
        }
        selection.unindexedClasses.addAll(context.unindexed)
        if (context.unindexed.size() > settings.unindexedLimit) {
            return runEverything(selection, "${context.unindexed.size()} modified classes are missing from the index (built from ${index.commit}); it is stale or the change is far from the base".toString())
        }
        if (selection.unmappedFiles) {
            if (settings.unmappedFiles == UnmappedFiles.FULL_RUN) {
                return runEverything(selection, "no rule maps ${selection.unmappedFiles.size()} changed files: ${listed(selection.unmappedFiles)}".toString())
            }
            selection.reason = "${selection.reason}; ${selection.unmappedFiles.size()} changed files no rule maps are left for review: ${listed(selection.unmappedFiles)}".toString()
        }
        if (context.addedClasses && selection.tasks.isEmpty() && selection.advisoryTasks.isEmpty() && settings.isOn(SelectionSettings.ADDED_CLASSES)) {
            // an added class takes effect through a class that references it, which is in the change too; a change
            // that reaches no test at all would otherwise skip every task
            return runEverything(selection, "the change adds classes no test is known to reach, and selects no test: ${listed(context.addedClasses)}".toString())
        }
        selection
    }

    /**
     * A selection that runs everything for the given reason, and recommends every advisory task of the layout. For the
     * caller's own fallbacks: no index, an index that does not describe the code, a failure.
     *
     * @param aggregator the path of the aggregator whose group the selection is for, null when not known
     */
    static TestSelection fullRun(String reason, BuildLayout layout, SelectionSettings settings, String aggregator = null) {
        TestSelection selection = new TestSelection(units: settings.selectUnitTests, unitTaskNames: new TreeSet<String>(settings.unitTaskNames),
                aggregator: aggregator, scope: scopeOf(layout))
        recommendAdvisoryTasks(selection, layout.testTaskPaths(), settings)
        selection.full(reason)
        selection
    }

    /** The test tasks of the layout's projects; null for a layout without projects, which is not known. */
    private static Set<String> scopeOf(BuildLayout layout) {
        layout.projects ? new TreeSet<String>(layout.testTaskPaths()) : null
    }

    private TestSelection runEverything(TestSelection selection, String reason) {
        Set<String> taskPaths = new TreeSet<>(layout.testTaskPaths())
        taskPaths.addAll(index.tasks())
        recommendAdvisoryTasks(selection, taskPaths, settings)
        selection.full(reason)
        selection
    }

    private TestSelection newSelection(String base, String head, Set<String> outside) {
        new TestSelection(base: base, head: head, indexCommit: index.commit, units: settings.selectUnitTests,
                unitTaskNames: new TreeSet<String>(settings.unitTaskNames), aggregator: groups.aggregator, scope: scopeOf(layout),
                outsideGroupFiles: new TreeSet<String>(outside))
    }

    private static void recommendAdvisoryTasks(TestSelection selection, Collection<String> taskPaths, SelectionSettings settings) {
        taskPaths.findAll { String taskPath -> settings.isAdvisoryTask(taskPath) }.each { String taskPath ->
            selection.recommend(taskPath, 'full run')
        }
    }

    private static String listed(Collection<String> files) {
        files.take(LISTED_FILES).join(', ') + (files.size() > LISTED_FILES ? '...' : '')
    }
}
