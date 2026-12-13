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

import java.nio.charset.StandardCharsets

/**
 * Tests that {@code processResources} replaces the {@code @info.app.*@} tokens in the resources, such as
 * {@code application.yml}, with the name, version and Grails version of the application.
 *
 * <p>The tokens are read when the task runs, so that a task that the build realized before its build script set the
 * version still gets that version, with and without the configuration cache. They are inputs of the task, so that it
 * runs again when the version changes.</p>
 *
 * @see GrailsGradlePlugin#enableNative2Ascii
 */
class ProcessResourcesTokensSpec extends GradleSpecification {

    private static final Map<String, String> REALIZATIONS = [
        'no task': '',
        'every ProcessResources task': 'tasks.withType(ProcessResources) { }',
        'processResources': "tasks.named('processResources').get()"
    ]

    private static final List<List<String>> CACHE_ARGUMENTS = [[], ['--no-configuration-cache']]

    def "processResources writes the version that build.gradle sets, with #realized realized before it, #cache"() {
        given: 'a build that realizes the task before it sets the version'
        final projectDir = setupTestResourceProject('process-resources-tokens').projectDir
        final buildFile = new File(projectDir, 'build.gradle')
        buildFile.text = buildFile.text.replace("version = '1.2.3'", "${realization}\nversion = '1.2.3'")

        when:
        executeTask('processResources', cacheArguments)

        then: 'application.yml has the values of the application'
        final applicationYml = new File(projectDir, 'build/resources/main/application.yml').text
        applicationYml.contains("name: 'process-resources-tokens'")
        applicationYml.contains("version: '1.2.3'")
        applicationYml.contains("grailsVersion: '${PROJECT_VERSION}'")

        where:
        [realized, cacheArguments] << [REALIZATIONS.keySet().toList(), CACHE_ARGUMENTS].combinations()
        realization = REALIZATIONS[realized]
        cache = cacheArguments ? 'without the configuration cache' : 'with the configuration cache'
    }

    def "a reused configuration cache entry writes the version set after processResources was realized"() {
        given: 'a build that realizes the task before it sets the version'
        final projectDir = setupTestResourceProject('process-resources-tokens').projectDir
        final buildFile = new File(projectDir, 'build.gradle')
        final realization = REALIZATIONS.processResources
        buildFile.text = buildFile.text.replace("version = '1.2.3'", "${realization}\nversion = '1.2.3'")
        final applicationYml = new File(projectDir, 'build/resources/main/application.yml')

        when: 'the resources are processed from a clean build, storing the configuration cache entry'
        final stored = executeTask('clean', ['processResources'])

        then:
        stored.output.contains('Configuration cache entry stored')
        applicationYml.text.contains("version: '1.2.3'")

        when: 'they are processed again from a clean build, reusing the entry'
        final reused = executeTask('clean', ['processResources'])

        then:
        reused.output.contains('Configuration cache entry reused')
        applicationYml.text.contains("version: '1.2.3'")
    }

    def "processResources writes the new version after it changed, #cache"() {
        given:
        final projectDir = setupTestResourceProject('process-resources-tokens').projectDir
        executeTask('processResources', cacheArguments)

        when: 'the version changes'
        final buildFile = new File(projectDir, 'build.gradle')
        buildFile.text = buildFile.text.replace("version = '1.2.3'", "version = '1.2.4'")
        executeTask('processResources', cacheArguments)

        then:
        new File(projectDir, 'build/resources/main/application.yml').text.contains("version: '1.2.4'")

        where:
        cacheArguments << CACHE_ARGUMENTS
        cache = cacheArguments ? 'without the configuration cache' : 'with the configuration cache'
    }

    def "processResources escapes the non-ASCII characters of a token value in a properties file"() {
        given: 'a version with a non-ASCII character, which native2ascii escapes'
        final projectDir = setupTestResourceProject('process-resources-tokens').projectDir
        final buildFile = new File(projectDir, 'build.gradle')
        final buildScript = buildFile.getText(StandardCharsets.UTF_8.name())
            .replace("version = '1.2.3'", "version = '1.2.3-Malm\u00f6'")
        buildFile.setText(buildScript + '''
            grails {
                native2ascii = true
            }
        ''', StandardCharsets.UTF_8.name())

        and: 'a properties file with the version token'
        new File(projectDir, 'grails-app/conf/tokens.properties').text = 'app.version=@info.app.version@\n'

        when:
        executeTask('processResources')

        then: 'the version replaces the token, and its non-ASCII character is escaped'
        new File(projectDir, 'build/resources/main/tokens.properties').text == 'app.version=1.2.3-Malm\\u00f6\n'
    }
}
