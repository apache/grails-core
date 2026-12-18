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

import java.nio.file.Files
import java.nio.file.Path

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * The container rows that need amd64 emulation read {@code -Dgrails.test.amd64.emulation=true} in the test JVM, but the flag is set in the
 * Gradle JVM only. Each shared Hibernate test configuration therefore gives it to its {@code Test} tasks. The configurations are staged as
 * test resources from the scripts of {@code gradle/}, applied to a small project, and a test in that project writes the value its forked
 * worker sees, for the flag set, unset, changed and removed, and after the configuration cache was reused.
 */
class HibernateTestConfigAmd64FlagSpec extends Specification {

    private static final String PROPERTY = 'grails.test.amd64.emulation'

    @TempDir
    Path projectDir

    private void project(String configuration) {
        URL staged = HibernateTestConfigAmd64FlagSpec.getResource("/shared-test-configurations/${configuration}")
        assert staged != null: "${configuration} is not staged as a test resource: processTestResources copies it from gradle/"
        String script = staged.text
        projectDir.resolve('shared-test-config.gradle').toFile().text = script
        projectDir.resolve('settings.gradle').toFile().text = "rootProject.name = 'fixture'\n"
        projectDir.resolve('build.gradle').toFile().text = """
            plugins {
                id 'java'
            }
            repositories {
                // the worker test needs the JUnit launcher, so this spec needs access to Maven Central, as the build itself does
                mavenCentral()
            }
            ext {
                isCiBuild = false
                doNotCacheTests = true
                postgresContainerVersion = '${System.getProperty('fixture.postgresContainerVersion')}'
                // the forks and heap that the root build gives the shared scripts, read by the scripts of some branches
                configuredTestParallel = 1
                testForkHeapMb = 768
            }
            dependencies {
                // the versions of the launcher and byte-buddy that the shared scripts leave out come from the Spring Boot BOM, and the one of objenesis from the build
                testImplementation platform('org.springframework.boot:spring-boot-dependencies:${System.getProperty('fixture.spring-boot.version')}')
                testImplementation 'org.junit.jupiter:junit-jupiter'
                constraints {
                    testRuntimeOnly 'org.objenesis:objenesis:${System.getProperty('fixture.objenesis.version')}'
                }
            }
            apply from: 'shared-test-config.gradle'
        """
        Path tests = Files.createDirectories(projectDir.resolve('src/test/java'))
        tests.resolve('FlagTest.java').toFile().text = """
            import java.nio.file.Files;
            import java.nio.file.Path;

            import org.junit.jupiter.api.Test;

            class FlagTest {
                @Test
                void writesTheFlagOfItsWorker() throws Exception {
                    Files.writeString(Path.of(System.getProperty("user.dir"), "flag.txt"), String.valueOf(System.getProperty("${PROPERTY}")));
                }
            }
        """
    }

    private BuildResult run(String... arguments) {
        projectDir.resolve('flag.txt').toFile().delete()
        GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(['test', '--rerun', '--configuration-cache', '--console=plain'] + (arguments as List))
                .build()
    }

    private String workerFlag() {
        projectDir.resolve('flag.txt').toFile().text
    }

    @Unroll
    void 'the test worker of #configuration sees the flag the command line sets: #value'() {
        given:
        project(configuration)

        when:
        BuildResult result = run("-D${PROPERTY}=${value}")

        then:
        result.task(':test').outcome == TaskOutcome.SUCCESS
        workerFlag() == value

        where:
        [configuration, value] << [['hibernate5-test-config.gradle', 'hibernate7-test-config.gradle'], ['true', 'false']].combinations()
    }

    @Unroll
    void 'the test worker of #configuration sees no flag when the command line sets none'() {
        given:
        project(configuration)

        when:
        BuildResult result = run()

        then:
        result.task(':test').outcome == TaskOutcome.SUCCESS
        workerFlag() == 'null'

        where:
        configuration << ['hibernate5-test-config.gradle', 'hibernate7-test-config.gradle']
    }

    @Unroll
    void 'the worker of #configuration sees the same flag after the configuration cache is reused, and a changed or removed flag is not read from it'() {
        given:
        project(configuration)

        when: 'the same command runs twice, and the tests run again each time'
        BuildResult first = run("-D${PROPERTY}=true")
        String afterFirst = workerFlag()
        BuildResult second = run("-D${PROPERTY}=true")

        then: 'the second run reuses the cache, runs the test task, and its worker has the same value'
        first.task(':test').outcome == TaskOutcome.SUCCESS
        afterFirst == 'true'
        second.output.contains('Reusing configuration cache')
        second.task(':test').outcome == TaskOutcome.SUCCESS
        workerFlag() == 'true'

        when: 'the flag changes, and then is left out'
        BuildResult changed = run("-D${PROPERTY}=false")
        String afterChange = workerFlag()
        BuildResult unset = run()

        then: 'the cache is calculated again, and the worker follows the command line'
        !changed.output.contains('Reusing configuration cache')
        changed.task(':test').outcome == TaskOutcome.SUCCESS
        afterChange == 'false'
        !unset.output.contains('Reusing configuration cache')
        unset.task(':test').outcome == TaskOutcome.SUCCESS
        workerFlag() == 'null'

        where:
        configuration << ['hibernate5-test-config.gradle', 'hibernate7-test-config.gradle']
    }
}
