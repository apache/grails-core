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
package org.apache.grails.gradle.testselection.grails

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.layout.DirKind
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import org.apache.grails.gradle.testselection.plugin.ProjectLayoutCapture
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.Dependency
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.testing.Test

/**
 * The Grails part of a project's layout:
 *
 * <ul>
 *   <li>a project with a {@code grails-app} directory gets the conventional Grails directories
 *   ({@link #withGrailsConventions});</li>
 *   <li>a test task whose source set's runtime classpath declares a dependency whose name starts with
 *   {@code grails-geb} is a browser task. The dependencies are read as declared, nothing is resolved.</li>
 * </ul>
 */
@CompileStatic
class GrailsLayoutContribution implements Action<ProjectLayoutCapture> {

    private static final String GEB_MODULE = 'grails-geb'

    @Override
    void execute(ProjectLayoutCapture capture) {
        if (new File(capture.project.projectDir, 'grails-app').directory) {
            withGrailsConventions(capture.layout)
        }
        for (Test test : capture.testTasks) {
            SourceSet sourceSet = capture.sourceSetOf(test)
            if (sourceSet && declaresGeb(capture.project, sourceSet)) {
                capture.browserTask(test)
            }
        }
    }

    /**
     * Adds the conventional Grails directories under the project directory: {@code grails-app/views}; the assets
     * {@code grails-app/assets} and {@code src/main/webapp}; the message bundles {@code grails-app/i18n}; and the
     * configuration {@code grails-app/conf}, {@code grails-app/init} and {@code grails-app/migrations}. A directory
     * already listed is not added twice.
     *
     * @return the layout
     */
    static ProjectLayout withGrailsConventions(ProjectLayout layout) {
        layout.addDirs(DirKind.VIEWS, 'grails-app/views')
                .addDirs(DirKind.ASSETS, 'grails-app/assets', 'src/main/webapp')
                .addDirs(DirKind.I18N, 'grails-app/i18n')
                .addDirs(DirKind.CONFIG, 'grails-app/conf', 'grails-app/init', 'grails-app/migrations')
    }

    private static boolean declaresGeb(Project project, SourceSet sourceSet) {
        Configuration runtime = project.configurations.findByName(sourceSet.runtimeClasspathConfigurationName)
        runtime != null && runtime.allDependencies.any { Dependency dependency -> dependency.name?.startsWith(GEB_MODULE) }
    }
}
