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
package org.apache.grails.gradle.testselection.selection

import spock.lang.Specification
import spock.lang.Unroll

class SelectionSettingsSpec extends Specification {

    SelectionSettings settings = new SelectionSettings()

    @Unroll
    void 'glob #glob matches #path: #matches'() {
        expect:
        PathPatterns.matches([glob], path) == matches

        where:
        glob                       | path                                  || matches
        'docs/**'                  | 'docs/guide/index.adoc'               || true
        'docs/**'                  | 'app/docs/x'                          || false
        '**/*.md'                  | 'README.md'                           || true
        '**/*.md'                  | 'app/src/notes.md'                    || true
        '**/*.md'                  | 'app/src/notes.mdx'                   || false
        '*.gradle'                 | 'build.gradle'                        || true
        '*.gradle'                 | 'app/build.gradle'                    || false
        '*'                        | '.gitignore'                          || true
        '*'                        | 'app/x'                               || false
        '**/grails-app/conf/**'    | 'grails-app/conf/application.yml'     || true
        '**/grails-app/conf/**'    | 'libs/a/grails-app/conf/logback.xml'  || true
        '**/grails-app/conf/**'    | 'grails-app/config/x'                 || false
        'a?c'                      | 'abc'                                 || true
        'a?c'                      | 'a/c'                                 || false
        '**/*.{png,svg}'           | 'grails-app/assets/images/logo.svg'   || true
        '**/*.{png,svg}'           | 'grails-app/assets/images/logo.gif'   || false
        'build-logic/**'           | 'build-logic/src/x.groovy'            || true
        'a+b(c).txt'               | 'a+b(c).txt'                          || true
    }

    void 'the last pattern that matches decides, and a negated one takes the path out'() {
        expect:
        PathPatterns.matches(['*', '!*.gradle'], 'README')
        !PathPatterns.matches(['*', '!*.gradle'], 'build.gradle')
        PathPatterns.matches(['*', '!*.gradle', 'build.gradle'], 'build.gradle')
        !PathPatterns.matches([], 'anything')
    }

    @Unroll
    void '#path is ignorable by default: #ignorable'() {
        expect:
        settings.isIgnorable(path) == ignorable

        where:
        path                                                 || ignorable
        'README.md'                                          || true
        'LICENSE'                                            || true
        '.gitignore'                                         || true
        'docs/guide/index.adoc'                              || true
        '.github/workflows/ci.yml'                           || true
        'grails-app/conf/notes.md'                           || true
        'grails-app/assets/images/logo.png'                  || true
        'build.gradle'                                       || false
        'settings.gradle.kts'                                || false
        'gradle.properties'                                  || false
        'app/build.gradle'                                   || false
        'grails-app/services/com/example/BookService.groovy' || false
        'grails-app/assets/javascripts/app.js'               || false
    }

    @Unroll
    void '#path runs everything by default: #fullRun'() {
        expect:
        settings.isFullRunPath(path) == fullRun

        where:
        path                                                 || fullRun
        'build.gradle'                                       || true
        'settings.gradle'                                    || true
        'app/build.gradle.kts'                               || true
        'gradle.properties'                                  || true
        'app/gradle.properties'                              || true
        'gradle/libs.versions.toml'                          || true
        'buildSrc/src/main/groovy/Conventions.groovy'        || true
        'build-logic/src/main/groovy/x.gradle'               || true
        'app/grails-app/conf/application.yml'                || true
        'grails-app/init/com/example/BootStrap.groovy'       || true
        'grails-app/migrations/changelog.groovy'             || true
        'grails-app/services/com/example/BookService.groovy' || false
        'grails-app/views/book/show.gsp'                     || false
    }

    @Unroll
    void '#className looks runnable: #runnable'() {
        expect:
        settings.looksRunnable(className) == runnable

        where:
        className                          || runnable
        'com.example.BookServiceSpec'      || true
        'com.example.BookServiceTest'      || true
        'com.example.BookServiceTests'     || true
        'com.example.AbstractBookSpec'     || false
        'com.example.BaseIntegrationTest'  || false
        'com.example.DataTableHelper'      || false
    }

    @Unroll
    void '#test is named after #className: #named'() {
        expect:
        settings.isNamedAfter(test, className) == named

        where:
        test                                        | className                     || named
        'com.example.BookServiceSpec'               | 'com.example.BookService'     || true
        'com.example.it.BookServiceIntegrationTest' | 'com.example.BookService'     || true
        'com.example.BookServiceTests'              | 'com.example.BookService'     || true
        'com.example.BookServiceHelper'             | 'com.example.BookService'     || false
        'com.example.OrderServiceSpec'              | 'com.example.BookService'     || false
    }

    void 'tasks are classified by their name in any project'() {
        given:
        settings.browserTaskNames = ['gebTest'] as Set
        settings.advisoryTaskNames = ['nightlyTest'] as Set

        expect:
        settings.isUnitTask(':app:test')
        settings.isUnitTask(':test')
        !settings.isUnitTask(':app:integrationTest')
        settings.isBrowserTask(':a:b:gebTest')
        settings.isAdvisoryTask(':app:nightlyTest')
        !settings.isAdvisoryTask(':app:nightlyTestReport')
    }

    void 'the defaults leave browser and advisory tasks to the build and are not shared between instances'() {
        given:
        SelectionSettings other = new SelectionSettings()

        when:
        settings.ignorablePaths.add('etc/**')

        then:
        settings.browserTaskNames.isEmpty()
        settings.advisoryTaskNames.isEmpty()
        settings.selectUnitTests
        settings.unindexedLimit == 10
        !other.ignorablePaths.contains('etc/**')
        other != settings
    }
}
