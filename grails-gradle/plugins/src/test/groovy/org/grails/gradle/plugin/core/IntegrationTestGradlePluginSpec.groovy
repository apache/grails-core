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
 * Tests that the test phases, such as the integration tests, read the configuration in {@code grails-app/conf} as the
 * application does when it runs.
 *
 * <p>The test phases have {@code grails-app/conf} as a resource directory of their own, which comes before the main
 * resources on their classpath. So their {@code processResources} tasks replace the {@code @info.app.*@} tokens in it,
 * as {@code processResources} does in the main resources. Otherwise the application would have the tokens as its
 * name, version and Grails version, and every plugin would log that it may not be compatible with the Grails version
 * of the application.</p>
 *
 * <p>The values of the tokens are read when the tasks run, so that a task realized before the build script sets the
 * version still gets it, in the main resources too. They are inputs of the tasks, so that they run again when the
 * version changes, and the files without tokens are copied unchanged. The files are read with the charset of the copy,
 * and the tokens are also replaced in the files that a convention of the build has filtered before, without running
 * its filter once more.</p>
 *
 * @see GrailsGradlePlugin#configureTestPhaseResources
 */
class IntegrationTestGradlePluginSpec extends GradleSpecification {

    def "the #phase phase reads application.yml with the tokens replaced"() {
        given:
        def projectDir = setupTestResourceProject('integration-test-resources').projectDir

        when:
        executeTask("process${phase.capitalize()}Resources")

        then:
        def applicationYml = new File(projectDir, "build/resources/${phase}/application.yml").text
        applicationYml.contains("name: 'integration-test-resources'")
        applicationYml.contains("version: '1.2.3'")
        applicationYml.contains("grailsVersion: '${PROJECT_VERSION}'")
        !applicationYml.contains('@info.app.')

        where:
        phase << ['integrationTest', 'functionalTest']
    }

    def "the #phase phase reads the new version after it changed"() {
        given:
        def projectDir = setupTestResourceProject('integration-test-resources').projectDir
        executeTask("process${phase.capitalize()}Resources", ['processResources'])

        when: 'the version changes'
        def buildFile = new File(projectDir, 'build.gradle')
        buildFile.text = buildFile.text.replace("version = '1.2.3'", "version = '1.2.4'")
        executeTask("process${phase.capitalize()}Resources", ['processResources'])

        then: 'the main resources and the resources of the phase have the new version'
        new File(projectDir, 'build/resources/main/application.yml').text.contains("version: '1.2.4'")
        new File(projectDir, "build/resources/${phase}/application.yml").text.contains("version: '1.2.4'")

        where:
        phase << ['integrationTest', 'functionalTest']
    }

    def "the resources get the version that build.gradle sets, with #realized realized before it"() {
        given: 'a build that realizes the tasks before it sets the version'
        final projectDir = setupTestResourceProject('integration-test-resources').projectDir
        final buildFile = new File(projectDir, 'build.gradle')
        buildFile.text = buildFile.text.replace("version = '1.2.3'", "${realization}\nversion = '1.2.3'")

        when:
        executeTask('processResources', ['processIntegrationTestResources'])

        then: 'the main resources and the resources of the integration tests have the version'
        new File(projectDir, 'build/resources/main/application.yml').text.contains("version: '1.2.3'")
        new File(projectDir, 'build/resources/integrationTest/application.yml').text.contains("version: '1.2.3'")

        where:
        realized                          | realization
        'no task'                         | ''
        'every ProcessResources task'     | 'tasks.withType(ProcessResources) { }'
        'processResources'                | "tasks.named('processResources').get()"
        'processIntegrationTestResources' | "tasks.named('processIntegrationTestResources').get()"
    }

    def "the #phase phase gets a file without tokens unchanged"() {
        given: 'a file in ISO-8859-1, which is not valid UTF-8'
        def projectDir = setupTestResourceProject('integration-test-resources').projectDir
        byte[] content = '<name>Malm\u00f6</name>'.getBytes(StandardCharsets.ISO_8859_1)
        new File(projectDir, 'grails-app/conf/latin1.xml').bytes = content

        when:
        executeTask("process${phase.capitalize()}Resources")

        then:
        new File(projectDir, "build/resources/${phase}/latin1.xml").bytes == content

        where:
        phase << ['integrationTest', 'functionalTest']
    }

    def "the #phase phase replaces the tokens in a file in the charset of the copy"() {
        given: 'a file in UTF-16, the charset of the copy'
        def projectDir = setupTestResourceProject('integration-test-resources').projectDir
        new File(projectDir, 'build.gradle') << """
            tasks.named('process${phase.capitalize()}Resources') {
                filteringCharset = 'UTF-16'
            }
        """
        new File(projectDir, 'grails-app/conf/utf16.xml').setText('<version>@info.app.version@</version>', 'UTF-16')

        when:
        executeTask("process${phase.capitalize()}Resources")

        then:
        new File(projectDir, "build/resources/${phase}/utf16.xml").getText('UTF-16') == '<version>1.2.3</version>'

        where:
        phase << ['integrationTest', 'functionalTest']
    }

    def "the #phase phase replaces the tokens after the filter of a convention, which runs once"() {
        given: 'a convention that numbers the lines of each file, configured before the Grails plugin is applied'
        def projectDir = setupTestResourceProject('integration-test-resources').projectDir
        new File(projectDir, 'settings.gradle') << '''
            gradle.beforeProject { project ->
                project.tasks.withType(ProcessResources).configureEach {
                    filesMatching('**/*.yml') {
                        int lines = 0
                        filter { String line -> "${++lines}: ${line}" }
                    }
                }
            }
        '''

        and: 'files that it numbers, with and without a token'
        new File(projectDir, 'grails-app/conf/token.yml').text = 'version: @info.app.version@\n'
        new File(projectDir, 'grails-app/conf/no-token.yml').text = 'a: 1\n'

        when:
        executeTask("process${phase.capitalize()}Resources")

        then: 'both filters change the file with a token'
        new File(projectDir, "build/resources/${phase}/token.yml").text == '1: version: 1.2.3\n'

        and: 'the file without a token is numbered once'
        new File(projectDir, "build/resources/${phase}/no-token.yml").text == '1: a: 1\n'

        where:
        phase << ['integrationTest', 'functionalTest']
    }

    def "the integration tests of a plugin get its spring/resources.groovy"() {
        given:
        def projectDir = setupTestResourceProject('integration-test-resources-plugin').projectDir

        when:
        executeTask('processIntegrationTestResources', ['processResources'])

        then: 'the main resources of a plugin leave it out'
        !new File(projectDir, 'build/resources/main/spring/resources.groovy').exists()

        and: 'the resources of its integration tests have it'
        new File(projectDir, 'build/resources/integrationTest/spring/resources.groovy').exists()
    }
}
