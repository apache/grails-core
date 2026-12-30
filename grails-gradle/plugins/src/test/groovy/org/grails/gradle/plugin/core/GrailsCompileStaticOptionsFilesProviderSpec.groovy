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
package org.grails.gradle.plugin.core

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification

import grails.util.BuildSettings

/**
 * Unit tests for {@link GrailsCompileStaticOptionsFilesProvider}.
 */
class GrailsCompileStaticOptionsFilesProviderSpec extends Specification {

    void 'emits the path-separated options files system property for all configured projects'() {
        given:
        Project project = ProjectBuilder.builder().build()
        List<String> files = [
                '/work/app/build/grails-compile-static.properties',
                '/work/plugin/output/grails-compile-static.properties'
        ]
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                project.providers.provider { files }, [:])

        expect:
        provider.asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_OPTIONS_FILES}=${files.join(File.pathSeparator)}".toString()
        ]
    }

    void 'emits nothing when no options files are available'() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                project.providers.provider { [] }, [:])

        expect:
        provider.asArguments().toList() == []
    }

    void 'preserves a value configured directly on the task system properties'() {
        given:
        Project project = ProjectBuilder.builder().build()
        Map<String, Object> taskProps = [(BuildSettings.COMPILE_STATIC_OPTIONS_FILES): '/custom/options.properties']
        GrailsCompileStaticOptionsFilesProvider provider = new GrailsCompileStaticOptionsFilesProvider(
                project.providers.provider { ['/work/app/build/grails-compile-static.properties'] }, taskProps)

        expect:
        provider.asArguments().toList() == []
    }
}
