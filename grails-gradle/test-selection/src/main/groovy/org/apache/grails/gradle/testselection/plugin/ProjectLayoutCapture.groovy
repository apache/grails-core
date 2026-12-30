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
import org.apache.grails.gradle.testselection.layout.DirKind
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import org.gradle.api.Project
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test

/**
 * What a layout contribution ({@link TestSelectionExtension#layoutContribution}) gets for one project: the project,
 * its {@link #getLayout() layout} as read from its main source set and its test tasks, and the test tasks. A
 * contribution adds the directories of the framework the project uses to the layout ({@link ProjectLayout#addDirs},
 * for example {@link DirKind#VIEWS} or {@link DirKind#CONFIG}) and reports the test tasks that drive a browser
 * ({@link #browserTask}).
 *
 * <p>It runs while the task graph is built, when every build script has configured the project, and only then: it may
 * read the project's model, but must not keep the project or a task anywhere a task action can reach.</p>
 */
@CompileStatic
final class ProjectLayoutCapture {

    final Project project
    /** The project's layout; every directory relative to the root directory. */
    final ProjectLayout layout

    private final SourceSetContainer sourceSets
    private final List<Test> testTasks
    private final Set<String> browserTaskPaths

    @PackageScope
    ProjectLayoutCapture(Project project, ProjectLayout layout, SourceSetContainer sourceSets, List<Test> testTasks, Set<String> browserTaskPaths) {
        this.project = project
        this.layout = layout
        this.sourceSets = sourceSets
        this.testTasks = Collections.unmodifiableList(testTasks)
        this.browserTaskPaths = browserTaskPaths
    }

    /** The project's test tasks, by name. */
    List<Test> getTestTasks() {
        testTasks
    }

    /**
     * The source set whose classes the test task runs (the same output classes directories, or failing that the source
     * set of the task's name); null when none does.
     */
    SourceSet sourceSetOf(Test test) {
        LayoutCapture.sourceSetOf(test, sourceSets)
    }

    /**
     * Reports the test task as a browser task, one whose tests observe views, assets and message bundles. With
     * {@link TestSelectionExtension#getDetectBrowserTasks()} on, every task of its name in the group counts as one.
     */
    void browserTask(Test test) {
        browserTaskPaths.add(test.path)
    }
}
