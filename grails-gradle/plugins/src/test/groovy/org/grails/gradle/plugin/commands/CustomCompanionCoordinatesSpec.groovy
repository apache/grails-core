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
package org.grails.gradle.plugin.commands

import java.util.jar.JarFile

import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper

import org.gradle.testkit.runner.BuildResult
import spock.lang.Unroll

/**
 * A plugin whose companions have coordinates of its own choosing ({@code cliArtifact { artifactId = ...;
 * standaloneArtifactId = ... }}) publishes each under that coordinate, and the companion {@code -cli} names
 * the companion {@code -cli-standalone} by the coordinate it is published under, in the POM and in the
 * module metadata: a build of its own that depends on the published {@code -cli} gets the standalone tools
 * with it, whether it reads the module metadata or the POM alone, and an application of a build of its own
 * that depends on the published plugin gets each companion in the scope of its kind.
 */
class CustomCompanionCoordinatesSpec extends CommandProjectSpecification {

    private static final String REPOSITORY = 'build/test-repo/org/example/test'

    @Unroll
    def "a -cli published as #cli depends on the -cli-standalone published as #standalone, and a build of its own resolves it"() {
        given:
        setupCompanions()
        new File(projectDir, 'my-plugin/build.gradle') << "\ncliArtifact {\n${declared}\n}\n"

        when: 'the plugin is published'
        executeTask(':my-plugin:publishAllPublicationsToTestCaseMavenRepoRepository')

        then: 'each companion is published under its coordinate, and the plugin names both'
        new File(projectDir, "${REPOSITORY}/${cli}").directory
        new File(projectDir, "${REPOSITORY}/${standalone}").directory
        !new File(projectDir, "${REPOSITORY}/my-plugin-cli-standalone").directory || standalone == 'my-plugin-cli-standalone'
        manifest() == ['Grails-Cli-Artifact': "org.example.test:${cli}".toString(),
                       'Grails-Cli-Standalone-Artifact': "org.example.test:${standalone}".toString()]

        and: 'the POM of -cli names -cli-standalone by the coordinate it is published under'
        pomDependencies(cli) == ['org.apache.grails:grails-core-cli:0.0.1-test', "org.example.test:${standalone}:1.0.0-SNAPSHOT".toString(),
                                 'org.example.test:my-plugin:1.0.0-SNAPSHOT'].sort()

        and: 'so does its module metadata, without a capability, which a consumer could not resolve'
        moduleDependencies(cli) == ['org.apache.grails:grails-core-cli:0.0.1-test', "org.example.test:${standalone}:1.0.0-SNAPSHOT".toString(),
                                    'org.example.test:my-plugin:1.0.0-SNAPSHOT'].sort()
        moduleRequestsNoCapability(cli)

        when: 'a build of its own depends on the published -cli, reading the module metadata, and reading the POM alone, and an application of it on the plugin'
        BuildResult result = resolveFromBuildOfItsOwn(cli)

        then: 'both resolve the two companions, the plugin and the tool API'
        List<String> expected = ["${cli}-1.0.0-SNAPSHOT.jar", "${standalone}-1.0.0-SNAPSHOT.jar", 'grails-core-cli-0.0.1-test.jar',
                                 'my-plugin-1.0.0-SNAPSHOT.jar'].collect { it.toString() }.sort()
        line(result, 'MODULE_METADATA') == expected
        // read from the POM alone, a snapshot jar keeps the name of its time stamp
        line(result, 'POM').collect { String name -> name.replaceAll(/-\d{8}\.\d{6}-\d+\.jar$/, '-SNAPSHOT.jar') }.sort() == expected

        and: 'the application has each companion in the scope of its kind, by the coordinate the plugin names'
        line(result, 'STANDALONE_CLASSPATH') == ["${standalone}-1.0.0-SNAPSHOT.jar", 'grails-core-cli-0.0.1-test.jar'].collect { it.toString() }.sort()
        line(result, 'CLASSPATH') == (expected + 'grails-console-0.0.1-test.jar').sort()
        line(result, 'RUNTIME') == ['my-plugin-1.0.0-SNAPSHOT.jar']

        where:
        declared                                                         | cli             | standalone
        ''                                                               | 'my-plugin-cli' | 'my-plugin-cli-standalone'
        "standaloneArtifactId = 'acme-files'"                            | 'my-plugin-cli' | 'acme-files'
        "artifactId = 'acme-tools'"                                      | 'acme-tools'    | 'my-plugin-cli-standalone'
        "artifactId = 'acme-tools'\nstandaloneArtifactId = 'acme-files'" | 'acme-tools'    | 'acme-files'
    }

    def "an application of the same build gets the companions of their coordinates, and the tools of src/cli compile against the standalone ones"() {
        given:
        setupCompanions()
        new File(projectDir, 'my-plugin/build.gradle') << "\ncliArtifact {\nartifactId = 'acme-tools'\nstandaloneArtifactId = 'acme-files'\n}\n"

        when:
        BuildResult result = executeTask(':app:inspectScopes', [':app:inspectClasspaths'])

        then: 'each companion is required by the capability of its coordinate'
        result.output.contains('grailsCli: project :my-plugin org.example.test:acme-tools')
        result.output.contains('grailsCliStandalone: project :my-plugin org.example.test:acme-files')

        and: 'the class paths of the tools have the companions, which the tools of src/cli compiled against'
        line(result, 'STANDALONE_CLASSPATH') == ['acme-files-1.0.0-SNAPSHOT.jar', 'grails-core-cli-0.0.1-test.jar']
        line(result, 'CLASSPATH') == ['acme-files-1.0.0-SNAPSHOT.jar', 'acme-tools-1.0.0-SNAPSHOT.jar', 'grails-console-0.0.1-test.jar',
                                      'grails-core-cli-0.0.1-test.jar', 'my-plugin-1.0.0-SNAPSHOT.jar']
        line(result, 'RUNTIME') == ['my-plugin-1.0.0-SNAPSHOT.jar']
    }

    private void setupCompanions() {
        runner = setupTestResourceProject('tool-companions')
        projectDir = runner.projectDir
        publish('org.apache.grails', 'grails-core-cli', GRAILS_VERSION, [:])
        publish('org.apache.grails', 'grails-console', GRAILS_VERSION, [:])
    }

    // a build with settings of its own beside the build of the plugin, which knows only the repositories: two
    // projects that depend on the -cli, one reading the module metadata and one the POM alone, and an application
    // that depends on the plugin, which the Grails Gradle plugin gives the companions the plugin names
    private BuildResult resolveFromBuildOfItsOwn(String cli) {
        File build = new File(projectDir, 'build-of-its-own')
        projectFile('build-of-its-own/settings.gradle', """\
            rootProject.name = 'build-of-its-own'
            include 'module-metadata', 'pom', 'application'
            """.stripIndent())
        // the version of the tool API the Grails Gradle plugin adds, as the build of the plugin has it
        projectFile('build-of-its-own/gradle.properties', "grailsVersion=${GRAILS_VERSION}\n")
        projectFile('build-of-its-own/application/build.gradle', """\
            plugins {
                id 'java'
                id 'org.apache.grails.gradle.grails-cli'
            }
            repositories {
                maven {
                    url = '${new File(projectDir, 'build/test-repo').toURI()}'
                }
                maven {
                    url = '${new File(projectDir, 'maven-repo').toURI()}'
                }
            }
            dependencies {
                implementation 'org.example.test:my-plugin:1.0.0-SNAPSHOT'
            }
            apply from: '${new File(projectDir, 'inspect.gradle').toURI()}'
            """.stripIndent())
        Map<String, String> repositories = [
                'module-metadata': '',
                'pom'            : 'metadataSources { mavenPom(); artifact(); ignoreGradleMetadataRedirection() }',
        ]
        repositories.each { String name, String metadataSources ->
            projectFile("build-of-its-own/${name}/build.gradle", """\
                plugins {
                    id 'java'
                }
                repositories {
                    maven {
                        url = '${new File(projectDir, 'build/test-repo').toURI()}'
                        ${metadataSources}
                    }
                    maven {
                        url = '${new File(projectDir, 'maven-repo').toURI()}'
                    }
                }
                dependencies {
                    implementation 'org.example.test:${cli}:1.0.0-SNAPSHOT'
                }
                tasks.register('resolveTools') {
                    def files = configurations.runtimeClasspath.incoming.files
                    doLast {
                        println "${name == 'pom' ? 'POM' : 'MODULE_METADATA'}=\${files.files*.name.sort().join(',')}"
                    }
                }
                """.stripIndent())
        }
        runner.withProjectDir(build)
        executeTask('resolveTools', [':application:inspectClasspaths'])
    }

    private static List<String> line(BuildResult result, String label) {
        String found = result.output.readLines().find { String line -> line.startsWith("${label}=") }
        assert found != null : "no line ${label}"
        String value = found.substring(label.length() + 1)
        value ? value.split(',').toList() : []
    }

    private File published(String artifact, String extension) {
        // a snapshot is published under a time stamp: the latest one of the ending
        File directory = new File(projectDir, "${REPOSITORY}/${artifact}/1.0.0-SNAPSHOT")
        File[] files = directory.listFiles({ File file -> file.name.startsWith("${artifact}-1.0.0-") && file.name.endsWith(extension) } as FileFilter)
        assert files : "no ${extension} was published in ${directory}"
        files.sort { it.name }.last()
    }

    private Map<String, String> manifest() {
        new JarFile(published('my-plugin', '.jar')).withCloseable { JarFile jar ->
            jar.manifest.mainAttributes.findAll { it.key.toString().startsWith('Grails-') }
                    .collectEntries { [(it.key.toString()): it.value.toString()] } as Map<String, String>
        }
    }

    private List<String> pomDependencies(String artifact) {
        def pom = new XmlSlurper().parse(published(artifact, '.pom'))
        pom.dependencies.dependency.collect { "${it.groupId}:${it.artifactId}:${it.version}".toString() }.unique().sort()
    }

    private List<String> moduleDependencies(String artifact) {
        Map module = (Map) new JsonSlurper().parse(published(artifact, '.module'))
        ((List<Map>) module.variants).collectMany { Map variant -> (List<Map>) (variant.dependencies ?: []) }
                .collect { Map dependency -> "${dependency.group}:${dependency.module}:${((Map) dependency.version)?.requires}".toString() }.unique().sort()
    }

    private boolean moduleRequestsNoCapability(String artifact) {
        Map module = (Map) new JsonSlurper().parse(published(artifact, '.module'))
        ((List<Map>) module.variants).every { Map variant -> ((List<Map>) (variant.dependencies ?: [])).every { Map dependency -> !dependency.requestedCapabilities } }
    }
}
