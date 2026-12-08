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

import java.nio.file.Path

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * The container rows that need amd64 emulation read {@code -Dgrails.test.amd64.emulation=true} in the test JVM, but the flag is set in the
 * Gradle JVM only. Each shared Hibernate test configuration therefore gives it to the {@code Test} tasks. The configurations are applied
 * here to a small project, and the property of its {@code test} task is read, for the flag set, unset, and after the configuration cache
 * was reused.
 */
class HibernateTestConfigAmd64FlagSpec extends Specification {

    private static final String PROPERTY = 'grails.test.amd64.emulation'

    @TempDir
    Path projectDir

    private static File sharedConfiguration(String name) {
        File directory = new File('.').canonicalFile
        while (directory != null && !new File(directory, "gradle/${name}").exists()) {
            directory = directory.parentFile
        }
        assert directory != null: "gradle/${name} is not above ${new File('.').canonicalPath}"
        new File(directory, "gradle/${name}")
    }

    private void project(String configuration) {
        projectDir.resolve('settings.gradle').toFile().text = "rootProject.name = 'fixture'\n"
        projectDir.resolve('build.gradle').toFile().text = """
            plugins {
                id 'java'
            }
            ext {
                isCiBuild = false
                doNotCacheTests = false
                // the forks and heap that the root build gives the shared scripts, read by the scripts of some branches
                configuredTestParallel = 1
                testForkHeapMb = 768
            }
            apply from: '${sharedConfiguration(configuration).absolutePath.replace('\\', '/')}'

            // the property of the test task, read once the shared script has configured it, and kept as a plain string for the cache
            String flag = tasks.named('test', Test).get().systemProperties['${PROPERTY}']
            tasks.register('showFlag') {
                doLast {
                    println "FLAG=" + flag
                }
            }
        """
    }

    private BuildResult run(String... arguments) {
        GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(['showFlag', '--configuration-cache', '--console=plain'] + (arguments as List))
                .build()
    }

    @Unroll
    void 'the test task of #configuration has the flag the command line sets'() {
        given:
        project(configuration)

        expect:
        run("-D${PROPERTY}=${value}").output.contains("FLAG=${value}")

        where:
        [configuration, value] << [['hibernate5-test-config.gradle', 'hibernate7-test-config.gradle'], ['true', 'false']].combinations()
    }

    @Unroll
    void 'the test task of #configuration has no flag when the command line sets none'() {
        given:
        project(configuration)

        expect:
        run().output.contains('FLAG=null')

        where:
        configuration << ['hibernate5-test-config.gradle', 'hibernate7-test-config.gradle']
    }

    @Unroll
    void 'the flag of #configuration is the same after the configuration cache is reused, and a changed flag is not read from it'() {
        given:
        project(configuration)

        when: 'the same command runs twice'
        BuildResult first = run("-D${PROPERTY}=true")
        BuildResult second = run("-D${PROPERTY}=true")

        then: 'the second run reuses the cache and the test task has the same value'
        first.output.contains('FLAG=true')
        second.output.contains('Reusing configuration cache')
        second.output.contains('FLAG=true')

        when: 'the flag changes, and then is left out'
        BuildResult changed = run("-D${PROPERTY}=false")
        BuildResult unset = run()

        then: 'the cache is calculated again, and the value follows the command line'
        !changed.output.contains('Reusing configuration cache')
        changed.output.contains('FLAG=false')
        !unset.output.contains('Reusing configuration cache')
        unset.output.contains('FLAG=null')

        where:
        configuration << ['hibernate5-test-config.gradle', 'hibernate7-test-config.gradle']
    }
}
