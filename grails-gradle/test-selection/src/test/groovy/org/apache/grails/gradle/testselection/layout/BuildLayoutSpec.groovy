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
package org.apache.grails.gradle.testselection.layout

import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

class BuildLayoutSpec extends Specification {

    @TempDir
    File tempDir

    /** A root application with a nested library project inside its directory, as in {@code libs/testing/geb}. */
    BuildLayout layout = new BuildLayout(projects: [
            new ProjectLayout(path: ':', dir: '',
                    sourceDirs: ['grails-app/controllers', 'grails-app/services', 'grails-app/init', 'src/main/groovy'],
                    resourceDirs: ['src/main/resources', 'grails-app/views', 'grails-app/i18n', 'grails-app/conf'],
                    testTasks: [
                            new TestTaskLayout(path: ':test', sourceDirs: ['src/test/groovy'], resourceDirs: ['src/test/resources']),
                            new TestTaskLayout(path: ':integrationTest', sourceDirs: ['src/integration-test/groovy']),
                    ]).withGrailsConventions(),
            new ProjectLayout(path: ':libs-testing-geb', dir: 'libs/testing/geb',
                    sourceDirs: ['libs/testing/geb/src/main/groovy'],
                    resourceDirs: ['libs/testing/geb/src/main/resources'],
                    testTasks: [
                            new TestTaskLayout(path: ':libs-testing-geb:test', sourceDirs: ['libs/testing/geb/src/test/groovy']),
                            // a second task over the same source set
                            new TestTaskLayout(path: ':libs-testing-geb:testJava25', sourceDirs: ['libs/testing/geb/src/test/groovy']),
                    ]),
    ])

    void 'a nested project is told apart from the project around it by the longest directory'() {
        when:
        DirMatch source = layout.find('libs/testing/geb/src/main/groovy/com/example/geb/Browser.groovy', DirKind.SOURCE)

        then:
        source.project.path == ':libs-testing-geb'
        source.dir == 'libs/testing/geb/src/main/groovy'
        source.relativePath == 'com/example/geb/Browser.groovy'
        source.className(['groovy', 'java']) == 'com.example.geb.Browser'

        and: 'the root project owns what lies outside every nested project'
        layout.find('src/main/groovy/com/example/App.groovy', DirKind.SOURCE).project.path == ':'
        layout.projectContaining('libs/testing/geb/README.adoc').path == ':libs-testing-geb'
        layout.projectContaining('libs/other/x.txt').path == ':'
        layout.projectContaining('build.gradle').path == ':'
    }

    void 'a project directory that is a prefix of another name is not mistaken for a parent'() {
        given:
        BuildLayout prefixed = new BuildLayout(projects: [
                new ProjectLayout(path: ':app', dir: 'app', sourceDirs: ['app/src/main/groovy']),
                new ProjectLayout(path: ':app2', dir: 'app2', sourceDirs: ['app2/src/main/groovy']),
        ])

        expect:
        prefixed.find('app2/src/main/groovy/a/B.groovy', DirKind.SOURCE).project.path == ':app2'
        prefixed.projectContaining('app2/x').path == ':app2'
        prefixed.projectContaining('other/x') == null
    }

    void 'a test source names every task that runs its directory'() {
        when:
        DirMatch test = layout.find('libs/testing/geb/src/test/groovy/com/example/geb/BrowserSpec.groovy', DirKind.TEST_SOURCE)

        then:
        test.className(['groovy']) == 'com.example.geb.BrowserSpec'
        test.taskPaths == [':libs-testing-geb:test', ':libs-testing-geb:testJava25'] as Set
        layout.find('src/integration-test/groovy/com/example/AppSpec.groovy', DirKind.TEST_SOURCE).taskPaths == [':integrationTest'] as Set
        layout.find('libs/testing/geb/src/main/groovy/com/example/geb/Browser.groovy', DirKind.TEST_SOURCE) == null
    }

    @Unroll
    void '#path has class #className with extensions #extensions'() {
        expect:
        layout.find(path, DirKind.SOURCE).className(extensions) == className

        where:
        path                                                 | extensions         || className
        'grails-app/services/com/example/BookService.groovy' | ['groovy', 'java'] || 'com.example.BookService'
        'src/main/groovy/com/example/Util.java'              | ['groovy', 'java'] || 'com.example.Util'
        'src/main/groovy/com/example/Util.kt'                | ['groovy', 'java'] || null
        'src/main/groovy/com/example/Util.kt'                | ['groovy', 'kt']   || 'com.example.Util'
        'src/main/groovy/META-INF/notes.xml'                 | ['groovy', 'java'] || null
    }

    @Unroll
    void '#path is a #kind of #project'() {
        expect:
        DirMatch match = layout.find(path, kind)
        match.project.path == project
        match.kind == kind

        where:
        path                                         | kind                 || project
        'grails-app/views/book/show.gsp'             | DirKind.VIEWS        || ':'
        'grails-app/views/book/show.gsp'             | DirKind.RESOURCE     || ':'
        'grails-app/assets/javascripts/app.js'       | DirKind.ASSETS       || ':'
        'src/main/webapp/robots.txt'                 | DirKind.ASSETS       || ':'
        'grails-app/i18n/messages.properties'        | DirKind.I18N         || ':'
        'grails-app/conf/application.yml'            | DirKind.CONFIG       || ':'
        'grails-app/init/com/example/BootStrap.groovy' | DirKind.CONFIG     || ':'
        'grails-app/migrations/changelog.groovy'     | DirKind.CONFIG       || ':'
        'src/test/resources/fixture.json'            | DirKind.TEST_RESOURCE || ':'
        'libs/testing/geb/src/main/resources/x.yml'  | DirKind.RESOURCE     || ':libs-testing-geb'
    }

    @Unroll
    void '#path is template #template of controller #controller'() {
        expect:
        DirMatch view = layout.find(path, DirKind.VIEWS)
        view.templatePath() == template
        view.viewController() == controller

        where:
        path                                           | template                  | controller
        'grails-app/views/account/_search.gsp'         | '/account/search'         | 'account'
        'grails-app/views/shipment/emails/_styles.gsp' | '/shipment/emails/styles' | 'shipment'
        'grails-app/views/layouts/_head.gsp'           | '/layouts/head'           | null
        'grails-app/views/book/show.gsp'               | null                      | 'book'
        'grails-app/views/_templates/x.gsp'            | null                      | null
        'grails-app/views/index.gsp'                   | null                      | null
        'grails-app/views/order/show.gson'             | null                      | 'order'
        'grails-app/views/order/_order.gson'           | null                      | 'order'
        'grails-app/views/order/show.gml'              | null                      | 'order'
        'grails-app/views/order/script.js'             | null                      | null
    }

    void 'the Grails conventions are added under the project directory once'() {
        given:
        ProjectLayout project = new ProjectLayout(path: ':app', dir: 'apps/app/', viewsDirs: ['apps/app/grails-app/views'])

        when:
        project.withGrailsConventions().withGrailsConventions()

        then:
        project.viewsDirs == ['apps/app/grails-app/views']
        project.assetsDirs == ['apps/app/grails-app/assets', 'apps/app/src/main/webapp']
        project.i18nDirs == ['apps/app/grails-app/i18n']
        project.configDirs == ['apps/app/grails-app/conf', 'apps/app/grails-app/init', 'apps/app/grails-app/migrations']
    }

    void 'directories are compared in canonical form'() {
        given:
        BuildLayout windows = new BuildLayout(projects: [
                new ProjectLayout(path: ':app', dir: 'app', sourceDirs: ['.\\app\\src\\main\\groovy\\']),
        ])

        expect:
        windows.find('app/src/main/groovy/a/B.groovy', DirKind.SOURCE).dir == 'app/src/main/groovy'
        BuildLayout.normalize('./a/b/') == 'a/b'
        BuildLayout.normalize('a//b') == 'a/b'
        BuildLayout.normalize('.') == ''
        BuildLayout.normalize(null) == ''
    }

    void 'task paths give their name and project'() {
        expect:
        layout.testTaskPaths() == [':integrationTest', ':libs-testing-geb:test', ':libs-testing-geb:testJava25', ':test'] as Set
        BuildLayout.taskName(':libs-testing-geb:test') == 'test'
        BuildLayout.projectPathOf(':libs-testing-geb:test') == ':libs-testing-geb'
        BuildLayout.projectPathOf(':test') == ':'
        BuildLayout.projectPathOf(':a:b:gebTest') == ':a:b'
    }

    void 'the layout round-trips through json'() {
        given:
        File file = new File(tempDir, 'layout.json')
        file.text = layout.toJson()

        when:
        BuildLayout loaded = BuildLayout.load(file)

        then:
        loaded == layout
        loaded.projects[1].testTasks[1].taskName() == 'testJava25'
        BuildLayout.fromJson(layout.toJson()) == layout
    }

    void 'a layout of another version is refused'() {
        when:
        BuildLayout.fromJson('{"version": 99, "projects": []}')

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('version 99')
    }
}
