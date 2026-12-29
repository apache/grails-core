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
package org.apache.grails.buildsrc

import javax.inject.Inject

import groovy.transform.CompileStatic

import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory

/**
 * The {@code grailsPitest} extension of {@link GrailsPitestPlugin}.
 */
@CompileStatic
class GrailsPitestExtension {

    /**
     * PITest writes a directory per project here.
     */
    final DirectoryProperty reportsDirectory

    private final Project project

    @Inject
    GrailsPitestExtension(ObjectFactory objects, Project project) {
        this.project = project
        reportsDirectory = objects.directoryProperty().convention(
                project.rootProject.layout.buildDirectory.dir('reports/pitest')
        )
    }

    /**
     * Opts this project into PITest mutation testing and configures it immediately, so the build script can customize
     * the {@code pitest} extension or task directly afterwards. {@code -Pgrails.pitest.enabled=false} keeps PITest off.
     */
    void enable() {
        GrailsPitestPlugin.enable(project, this)
    }
}
