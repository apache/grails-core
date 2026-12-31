/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package grails.doc.dropdown

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

class CreateReleaseDropDownTaskSpec extends Specification {

    private static final String TAGS = '''\
        v6.2.0
        v7.0.0
        v7.1.0-M2
        v4.0.0
        v7.0.1
        v7.1.0-RC1
        v1.0
        v1.0.RC1
        v1.0.RC2
        v1.3RC1
        v3.0.0.M1
        v3.0.0.BUILD-SNAPSHOT
        v7.1.0.RC1
        release-notes
        v7.0.2
        '''.stripIndent()

    @TempDir
    File projectDir

    void 'the released versions are listed from the newest to the oldest, with the version of the page selected'() {
        given:
        writeProject('7.0.2', "it.minimumVersion = '5.0.0'")

        when:
        run('dropdown')

        then:
        options() == [
                '<option value=\'https://example.org/docs/snapshot/guide/single.html\'>SNAPSHOT</option>',
                '<option value=\'https://example.org/docs/7.1.0-RC1/guide/single.html\'>7.1.0-RC1</option>',
                '<option value=\'https://example.org/docs/7.1.0-M2/guide/single.html\'>7.1.0-M2</option>',
                '<option selected=\'selected\' value=\'https://example.org/docs/7.0.2/guide/single.html\'>7.0.2</option>',
                '<option value=\'https://example.org/docs/7.0.1/guide/single.html\'>7.0.1</option>',
                '<option value=\'https://example.org/docs/7.0.0/guide/single.html\'>7.0.0</option>',
                '<option value=\'https://example.org/docs/6.2.0/guide/single.html\'>6.2.0</option>',
        ]
    }

    void 'every version of three numbers is listed when there is no minimum version, and no other tag'() {
        given:
        writeProject('7.0.2', '')

        when:
        run('dropdown')

        then:
        options()*.find(/>([^<]+)</) { String match, String version -> version } == [
                'SNAPSHOT', '7.1.0-RC1', '7.1.0-M2', '7.0.2', '7.0.1', '7.0.0', '6.2.0', '4.0.0',
                '3.0.0.BUILD-SNAPSHOT', '3.0.0.M1'
        ]
    }

    void 'the documentation of a snapshot is published under the snapshot path'() {
        given:
        writeProject('7.2.0-SNAPSHOT', "it.minimumVersion = '7.0.2'")

        when:
        run('dropdown')

        then:
        options() == [
                '<option selected=\'selected\' value=\'https://example.org/docs/snapshot/guide/single.html\'>SNAPSHOT</option>',
                '<option selected=\'selected\' value=\'https://example.org/docs/snapshot/guide/single.html\'>7.2.0-SNAPSHOT</option>',
                '<option value=\'https://example.org/docs/7.1.0-RC1/guide/single.html\'>7.1.0-RC1</option>',
                '<option value=\'https://example.org/docs/7.1.0-M2/guide/single.html\'>7.1.0-M2</option>',
                '<option value=\'https://example.org/docs/7.0.2/guide/single.html\'>7.0.2</option>',
        ]
    }

    void 'a snapshot is listed below the milestones and release candidates of its version'() {
        given:
        writeProject('7.1.0-SNAPSHOT', "it.minimumVersion = '7.0.2'")

        when:
        run('dropdown')

        then:
        options()*.find(/>([^<]+)</) { String match, String version -> version } == [
                'SNAPSHOT', '7.1.0-RC1', '7.1.0-M2', '7.1.0-SNAPSHOT', '7.0.2'
        ]
    }

    @Unroll
    void 'a minimum version of #minimumVersion, which is not a version, fails the task and is named'(String minimumVersion) {
        given:
        writeProject('7.0.2', "it.minimumVersion = '${minimumVersion}'")

        when:
        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDir)
                .withArguments('dropdown', '--stacktrace')
                .buildAndFail()

        then:
        result.output.contains("The minimumVersion [${minimumVersion}] of task :dropdown is not a version, such as 5.0.0")

        where:
        minimumVersion << ['5.0', 'v5.0.0', '5.0.typo']
    }

    @Unroll
    void 'a minimum version of #minimumVersion is inclusive'(String minimumVersion, String oldest) {
        given:
        writeProject('7.0.2', "it.minimumVersion = '${minimumVersion}'")

        when:
        run('dropdown')

        then:
        options()*.find(/>([^<]+)</) { String match, String version -> version }.last() == oldest

        where:
        minimumVersion || oldest
        '4.0.0'        || '4.0.0'
        '7.1.0-M2'     || '7.1.0-M2'
        '7.1.0-RC1'    || '7.1.0-RC1'
    }

    void 'the URL the documentation is published under has to be set'() {
        given:
        writeProject('7.0.2', '', false)

        when:
        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDir)
                .withArguments('dropdown', '--stacktrace')
                .buildAndFail()

        then:
        result.output.contains("property 'docBaseUrl' doesn't have a configured value")
    }

    private List<String> options() {
        String page = new File(projectDir, 'build/modified/guide/single.html').text
        (page =~ /<option[^>]*>[^<]*<\/option>/).collect { it as String }
    }

    private BuildResult run(String... arguments) {
        GradleRunner.create()
                .withProjectDir(projectDir)
                .withArguments(arguments.toList() + ['--stacktrace'])
                .build()
    }

    private void writeProject(String version, String configuration, boolean withBaseUrl = true) {
        String classpath = System.getProperty('docsCoreClasspath').split(File.pathSeparator)
                .collect { "'${it.replace('\\', '/')}'" }.join(', ')
        new File(projectDir, 'settings.gradle').text = "rootProject.name = 'dropdown-fixture'"
        new File(projectDir, 'gradle.properties').text = '''
            org.gradle.configuration-cache=true
            org.gradle.configuration-cache.problems=fail
        '''.stripIndent()
        new File(projectDir, 'build.gradle').text = """
            buildscript {
                dependencies {
                    classpath files(${classpath})
                }
            }

            import grails.doc.dropdown.CreateReleaseDropDownTask

            version = '${version}'

            tasks.register('dropdown', CreateReleaseDropDownTask) { CreateReleaseDropDownTask it ->
                it.sourceDocsDirectory = layout.projectDirectory.dir('original')
                it.modifiedPagesDirectory = layout.buildDirectory.dir('modified')
                it.filesToAddDropdowns = layout.buildDirectory.files('modified/guide/single.html')
                it.gitTags = layout.projectDirectory.file('git-tags.txt')
                ${withBaseUrl ? "it.docBaseUrl = 'https://example.org/docs'" : ''}
                ${configuration}
            }
        """
        new File(projectDir, 'git-tags.txt').text = TAGS
        File page = new File(projectDir, 'original/guide/single.html')
        page.parentFile.mkdirs()
        page.text = "<html><body><p><strong>Version:</strong> ${version}</p></body></html>\n"
    }
}
