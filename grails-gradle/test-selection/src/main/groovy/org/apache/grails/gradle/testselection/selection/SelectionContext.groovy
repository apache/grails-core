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
import groovy.transform.PackageScope
import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.layout.DirMatch
import org.apache.grails.gradle.testselection.layout.ProjectLayout

/**
 * What the {@link SelectionRule}s of one {@link TestSelector#select} run share: its inputs ({@link #index},
 * {@link #layout}, {@link #settings}), the selection being built, and what the rules found that decides between a
 * selective and a full run.
 *
 * <p>A rule records its decision for a changed file through this context: it selects tests
 * ({@link #select(String, String)}, {@link #select(String, String, String)}, {@link #selectBrowserTests}), marks the
 * file {@link #unmapped(String) unmapped}, or {@link #runEverything(String, String) makes everything run}.</p>
 */
@CompileStatic
class SelectionContext {

    final TestIndex index
    /** The layout of the group's projects. */
    final BuildLayout layout
    final SelectionSettings settings
    /** The selection being built; rules add to it through the methods of this context. */
    final TestSelection selection

    /** The changes no test could observe. */
    @PackageScope
    int ignored
    /** The changes that run everything: reason to the changed paths, in the order they were found. */
    @PackageScope
    final Map<String, Set<String>> fullRunFiles = new LinkedHashMap<>()
    /** The modified classes the index has no test for. */
    @PackageScope
    final Set<String> unindexed = new TreeSet<>()
    /** The production classes the change adds. */
    @PackageScope
    final Set<String> addedClasses = new TreeSet<>()

    @PackageScope
    SelectionContext(TestIndex index, BuildLayout layout, SelectionSettings settings, TestSelection selection) {
        this.index = index
        this.layout = layout
        this.settings = settings
        this.selection = selection
    }

    /** Selects the test in every task the index runs it in. */
    void select(String test, String why) {
        index.tasksOf(test).each { String taskPath -> select(test, taskPath, why) }
    }

    /** Selects the test in the task, unless unit tests are left whole or the task is advisory, which is only recommended. */
    void select(String test, String taskPath, String why) {
        if (settings.isUnitTask(taskPath) && !settings.selectUnitTests) {
            return
        }
        if (settings.isAdvisoryTask(taskPath)) {
            selection.recommend(taskPath, why)
            return
        }
        selection.select(taskPath, test, why)
    }

    /**
     * The classes compiled from the source file of the match, as far as the index knows them: those it files under the
     * file ({@link TestIndex#sources}), which its class files name as their source, and the class the file's path names
     * by the source-set convention ({@code com/example/Foo.groovy} is {@code com.example.Foo}), which is all an index
     * knows of a file none of whose classes it recorded. Empty when the file's extension is not one of
     * {@link SelectionSettings#sourceExtensions}.
     */
    Set<String> classesOf(DirMatch match) {
        String named = match.className(settings.sourceExtensions)
        if (!named) {
            return Collections.<String> emptySet()
        }
        Set<String> classes = new TreeSet<>(index.classesIn(match.relativePath))
        classes.add(named)
        classes
    }

    /** The indexed tests named after the class; none when {@link SelectionSettings#NAMED_TESTS} is off. */
    Set<String> testsNamedAfter(String className) {
        if (!settings.isOn(SelectionSettings.NAMED_TESTS)) {
            return Collections.<String> emptySet()
        }
        index.tests.keySet().findAll { String test -> settings.isNamedAfter(test, className) } as Set<String>
    }

    /**
     * Selects the browser tests of the project, or, for a project without any, every browser test the index knows: a
     * project with no browser tests of its own (a plugin, a shared module) shows its views and assets in the
     * applications that use it. With no browser test at all, nothing can observe the change and the file is unmapped.
     */
    void selectBrowserTests(ProjectLayout project, String path, String why) {
        Set<String> own = browserTests { String taskPath -> BuildLayout.projectPathOf(taskPath) == project.path }
        if (own) {
            own.each { String test -> select(test, why) }
            return
        }
        Set<String> all = browserTests { String taskPath -> true }
        if (all) {
            all.each { String test -> select(test, "${why}, shared by every application".toString()) }
            return
        }
        unmapped(path)
    }

    /**
     * Marks the changed file as one no rule maps to tests: it runs everything, or with {@link UnmappedFiles#REPORT}
     * stays in {@link TestSelection#unmappedFiles} for a later step to review.
     */
    void unmapped(String path) {
        selection.unmappedFiles.add(path)
    }

    /**
     * Makes everything run because of the changed file, for the given reason. The selection's reason lists the files
     * of each reason after it, {@code <why>: <paths>}, the reasons in the order they were first given.
     */
    void runEverything(String path, String why) {
        fullRunFiles.computeIfAbsent(why) { new LinkedHashSet<String>() }.add(path)
    }

    /** The changed file a derived change was expanded from, for the reason text; empty for a real change. */
    static String origin(ChangedFile change) {
        change.via ? " (renders ${change.via})".toString() : ''
    }

    private Set<String> browserTests(Closure<Boolean> taskFilter) {
        Set<String> found = new TreeSet<>()
        index.tests.each { String test, Set<String> tasks ->
            if (tasks.any { String taskPath -> settings.isBrowserTask(taskPath) && taskFilter.call(taskPath) }) {
                found.add(test)
            }
        }
        found
    }
}
