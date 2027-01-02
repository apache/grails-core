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
import groovy.transform.EqualsAndHashCode
import groovy.transform.ToString
import org.apache.grails.gradle.testselection.layout.BuildLayout

/**
 * The policy {@link TestSelector} applies, with defaults for any Gradle JVM build, and the {@link #conventions} of the
 * frameworks the build uses.
 *
 * <p>Path patterns are Ant-style globs relative to the build's root, matched by {@link PathPatterns}: the last pattern
 * that matches decides, and a pattern that starts with {@code !} takes a path out again. The conventions' patterns are
 * matched first, then the defaults ({@link #DEFAULT_IGNORABLE_PATHS}, {@link #DEFAULT_FULL_RUN_PATHS}), then
 * {@link #ignorablePaths} or {@link #fullRunPaths}, so the build's own patterns decide last. Ignorable paths are checked
 * first, so a Markdown file in a configuration directory is ignored rather than running everything.</p>
 *
 * <p>Besides the full-run patterns, a change under a directory the {@link BuildLayout} lists as configuration, as a
 * main resource directory (other than the views, message bundle, assets and configuration directories inside it), or as
 * a test task's resource directory runs everything.</p>
 *
 * <p>Every decision the selection takes without the build asking for it is a default with a name, which the build
 * turns off by listing it in {@link #defaultsOff}: the names in {@link #DEFAULTS}, and those of the
 * {@link #conventions} ({@link SelectionConventions#getName()}). A change a default that is off would have decided for
 * goes on to the next rule.</p>
 */
@CompileStatic
@EqualsAndHashCode
@ToString(includeNames = true, includePackage = false)
class SelectionSettings implements Serializable {

    private static final long serialVersionUID = 1L

    /** Documentation, IDE and CI settings, and every file at the root but the build scripts and properties. */
    static final List<String> DEFAULT_IGNORABLE_PATHS = [
            'docs/**',
            '.github/**',
            '.idea/**',
            '.vscode/**',
            '**/*.{md,adoc,txt,png,jpg,jpeg,gif,svg,ico,pdf}',
            '*',
            '!*.gradle',
            '!*.kts',
            '!*.properties',
            '!*.groovy',
    ].asImmutable()

    /** Build logic, which every test depends on. */
    static final List<String> DEFAULT_FULL_RUN_PATHS = [
            '**/*.gradle',
            '**/*.gradle.kts',
            '**/gradle.properties',
            'gradle/**',
            'buildSrc/**',
            'build-logic/**',
    ].asImmutable()

    /** {@link #DEFAULT_IGNORABLE_PATHS} select nothing. */
    static final String IGNORABLE_PATHS = 'ignorable-paths'
    /** {@link #DEFAULT_FULL_RUN_PATHS} run everything. */
    static final String FULL_RUN_PATHS = 'full-run-paths'
    /** A file under a configuration directory of the layout runs everything. */
    static final String CONFIGURATION_DIRECTORIES = 'configuration-directories'
    /** A file under a main resource directory runs everything, but in the views, message bundle, assets and configuration directories inside it. */
    static final String RESOURCE_DIRECTORIES = 'resource-directories'
    /** A file under a test task's resource directory runs everything. */
    static final String TEST_RESOURCE_DIRECTORIES = 'test-resource-directories'
    /** A changed production class also selects the tests named after it. */
    static final String NAMED_TESTS = 'named-tests'
    /** A class only startup tests executed selects every indexed test of the tasks they ran in. */
    static final String STARTUP_CLASSES = 'startup-classes'
    /** A modified file no recorded test reaches runs everything when coverage cannot record the use of one of its classes. */
    static final String UNRECORDABLE_CLASSES = 'unrecordable-classes'
    /** A change that adds production classes, but selects no test and recommends no advisory task, runs everything. */
    static final String ADDED_CLASSES = 'added-classes'
    /** A change none of whose files is relevant (all ignorable, or none at all) runs everything. */
    static final String IRRELEVANT_CHANGES = 'irrelevant-changes'
    /** An index whose commit is not an ancestor of the merge base with the base ref runs everything. */
    static final String INDEX_ANCESTRY = 'index-ancestry'
    /** The change is diffed from the index commit, so what the base branch changed since the index is selected too. */
    static final String CHANGES_SINCE_INDEX = 'changes-since-index'

    /** The names of the defaults of the generic selection, which {@link #defaultsOff} can list. */
    static final List<String> DEFAULTS = [
            IGNORABLE_PATHS, FULL_RUN_PATHS, CONFIGURATION_DIRECTORIES, RESOURCE_DIRECTORIES, TEST_RESOURCE_DIRECTORIES, NAMED_TESTS,
            STARTUP_CLASSES, UNRECORDABLE_CLASSES, ADDED_CLASSES, IRRELEVANT_CHANGES, INDEX_ANCESTRY, CHANGES_SINCE_INDEX,
    ].asImmutable()

    /** The build's own patterns of changes that select nothing, matched after the defaults and the conventions' patterns. */
    List<String> ignorablePaths = []
    /** The build's own patterns of changes that run everything, matched after the defaults and the conventions' patterns. */
    List<String> fullRunPaths = []
    /**
     * The names of the defaults the build turns off ({@link #DEFAULTS}, and the names of the {@link #conventions}): a
     * change such a default would have decided for goes on to the next rule. Empty by default.
     */
    Set<String> defaultsOff = new LinkedHashSet<>()
    /**
     * Whether the unit test tasks are narrowed like the others. Off, they never appear in a selection and run whole:
     * a heavily mocked unit test executes little production code, so the index can underestimate what it depends on.
     */
    boolean selectUnitTests = true
    /** The names of the unit test tasks. */
    Set<String> unitTaskNames = new LinkedHashSet<>(['test'])
    /**
     * The names of the test tasks whose tests drive a browser, and so observe views, assets and message bundles that
     * coverage cannot attribute to a class.
     */
    Set<String> browserTaskNames = new LinkedHashSet<>()
    /**
     * The names of the test tasks that are never selected. A change that reaches one of their tests only recommends the
     * task, with the reasons, in {@link TestSelection#advisoryTasks}; so does every full run.
     */
    Set<String> advisoryTaskNames = new LinkedHashSet<>()
    /**
     * More modified source files than this with no class in the index means the index no longer describes the code (it
     * is stale, or the branch is far from the base), and everything runs.
     */
    int unindexedLimit = 10
    /** The simple-name suffixes of a runnable test class. */
    List<String> testClassSuffixes = ['Spec', 'Test', 'Tests']
    /** The simple-name prefixes of a test class that is a base for others, not runnable itself. */
    List<String> nonRunnablePrefixes = ['Abstract', 'Base']
    /** The extensions of the source files the rules match to the classes compiled from them. */
    List<String> sourceExtensions = ['groovy', 'java']
    /**
     * What a changed file no rule maps to tests does: run everything (the default), or stay in
     * {@link TestSelection#unmappedFiles} of a selective selection for a later step to review.
     */
    UnmappedFiles unmappedFiles = UnmappedFiles.FULL_RUN
    /**
     * What the frameworks the build uses contribute: path patterns, rules, and a way to widen the change. Empty by
     * default, which selects with the generic rules only.
     */
    List<SelectionConventions> conventions = []

    /** Whether the default of the given name is on: it is, unless {@link #defaultsOff} lists it. */
    boolean isOn(String name) {
        !defaultsOff.contains(name)
    }

    /**
     * The conventions the selection uses: those of {@link #conventions} whose name {@link #defaultsOff} does not list,
     * each replaced by its parts that are on when it has parts ({@link SelectionConventions#getParts()}), in their
     * order.
     */
    List<SelectionConventions> activeConventions() {
        conventions.collectMany { SelectionConventions c -> active(c) }
    }

    /** The names of every default {@link #defaultsOff} can list: {@link #DEFAULTS}, and those of the conventions and their parts. */
    Set<String> knownDefaults() {
        Set<String> known = new LinkedHashSet<>(DEFAULTS)
        conventions.each { SelectionConventions c -> known.addAll(names(c)) }
        known
    }

    /** The names {@link #defaultsOff} lists that are no default (see {@link #knownDefaults()}); a misspelt name would leave its default on. */
    Set<String> unknownDefaultsOff() {
        Set<String> known = knownDefaults()
        new TreeSet<String>(defaultsOff.findAll { String name -> !known.contains(name) })
    }

    /**
     * Whether a change to the path selects nothing: the active conventions' ignorable patterns, then
     * {@link #DEFAULT_IGNORABLE_PATHS} unless {@value #IGNORABLE_PATHS} is off, then {@link #ignorablePaths}.
     */
    boolean isIgnorable(String path) {
        PathPatterns.matches(activeConventions().collectMany { SelectionConventions c -> c.ignorablePaths } +
                (isOn(IGNORABLE_PATHS) ? DEFAULT_IGNORABLE_PATHS : []) + ignorablePaths, path)
    }

    /**
     * Whether a change to the path runs everything: the active conventions' full-run patterns, then
     * {@link #DEFAULT_FULL_RUN_PATHS} unless {@value #FULL_RUN_PATHS} is off, then {@link #fullRunPaths}.
     */
    boolean isFullRunPath(String path) {
        PathPatterns.matches(activeConventions().collectMany { SelectionConventions c -> c.fullRunPaths } +
                (isOn(FULL_RUN_PATHS) ? DEFAULT_FULL_RUN_PATHS : []) + fullRunPaths, path)
    }

    /** The active conventions' rules, in the order of the conventions. */
    List<SelectionRule> conventionRules() {
        activeConventions().collectMany { SelectionConventions c -> c.rules }
    }

    boolean isUnitTask(String taskPath) {
        unitTaskNames.contains(BuildLayout.taskName(taskPath))
    }

    boolean isBrowserTask(String taskPath) {
        browserTaskNames.contains(BuildLayout.taskName(taskPath))
    }

    boolean isAdvisoryTask(String taskPath) {
        advisoryTaskNames.contains(BuildLayout.taskName(taskPath))
    }

    /**
     * Whether a test class looks runnable by its name: a test source directory holds helpers and abstract bases as well
     * as tests, so only the name can tell a test the index has not seen from a helper.
     */
    boolean looksRunnable(String className) {
        String simple = simpleName(className)
        testClassSuffixes.any { String suffix -> simple.endsWith(suffix) } &&
                !nonRunnablePrefixes.any { String prefix -> simple.startsWith(prefix) }
    }

    /** Whether the test is named after the class: {@code BookServiceSpec} and {@code BookServiceIntegrationTest} are named after {@code BookService}. */
    boolean isNamedAfter(String testClassName, String className) {
        String test = simpleName(testClassName)
        test.startsWith(simpleName(className)) && testClassSuffixes.any { String suffix -> test.endsWith(suffix) }
    }

    static String simpleName(String className) {
        className.substring(className.lastIndexOf('.') + 1)
    }

    private List<SelectionConventions> active(SelectionConventions conventions) {
        if (conventions.name != null && !isOn(conventions.name)) {
            return Collections.<SelectionConventions> emptyList()
        }
        conventions.parts ? conventions.parts.collectMany { SelectionConventions part -> active(part) } : [conventions]
    }

    private static Set<String> names(SelectionConventions conventions) {
        Set<String> found = new LinkedHashSet<>()
        if (conventions.name != null) {
            found.add(conventions.name)
        }
        conventions.parts.each { SelectionConventions part -> found.addAll(names(part)) }
        found
    }
}
