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

import groovy.json.JsonSlurper
import org.apache.grails.gradle.testselection.grails.GrailsLayoutContribution
import org.apache.grails.gradle.testselection.grails.GrailsSelectionConventions
import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.layout.DirKind
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import org.apache.grails.gradle.testselection.layout.TestTaskLayout
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The rules against the layout and index of a Grails build: {@code common} is a plugin, {@code app} and {@code api}
 * are applications, with the Grails conventions, unless a feature takes them away.
 */
class TestSelectorSpec extends Specification {

    static final String UNRECORDABLE = 'coverage cannot record what depends on these files: their classes have no code, ' +
            'or declare constants that compilers copy into the classes that use them'

    /** The source set directory of each test task. */
    static final Map<String, String> TEST_TASKS = [
            test: 'test',
            integrationTest: 'integration-test',
            gebTest: 'geb-test',
            nightlyTest: 'nightly-test',
    ]

    TestIndex index = new TestIndex(commit: 'abc')

    /**
     * {@code common} is a plugin with no browser tests of its own, {@code app} and {@code api} are applications, and
     * {@code libs/testing/geb} is a library nested two directories down.
     */
    BuildLayout layout = new BuildLayout(projects: [
            grailsProject(':common', 'common'),
            grailsProject(':app', 'app'),
            grailsProject(':api', 'api'),
            new ProjectLayout(path: ':libs-testing-geb', dir: 'libs/testing/geb',
                    sourceDirs: ['libs/testing/geb/src/main/groovy'],
                    resourceDirs: ['libs/testing/geb/src/main/resources'],
                    testTasks: [new TestTaskLayout(path: ':libs-testing-geb:test', sourceDirs: ['libs/testing/geb/src/test/groovy'])]),
    ])

    SelectionSettings settings = new SelectionSettings(browserTaskNames: ['gebTest'] as Set, advisoryTaskNames: ['nightlyTest'] as Set,
            conventions: [new GrailsSelectionConventions()])

    void setup() {
        index.tests.putAll([
                'com.example.book.BookServiceSpec': [':common:test'] as Set,
                'com.example.book.BookServiceIntegrationSpec': [':common:integrationTest'] as Set,
                'com.example.book.BookControllerSpec': [':app:integrationTest'] as Set,
                'com.example.book.BookGebSpec': [':app:gebTest'] as Set,
                'com.example.reports.ReportNightlySpec': [':app:nightlyTest'] as Set,
                'com.example.other.OtherGebSpec': [':app:gebTest'] as Set,
                'com.example.api.OrderApiSpec': [':api:integrationTest'] as Set,
                'com.example.api.OrderGebSpec': [':api:gebTest'] as Set,
                // the same name in two source sets of one project
                'com.example.author.AuthorSpec': [':common:test', ':common:integrationTest'] as Set,
                'com.example.geb.BrowserSpec': [':libs-testing-geb:test'] as Set,
        ])
        index.classes.putAll([
                'com.example.book.BookService': ['com.example.book.BookServiceSpec', 'com.example.book.BookServiceIntegrationSpec',
                                                 'com.example.book.BookControllerSpec', 'com.example.reports.ReportNightlySpec'] as Set,
                'com.example.book.BookController': ['com.example.book.BookControllerSpec', 'com.example.book.BookGebSpec'] as Set,
                'com.example.api.OrderService': ['com.example.api.OrderApiSpec'] as Set,
                'com.example.api.OrderController': ['com.example.api.OrderApiSpec'] as Set,
                'com.example.reports.ReportService': ['com.example.reports.ReportNightlySpec'] as Set,
                'com.example.author.AuthorService': ['com.example.author.AuthorSpec'] as Set,
                'com.example.geb.Browser': ['com.example.geb.BrowserSpec', 'com.example.book.BookGebSpec'] as Set,
                // test support the tests executed: an abstract base and a helper
                'com.example.book.AbstractBookGebSpec': ['com.example.book.BookGebSpec'] as Set,
                'com.example.test.DataTableHelper': ['com.example.book.BookGebSpec', 'com.example.other.OtherGebSpec'] as Set,
        ])
    }

    /**
     * The layout's projects as the group of the root project; {@code tools}, and {@code app/legacy} nested in a member,
     * are the group of {@code :tools}; {@code tools/docs} applies no plugin.
     */
    ProjectGroups groups = new ProjectGroups(aggregator: ':',
            projectDirs: [':': '', ':common': 'common', ':app': 'app', ':api': 'api', ':libs-testing-geb': 'libs/testing/geb',
                          ':tools': 'tools', ':app-legacy': 'app/legacy', ':tools-docs': 'tools/docs'],
            foreignProjects: [':tools': ':tools', ':app-legacy': ':tools'])

    TestSelection select(List<List<String>> files) {
        new TestSelector(index, layout, settings).select(changes(files), 'base', 'head')
    }

    TestSelection selectInGroup(List<List<String>> files) {
        new TestSelector(index, layout, settings, groups).select(changes(files), 'base', 'head')
    }

    static List<ChangedFile> changes(List<List<String>> files) {
        files.collect { List<String> f -> new ChangedFile(status: f[0], path: f[1], via: f.size() > 2 ? f[2] : null) }
    }

    void 'a test name that runs in two tasks runs in both when its class changes, and only in the task its file is in when it changes'() {
        expect:
        select([['M', 'common/grails-app/services/com/example/author/AuthorService.groovy']]).tasks ==
                [':common:test': ['com.example.author.AuthorSpec'] as Set, ':common:integrationTest': ['com.example.author.AuthorSpec'] as Set]
        select([['M', 'common/src/integration-test/groovy/com/example/author/AuthorSpec.groovy']]).tasks ==
                [':common:integrationTest': ['com.example.author.AuthorSpec'] as Set]
    }

    void 'a changed abstract base or test helper runs the tests that executed it'() {
        expect:
        select([['M', 'app/src/geb-test/groovy/com/example/book/AbstractBookGebSpec.groovy']]).tasks ==
                [':app:gebTest': ['com.example.book.BookGebSpec'] as Set]
        select([['M', 'app/src/geb-test/groovy/com/example/test/DataTableHelper.groovy']]).tasks ==
                [':app:gebTest': ['com.example.other.OtherGebSpec', 'com.example.book.BookGebSpec'] as Set]
        select([['M', 'app/src/geb-test/groovy/com/example/test/DataTableHelper.groovy']]).selectedBy['com.example.other.OtherGebSpec'] == ['uses DataTableHelper'] as Set
    }

    void 'a modified test source the index never saw runs by name when it looks like a test, otherwise it is unmapped and everything runs'() {
        expect:
        select([['M', 'app/src/integration-test/groovy/com/example/book/NewerSpec.groovy']]).tasks ==
                [':app:integrationTest': ['com.example.book.NewerSpec'] as Set]
        select([['M', 'app/src/integration-test/groovy/com/example/book/NewerTests.groovy']]).tasks ==
                [':app:integrationTest': ['com.example.book.NewerTests'] as Set]

        when:
        TestSelection s = select([['M', 'app/src/integration-test/groovy/com/example/book/UnseenHelper.groovy']])

        then:
        !s.selective
        s.tasks.isEmpty()
        s.unmappedFiles == ['app/src/integration-test/groovy/com/example/book/UnseenHelper.groovy'] as Set
    }

    void 'a deleted test source selects nothing, a deleted production class runs the tests that executed it'() {
        expect:
        select([['D', 'app/src/geb-test/groovy/com/example/book/AbstractBookGebSpec.groovy']]).tasks.isEmpty()
        select([['D', 'app/src/geb-test/groovy/com/example/book/AbstractBookGebSpec.groovy']]).selective
        select([['D', 'common/grails-app/services/com/example/api/OrderService.groovy']]).tasks ==
                [':api:integrationTest': ['com.example.api.OrderApiSpec'] as Set]
    }

    void 'shared UI in a project without browser tests runs every application\'s browser tests'() {
        when:
        TestSelection s = select([['M', 'common/grails-app/views/layouts/_head.gsp']])

        then:
        s.tasks == [':app:gebTest': ['com.example.other.OtherGebSpec', 'com.example.book.BookGebSpec'] as Set,
                    ':api:gebTest': ['com.example.api.OrderGebSpec'] as Set]
        s.selectedBy['com.example.api.OrderGebSpec'].first().endsWith('shared by every application')
    }

    void 'assets and messages run the browser tests of their own project, or every browser test for a project without any'() {
        expect:
        select([['M', 'api/grails-app/assets/javascripts/order.js']]).tasks == [':api:gebTest': ['com.example.api.OrderGebSpec'] as Set]
        select([['M', 'api/src/main/webapp/css/print.css']]).tasks == [':api:gebTest': ['com.example.api.OrderGebSpec'] as Set]
        select([['M', 'app/grails-app/i18n/messages.properties']]).tasks == [':app:gebTest': ['com.example.other.OtherGebSpec', 'com.example.book.BookGebSpec'] as Set]
        select([['M', 'common/grails-app/i18n/messages_de.properties']]).tasks.keySet() == [':app:gebTest', ':api:gebTest'] as Set
        select([['M', 'common/grails-app/i18n/messages_de.properties']]).selectedBy['com.example.book.BookGebSpec'] ==
                ['browser-visible change common/grails-app/i18n/messages_de.properties, shared by every application'] as Set
    }

    void 'with no browser test at all, nothing can observe a shared view or an asset and everything runs'() {
        given:
        settings.browserTaskNames = [] as Set

        when:
        TestSelection s = select([['M', 'app/grails-app/views/layouts/main.gsp'], ['M', 'app/grails-app/assets/stylesheets/app.css']])

        then:
        !s.selective
        s.unmappedFiles == ['app/grails-app/views/layouts/main.gsp', 'app/grails-app/assets/stylesheets/app.css'] as Set
    }

    void 'a template\'s consumer, expanded from the template, selects its own controller\'s tests and says why'() {
        when:
        TestSelection s = select([['M', 'app/grails-app/views/account/_search.gsp'],
                                  ['M', 'app/grails-app/views/book/list.gsp', 'app/grails-app/views/account/_search.gsp']])

        then:
        // the template's own directory has no controller in the index: a shared view
        s.tasks[':app:gebTest'] == ['com.example.other.OtherGebSpec', 'com.example.book.BookGebSpec'] as Set
        s.selectedBy['com.example.book.BookControllerSpec'].contains('view of BookController (renders app/grails-app/views/account/_search.gsp)')
    }

    void 'a changed service selects the tests that execute it, unit tests included, and recommends the advisory task it reaches'() {
        when:
        TestSelection s = select([['M', 'common/grails-app/services/com/example/book/BookService.groovy']])

        then:
        s.selective
        s.units
        s.tasks == [':common:test': ['com.example.book.BookServiceSpec'] as Set,
                    ':common:integrationTest': ['com.example.book.BookServiceIntegrationSpec'] as Set,
                    ':app:integrationTest': ['com.example.book.BookControllerSpec'] as Set]
        s.advisoryRecommended
        s.advisoryTasks == [':app:nightlyTest': ['executes com.example.book.BookService'] as Set]
        s.selectedBy['com.example.book.BookServiceIntegrationSpec'] == ['executes com.example.book.BookService', 'named after BookService'] as Set
    }

    void 'a change only an advisory test reaches selects nothing, and recommends the task'() {
        when:
        TestSelection s = select([['M', 'app/grails-app/services/com/example/reports/ReportService.groovy']])

        then:
        s.selective
        s.tasks.isEmpty()
        s.advisoryTasks == [':app:nightlyTest': ['executes com.example.reports.ReportService'] as Set]
        s.narrows(':app:nightlyTest')
        s.testsFor(':app:nightlyTest').isEmpty()
    }

    void 'a change no advisory test reaches recommends none'() {
        expect:
        !select([['M', 'api/grails-app/services/com/example/api/OrderService.groovy']]).advisoryRecommended
    }

    void 'with unit selection off, unit tests are left to the build and never appear in a selection'() {
        given:
        settings.selectUnitTests = false

        when:
        TestSelection s = select([['M', 'common/grails-app/services/com/example/book/BookService.groovy'],
                                  ['M', 'common/src/test/groovy/com/example/book/BookServiceSpec.groovy']])

        then:
        !s.units
        s.tasks.keySet() == [':common:integrationTest', ':app:integrationTest'] as Set
        !s.narrows(':common:test')
        s.narrows(':common:integrationTest')
    }

    void 'a view selects the tests of its controller, a shared view selects every browser test of the project'() {
        expect:
        select([['M', 'app/grails-app/views/book/show.gsp']]).tasks ==
                [':app:integrationTest': ['com.example.book.BookControllerSpec'] as Set, ':app:gebTest': ['com.example.book.BookGebSpec'] as Set]
        select([['M', 'app/grails-app/views/layouts/main.gsp']]).tasks ==
                [':app:gebTest': ['com.example.other.OtherGebSpec', 'com.example.book.BookGebSpec'] as Set]
    }

    void 'a JSON view selects the tests of its controller like a GSP'() {
        when:
        TestSelection s = select([['M', 'api/grails-app/views/order/show.gson'], ['M', 'api/grails-app/views/order/_line.gson']])

        then:
        s.tasks == [':api:integrationTest': ['com.example.api.OrderApiSpec'] as Set]
        s.selectedBy['com.example.api.OrderApiSpec'] == ['view of OrderController'] as Set
    }

    void 'a test changed on the branch runs even when the index has never seen it'() {
        when:
        TestSelection s = select([['A', 'api/src/integration-test/groovy/com/example/api/NewApiSpec.groovy']])

        then:
        s.tasks == [':api:integrationTest': ['com.example.api.NewApiSpec'] as Set]
        s.selectedBy['com.example.api.NewApiSpec'] == ['added on the branch'] as Set
    }

    void 'a nested project resolves its classes and tests through its own directories'() {
        expect:
        select([['M', 'libs/testing/geb/src/main/groovy/com/example/geb/Browser.groovy']]).tasks ==
                [':libs-testing-geb:test': ['com.example.geb.BrowserSpec'] as Set, ':app:gebTest': ['com.example.book.BookGebSpec'] as Set]
        select([['M', 'libs/testing/geb/src/test/groovy/com/example/geb/BrowserSpec.groovy']]).tasks ==
                [':libs-testing-geb:test': ['com.example.geb.BrowserSpec'] as Set]
        !select([['M', 'libs/testing/geb/src/main/resources/geb.properties']]).selective
        select([['M', 'libs/testing/geb/notes/odd.xml']]).unmappedFiles == ['libs/testing/geb/notes/odd.xml'] as Set
    }

    void 'tasks that run the same test source directory all run a changed test'() {
        given:
        layout.project(':api').testTasks.add(new TestTaskLayout(path: ':api:integrationTestHibernate7', sourceDirs: ['api/src/integration-test/groovy']))

        expect:
        select([['M', 'api/src/integration-test/groovy/com/example/api/OrderApiSpec.groovy']]).tasks ==
                [':api:integrationTest': ['com.example.api.OrderApiSpec'] as Set, ':api:integrationTestHibernate7': ['com.example.api.OrderApiSpec'] as Set]
    }

    @Unroll
    void '#path forces a full run'() {
        expect:
        !select([['M', path]]).selective

        where:
        path << ['build-logic/src/main/groovy/com.example.testing.gradle', 'common/grails-app/migrations/current/M0800.groovy',
                 'app/grails-app/conf/application.yml', 'app/grails-app/init/com/example/BootStrap.groovy', 'gradle.properties',
                 'settings.gradle', 'app/build.gradle', 'gradle/libs.versions.toml', 'app/src/main/resources/logback.xml',
                 'app/src/integration-test/resources/fixture.json', 'buildSrc/src/main/groovy/Conventions.groovy']
    }

    void 'a full-run path added to the settings forces a full run and recommends every advisory task'() {
        given:
        settings.fullRunPaths.add('test-support/**')

        when:
        TestSelection s = select([['M', 'app/grails-app/services/com/example/book/BookService.groovy'],
                                  ['M', 'test-support/src/main/groovy/com/example/test/AutoCleaner.groovy']])

        then:
        !s.selective
        s.reason.contains('test-support/src/main/groovy/com/example/test/AutoCleaner.groovy')
        s.tasks.isEmpty()
        s.advisoryTasks == [':app:nightlyTest': ['full run'] as Set, ':api:nightlyTest': ['full run'] as Set, ':common:nightlyTest': ['full run'] as Set]
    }

    void 'documentation changes select nothing, and with nothing relevant everything runs'() {
        when:
        TestSelection s = select([['M', 'docs/design/x.md'], ['M', 'README.md'], ['M', 'common/grails-app/conf/notes.md']])

        then:
        !s.selective // nothing relevant changed at all: run everything (this is what the base branch itself looks like)
        s.reason.contains('no relevant changes')
        select([]).mode == TestSelection.MODE_FULL
    }

    void 'an unmapped file runs everything and is reported'() {
        when:
        TestSelection s = select([['M', 'app/grails-app/services/com/example/book/BookService.groovy'], ['M', 'app/something/odd.xml'],
                                  ['M', 'outside/any/project.txt.bak']])

        then:
        !s.selective
        s.unmappedFiles == ['app/something/odd.xml', 'outside/any/project.txt.bak'] as Set
        s.reason.startsWith('no rule maps 2 changed files')
        s.advisoryTasks.keySet() == [':app:nightlyTest', ':api:nightlyTest', ':common:nightlyTest'] as Set
        // what the rules would have selected stays in the report
        s.tasks[':app:integrationTest'] == ['com.example.book.BookControllerSpec'] as Set
    }

    void 'with unmapped files left for review, the selection stays selective and lists them'() {
        given:
        settings.unmappedFiles = UnmappedFiles.REPORT

        when:
        TestSelection s = select([['M', 'app/grails-app/services/com/example/book/BookService.groovy'], ['M', 'app/something/odd.xml']])

        then:
        s.selective
        s.unmappedFiles == ['app/something/odd.xml'] as Set
        s.reason == 'selected from the test index; 1 changed files no rule maps are left for review: app/something/odd.xml'
        s.tasks[':app:integrationTest'] == ['com.example.book.BookControllerSpec'] as Set

        when: 'the index is stale'
        settings.unindexedLimit = 0

        then: 'everything still runs'
        !select([['M', 'app/grails-app/services/com/example/Unknown1Service.groovy'], ['M', 'app/something/odd.xml']]).selective
    }

    void 'more modified classes missing from the index than the limit run everything'() {
        given:
        settings.unindexedLimit = 2
        List<List<String>> unknown = (1..3).collect { int i -> ['M', "app/grails-app/services/com/example/Unknown${i}Service.groovy".toString()] }

        expect:
        select(unknown.take(2)).selective
        select(unknown.take(2)).unindexedClasses == ['com.example.Unknown1Service', 'com.example.Unknown2Service'] as Set
        !select(unknown).selective
        select(unknown).reason.startsWith('3 modified classes are missing from the index')
        select(unknown).unindexedClasses.size() == 3

        and: 'added and deleted classes do not count'
        List<List<String>> others = (1..3).collect { int i -> ['M', "app/src/main/groovy/com/example/Other${i}.groovy".toString()] }
        TestSelection s = select(others.collect { List<String> f -> ['A', f[1]] } + others.collect { List<String> f -> ['D', f[1].replace('Other', 'Gone')] } +
                [['M', 'common/grails-app/services/com/example/book/BookService.groovy']])
        s.selective
        s.unindexedClasses.isEmpty()
    }

    void 'a full run for the caller\'s own reason recommends every advisory task of the layout'() {
        when:
        TestSelection s = TestSelector.fullRun('no test index', layout, settings)

        then:
        !s.selective
        s.reason == 'no test index'
        s.advisoryTasks == [':app:nightlyTest': ['full run'] as Set, ':api:nightlyTest': ['full run'] as Set, ':common:nightlyTest': ['full run'] as Set]
        !s.narrows(':app:integrationTest')
    }

    void 'the selection round-trips through json and summarises itself'() {
        given:
        settings.selectUnitTests = false
        TestSelection s = select([['M', 'common/grails-app/services/com/example/book/BookService.groovy']])

        when:
        TestSelection loaded = TestSelection.fromJson(s.toJson())

        then:
        loaded.mode == s.mode
        loaded.reason == s.reason
        loaded.base == 'base'
        loaded.head == 'head'
        loaded.indexCommit == 'abc'
        !loaded.units
        loaded.unitTaskNames == ['test'] as Set
        loaded.tasks == s.tasks
        loaded.selectedBy == s.selectedBy
        loaded.advisoryTasks == s.advisoryTasks
        loaded.unmappedFiles == s.unmappedFiles
        loaded.toJson() == s.toJson()
        s.copy().toJson() == s.toJson()
        !s.copy().is(s)

        and: 'the format is versioned, and carries the count for readers that do not load the class'
        Map<String, Object> json = (Map<String, Object>) new JsonSlurper().parseText(s.toJson())
        json.version == TestSelection.VERSION
        json.selectedCount == s.selectedCount()

        and:
        String md = s.toMarkdown()
        md.contains('- Mode: **selected** (selected from the test index)')
        md.contains('- Unit tests: all')
        md.contains('- Advisory task recommended: **:app:nightlyTest** (executes com.example.book.BookService)')
        md.contains('### :app:integrationTest (1)')
        md.contains('- com.example.book.BookControllerSpec: executes com.example.book.BookService')
    }

    void 'a step after the selector adds tests or runs everything through the stable API, and another format version is refused'() {
        given:
        TestSelection s = TestSelection.fromJson(select([['M', 'common/grails-app/services/com/example/author/AuthorService.groovy']]).toJson())

        when:
        s.select(':app:gebTest', 'com.example.book.BookGebSpec', 'reviewer: the screen lists authors')
        TestSelection reloaded = TestSelection.fromJson(s.toJson())

        then:
        reloaded.selective
        reloaded.testsFor(':app:gebTest') == ['com.example.book.BookGebSpec']
        reloaded.selectedBy['com.example.book.BookGebSpec'] == ['reviewer: the screen lists authors'] as Set
        reloaded.selectedCount() == 3

        when:
        reloaded.full('reviewer: the change reaches the nightly report')

        then:
        !TestSelection.fromJson(reloaded.toJson()).selective
        TestSelection.fromJson(reloaded.toJson()).reason == 'reviewer: the change reaches the nightly report'

        when: 'a file without a version is read as the current version, another version is refused'
        assert TestSelection.fromJson('{"mode": "selected", "tasks": {":app:test": ["a.BSpec"]}}').testsFor(':app:test') == ['a.BSpec']
        TestSelection.fromJson('{"version": 2, "mode": "full"}')

        then:
        thrown(IllegalArgumentException)
    }

    void 'the changes of another group\'s projects are left out before any rule runs, and listed'() {
        when:
        TestSelection s = selectInGroup([['M', 'common/grails-app/services/com/example/book/BookService.groovy'],
                                         ['M', 'tools/src/main/groovy/com/example/tools/BookImporter.groovy'],
                                         ['M', 'tools/build.gradle'],
                                         ['M', 'app/legacy/src/main/groovy/com/example/legacy/BookExport.groovy']])

        then: 'the group\'s own change selects as without groups, and the other group\'s build script forces nothing'
        s.selective
        s.reason == 'selected from the test index'
        s.tasks == select([['M', 'common/grails-app/services/com/example/book/BookService.groovy']]).tasks
        s.unmappedFiles.isEmpty()
        s.outsideGroupFiles == ['app/legacy/src/main/groovy/com/example/legacy/BookExport.groovy', 'tools/build.gradle',
                                'tools/src/main/groovy/com/example/tools/BookImporter.groovy'] as Set
        s.aggregator == ':'
        s.toMarkdown().contains("- Changed files of other groups' projects, left to their own selections: " +
                'app/legacy/src/main/groovy/com/example/legacy/BookExport.groovy, tools/build.gradle, tools/src/main/groovy/com/example/tools/BookImporter.groovy')
    }

    void 'when every relevant change is in another group\'s projects, nothing of this group is selected'() {
        when:
        TestSelection s = selectInGroup([['M', 'tools/src/main/groovy/com/example/tools/BookImporter.groovy'], ['M', 'README.md']])

        then:
        s.selective
        s.tasks.isEmpty()
        s.reason == "no change in the projects of this group; 1 changed files are in other groups' projects: tools/src/main/groovy/com/example/tools/BookImporter.groovy"

        and: 'with nothing relevant anywhere everything still runs'
        !selectInGroup([['M', 'README.md']]).selective
        !selectInGroup([]).selective
    }

    @Unroll
    void '#path still forces a full run in a build split into groups'() {
        when:
        TestSelection s = selectInGroup([['M', path]])

        then:
        !s.selective
        s.outsideGroupFiles.isEmpty()

        where:
        path << ['settings.gradle', 'gradle/libs.versions.toml', 'build.gradle', 'app/build.gradle',
                 // files of no project, and of a project without the plugin nested in another group's project, are unmapped
                 'scripts/deploy.sh', 'tools/docs/src/main/java/com/example/Docs.java']
    }

    void 'a selection covers the test tasks of its group, and a test selected in another task brings that task in'() {
        when:
        TestSelection s = selectInGroup([['M', 'common/grails-app/services/com/example/book/BookService.groovy']])

        then:
        s.scope == layout.testTaskPaths()
        s.covers(':app:gebTest')
        !s.covers(':tools:test')
        !s.narrows(':tools:test')
        s.toMarkdown().contains("- Scope: ${layout.testTaskPaths().size()} test tasks of the group of the root project; any other test task runs every test class")

        when:
        s.select(':tools:test', 'com.example.tools.BookImporterSpec', 'reviewer: the import fills the catalog')

        then:
        s.covers(':tools:test')
        s.narrows(':tools:test')
    }

    void 'the scope, the aggregator and the files outside the group round-trip through json, and a file without a scope covers every task'() {
        given:
        TestSelection s = selectInGroup([['M', 'common/grails-app/services/com/example/book/BookService.groovy'], ['M', 'tools/build.gradle']])

        when:
        TestSelection loaded = TestSelection.fromJson(s.toJson())

        then:
        loaded.aggregator == ':'
        loaded.scope == s.scope
        loaded.outsideGroupFiles == ['tools/build.gradle'] as Set
        loaded.toJson() == s.toJson()

        and:
        TestSelection older = TestSelection.fromJson('{"version": 1, "mode": "selected", "tasks": {":app:test": ["a.BSpec"]}}')
        older.scope == null
        older.aggregator == null
        older.covers(':tools:test')
        older.narrows(':tools:test')
        older.outsideGroupFiles.isEmpty()
        !older.toMarkdown().contains('- Scope:')
    }

    void 'a full run for a layout without projects, which is not known, has no scope'() {
        expect:
        TestSelector.fullRun('selection failed: unreadable layout', new BuildLayout(), settings, ':').scope == null
        TestSelector.fullRun('no test index', layout, settings, ':').scope == layout.testTaskPaths()
        TestSelector.fullRun('no test index', layout, settings, ':').aggregator == ':'
    }

    void 'the modified classes no test executed are listed in the selection and its summary'() {
        when:
        TestSelection s = select([['M', 'common/grails-app/services/com/example/book/BookService.groovy'],
                                  ['M', 'app/src/main/groovy/com/example/Constants.groovy'],
                                  ['M', 'app/src/main/groovy/com/example/Limits.java']])

        then:
        s.selective
        s.unindexedClasses == ['com.example.Constants', 'com.example.Limits'] as Set
        s.toMarkdown().contains('- Changed classes no indexed test executes, which select only the tests named after them: com.example.Constants, com.example.Limits')
        TestSelection.fromJson(s.toJson()).unindexedClasses == s.unindexedClasses
        ((Map<String, Object>) new JsonSlurper().parseText(s.toJson())).unindexedClasses == ['com.example.Constants', 'com.example.Limits']

        and: 'a file without the key has none'
        TestSelection.fromJson('{"version": 1, "mode": "selected"}').unindexedClasses.isEmpty()
        !select([['M', 'common/grails-app/services/com/example/book/BookService.groovy']]).toMarkdown().contains('no indexed test executes')
    }

    void 'a changed source file selects by every class compiled from it, whatever their names: #status #path'() {
        given: 'the index files classes under source files not named after them, and a helper under a specification'
        index.tests.putAll([
                'com.example.shop.CheckoutSpec': [':common:test'] as Set,
                'com.example.shop.TaxSpec': [':common:test'] as Set,
                'com.example.shop.RoundedTotalSpec': [':common:test'] as Set,
                'com.example.shop.PaymentSpec': [':common:test'] as Set,
                'com.example.shop.RefundSpec': [':common:test'] as Set,
        ])
        index.classes.putAll([
                'com.example.shop.PriceRules': ['com.example.shop.CheckoutSpec'] as Set,
                'com.example.shop.Tax': ['com.example.shop.TaxSpec'] as Set,
                'com.example.shop.Rounding': ['com.example.shop.RoundedTotalSpec'] as Set,
                'com.example.shop.Cards': ['com.example.shop.PaymentSpec', 'com.example.shop.RefundSpec'] as Set,
        ])
        index.sources.putAll([
                'com/example/shop/Pricing.groovy': ['com.example.shop.PriceRules'] as Set,
                'com/example/shop/Tax.groovy': ['com.example.shop.Rounding', 'com.example.shop.Tax'] as Set,
                'com/example/shop/PaymentSpec.groovy': ['com.example.shop.Cards', 'com.example.shop.PaymentSpec'] as Set,
        ])

        when:
        TestSelection s = select([[status, path]])

        then:
        s.selective
        s.tasks == (selected ? [':common:test': selected.collect { String test -> "com.example.shop.${test}".toString() } as Set] : [:])
        s.selectedBy == reasons.collectEntries { String test, List<String> why -> ["com.example.shop.${test}".toString(), why as Set] }
        s.unindexedClasses == unindexed as Set

        where:
        status | path                                                           || selected                           | reasons                                                                                              | unindexed
        // a file that declares one class of another name, as WriterFilteringMap.groovy declares WriteFilteringMap
        'M'    | 'common/src/main/groovy/com/example/shop/Pricing.groovy'       || ['CheckoutSpec']                   | [CheckoutSpec: ['executes com.example.shop.PriceRules']]                                             | []
        // a file that declares a second class, as GormApiResolver.groovy declares its datastore selectors
        'M'    | 'common/src/main/groovy/com/example/shop/Tax.groovy'           || ['RoundedTotalSpec', 'TaxSpec']    | [RoundedTotalSpec: ['executes com.example.shop.Rounding'], TaxSpec: ['executes com.example.shop.Tax', 'named after Tax']] | []
        'D'    | 'common/src/main/groovy/com/example/shop/Tax.groovy'           || ['RoundedTotalSpec', 'TaxSpec']    | [RoundedTotalSpec: ['executes com.example.shop.Rounding'], TaxSpec: ['executes com.example.shop.Tax', 'named after Tax']] | []
        // a helper declared in a specification's file, which another specification uses too
        'M'    | 'common/src/test/groovy/com/example/shop/PaymentSpec.groovy'   || ['PaymentSpec', 'RefundSpec']      | [PaymentSpec: ['changed on the branch', 'uses Cards'], RefundSpec: ['uses Cards']]                  | []
        // a file none of whose classes the index knows counts as the class its path names
        'M'    | 'common/src/main/groovy/com/example/shop/Basket.groovy'        || []                                 | [:]                                                                                                  | ['com.example.shop.Basket']
    }

    void 'a modified file no recorded test reaches runs everything when coverage cannot record its classes: #status #file'() {
        given: 'an annotation, a constant holder, and an annotation nested in a class a test executed'
        index.tests.put('com.example.shop.JobSpec', [':common:test'] as Set)
        index.classes.put('com.example.shop.Job', ['com.example.shop.JobSpec'] as Set)
        if (keyed) {
            index.unrecordable.putAll([
                    'com/example/shop/Limit.java': ['com.example.shop.Limit'] as Set,
                    'com/example/shop/Quantities.java': ['com.example.shop.Quantities'] as Set,
                    'com/example/shop/Job.groovy': ['com.example.shop.Job$Retries'] as Set,
            ])
        }
        String path = "common/src/main/groovy/com/example/shop/${file}".toString()

        when:
        TestSelection s = select([[status, path]])

        then:
        s.selective == !everything
        s.reason == (everything ? "${UNRECORDABLE}: ${path}".toString() : 'selected from the test index')
        s.tasks == (selected ? [':common:test': selected.collect { String test -> "com.example.shop.${test}".toString() } as Set] : [:])
        s.unindexedClasses == unindexed as Set

        where:
        status | file                | keyed || everything | selected    | unindexed
        'M'    | 'Limit.java'        | true  || true       | []          | []
        'M'    | 'Quantities.java'   | true  || true       | []          | []
        // a file a test reaches selects its tests, whatever else it declares
        'M'    | 'Job.groovy'        | true  || false      | ['JobSpec'] | []
        // code no test executed: a full run does not run it either
        'M'    | 'Audit.groovy'      | true  || false      | []          | ['com.example.shop.Audit']
        'D'    | 'Limit.java'        | true  || false      | []          | []
        // an index written before the key existed knows no such class
        'M'    | 'Limit.java'        | false || false      | []          | ['com.example.shop.Limit']
    }

    void 'a class only startup tests execute selects every test of the tasks those tests ran in'() {
        given: 'BookControllerSpec was the first test class of its JVM, and the only test to execute a class that runs at startup'
        index.tests['com.example.book.ShelfControllerSpec'] = [':app:integrationTest'] as Set
        index.classes['com.example.StartupConfig'] = ['com.example.book.BookControllerSpec'] as Set
        index.startupTests.add('com.example.book.BookControllerSpec')

        when:
        TestSelection s = select([['M', 'app/src/main/groovy/com/example/StartupConfig.groovy']])

        then:
        s.selective
        s.tasks == [':app:integrationTest': ['com.example.book.BookControllerSpec', 'com.example.book.ShelfControllerSpec'] as Set]
        s.selectedBy['com.example.book.ShelfControllerSpec'] == ['only startup executes com.example.StartupConfig'] as Set
        s.unindexedClasses.isEmpty()
    }

    void 'a class the startup tests of several tasks execute selects every test of each of those tasks, advisory ones only recommended'() {
        given:
        index.classes['com.example.StartupConfig'] = ['com.example.book.BookServiceSpec', 'com.example.reports.ReportNightlySpec'] as Set
        index.startupTests.addAll(['com.example.book.BookServiceSpec', 'com.example.reports.ReportNightlySpec'])

        when:
        TestSelection s = select([['M', 'app/src/main/groovy/com/example/StartupConfig.groovy']])

        then:
        s.tasks == [':common:test': ['com.example.book.BookServiceSpec', 'com.example.author.AuthorSpec'] as Set]
        s.advisoryTasks == [':app:nightlyTest': ['only startup executes com.example.StartupConfig'] as Set]

        when: 'unit tests are left whole'
        settings.selectUnitTests = false

        then:
        select([['M', 'app/src/main/groovy/com/example/StartupConfig.groovy']]).tasks.isEmpty()
    }

    void 'a class a startup test and another test execute, and any class of an index without startup tests, selects as before'() {
        given:
        index.tests['com.example.book.ShelfControllerSpec'] = [':app:integrationTest'] as Set
        index.classes['com.example.StartupConfig'] = ['com.example.book.BookControllerSpec'] as Set
        index.startupTests.add('com.example.book.BookControllerSpec')

        expect: 'BookGebSpec executes BookController too, and it is no startup test'
        select([['M', 'app/grails-app/controllers/com/example/book/BookController.groovy']]).tasks ==
                [':app:integrationTest': ['com.example.book.BookControllerSpec'] as Set, ':app:gebTest': ['com.example.book.BookGebSpec'] as Set]

        when: 'an index written before startup tests were recorded'
        TestIndex older = TestIndex.fromJson(index.toJson().replaceAll(/(?s),\s*"startupTests": \[[^\]]*\]/, ''))

        then: 'the class only the first test executed selects that test alone'
        older.startupTests.isEmpty()
        older.classes == index.classes
        new TestSelector(older, layout, settings).select(changes([['M', 'app/src/main/groovy/com/example/StartupConfig.groovy']])).tasks ==
                [':app:integrationTest': ['com.example.book.BookControllerSpec'] as Set]
    }

    void 'a change to the URL mappings runs everything'() {
        when:
        TestSelection s = select([['M', 'app/grails-app/controllers/com/example/UrlMappings.groovy'], ['M', 'common/grails-app/services/com/example/book/BookService.groovy']])

        then:
        !s.selective
        s.reason == 'build, configuration or resources changed: app/grails-app/controllers/com/example/UrlMappings.groovy'
        !select([['M', 'api/grails-app/controllers/com/example/api/ApiUrlMappings.groovy']]).selective
    }

    @Unroll
    void 'an interceptor added under grails-app runs everything with its own reason: #path'() {
        when:
        TestSelection s = select([['M', 'common/grails-app/services/com/example/book/BookService.groovy'], ['A', path]])

        then:
        !s.selective
        s.reason == "an added interceptor matches requests by convention, without any other file changing: ${path}"
        s.advisoryTasks.keySet() == [':app:nightlyTest', ':api:nightlyTest', ':common:nightlyTest'] as Set

        where:
        path << ['app/grails-app/controllers/com/example/AuditInterceptor.groovy', 'api/grails-app/controllers/com/example/api/ApiAuditInterceptor.groovy']
    }

    @Unroll
    void 'any other artefact added under grails-app selects like a class added anywhere: #path'() {
        expect:
        select([['M', 'common/grails-app/services/com/example/book/BookService.groovy'], ['A', path]]).selective
        select([['M', 'common/grails-app/services/com/example/book/BookService.groovy'], ['A', path]]).tasks ==
                select([['M', 'common/grails-app/services/com/example/book/BookService.groovy']]).tasks

        where:
        path << ['app/grails-app/services/com/example/AuditService.groovy', 'common/grails-app/taglib/com/example/FormatTagLib.groovy',
                 'api/grails-app/domain/com/example/api/Shipment.groovy', 'app/grails-app/controllers/com/example/AuditController.groovy',
                 'app/src/main/groovy/com/example/AuditInterceptor.groovy']
    }

    void 'a modified or deleted artefact, and a class added outside grails-app, select as the production-class rule says'() {
        expect:
        select([['M', 'app/grails-app/controllers/com/example/book/BookController.groovy']]).selective
        select([['D', 'common/grails-app/services/com/example/book/BookService.groovy']]).selective
        select([['A', 'common/src/main/groovy/com/example/book/Shelf.groovy'], ['M', 'common/grails-app/services/com/example/book/BookService.groovy']]).tasks ==
                select([['M', 'common/grails-app/services/com/example/book/BookService.groovy']]).tasks

        and: 'an added class selects the tests named after it'
        select([['A', 'common/src/main/groovy/com/example/author/Author.groovy']]).tasks ==
                [':common:test': ['com.example.author.AuthorSpec'] as Set, ':common:integrationTest': ['com.example.author.AuthorSpec'] as Set]
    }

    void 'the reasons of several files that run everything are listed together, each with its files'() {
        when:
        TestSelection s = select([['A', 'app/grails-app/controllers/com/example/AuditInterceptor.groovy'], ['M', 'app/build.gradle'],
                                  ['M', 'settings.gradle'], ['A', 'app/grails-app/controllers/com/example/ArchiveInterceptor.groovy']])

        then:
        s.reason == 'an added interceptor matches requests by convention, without any other file changing: ' +
                'app/grails-app/controllers/com/example/AuditInterceptor.groovy, app/grails-app/controllers/com/example/ArchiveInterceptor.groovy; ' +
                'build, configuration or resources changed: app/build.gradle, settings.gradle'
    }

    void 'a change that adds a class and selects no test at all runs everything'() {
        when:
        TestSelection s = select([['A', 'app/src/main/groovy/com/example/PriceRounding.groovy'], ['M', 'README.md']])

        then:
        !s.selective
        s.reason == 'the change adds classes no test is known to reach, and selects no test: com.example.PriceRounding'

        and: 'a test it selects, or an advisory task it recommends, keeps the selection selective'
        select([['A', 'app/src/main/groovy/com/example/PriceRounding.groovy'], ['A', 'app/src/test/groovy/com/example/PriceRoundingSpec.groovy']]).tasks ==
                [':app:test': ['com.example.PriceRoundingSpec'] as Set]
        select([['A', 'app/src/main/groovy/com/example/reports/ReportNightly.groovy']]).selective
        select([['A', 'app/src/main/groovy/com/example/reports/ReportNightly.groovy']]).advisoryTasks.keySet() == [':app:nightlyTest'] as Set

        and: 'a modified class that selects nothing is no reason to run everything'
        select([['M', 'app/src/main/groovy/com/example/PriceRounding.groovy']]).selective
    }

    void 'without the Grails conventions a view is a resource, an asset unmapped, the URL mappings a class, and an added artefact any added class'() {
        given: 'the layout the generic plugin captures for a Grails project, and no conventions'
        BuildLayout plain = new BuildLayout(projects: [plainProject(':app', 'app')])
        settings.conventions = []

        expect:
        new TestSelector(index, plain, settings).select(changes([['M', 'app/grails-app/views/book/show.gsp']])).reason ==
                'build, configuration or resources changed: app/grails-app/views/book/show.gsp'
        new TestSelector(index, plain, settings).select(changes([['M', 'app/grails-app/assets/javascripts/app.js']])).reason ==
                'no rule maps 1 changed files: app/grails-app/assets/javascripts/app.js'
        new TestSelector(index, plain, settings).select(changes([['M', 'app/grails-app/controllers/com/example/UrlMappings.groovy']])).selective
        new TestSelector(index, plain, settings).select(changes([['A', 'app/grails-app/services/com/example/AuditService.groovy']])).reason ==
                'the change adds classes no test is known to reach, and selects no test: com.example.AuditService'
        plain.project(':app').dirs(DirKind.VIEWS).isEmpty()
    }

    void 'the rules of the conventions run after the test-source rule and before the production-class rule'() {
        given:
        settings.conventions = [new GeneratedCodeConventions()]

        expect: 'a production class is the contributed rule\'s'
        select([['M', 'app/src/main/groovy/com/example/OrderGenerated.groovy']]).reason == 'generated code changed: app/src/main/groovy/com/example/OrderGenerated.groovy'

        and: 'a test source is the test-source rule\'s, a full-run file the full-run rule\'s'
        select([['M', 'app/src/integration-test/groovy/com/example/book/BookControllerSpecGenerated.groovy']]).reason.startsWith('no rule maps')
        select([['M', 'app/build.gradle']]).reason.startsWith('build, configuration or resources changed')

        and: 'any other production class the production-class rule\'s'
        select([['M', 'common/grails-app/services/com/example/book/BookService.groovy']]).selective
    }

    @Unroll
    void 'with #name off, #files goes on to the next rule'() {
        given: 'a class only the startup test BookControllerSpec executed, and a constant holder no test executed'
        index.tests['com.example.book.ShelfControllerSpec'] = [':app:integrationTest'] as Set
        index.classes['com.example.StartupConfig'] = ['com.example.book.BookControllerSpec'] as Set
        index.startupTests.add('com.example.book.BookControllerSpec')
        index.unrecordable['com/example/shop/Limit.java'] = ['com.example.shop.Limit'] as Set
        settings.fullRunPaths.addAll(patterns)

        when:
        Object on = outcome(select(files))
        settings.defaultsOff.add(name)
        Object off = outcome(select(files))

        then:
        on == whenOn
        off == whenOff

        where:
        name                        | files                                                                                      | patterns                   || whenOn                                                                                                                                                 | whenOff
        'ignorable-paths'           | [['M', 'README.md'], ['M', 'api/grails-app/services/com/example/api/OrderService.groovy']] | []                         || [':api:integrationTest': ['com.example.api.OrderApiSpec'] as Set]                                                                                      | 'no rule maps 1 changed files: README.md'
        'full-run-paths'            | [['M', 'app/build.gradle']]                                                                | []                         || 'build, configuration or resources changed: app/build.gradle'                                                                                          | 'no rule maps 1 changed files: app/build.gradle'
        'configuration-directories' | [['M', 'app/grails-app/init/com/example/BootStrap.groovy']]                                | ['!**/grails-app/init/**'] || 'build, configuration or resources changed: app/grails-app/init/com/example/BootStrap.groovy'                                                          | [:]
        'resource-directories'      | [['M', 'app/src/main/resources/logback.xml']]                                              | []                         || 'build, configuration or resources changed: app/src/main/resources/logback.xml'                                                                        | 'no rule maps 1 changed files: app/src/main/resources/logback.xml'
        'resource-directories'      | [['M', 'app/grails-app/conf/application.yml']]                                             | []                         || 'build, configuration or resources changed: app/grails-app/conf/application.yml'                                                                       | 'build, configuration or resources changed: app/grails-app/conf/application.yml'
        'test-resource-directories' | [['M', 'app/src/integration-test/resources/fixture.json']]                                 | []                         || 'build, configuration or resources changed: app/src/integration-test/resources/fixture.json'                                                           | 'no rule maps 1 changed files: app/src/integration-test/resources/fixture.json'
        'named-tests'               | [['A', 'common/src/main/groovy/com/example/author/Author.groovy']]                         | []                         || [':common:test': ['com.example.author.AuthorSpec'] as Set, ':common:integrationTest': ['com.example.author.AuthorSpec'] as Set]                        | 'the change adds classes no test is known to reach, and selects no test: com.example.author.Author'
        'startup-classes'           | [['M', 'app/src/main/groovy/com/example/StartupConfig.groovy']]                            | []                         || [':app:integrationTest': ['com.example.book.BookControllerSpec', 'com.example.book.ShelfControllerSpec'] as Set]                                       | [':app:integrationTest': ['com.example.book.BookControllerSpec'] as Set]
        'unrecordable-classes'      | [['M', 'common/src/main/groovy/com/example/shop/Limit.java']]                              | []                         || "${UNRECORDABLE}: common/src/main/groovy/com/example/shop/Limit.java".toString()                                                                       | [:]
        'added-classes'             | [['A', 'app/src/main/groovy/com/example/PriceRounding.groovy']]                            | []                         || 'the change adds classes no test is known to reach, and selects no test: com.example.PriceRounding'                                                    | [:]
        'irrelevant-changes'        | [['M', 'README.md'], ['M', 'docs/design/x.md']]                                            | []                         || 'no relevant changes against the base, running everything'                                                                                             | [:]
        'grails-full-run-paths'     | [['M', 'app/grails-app/controllers/com/example/UrlMappings.groovy']]                       | []                         || 'build, configuration or resources changed: app/grails-app/controllers/com/example/UrlMappings.groovy'                                                 | [:]
        'grails-added-interceptors' | [['A', 'app/grails-app/controllers/com/example/AuditInterceptor.groovy']]                  | []                         || 'an added interceptor matches requests by convention, without any other file changing: app/grails-app/controllers/com/example/AuditInterceptor.groovy' | 'the change adds classes no test is known to reach, and selects no test: com.example.AuditInterceptor'
        'grails-views'              | [['M', 'app/grails-app/views/book/show.gsp']]                                              | []                         || [':app:integrationTest': ['com.example.book.BookControllerSpec'] as Set, ':app:gebTest': ['com.example.book.BookGebSpec'] as Set]                      | 'no rule maps 1 changed files: app/grails-app/views/book/show.gsp'
        'grails-browser-resources'  | [['M', 'api/grails-app/assets/javascripts/order.js']]                                      | []                         || [':api:gebTest': ['com.example.api.OrderGebSpec'] as Set]                                                                                              | 'no rule maps 1 changed files: api/grails-app/assets/javascripts/order.js'
    }

    void 'the defaults that are off are listed by name, and each Grails part is turned off by its own'() {
        expect:
        settings.knownDefaults() == (SelectionSettings.DEFAULTS + ['grails-full-run-paths', 'grails-added-interceptors', 'grails-views',
                                                                   'grails-browser-resources', 'grails-templates']) as Set
        settings.unknownDefaultsOff().isEmpty()

        when:
        settings.defaultsOff.addAll(['grails-views', 'resource-directory'])

        then:
        settings.unknownDefaultsOff() == ['resource-directory'] as Set
        settings.conventionRules()*.getClass()*.simpleName == ['GrailsAddedInterceptorRule', 'BrowserResourceRule']
    }

    /** The tests of each task when the selection is selective, else the reason everything runs. */
    static Object outcome(TestSelection selection) {
        selection.selective ? selection.tasks : selection.reason
    }

    /** A framework that regenerates code in a build step no coverage sees: a change to it runs everything. */
    static class GeneratedCodeConventions extends SelectionConventions {

        @Override
        List<SelectionRule> getRules() {
            [new GeneratedCodeRule()] as List<SelectionRule>
        }
    }

    static class GeneratedCodeRule implements SelectionRule {

        @Override
        boolean apply(ChangedFile change, SelectionContext context) {
            if (!change.path.endsWith('Generated.groovy')) {
                return false
            }
            context.runEverything(change.path, 'generated code changed')
            true
        }
    }

    private static ProjectLayout plainProject(String path, String dir) {
        new ProjectLayout(path: path, dir: dir,
                sourceDirs: ['controllers', 'domain', 'init', 'services', 'taglib'].collect { "${dir}/grails-app/${it}".toString() } + ["${dir}/src/main/groovy".toString()],
                resourceDirs: ["${dir}/src/main/resources".toString()] + ['conf', 'i18n', 'migrations', 'views'].collect { "${dir}/grails-app/${it}".toString() },
                testTasks: TEST_TASKS.collect { String name, String sourceSet ->
                    new TestTaskLayout(path: "${path}:${name}".toString(),
                            sourceDirs: ["${dir}/src/${sourceSet}/groovy".toString()],
                            resourceDirs: ["${dir}/src/${sourceSet}/resources".toString()])
                })
    }

    private static ProjectLayout grailsProject(String path, String dir) {
        GrailsLayoutContribution.withGrailsConventions(plainProject(path, dir))
    }
}
