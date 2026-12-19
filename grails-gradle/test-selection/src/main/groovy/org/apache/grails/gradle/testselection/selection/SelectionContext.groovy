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
import org.apache.grails.gradle.testselection.layout.ProjectLayout

/**
 * What the {@link SelectionRule}s of one {@link TestSelector#select} run share: its inputs, the selection being built,
 * and what the rules found that decides between a selective and a full run.
 */
@CompileStatic
@PackageScope
class SelectionContext {

    final TestIndex index
    final BuildLayout layout
    final SelectionSettings settings
    final TestSelection selection
    /** The changes no test could observe. */
    int ignored
    /** The changes that run everything. */
    final List<String> fullRunFiles = []
    /** The modified classes the index has no test for. */
    final Set<String> unindexed = new TreeSet<>()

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

    /** The indexed tests named after the class. */
    Set<String> testsNamedAfter(String className) {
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

    void unmapped(String path) {
        selection.unmappedFiles.add(path)
    }

    /** The template a derived change renders, for the reason text; empty for a real change. */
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
