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

import org.gradle.testkit.runner.GradleRunner
import spock.lang.Specification
import spock.lang.TempDir

class PublishPluginSigningSpec extends Specification {

    @TempDir
    File projectDir

    void "a release build testing reproducibility says once that signing is disabled, and disables it in every project"() {
        given: 'a release build of two published projects, set up like the grails-core builds'
        new File(projectDir, '.asf.yaml').text = ''
        new File(projectDir, 'settings.gradle').text = '''
            rootProject.name = 'root'
            include 'one', 'two'
        '''
        new File(projectDir, 'gradle.properties').text = 'projectVersion=1.0.0'
        new File(projectDir, 'build.gradle').text = '''
            import org.gradle.plugins.signing.Sign

            plugins {
                id 'org.apache.grails.buildsrc.publish' apply false
            }

            version = projectVersion
            group = 'org.example'

            subprojects {
                version = projectVersion
                apply plugin: 'org.apache.grails.gradle.grails-publish'
            }

            gradle.projectsEvaluated {
                subprojects.each { subproject ->
                    subproject.tasks.withType(Sign).each { signTask ->
                        println("${signTask.path} enabled: ${signTask.enabled}")
                    }
                }
            }
        '''
        ['one', 'two'].each {
            new File(projectDir, it).mkdir()
            new File(projectDir, "${it}/build.gradle").text = '''
                plugins {
                    id 'java-library'
                    id 'org.apache.grails.buildsrc.publish'
                }
            '''
        }

        when: 'the build is configured to test reproducibility'
        final result = GradleRunner.create()
                .withProjectDir(projectDir)
                .withEnvironment(System.getenv() + [TEST_BUILD_REPRODUCIBLE: 'true'])
                .withArguments('help', '--offline', '--stacktrace')
                .withPluginClasspath()
                .build()

        then: 'it says once that signing is disabled'
        result.output.count('Signing is disabled for this build to test build reproducibility.') == 1

        and: 'signing is disabled in both projects'
        result.output.contains(':one:signMavenPublication enabled: false')
        result.output.contains(':two:signMavenPublication enabled: false')
    }
}
