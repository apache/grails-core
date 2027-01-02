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

import org.apache.grails.gradle.testselection.grails.GrailsSelectionConventions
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
    void '#path runs everything by default: #fullRun, and with the Grails conventions: #grailsFullRun'() {
        given:
        SelectionSettings grails = new SelectionSettings(conventions: [new GrailsSelectionConventions()])

        expect:
        settings.isFullRunPath(path) == fullRun
        grails.isFullRunPath(path) == grailsFullRun

        where:
        path                                                              || fullRun | grailsFullRun
        'build.gradle'                                                    || true    | true
        'settings.gradle'                                                 || true    | true
        'app/build.gradle.kts'                                            || true    | true
        'gradle.properties'                                               || true    | true
        'app/gradle.properties'                                           || true    | true
        'gradle/libs.versions.toml'                                       || true    | true
        'buildSrc/src/main/groovy/Conventions.groovy'                     || true    | true
        'build-logic/src/main/groovy/x.gradle'                            || true    | true
        'app/grails-app/conf/application.yml'                             || false   | true
        'grails-app/init/com/example/BootStrap.groovy'                    || false   | true
        'grails-app/migrations/changelog.groovy'                          || false   | true
        'grails-app/controllers/com/example/UrlMappings.groovy'           || false   | true
        'app/grails-app/controllers/com/example/admin/AdminUrlMappings.groovy' || false | true
        'grails-app/services/com/example/BookService.groovy'              || false   | false
        'grails-app/views/book/show.gsp'                                  || false   | false
        'src/main/groovy/com/example/UrlMappings.groovy'                  || false   | false
    }

    void 'the conventions\' patterns come first, so the settings\' own patterns can take a path out of them again'() {
        given:
        SelectionSettings with = new SelectionSettings(conventions: [new GrailsSelectionConventions(), new DraftConventions()])

        expect:
        with.isFullRunPath('app/grails-app/conf/application.yml')
        with.isIgnorable('app/notes/plan.draft')

        when:
        with.fullRunPaths.add('!app/grails-app/conf/**')
        with.ignorablePaths.add('!app/notes/**')

        then:
        !with.isFullRunPath('app/grails-app/conf/application.yml')
        with.isFullRunPath('api/grails-app/conf/application.yml')
        !with.isIgnorable('app/notes/plan.draft')
        with.isIgnorable('api/notes/plan.draft')
        with.conventionRules()*.getClass()*.simpleName == ['GrailsAddedInterceptorRule', 'ViewRule', 'BrowserResourceRule']
    }

    void 'the settings and their conventions survive serialization, as a task input stored in the configuration cache does'() {
        given:
        SelectionSettings original = new SelectionSettings(conventions: [new GrailsSelectionConventions(), new DraftConventions()],
                browserTaskNames: ['gebTest'] as Set)

        when:
        ByteArrayOutputStream bytes = new ByteArrayOutputStream()
        new ObjectOutputStream(bytes).withCloseable { ObjectOutputStream out -> out.writeObject(original) }
        SelectionSettings copy = (SelectionSettings) new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject()

        then:
        copy == original
        copy.conventions*.getClass() == [GrailsSelectionConventions, DraftConventions]
        copy.conventionRules().every { SelectionRule rule -> rule instanceof Serializable }
        new GrailsSelectionConventions() == new GrailsSelectionConventions()
        new GrailsSelectionConventions() != new DraftConventions()
        new GrailsSelectionConventions().hashCode() == new GrailsSelectionConventions().hashCode()
    }

    void 'conventions contribute nothing by default'() {
        given:
        SelectionConventions none = new SelectionConventions() { }
        List<ChangedFile> changes = [new ChangedFile(status: 'M', path: 'a/B.groovy')]

        expect:
        none.ignorablePaths.isEmpty()
        none.fullRunPaths.isEmpty()
        none.rules.isEmpty()
        none.expandChanges(new File('.'), null, changes).is(changes)
    }

    void 'a default defaultsOff lists no longer decides, and the build\'s own patterns still do'() {
        given:
        SelectionSettings grails = new SelectionSettings(conventions: [new GrailsSelectionConventions()], ignorablePaths: ['etc/**'],
                fullRunPaths: ['test-support/**'])

        expect:
        grails.isIgnorable('README.md')
        grails.isFullRunPath('build.gradle')
        grails.isFullRunPath('app/grails-app/conf/application.yml')

        when:
        grails.defaultsOff.addAll([SelectionSettings.IGNORABLE_PATHS, SelectionSettings.FULL_RUN_PATHS, GrailsSelectionConventions.FULL_RUN_PATHS_DEFAULT])

        then:
        !grails.isOn(SelectionSettings.IGNORABLE_PATHS)
        grails.isOn(SelectionSettings.RESOURCE_DIRECTORIES)
        !grails.isIgnorable('README.md')
        !grails.isFullRunPath('build.gradle')
        !grails.isFullRunPath('app/grails-app/conf/application.yml')
        grails.isIgnorable('etc/deploy.sh')
        grails.isFullRunPath('test-support/Fixtures.groovy')
    }

    void 'conventions with a name are one default, and conventions with parts one default per part'() {
        given:
        SelectionSettings with = new SelectionSettings(conventions: [new WipConventions(), new DraftConventions(), new GrailsSelectionConventions()])

        expect:
        with.activeConventions()*.getClass()*.simpleName ==
                ['WipConventions', 'DraftConventions', 'FullRunPaths', 'AddedInterceptors', 'Views', 'BrowserResources', 'Templates']
        with.isIgnorable('notes/plan.wip')
        with.knownDefaults() == (SelectionSettings.DEFAULTS + ['wip', 'grails-full-run-paths', 'grails-added-interceptors', 'grails-views',
                                                               'grails-browser-resources', 'grails-templates']) as Set

        when:
        with.defaultsOff.addAll(['wip', GrailsSelectionConventions.TEMPLATES, GrailsSelectionConventions.VIEWS])

        then:
        with.activeConventions()*.getClass()*.simpleName == ['DraftConventions', 'FullRunPaths', 'AddedInterceptors', 'BrowserResources']
        !with.isIgnorable('notes/plan.wip')
        with.isIgnorable('notes/plan.draft')
        with.conventionRules()*.getClass()*.simpleName == ['GrailsAddedInterceptorRule', 'BrowserResourceRule']
        with.unknownDefaultsOff().isEmpty()

        and: 'conventions have neither a name nor parts by default'
        new DraftConventions().name == null
        new DraftConventions().parts.isEmpty()
    }

    void 'the names of the defaults that are off survive serialization'() {
        given:
        SelectionSettings original = new SelectionSettings(conventions: [new GrailsSelectionConventions()],
                defaultsOff: [SelectionSettings.NAMED_TESTS, GrailsSelectionConventions.VIEWS] as Set)

        when:
        ByteArrayOutputStream bytes = new ByteArrayOutputStream()
        new ObjectOutputStream(bytes).withCloseable { ObjectOutputStream out -> out.writeObject(original) }
        SelectionSettings copy = (SelectionSettings) new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject()

        then:
        copy == original
        copy.defaultsOff == [SelectionSettings.NAMED_TESTS, GrailsSelectionConventions.VIEWS] as Set
        copy.conventionRules()*.getClass()*.simpleName == ['GrailsAddedInterceptorRule', 'BrowserResourceRule']
        new SelectionSettings(defaultsOff: [SelectionSettings.NAMED_TESTS] as Set) != new SelectionSettings()
    }

    /** Work in progress nobody reads, a default a build can turn off. */
    static class WipConventions extends SelectionConventions {

        @Override
        String getName() {
            'wip'
        }

        @Override
        List<String> getIgnorablePaths() {
            ['**/*.wip']
        }
    }

    /** Draft notes nobody reads. */
    static class DraftConventions extends SelectionConventions {

        @Override
        List<String> getIgnorablePaths() {
            ['**/*.draft']
        }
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
