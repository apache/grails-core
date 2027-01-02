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
 * matched first, then {@link #ignorablePaths} or {@link #fullRunPaths}, so the build's own patterns decide last.
 * Ignorable paths are checked first, so a Markdown file in a configuration directory is ignored rather than running
 * everything.</p>
 *
 * <p>Besides the full-run patterns, a change under a directory the {@link BuildLayout} lists as configuration, as a
 * main resource directory (other than the views, message bundle and assets directories inside it), or as a test task's
 * resource directory always runs everything.</p>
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

    /** Changes that carry no behaviour a test could observe; they select nothing. */
    List<String> ignorablePaths = new ArrayList<>(DEFAULT_IGNORABLE_PATHS)
    /** Changes that can affect any test; one of them runs everything. */
    List<String> fullRunPaths = new ArrayList<>(DEFAULT_FULL_RUN_PATHS)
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

    /** Whether a change to the path selects nothing: the conventions' ignorable patterns, then {@link #ignorablePaths}. */
    boolean isIgnorable(String path) {
        PathPatterns.matches(conventions.collectMany { SelectionConventions c -> c.ignorablePaths } + ignorablePaths, path)
    }

    /** Whether a change to the path runs everything: the conventions' full-run patterns, then {@link #fullRunPaths}. */
    boolean isFullRunPath(String path) {
        PathPatterns.matches(conventions.collectMany { SelectionConventions c -> c.fullRunPaths } + fullRunPaths, path)
    }

    /** The conventions' rules, in the order of the conventions. */
    List<SelectionRule> conventionRules() {
        conventions.collectMany { SelectionConventions c -> c.rules }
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
}
