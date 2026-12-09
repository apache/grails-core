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

import java.nio.charset.StandardCharsets
import java.nio.file.Path

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir

/**
 * Applies the root build's shared test scripts, {@code gradle/test-config.gradle} and
 * {@code gradle/hibernate7-test-config.gradle}, to a fixture build and checks the
 * {@code postgresContainerVersion} system property every {@code Test} task receives.
 */
class SharedTestConfigSpec extends Specification {

    private static final String MARKER = 'POSTGRES_CONTAINER_VERSION'
    private static final List<String> MODULES = [':core-module', ':hibernate7-module']
    private static final List<String> TEST_TASKS = ['integrationTest', 'test', 'testCli']

    @Shared
    File repositoryRoot = findRepositoryRoot()

    @Shared
    String defaultVersion = readDefaultVersion()

    @TempDir
    Path testProjectDir

    def setup() {
        writeFixture("postgresContainerVersion=${defaultVersion}\n")
    }

    def "every Test task receives the default from gradle.properties"() {
        when:
        BuildResult result = run()

        then:
        defaultVersion
        everyTestTaskReceives(result, defaultVersion)

        when: 'the same build runs again'
        BuildResult reused = run()

        then: 'the value captured while configuring is reused with the configuration cache entry'
        reused.output.contains('Configuration cache entry reused')
        everyTestTaskReceives(reused, defaultVersion)
    }

    def "a command-line -P override reaches every Test task"() {
        when:
        BuildResult result = run('-PpostgresContainerVersion=17-alpine')

        then:
        everyTestTaskReceives(result, '17-alpine')
    }

    def "a local.properties override reaches every Test task, and a change to it is not served from the cache"() {
        given:
        file('local.properties').text = 'postgresContainerVersion=15-alpine\n'

        when:
        BuildResult result = run()

        then:
        everyTestTaskReceives(result, '15-alpine')

        when:
        file('local.properties').text = 'postgresContainerVersion=14-alpine\n'
        BuildResult changed = run()

        then:
        !changed.output.contains('Configuration cache entry reused')
        everyTestTaskReceives(changed, '14-alpine')
    }

    def "a local.properties override wins over a command-line -P override, as for every shared property"() {
        given:
        file('local.properties').text = 'postgresContainerVersion=15-alpine\n'

        when:
        BuildResult result = run('-PpostgresContainerVersion=17-alpine')

        then:
        everyTestTaskReceives(result, '15-alpine')
    }

    def "a build without the property fails while configuring and names it"() {
        given:
        writeFixture('')

        when:
        BuildResult result = runner().buildAndFail()

        then:
        result.output.contains('The postgresContainerVersion property is missing or blank')
    }

    private boolean everyTestTaskReceives(BuildResult result, String version) {
        String expected = TEST_TASKS.collect { "${it}=${version}" }.join(', ')
        MODULES.each { String module ->
            assert result.output.readLines().contains("${MARKER} ${module} ${expected}".toString())
        }
        true
    }

    private BuildResult run(String... arguments) {
        runner(arguments).build()
    }

    private GradleRunner runner(String... arguments) {
        GradleRunner.create()
                .withProjectDir(testProjectDir.toFile())
                .withArguments(['printPostgresContainerVersion'] + (arguments as List) +
                        ['--stacktrace', '--configuration-cache', '--configuration-cache-problems=fail'])
                .withPluginClasspath()
    }

    private void writeFixture(String gradleProperties) {
        file('.asf.yaml').text = ''
        file('gradle.properties').text = gradleProperties
        file('settings.gradle').text = """
            rootProject.name = 'shared-test-config-fixture'
            include 'grails-test-listener', 'core-module', 'hibernate7-module'
        """
        // the extra properties the root build.gradle defines and the shared scripts read
        file('build.gradle').text = """
            ext {
                isCiBuild = false
                doNotCacheTests = false
                configuredTestParallel = 1
                testForkHeapMb = 1024
            }
        """
        file('grails-test-listener/build.gradle').text = """
            plugins {
                id 'java'
            }
        """
        file('core-module/build.gradle').text = moduleBuildScript('gradle/test-config.gradle')
        file('hibernate7-module/build.gradle').text = moduleBuildScript('gradle/hibernate7-test-config.gradle')
    }

    /**
     * A module like the ones that run the Postgres specs: the properties plugin, a Test task registered
     * before the shared script is applied (as grails-plugin-cli registers testCli) and one registered after it.
     */
    private String moduleBuildScript(String sharedScript) {
        String scriptPath = new File(repositoryRoot, sharedScript).absolutePath.replace('\\', '/')
        """
            plugins {
                id 'java'
                id 'org.apache.grails.buildsrc.properties'
            }

            tasks.register('testCli', Test)

            apply from: '${scriptPath}'

            tasks.register('integrationTest', Test)

            String projectPath = project.path
            TaskCollection<Test> testTasks = tasks.withType(Test)
            Provider<String> versions = providers.provider {
                testTasks.sort { it.name }.collect { Test task ->
                    "\${task.name}=\${task.systemProperties['postgresContainerVersion']}"
                }.join(', ')
            }
            tasks.register('printPostgresContainerVersion') {
                doLast {
                    println("${MARKER} \${projectPath} \${versions.get()}")
                }
            }
        """
    }

    private File file(String path) {
        File file = testProjectDir.resolve(path).toFile()
        file.parentFile.mkdirs()
        file
    }

    private String readDefaultVersion() {
        Properties properties = new Properties()
        new File(repositoryRoot, 'gradle.properties').withReader(StandardCharsets.UTF_8.name()) {
            properties.load(it)
        }
        properties.getProperty('postgresContainerVersion')
    }

    private static File findRepositoryRoot() {
        File directory = new File('.').canonicalFile
        while (directory != null) {
            if (new File(directory, '.asf.yaml').isFile()) {
                return directory
            }
            directory = directory.parentFile
        }
        throw new IllegalStateException("Unable to locate repository root containing .asf.yaml from ${new File('.').canonicalPath}")
    }
}
