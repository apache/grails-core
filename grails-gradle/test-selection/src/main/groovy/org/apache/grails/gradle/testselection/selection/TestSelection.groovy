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

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.layout.BuildLayout

/**
 * What a build should run: either everything ({@link #isSelective()} false) or, per Gradle test task, the test classes
 * {@link TestSelector} chose.
 *
 * <p>A selection covers the test tasks of one group of projects, its {@link #scope}: a task outside it runs every test
 * class, whatever the mode. When the selection is selective, a task {@link #narrows(String) it narrows} runs only
 * {@link #testsFor(String)}, and none at all when that is empty. The unit test tasks are narrowed only when
 * {@link #units} is on; otherwise they run whole. Advisory tasks are never selected: {@link #advisoryTasks} names the
 * ones worth running, and why.</p>
 *
 * <p><b>Stable format.</b> The JSON {@link #toJson()} writes and {@link #fromJson(String)} / {@link #load(File)} read
 * is a public contract, for tools that read a selection (CI reporting) and for a step that runs between the selector
 * and the test tasks and rewrites it: such a step loads the file, adds tests with {@link #select(String, String, String)}
 * or runs everything with {@link #full(String)}, and writes it back with {@link #toJson()}. Its top-level keys are
 * {@code version} (currently {@value #VERSION}), {@code mode} ({@value #MODE_FULL} or {@value #MODE_SELECTED}),
 * {@code reason}, {@code base}, {@code head}, {@code indexCommit}, {@code units}, {@code unitTaskNames},
 * {@code tasks} (task path to test classes), {@code selectedBy} (test class to reasons), {@code advisoryTasks}
 * (task path to reasons), {@code unmappedFiles}, {@code aggregator} (the path of the project whose group the
 * selection is for), {@code scope} (the test task paths it covers; absent or null in a file written before the key
 * existed, which covers every task), {@code outsideGroupFiles} (changed files left to another group's selection),
 * {@code unindexedClasses} (modified classes no indexed test executes) and {@code selectedCount}, which is written for
 * readers that do not load the class and ignored when read. A version change
 * marks an incompatible change; keys may be added.</p>
 */
@CompileStatic
class TestSelection implements Serializable {

    private static final long serialVersionUID = 1L

    /** The version of the JSON format. */
    static final int VERSION = 1

    static final String MODE_FULL = 'full'
    static final String MODE_SELECTED = 'selected'

    String mode = MODE_FULL
    /** Why the mode was chosen, one line. */
    String reason
    /** The commit the changes were measured from; null when the changes were not taken from git. */
    String base
    /** The commit the changes lead to (the checkout's HEAD); null when the changes were not taken from git. */
    String head
    /** The commit the test index was built from; null without an index. */
    String indexCommit
    /** Whether the unit test tasks are narrowed too; off means every unit test runs. */
    boolean units = true
    /** The names of the unit test tasks. */
    Set<String> unitTaskNames = new TreeSet<>(['test'])
    /** Task path to the test classes to run; a task that is absent runs none. Only meaningful when selective. */
    Map<String, Set<String>> tasks = new TreeMap<>()
    /** Test class to the reasons it was chosen, for the summary. */
    Map<String, Set<String>> selectedBy = new TreeMap<>()
    /** Advisory task path to the reasons it is worth running for this change; empty when none is. */
    Map<String, Set<String>> advisoryTasks = new TreeMap<>()
    /** Files no rule could map to tests. */
    Set<String> unmappedFiles = new TreeSet<>()
    /** The path of the aggregator project whose group the selection is for; null when not known. */
    String aggregator
    /**
     * The paths of the test tasks the selection decides for: the test tasks of its group's projects. A task outside it
     * runs every test class. Null when not known, as in a file written before the key existed: then it covers every
     * task.
     */
    Set<String> scope
    /** Changed files of the projects of other groups, which no rule saw: they are left to those groups' selections. */
    Set<String> outsideGroupFiles = new TreeSet<>()
    /**
     * The modified classes no indexed test executes, which count towards the limit of classes missing from the index.
     * Each selected only the tests named after it, if any.
     */
    Set<String> unindexedClasses = new TreeSet<>()

    boolean isSelective() {
        mode == MODE_SELECTED
    }

    /** Whether any advisory task is worth running. */
    boolean isAdvisoryRecommended() {
        !advisoryTasks.isEmpty()
    }

    /** Whether the selection decides for the task: true when the task is in its {@link #scope}, or the scope is not known. */
    boolean covers(String taskPath) {
        scope == null || scope.contains(taskPath)
    }

    /**
     * Whether the task runs only its selected tests: true for every task a selective selection {@link #covers covers},
     * but for the unit test tasks when {@link #units} is off.
     */
    boolean narrows(String taskPath) {
        selective && covers(taskPath) && (units || !unitTaskNames.contains(BuildLayout.taskName(taskPath)))
    }

    /** The test classes selected for the task, empty when none is. */
    List<String> testsFor(String taskPath) {
        (tasks.get(taskPath) ?: Collections.<String> emptySet()).toList()
    }

    /**
     * Selects the test class (an outermost class, by its fully qualified name) in the task (by its path,
     * {@code :app:integrationTest}), for the given reason. Part of the stable API: a step after the selector uses it
     * to add tests; it does not change the {@link #mode}. A task outside the {@link #scope} is added to it.
     */
    void select(String taskPath, String test, String why) {
        tasks.computeIfAbsent(taskPath) { new TreeSet<String>() }.add(test)
        selectedBy.computeIfAbsent(test) { new TreeSet<String>() }.add(why)
        scope?.add(taskPath)
    }

    /** Recommends running the advisory task, for the given reason. */
    void recommend(String advisoryTaskPath, String why) {
        advisoryTasks.computeIfAbsent(advisoryTaskPath) { new TreeSet<String>() }.add(why)
    }

    /**
     * Makes this a selection that runs everything, for the given one-line reason. Part of the stable API: a step after
     * the selector uses it when it cannot vouch for a selective run. The selected tests are kept for the report.
     */
    void full(String why) {
        mode = MODE_FULL
        reason = why
    }

    /** The number of test classes selected over every task; a test selected in two tasks counts twice. */
    int selectedCount() {
        int count = 0
        tasks.values().each { Set<String> tests -> count += tests.size() }
        count
    }

    /** A copy that shares no state with this selection. */
    TestSelection copy() {
        fromJson(toJson())
    }

    /** The group the selection is for, for messages: {@code the group of :tools}; null when not known. */
    String describeGroup() {
        aggregator == null ? null : aggregator == ':' ? 'the group of the root project' : "the group of ${aggregator}".toString()
    }

    String toJson() {
        JsonOutput.prettyPrint(JsonOutput.toJson([
                version: VERSION,
                mode: mode,
                reason: reason,
                base: base,
                head: head,
                indexCommit: indexCommit,
                units: units,
                unitTaskNames: unitTaskNames.sort(),
                tasks: sortedValues(tasks),
                selectedBy: sortedValues(selectedBy),
                advisoryTasks: sortedValues(advisoryTasks),
                unmappedFiles: unmappedFiles.sort(),
                aggregator: aggregator,
                scope: scope?.sort(),
                outsideGroupFiles: outsideGroupFiles.sort(),
                unindexedClasses: unindexedClasses.sort(),
                selectedCount: selectedCount(),
        ]))
    }

    /** A Markdown summary for the build log and artifacts. */
    String toMarkdown() {
        StringBuilder md = new StringBuilder()
        md << '# Test selection\n\n'
        md << "- Mode: **${mode}** (${reason})\n"
        if (scope != null) {
            String group = describeGroup()
            md << "- Scope: ${scope.size()} test tasks${group ? " of ${group}" : ''}; any other test task runs every test class\n"
        }
        md << "- Unit tests: ${units ? 'selected like the other tasks' : 'all'}\n"
        md << "- Base: ${base}, head: ${head}, index built from ${indexCommit}\n"
        if (advisoryTasks) {
            advisoryTasks.each { String task, Set<String> why ->
                md << "- Advisory task recommended: **${task}** (${why.join('; ')})\n"
            }
        } else {
            md << '- Advisory tasks recommended: none\n'
        }
        if (unmappedFiles) {
            md << "- Files no rule could map: ${unmappedFiles.join(', ')}\n"
        }
        if (outsideGroupFiles) {
            md << "- Changed files of other groups' projects, left to their own selections: ${outsideGroupFiles.join(', ')}\n"
        }
        if (unindexedClasses) {
            md << "- Changed classes no indexed test executes, which select only the tests named after them: ${unindexedClasses.join(', ')}\n"
        }
        if (selective) {
            md << "\n## Selected tests (${selectedCount()})\n"
            tasks.each { String task, Set<String> tests ->
                md << "\n### ${task} (${tests.size()})\n\n"
                tests.each { String test ->
                    md << "- ${test}: ${selectedBy[test]?.join('; ')}\n"
                }
            }
        }
        md.toString()
    }

    /**
     * Reads the JSON {@link #toJson()} writes. A file without a {@code version} is read as the current version; one of
     * another version is refused.
     */
    static TestSelection fromJson(String json) {
        Map<String, Object> map = (Map<String, Object>) new JsonSlurper().parseText(json)
        if (map.version != null && (map.version as Integer) != VERSION) {
            throw new IllegalArgumentException("Test selection version ${map.version} is not supported, expected ${VERSION}")
        }
        TestSelection selection = new TestSelection(mode: map.mode as String, reason: map.reason as String,
                base: map.base as String, head: map.head as String, indexCommit: map.indexCommit as String,
                units: map.containsKey('units') ? map.units as boolean : true)
        if (map.containsKey('unitTaskNames')) {
            selection.unitTaskNames = new TreeSet<String>(BuildLayout.strings(map.unitTaskNames))
        }
        selection.tasks.putAll(readSets(map.tasks))
        selection.selectedBy.putAll(readSets(map.selectedBy))
        selection.advisoryTasks.putAll(readSets(map.advisoryTasks))
        selection.unmappedFiles.addAll(BuildLayout.strings(map.unmappedFiles))
        selection.aggregator = map.aggregator as String
        if (map.scope != null) {
            selection.scope = new TreeSet<String>(BuildLayout.strings(map.scope))
        }
        selection.outsideGroupFiles.addAll(BuildLayout.strings(map.outsideGroupFiles))
        selection.unindexedClasses.addAll(BuildLayout.strings(map.unindexedClasses))
        selection
    }

    /** Reads a file {@link #toJson()} wrote. */
    static TestSelection load(File file) {
        if (!file.file) {
            throw new IllegalArgumentException("Test selection file ${file.absolutePath} does not exist")
        }
        fromJson(file.getText('UTF-8'))
    }

    private static Map<String, List<String>> sortedValues(Map<String, Set<String>> map) {
        Map<String, List<String>> sorted = new TreeMap<>()
        map.each { String key, Set<String> values -> sorted.put(key, values.sort()) }
        sorted
    }

    private static Map<String, Set<String>> readSets(Object value) {
        Map<String, Set<String>> read = new TreeMap<>()
        ((value ?: [:]) as Map<String, Object>).each { String key, Object values ->
            read.put(key, new TreeSet<String>(BuildLayout.strings(values)))
        }
        read
    }
}
