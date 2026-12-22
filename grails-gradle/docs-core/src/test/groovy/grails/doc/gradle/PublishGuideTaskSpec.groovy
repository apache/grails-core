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
package grails.doc.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import spock.lang.Specification
import spock.lang.TempDir

import grails.doc.TestTemplate

class PublishGuideTaskSpec extends Specification {

    @TempDir
    File projectDir

    void 'the guide is laid out with the template the build supplies, with the overrides of its resources'() {
        given:
        writeProject("it.template.from('${templatePath(TestTemplate.directory())}')")
        write('resources/css/override.css', 'h1 { color: black; }')

        when:
        run('publish')

        then: 'the pages are rendered with the template'
        File page = new File(projectDir, 'build/docs/guide/introduction.html')
        page.text.contains('A sentence that has to reach the rendered guide.')
        page.text.contains('href="../css/main.css"')

        and: 'the template files and the overrides of the resources are published with the guide'
        new File(projectDir, 'build/docs/css/main.css').exists()
        new File(projectDir, 'build/docs/css/override.css').exists()
        new File(projectDir, 'build/docs/js/docs.js').exists()
    }

    void 'a guide cannot be published without a template'() {
        given:
        writeProject('')

        when:
        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDir)
                .withArguments('publish', '--stacktrace')
                .buildAndFail()

        then:
        result.output.contains('The template of :publish must be a single directory, but is []')
    }

    private static String templatePath(File template) {
        template.absolutePath.replace('\\', '/')
    }

    private BuildResult run(String... arguments) {
        GradleRunner.create()
                .withProjectDir(projectDir)
                .withArguments(arguments.toList() + ['--stacktrace'])
                .build()
    }

    private void writeProject(String templateConfiguration) {
        String classpath = System.getProperty('docsCoreClasspath').split(File.pathSeparator)
                .collect { "'${it.replace('\\', '/')}'" }.join(', ')
        new File(projectDir, 'settings.gradle').text = "rootProject.name = 'guide-fixture'"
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

            import grails.doc.gradle.PublishGuideTask

            version = '1.2.3'

            tasks.register('publish', PublishGuideTask) { PublishGuideTask it ->
                it.sourceDir = layout.projectDirectory.dir('src')
                it.targetDir = layout.buildDirectory.dir('docs')
                it.properties = [title: 'Template Guide']
                ${templateConfiguration}
            }
        """
        write('src/guide/toc.yml', 'introduction: Introduction')
        write('src/guide/introduction.adoc', 'A sentence that has to reach the rendered guide.')
        write('resources/doc.properties', 'title=Template Guide')
    }

    private void write(String path, String text) {
        File file = new File(projectDir, path)
        file.parentFile.mkdirs()
        file.text = text + '\n'
    }
}
