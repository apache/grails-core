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
package org.apache.grails.gradle.testselection.plugin

import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.selection.TestSelection
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
import spock.lang.Unroll

/**
 * {@code selectTests} in a project laid out as the Grails Gradle plugin lays out an application (the artefact and
 * {@code grails-app/init} directories are source directories, {@code grails-app/conf}, {@code i18n},
 * {@code migrations} and {@code views} resource directories), with the Grails aggregate plugin, a hand-written index,
 * and the changes listed in a file, so that a change to the build script is no change of the selection.
 */
class DefaultsOffFunctionalSpec extends TestSelectionFunctionalSpec {

    static final String FULL_RUN = 'build, configuration or resources changed'
    static final String UNRECORDABLE = 'coverage cannot record what depends on these files: their classes have no code, ' +
            'or declare constants that compilers copy into the classes that use them'
    static final String ADDED = 'the change adds classes no test is known to reach, and selects no test'
    static final String UNMAPPED = 'no rule maps 1 changed files'

    void setup() {
        write('settings.gradle', "rootProject.name = 'grailsapp'\n")
        write('build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.grails-test-selection-aggregate'
            }
            sourceSets {
                main {
                    groovy {
                        srcDirs = ['grails-app/controllers', 'grails-app/init', 'grails-app/services', 'src/main/groovy']
                    }
                    resources {
                        srcDirs = ['src/main/resources', 'grails-app/conf', 'grails-app/i18n', 'grails-app/migrations', 'grails-app/views']
                    }
                }
                integrationTest {
                    groovy {
                        srcDirs = ['src/integration-test/groovy']
                    }
                    resources {
                        srcDirs = ['src/integration-test/resources']
                    }
                }
                gebTest {
                    groovy {
                        srcDirs = ['src/geb-test/groovy']
                    }
                }
            }
            dependencies {
                // declared, never resolved: selectTests only reads what is declared
                gebTestImplementation 'org.apache.grails:grails-geb:8.0.0'
            }
            ['integrationTest', 'gebTest'].each { String name ->
                tasks.register(name, Test) {
                    testClassesDirs = sourceSets[name].output.classesDirs
                    classpath = sourceSets[name].runtimeClasspath
                }
            }
            ''')
        groovyClass('grails-app/controllers', 'com.example.BookController')
        groovyClass('grails-app/controllers', 'com.example.UrlMappings')
        groovyClass('grails-app/init', 'com.example.BootStrap')
        groovyClass('grails-app/services', 'com.example.BookService')
        groovyClass('src/main/groovy', 'com.example.StartupConfig')
        groovyClass('src/main/groovy', 'com.example.Limits', 'static final int MAX = 10')
        write('grails-app/conf/application.yml', 'grails:\n    profile: web\n')
        write('grails-app/migrations/changelog.groovy', 'databaseChangeLog = {}\n')
        write('grails-app/i18n/messages.properties', 'book.title=Title\n')
        write('grails-app/views/book/show.gsp', '<g:render template="/shared/price"/>\n')
        write('grails-app/views/shared/_price.gsp', '<p>price</p>\n')
        write('grails-app/assets/javascripts/app.js', 'var app = 1;\n')
        write('src/main/resources/data/countries.json', '[]\n')
        write('src/integration-test/resources/fixture.json', '{}\n')
        groovyClass('src/test/groovy', 'com.example.BookServiceSpec')
        groovyClass('src/integration-test/groovy', 'com.example.AppStartSpec')
        groovyClass('src/integration-test/groovy', 'com.example.BookControllerSpec')
        groovyClass('src/geb-test/groovy', 'com.example.BookGebSpec')
        write('README.md', '# app\n')

        TestIndex index = new TestIndex(commit: 'abc', built: '2027-01-01T00:00:00Z')
        index.tests.putAll([
                'com.example.BookServiceSpec': [':test'] as Set,
                'com.example.AppStartSpec': [':integrationTest'] as Set,
                'com.example.BookControllerSpec': [':integrationTest'] as Set,
                'com.example.BookGebSpec': [':gebTest'] as Set,
        ])
        index.classes.putAll([
                // BookServiceSpec mocks the service: it is only named after it
                'com.example.BookService': ['com.example.BookControllerSpec'] as Set,
                'com.example.BookController': ['com.example.BookControllerSpec', 'com.example.BookGebSpec'] as Set,
                // AppStartSpec is the first test class of the integration test JVM, which starts the application
                'com.example.BootStrap': ['com.example.AppStartSpec'] as Set,
                'com.example.StartupConfig': ['com.example.AppStartSpec'] as Set,
        ])
        index.startupTests.add('com.example.AppStartSpec')
        index.unrecordable.put('com/example/Limits.groovy', ['com.example.Limits'] as Set)
        file('build/test-index.json').text = index.toJson()
    }

    static final String BOOK_SERVICE_SPEC = 'com.example.BookServiceSpec'
    static final String BOOK_CONTROLLER_SPEC = 'com.example.BookControllerSpec'
    static final String APP_START_SPEC = 'com.example.AppStartSpec'
    static final String BOOK_GEB_SPEC = 'com.example.BookGebSpec'

    /** Selects for the listed changes, each a path (modified) or a {@code git diff --name-status} line. */
    TestSelection select(String... changes) {
        write('changes.txt', changes.join('\n') + '\n')
        run('selectTests', '-Pgrails.test.changedFiles=changes.txt')
        selection()
    }

    /** The reason of the selection, without the note of where the changes were listed. */
    static String reason(TestSelection selection) {
        selection.reason - ~/; changes listed in .*$/
    }

    /** What the selection runs: the tests of each task when it is selective, else the reason everything runs. */
    static Object outcome(TestSelection selection) {
        selection.selective ? selection.tasks : reason(selection)
    }

    void configure(String block) {
        file('build.gradle') << "\ntestSelection {\n    ${block}\n}\n"
    }

    void 'a ! pattern in fullRunPaths takes the URL mappings out of the Grails full-run paths, but not the files of a configuration directory'() {
        given:
        configure("fullRunPaths = ['!**/grails-app/**/*UrlMappings.groovy', '!**/grails-app/conf/**', '!**/grails-app/init/**', " +
                "'!**/grails-app/migrations/**']")

        expect: 'the URL mappings are a class no test executed'
        select('grails-app/controllers/com/example/UrlMappings.groovy').selective
        selection().unindexedClasses == ['com.example.UrlMappings'] as Set

        and: 'the configuration directories of the layout still run everything'
        reason(select('grails-app/conf/application.yml')) == "${FULL_RUN}: grails-app/conf/application.yml"
        reason(select('grails-app/init/com/example/BootStrap.groovy')) == "${FULL_RUN}: grails-app/init/com/example/BootStrap.groovy"
        reason(select('grails-app/migrations/changelog.groovy')) == "${FULL_RUN}: grails-app/migrations/changelog.groovy"
    }

    @Unroll
    void '#name: on, the selection of today; off, the change goes on to the next rule'() {
        given:
        if (patterns) {
            configure(patterns)
        }

        when:
        Object on = outcome(select(*changes))
        configure("defaultsOff = ['${name}']")
        Object off = outcome(select(*changes))

        then:
        on == whenOn
        off == whenOff

        where:
        name                        | changes                                                             | patterns                                    || whenOn                                                                                                                                             | whenOff
        'ignorable-paths'           | ['README.md', 'grails-app/services/com/example/BookService.groovy'] | null                                        || [':integrationTest': [BOOK_CONTROLLER_SPEC] as Set, ':test': [BOOK_SERVICE_SPEC] as Set]                                                           | "${UNMAPPED}: README.md"
        'full-run-paths'            | ['build.gradle']                                                    | null                                        || "${FULL_RUN}: build.gradle"                                                                                                                        | "${UNMAPPED}: build.gradle"
        'configuration-directories' | ['grails-app/init/com/example/BootStrap.groovy']                    | "fullRunPaths = ['!**/grails-app/init/**']" || "${FULL_RUN}: grails-app/init/com/example/BootStrap.groovy"                                                                                        | [':integrationTest': [APP_START_SPEC, BOOK_CONTROLLER_SPEC] as Set]
        'resource-directories'      | ['src/main/resources/data/countries.json']                          | null                                        || "${FULL_RUN}: src/main/resources/data/countries.json"                                                                                              | "${UNMAPPED}: src/main/resources/data/countries.json"
        'resource-directories'      | ['grails-app/conf/application.yml']                                 | null                                        || "${FULL_RUN}: grails-app/conf/application.yml"                                                                                                     | "${FULL_RUN}: grails-app/conf/application.yml"
        'test-resource-directories' | ['src/integration-test/resources/fixture.json']                     | null                                        || "${FULL_RUN}: src/integration-test/resources/fixture.json"                                                                                         | "${UNMAPPED}: src/integration-test/resources/fixture.json"
        'named-tests'               | ['grails-app/services/com/example/BookService.groovy']              | null                                        || [':integrationTest': [BOOK_CONTROLLER_SPEC] as Set, ':test': [BOOK_SERVICE_SPEC] as Set]                                                           | [':integrationTest': [BOOK_CONTROLLER_SPEC] as Set]
        'startup-classes'           | ['src/main/groovy/com/example/StartupConfig.groovy']                | null                                        || [':integrationTest': [APP_START_SPEC, BOOK_CONTROLLER_SPEC] as Set]                                                                                | [':integrationTest': [APP_START_SPEC] as Set]
        'unrecordable-classes'      | ['src/main/groovy/com/example/Limits.groovy']                       | null                                        || "${UNRECORDABLE}: src/main/groovy/com/example/Limits.groovy"                                                                                       | [:]
        'added-classes'             | ['A\tsrc/main/groovy/com/example/PriceRounding.groovy']             | null                                        || "${ADDED}: com.example.PriceRounding"                                                                                                              | [:]
        'irrelevant-changes'        | ['README.md']                                                       | null                                        || 'no relevant changes against the base, running everything'                                                                                         | [:]
        'grails-full-run-paths'     | ['grails-app/controllers/com/example/UrlMappings.groovy']           | null                                        || "${FULL_RUN}: grails-app/controllers/com/example/UrlMappings.groovy"                                                                               | [:]
        'grails-added-interceptors' | ['A\tgrails-app/controllers/com/example/AuditInterceptor.groovy']   | null                                        || 'an added interceptor matches requests by convention, without any other file changing: grails-app/controllers/com/example/AuditInterceptor.groovy' | "${ADDED}: com.example.AuditInterceptor"
        'grails-views'              | ['grails-app/views/book/show.gsp']                                  | null                                        || [':gebTest': [BOOK_GEB_SPEC] as Set, ':integrationTest': [BOOK_CONTROLLER_SPEC] as Set]                                                            | "${UNMAPPED}: grails-app/views/book/show.gsp"
        'grails-browser-resources'  | ['grails-app/assets/javascripts/app.js']                            | null                                        || [':gebTest': [BOOK_GEB_SPEC] as Set]                                                                                                               | "${UNMAPPED}: grails-app/assets/javascripts/app.js"
        'grails-browser-resources'  | ['grails-app/i18n/messages.properties']                             | null                                        || [':gebTest': [BOOK_GEB_SPEC] as Set]                                                                                                               | "${UNMAPPED}: grails-app/i18n/messages.properties"
        'grails-templates'          | ['grails-app/views/shared/_price.gsp']                              | null                                        || [':gebTest': [BOOK_GEB_SPEC] as Set, ':integrationTest': [BOOK_CONTROLLER_SPEC] as Set]                                                            | [':gebTest': [BOOK_GEB_SPEC] as Set]
    }

    void 'with nothing relevant and irrelevant-changes off, the selection says so and selects nothing'() {
        given:
        configure("defaultsOff = ['irrelevant-changes']")

        when:
        TestSelection selection = select('README.md', 'docs/guide.adoc')

        then:
        selection.selective
        selection.tasks.isEmpty()
        reason(selection) == 'no relevant changes against the base, nothing selected'
    }

    void 'with the configuration directories off, a ! pattern in fullRunPaths takes any of the Grails full-run paths out'() {
        given:
        configure("defaultsOff = ['configuration-directories']\n    fullRunPaths = ['!**/grails-app/conf/application-development.yml']")
        write('grails-app/conf/application-development.yml', 'dataSource:\n    dbCreate: update\n')

        expect: 'the file the pattern takes out goes on to the next rules, and no rule maps a resource'
        reason(select('grails-app/conf/application-development.yml')) == "${UNMAPPED}: grails-app/conf/application-development.yml"

        and: 'the other configuration still runs everything, through the Grails full-run paths'
        reason(select('grails-app/conf/application.yml')) == "${FULL_RUN}: grails-app/conf/application.yml"
        reason(select('grails-app/migrations/changelog.groovy')) == "${FULL_RUN}: grails-app/migrations/changelog.groovy"
    }

    void 'a build drops the Grails conventions as a whole by setting the conventions of the aggregator'() {
        given:
        configure('conventions = []')

        expect: 'a view and an asset are files no rule maps, and the URL mappings a class'
        reason(select('grails-app/views/book/show.gsp')) == "${UNMAPPED}: grails-app/views/book/show.gsp"
        reason(select('grails-app/assets/javascripts/app.js')) == "${UNMAPPED}: grails-app/assets/javascripts/app.js"
        select('grails-app/controllers/com/example/UrlMappings.groovy').tasks.isEmpty()
        selection().selective

        and: 'the configuration directories the Grails plugin puts in the layout still run everything'
        reason(select('grails-app/conf/application.yml')) == "${FULL_RUN}: grails-app/conf/application.yml"
    }

    void 'a name that is no default fails the build and lists the defaults'() {
        given:
        configure("defaultsOff = ['resource-directory']")
        write('changes.txt', 'README.md\n')

        when:
        BuildResult result = runAndFail('selectTests', '-Pgrails.test.changedFiles=changes.txt')

        then:
        result.output.contains("testSelection.defaultsOff of project ':' names no default: resource-directory. The defaults are: ignorable-paths, " +
                'full-run-paths, configuration-directories, resource-directories, test-resource-directories, named-tests, startup-classes, ' +
                'unrecordable-classes, added-classes, irrelevant-changes, index-ancestry, changes-since-index, grails-full-run-paths, ' +
                'grails-added-interceptors, grails-views, grails-browser-resources, grails-templates')
    }

    void 'a Grails application lets a change to its BootStrap select the tests that start the application, and no unit test'() {
        given: 'an application whose integration tests start it, AppStartSpec first, and whose unit tests never do'
        write('build.gradle', """\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.grails-test-selection-aggregate'
            }
            sourceSets {
                main {
                    groovy {
                        srcDirs = ['grails-app/controllers', 'grails-app/init', 'grails-app/services', 'src/main/groovy']
                    }
                    resources {
                        srcDirs = ['src/main/resources', 'grails-app/conf', 'grails-app/i18n', 'grails-app/migrations', 'grails-app/views']
                    }
                }
                integrationTest {
                    compileClasspath += sourceSets.main.output
                    runtimeClasspath += sourceSets.main.output
                    groovy {
                        srcDirs = ['src/integration-test/groovy']
                    }
                    java {
                        srcDirs = ['src/integration-test/java']
                    }
                }
            }
            configurations {
                integrationTestImplementation.extendsFrom testImplementation
            }
            tasks.register('integrationTest', Test) {
                testClassesDirs = sourceSets.integrationTest.output.classesDirs
                classpath = sourceSets.integrationTest.runtimeClasspath
            }
            """.stripIndent() + fixtureWiring())
        new File(projectDir, 'src/integration-test/groovy/com/example/BookControllerSpec.groovy').delete()
        new File(projectDir, 'src/geb-test').deleteDir()
        new File(projectDir, 'build').deleteDir()
        groovyClass('grails-app/init', 'com.example.BootStrap', 'static boolean started\n    static void init() { started = true }')
        groovyClass('grails-app/controllers', 'com.example.BookController', "String index() { 'book' }")
        groovyClass('grails-app/services', 'com.example.BookService', "String title() { 'title' }")
        spockSpec('src/test/groovy', 'com.example.BookServiceSpec', "assert new BookService().title() == 'title'")
        spockSpec('src/integration-test/groovy', 'com.example.AppStartSpec', 'BootStrap.init()\n                    assert BootStrap.started')
        jupiterTest('src/integration-test/java', 'com.example.BookControllerTest', '"book".equals(new BookController().index())')
        initRepository()
        run('test', 'integrationTest', '-Pgrails.test.index')

        expect: 'the index has AppStartSpec as the only test that executed BootStrap, and as the startup test of the integration tests'
        index().classes['com.example.BootStrap'] == [APP_START_SPEC] as Set
        index().startupTests.contains(APP_START_SPEC)

        when: 'BootStrap changes'
        file('grails-app/init/com/example/BootStrap.groovy') << '// changed\n'
        run('selectTests')

        then: 'by default it is configuration, and everything runs'
        !selection().selective
        selection().reason == "${FULL_RUN}: grails-app/init/com/example/BootStrap.groovy"

        when: 'the build turns the configuration directories off and takes grails-app/init out of the Grails full-run paths'
        configure("defaultsOff = ['configuration-directories']\n    fullRunPaths = ['!**/grails-app/init/**']")
        write('changes.txt', 'grails-app/init/com/example/BootStrap.groovy\n')
        run('selectTests', '-Pgrails.test.changedFiles=changes.txt')

        then: 'BootStrap is a class only the startup test executed, so it selects every test of the integration tests'
        selection().selective
        selection().tasks == [':integrationTest': [APP_START_SPEC, 'com.example.BookControllerTest'] as Set]
        selection().selectedBy['com.example.BookControllerTest'] == ['only startup executes com.example.BootStrap'] as Set

        when: 'the selection is applied'
        clearRan()
        BuildResult result = run('test', 'integrationTest', '-Pgrails.test.selection')

        then: 'the integration tests run, and the unit tests are skipped'
        ran() == ['AppStartSpec', 'BookControllerTest'] as Set
        outcome(result, ':test') == TaskOutcome.SKIPPED
        result.output.contains('Test selection: :test has no selected test classes, skipping')
    }
}
