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

import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import spock.lang.Specification
import spock.lang.TempDir

class BundledLicensesTaskSpec extends Specification {

    private static final String SEPARATOR = '-' * 74

    @TempDir
    File projectDir

    void setup() {
        publishModule('org.example', 'apache-licensed', 'Apache-2.0')
        publishModule('org.example', 'mit-with-license-file', 'MIT', 'META-INF/LICENSE.txt')
        publishModule('org.example', 'mit-with-empty-license-file', 'MIT', 'META-INF/LICENSE', ' \n')
        publishModule('org.example', 'mit-with-bundled-license-only', 'MIT', 'META-INF/licenses/asm-license.txt')
        publishModule('org.example', 'mit-with-third-party-licenses-only', 'MIT', 'META-INF/THIRD-PARTY-LICENSES.txt')
        publishModule('org.example', 'bsd-without-license-file', 'BSD-3-Clause')
        publishModule('org.example', 'unlicensed', null)
        publishModule('org.bsd', 'first', 'BSD-3-Clause')
        publishModule('org.bsd', 'second', 'BSD-3-Clause')
        publishModule('org.bsd', 'with-license-file', 'BSD-3-Clause', 'LICENSE')
    }

    void 'the bundled components under other licenses are listed, followed by the license texts their jars lack'() {
        given: 'a project that bundles a component under each kind of license, and one of its own subprojects'
        writeBuild([
                'org.example:apache-licensed:1.0',
                'org.example:mit-with-license-file:1.0',
                'org.example:bsd-without-license-file:1.0',
        ], [
                'org.example:bsd-without-license-file:1.0': 'Copyright (c) 2026 Example\n\nThe BSD text.\n',
        ], true)

        when: 'the licenses of the bundled components are written'
        build('bundledLicenses')

        then: 'they name the components that are not under the Apache License, and add the text the BSD one lacks'
        new File(projectDir, 'build/bundled-licenses/LICENSE').text == """\
            |$SEPARATOR
            |
            |This product bundles the following components, which are licensed under the
            |licenses named here and not under the Apache License, Version 2.0. Their
            |license texts are part of this file.
            |
            |    org.example:bsd-without-license-file 1.0 (BSD-3-Clause)
            |    org.example:mit-with-license-file 1.0 (MIT)
            |
            |$SEPARATOR
            |
            |License of org.example:bsd-without-license-file 1.0:
            |
            |Copyright (c) 2026 Example
            |
            |The BSD text.
            |""".stripMargin()
    }

    void 'a license text given for a group and version is added once for its components whose jars carry none'() {
        given: 'a project that bundles three components of one group, one of them with a license file'
        writeBuild([
                'org.bsd:first:1.0',
                'org.bsd:second:1.0',
                'org.bsd:with-license-file:1.0',
        ], [
                'org.bsd:1.0': 'The BSD text of the group.',
        ])

        when: 'the licenses of the bundled components are written'
        build('bundledLicenses')

        then: 'the text of the group follows the list once, for the two components without a license file'
        new File(projectDir, 'build/bundled-licenses/LICENSE').text.endsWith("""\
            |    org.bsd:first 1.0 (BSD-3-Clause)
            |    org.bsd:second 1.0 (BSD-3-Clause)
            |    org.bsd:with-license-file 1.0 (BSD-3-Clause)
            |
            |$SEPARATOR
            |
            |License of org.bsd:first 1.0, org.bsd:second 1.0:
            |
            |The BSD text of the group.
            |""".stripMargin())
    }

    void 'nothing is written when every bundled component is licensed under the Apache License'() {
        given: 'a project that only bundles a component under the Apache License'
        writeBuild(['org.example:apache-licensed:1.0'], [:])

        when: 'the licenses of the bundled components are written'
        build('bundledLicenses')

        then: 'the file is empty'
        new File(projectDir, 'build/bundled-licenses/LICENSE').text == ''
    }

    void 'the build fails when #problem'() {
        given: 'a project that bundles the components'
        writeBuild(dependencies, licenseTexts)

        when: 'the licenses of the bundled components are written'
        final result = buildAndFail('bundledLicenses')

        then: 'the failure says what is missing or not needed'
        result.output.contains(message)

        where:
        problem                                                        | dependencies                                   | licenseTexts                                                                     || message
        'a component without a license file has no license text'      | ['org.example:bsd-without-license-file:1.0']   | [:]                                                                              || 'org.example:bsd-without-license-file 1.0 is licensed under BSD-3-Clause, but its jar carries no license file of its own and no license text is given for org.example:bsd-without-license-file:1.0.'
        'the license file of a component is blank'                    | ['org.example:mit-with-empty-license-file:1.0'] | [:]                                                                             || 'org.example:mit-with-empty-license-file 1.0 is licensed under MIT, but its jar carries no license file of its own and no license text is given for org.example:mit-with-empty-license-file:1.0.'
        'a jar carries only the license of what it bundles'           | ['org.example:mit-with-bundled-license-only:1.0'] | [:]                                                                           || 'org.example:mit-with-bundled-license-only 1.0 is licensed under MIT, but its jar carries no license file of its own and no license text is given for org.example:mit-with-bundled-license-only:1.0.'
        'a jar carries only a file of third-party licenses'           | ['org.example:mit-with-third-party-licenses-only:1.0'] | [:]                                                                      || 'org.example:mit-with-third-party-licenses-only 1.0 is licensed under MIT, but its jar carries no license file of its own and no license text is given for org.example:mit-with-third-party-licenses-only:1.0.'
        'a license text is blank'                                      | ['org.example:bsd-without-license-file:1.0']   | ['org.example:bsd-without-license-file:1.0': ' \n ']                             || 'The license text given for org.example:bsd-without-license-file:1.0 is blank.'
        'the SBOM gives a bundled component no license'                | ['org.example:unlicensed:1.0']                 | [:]                                                                              || 'The SBOM gives org.example:unlicensed 1.0 no license.'
        'a license text is given for a component with a license file'  | ['org.example:mit-with-license-file:1.0']      | ['org.example:mit-with-license-file:1.0': 'MIT']                                || 'A license text is given for org.example:mit-with-license-file:1.0, but no bundled component of it needs one'
        'a license text is given for a component under the Apache License' | ['org.example:apache-licensed:1.0']        | ['org.example:apache-licensed:1.0': 'Apache']                                   || 'A license text is given for org.example:apache-licensed:1.0, but no bundled component of it needs one'
        'a license text is given for a component that is not bundled' | ['org.example:apache-licensed:1.0']            | ['org.example:bsd-without-license-file:1.0': 'BSD']                             || 'A license text is given for org.example:bsd-without-license-file:1.0, but no bundled component of it needs one'
    }

    void 'the build fails when a component is bundled at another version than its license text is given for'() {
        given: 'a component without a license file at 2.0, and its license text given for 1.0'
        publishModule('org.example', 'bsd-without-license-file', 'BSD-3-Clause', null, null, '2.0')
        publishModule('org.bsd', 'first', 'BSD-3-Clause', null, null, '2.0')
        writeBuild([dependency], [(key): 'The BSD text of version 1.0.'])

        when: 'the licenses of the bundled components are written'
        final result = buildAndFail('bundledLicenses')

        then: 'the failure asks for a text at the new version, and names the text of the old one as not needed'
        result.output.contains("$component 2.0 is licensed under BSD-3-Clause, but its jar carries no license file " +
                "of its own and no license text is given for $component:2.0.")
        result.output.contains("A license text is given for $key, but no bundled component of it needs one: it is " +
                'not bundled at that version')

        where:
        dependency                                 | key                                        || component
        'org.example:bsd-without-license-file:2.0' | 'org.example:bsd-without-license-file:1.0' || 'org.example:bsd-without-license-file'
        'org.bsd:first:2.0'                        | 'org.bsd:1.0'                              || 'org.bsd:first'
    }

    void 'the build fails when a component is bundled that the SBOM does not list'() {
        given: 'a project that bundles a component that its runtime classpath, from which its SBOM is made, lacks'
        writeBuild(['org.example:apache-licensed:1.0'], [:], false, ['org.example:bsd-without-license-file:1.0'])

        when: 'the licenses of the bundled components are written'
        final result = buildAndFail('bundledLicenses')

        then: 'the failure names the component'
        result.output.contains('org.example:bsd-without-license-file 1.0 is bundled, but the SBOM does not list it.')
    }

    // bundled lists the components that are bundled when they are not those of the runtime classpath
    void 'the licenses are written again when the bundled jar is the same but belongs to another component'() {
        given: 'two components of different groups with the same jar, which the SBOM both lists'
        publishModule('org.first', 'same', 'MIT', 'META-INF/LICENSE')
        publishModule('org.second', 'same', 'MIT', 'META-INF/LICENSE')
        new File(projectDir, 'repo/org/second/same/1.0/same-1.0.jar').bytes =
                new File(projectDir, 'repo/org/first/same/1.0/same-1.0.jar').bytes
        final listed = ['org.first:same:1.0', 'org.second:same:1.0']

        and: 'the licenses written while the component of the first group is bundled'
        writeBuild(listed, [:], false, ['org.first:same:1.0'])
        build('bundledLicenses')

        when: 'the component of the second group is bundled instead'
        writeBuild(listed, [:], false, ['org.second:same:1.0'])
        final result = runner('bundledLicenses').build()

        then: 'the licenses are written again and name the component of the second group'
        result.task(':bundledLicenses').outcome == TaskOutcome.SUCCESS
        final licenses = new File(projectDir, 'build/bundled-licenses/LICENSE').text
        licenses.contains('    org.second:same 1.0 (MIT)\n')
        !licenses.contains('org.first')
    }

    private void writeBuild(List<String> dependencies, Map<String, String> licenseTexts, boolean withSubproject = false,
                            List<String> bundled = []) {
        new File(projectDir, 'settings.gradle').text = """\
            rootProject.name = 'cli'
            ${withSubproject ? "include 'helper'" : ''}
        """.stripIndent()
        new File(projectDir, 'gradle.properties').text = 'projectVersion=1.0.0'
        if (withSubproject) {
            new File(projectDir, 'helper').mkdirs()
            new File(projectDir, 'helper/build.gradle').text = "plugins { id 'java-library' }"
        }
        new File(projectDir, 'build.gradle').text = """\
            import org.apache.grails.buildsrc.BundledLicensesTask
            import org.cyclonedx.gradle.CyclonedxDirectTask

            plugins {
                id 'java'
                id 'org.apache.grails.buildsrc.sbom'
            }

            repositories {
                maven {
                    url = uri('repo')
                }
            }

            configurations {
                bundled
            }

            dependencies {
                ${dependencies.collect { "implementation '$it'" }.join('\n                ')}
                ${withSubproject ? "implementation project(':helper')" : ''}
                ${bundled.collect { "bundled '$it'" }.join('\n                ')}
            }

            tasks.register('bundledLicenses', BundledLicensesTask) {
                it.sbom = tasks.named('cyclonedxDirectBom', CyclonedxDirectTask).flatMap { it.jsonOutput }
                it.bundle(configurations.${bundled ? 'bundled' : 'runtimeClasspath'}.incoming.artifacts)
                ${licenseTexts.collect { key, text -> "it.licenseTexts.put('$key', '${text.replace('\n', '\\n')}')" }.join('\n                ')}
                it.outputFile = layout.buildDirectory.file('bundled-licenses/LICENSE')
            }
        """.stripIndent()
    }

    private void build(String task) {
        runner(task).build()
    }

    private BuildResult buildAndFail(String task) {
        runner(task).buildAndFail()
    }

    private GradleRunner runner(String task) {
        GradleRunner.create()
                .withProjectDir(projectDir)
                .withArguments(task, '--offline', '--stacktrace')
                .withPluginClasspath()
    }

    private void publishModule(String group, String name, String licenseName, String licenseFile = null,
                               String licenseFileText = "The license of $name", String version = '1.0') {
        final moduleDir = new File(projectDir, "repo/${group.replace('.', '/')}/$name/$version")
        moduleDir.mkdirs()
        final licenses = licenseName ? """
                <licenses>
                    <license>
                        <name>$licenseName</name>
                    </license>
                </licenses>""" : ''
        new File(moduleDir, "${name}-${version}.pom").text = """\
            <project xmlns="http://maven.apache.org/POM/4.0.0">
                <modelVersion>4.0.0</modelVersion>
                <groupId>$group</groupId>
                <artifactId>$name</artifactId>
                <version>$version</version>$licenses
            </project>
        """.stripIndent()
        new JarOutputStream(new FileOutputStream(new File(moduleDir, "${name}-${version}.jar"))).withCloseable { jar ->
            if (licenseFile) {
                jar.putNextEntry(new JarEntry(licenseFile))
                jar.write(licenseFileText.bytes)
                jar.closeEntry()
            }
        }
    }
}
