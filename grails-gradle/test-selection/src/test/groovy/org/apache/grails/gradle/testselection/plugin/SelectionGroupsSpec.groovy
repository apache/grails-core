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

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome

/**
 * Builds split into groups of unrelated projects, each with its own aggregator: sibling aggregators with nothing on the
 * root project, a flat group formed with {@code testSelection.aggregator}, a nested aggregator inside the root
 * project's group, and the per-project plugin with no aggregator at all.
 */
class SelectionGroupsSpec extends TestSelectionFunctionalSpec {

    /** A project with tests that applies the given plugins. */
    void project(String dir, List<String> pluginIds, String body = '') {
        write("${dir}/build.gradle", "plugins {\n    id 'groovy'\n" + pluginIds.collect { String id -> "    id '${id}'\n" }.join('') + '}\n' +
                body + fixtureWiring())
    }

    void 'sibling aggregators, with no plugin on the root project, index and select their own groups'() {
        given:
        write('settings.gradle', "rootProject.name = 'groups'\ninclude 'store', 'catalog'\n")
        // the aggregator is looked up when it is needed, so the order of the ids does not matter; the Grails aggregate
        // plugin counts as an aggregator like the generic one
        project('store', [GRAILS_PER_PROJECT_PLUGIN, GRAILS_AGGREGATE_PLUGIN])
        project('catalog', [AGGREGATE_PLUGIN])
        groovyClass('store/src/main/groovy', 'com.example.store.BookService', "static String title() { 'title' }")
        spockSpec('store/src/test/groovy', 'com.example.store.BookServiceSpec', "assert BookService.title() == 'title'")
        groovyClass('catalog/src/main/groovy', 'com.example.catalog.Author', "static String name() { 'name' }")
        spockSpec('catalog/src/test/groovy', 'com.example.catalog.AuthorSpec', "assert Author.name() == 'name'")
        initRepository()

        when:
        BuildResult indexing = run('test', '-Pgrails.test.index')

        then: 'each aggregator indexes its own group, in its own build directory'
        outcome(indexing, ':store:testIndex') == TaskOutcome.SUCCESS
        outcome(indexing, ':catalog:testIndex') == TaskOutcome.SUCCESS
        index('store').tests == ['com.example.store.BookServiceSpec': [':store:test'] as Set]
        index('catalog').tests == ['com.example.catalog.AuthorSpec': [':catalog:test'] as Set]
        !new File(projectDir, 'build/test-index.json').exists()

        when: 'one group changes, and each aggregator selects with its own index, also from a reused configuration cache entry'
        file('store/src/main/groovy/com/example/store/BookService.groovy') << '// changed\n'
        run('selectTests')
        BuildResult reused = run('selectTests')

        then:
        reused.output.contains('Configuration cache entry reused')
        selection('store').selective
        selection('store').tasks == [':store:test': ['com.example.store.BookServiceSpec'] as Set]
        selection('store').aggregator == ':store'
        selection('store').scope == [':store:test'] as Set
        selection('store').outsideGroupFiles.isEmpty()

        and: 'the other group selects nothing, and says the change is outside it'
        selection('catalog').selective
        selection('catalog').tasks.isEmpty()
        selection('catalog').scope == [':catalog:test'] as Set
        selection('catalog').outsideGroupFiles == ['store/src/main/groovy/com/example/store/BookService.groovy'] as Set
        selection('catalog').reason == 'no change in the projects of this group; 1 changed files are in other groups\' projects: ' +
                'store/src/main/groovy/com/example/store/BookService.groovy'
        new File(projectDir, 'catalog/build/test-selection.md').text.contains(
                "- Changed files of other groups' projects, left to their own selections: store/src/main/groovy/com/example/store/BookService.groovy")

        when: 'each project applies the selection of its own aggregator'
        clearRan('store')
        clearRan('catalog')
        BuildResult own = run('test', '-Pgrails.test.selection')

        then:
        ran('store') == ['BookServiceSpec'] as Set
        ran('catalog').isEmpty()
        own.output.contains('Test selection: :store:test narrowed to 1 selected test classes')
        outcome(own, ':catalog:test') == TaskOutcome.SKIPPED

        when: 'one group\'s selection is given to every project'
        clearRan('catalog')
        BuildResult shared = run('test', '-Pgrails.test.selection=store/build/test-selection.json')

        then: 'the task it does not cover runs every test class instead of being skipped'
        shared.output.contains('Test selection: :store:test narrowed to 1 selected test classes')
        shared.output.contains('Test selection: :catalog:test runs every test class (the task is outside the selection, which was made for the group of :store)')
        ran('catalog') == ['AuthorSpec'] as Set
    }

    void 'siblings of a flat build form a group with the aggregator property'() {
        given: ':core is configured before :web, the aggregator it names'
        write('settings.gradle', "rootProject.name = 'flat'\ninclude 'admin', 'core', 'web'\n")
        project('admin', [AGGREGATE_PLUGIN])
        project('core', [PER_PROJECT_PLUGIN], "testSelection {\n    aggregator = ':web'\n}\n")
        project('web', [GRAILS_AGGREGATE_PLUGIN], "dependencies {\n    implementation project(':core')\n}\n")
        groovyClass('core/src/main/groovy', 'com.example.core.Book', "static String title() { 'title' }")
        spockSpec('core/src/test/groovy', 'com.example.core.BookSpec', "assert Book.title() == 'title'")
        groovyClass('web/src/main/groovy', 'com.example.web.BookController', "static String show() { com.example.core.Book.title() }")
        spockSpec('web/src/test/groovy', 'com.example.web.BookControllerSpec', "assert BookController.show() == 'title'")
        groovyClass('admin/src/main/groovy', 'com.example.admin.Report', "static String render() { 'report' }")
        spockSpec('admin/src/test/groovy', 'com.example.admin.ReportSpec', "assert Report.render() == 'report'")
        initRepository()

        when:
        BuildResult indexing = run('test', '-Pgrails.test.index')

        then: 'the group of :web is :web and :core'
        outcome(indexing, ':web:testIndex') == TaskOutcome.SUCCESS
        outcome(indexing, ':admin:testIndex') == TaskOutcome.SUCCESS
        index('web').tests == ['com.example.core.BookSpec': [':core:test'] as Set, 'com.example.web.BookControllerSpec': [':web:test'] as Set]
        index('web').classes['com.example.core.Book'] == ['com.example.core.BookSpec', 'com.example.web.BookControllerSpec'] as Set
        index('admin').tests == ['com.example.admin.ReportSpec': [':admin:test'] as Set]

        when:
        file('core/src/main/groovy/com/example/core/Book.groovy') << '// changed\n'
        run('selectTests')

        then:
        selection('web').tasks == [':core:test': ['com.example.core.BookSpec'] as Set, ':web:test': ['com.example.web.BookControllerSpec'] as Set]
        selection('web').scope == [':core:test', ':web:test'] as Set
        selection('admin').selective
        selection('admin').tasks.isEmpty()
        selection('admin').outsideGroupFiles == ['core/src/main/groovy/com/example/core/Book.groovy'] as Set

        when: 'each project applies the selection of its own aggregator'
        clearRan('admin')
        clearRan('core')
        clearRan('web')
        BuildResult result = run('test', '-Pgrails.test.selection')

        then:
        ran('core') == ['BookSpec'] as Set
        ran('web') == ['BookControllerSpec'] as Set
        ran('admin').isEmpty()
        outcome(result, ':admin:test') == TaskOutcome.SKIPPED
    }

    void 'a nested aggregator carves its projects out of the root project\'s group'() {
        given:
        write('settings.gradle', "rootProject.name = 'nested'\ninclude 'app', 'tools', 'tools:cli'\n")
        write('build.gradle', "plugins {\n    id '${AGGREGATE_PLUGIN}'\n}\n")
        write('tools/build.gradle', "plugins {\n    id '${AGGREGATE_PLUGIN}'\n}\n")
        project('app', [PER_PROJECT_PLUGIN])
        project('tools/cli', [PER_PROJECT_PLUGIN])
        groovyClass('app/src/main/groovy', 'com.example.app.Shelf', 'static int size() { 3 }')
        spockSpec('app/src/test/groovy', 'com.example.app.ShelfSpec', 'assert Shelf.size() == 3')
        groovyClass('tools/cli/src/main/groovy', 'com.example.cli.BookImporter', "static String run() { 'imported' }")
        spockSpec('tools/cli/src/test/groovy', 'com.example.cli.BookImporterSpec', "assert BookImporter.run() == 'imported'")
        initRepository()

        when:
        run('test', '-Pgrails.test.index')

        then:
        index().tests == ['com.example.app.ShelfSpec': [':app:test'] as Set]
        index('tools').tests == ['com.example.cli.BookImporterSpec': [':tools:cli:test'] as Set]

        when: 'a change in the nested group'
        write('changes.txt', 'tools/cli/src/main/groovy/com/example/cli/BookImporter.groovy\n')
        run('selectTests', '-Pgrails.test.changedFiles=changes.txt')

        then:
        selection().selective
        selection().tasks.isEmpty()
        selection().scope == [':app:test'] as Set
        selection().outsideGroupFiles == ['tools/cli/src/main/groovy/com/example/cli/BookImporter.groovy'] as Set
        selection('tools').tasks == [':tools:cli:test': ['com.example.cli.BookImporterSpec'] as Set]
        selection('tools').outsideGroupFiles.isEmpty()

        when: 'a build script of the nested group is that group\'s business only'
        write('changes.txt', 'tools/build.gradle\n')
        run('selectTests', '-Pgrails.test.changedFiles=changes.txt')

        then:
        selection().selective
        selection().tasks.isEmpty()
        selection().outsideGroupFiles == ['tools/build.gradle'] as Set
        !selection('tools').selective
        selection('tools').reason.startsWith('build, configuration or resources changed: tools/build.gradle')

        when: 'a change in the root project\'s directory reaches every group'
        write('changes.txt', 'settings.gradle\n')
        run('selectTests', '-Pgrails.test.changedFiles=changes.txt')

        then:
        !selection().selective
        !selection('tools').selective
        selection('tools').reason.startsWith('build, configuration or resources changed: settings.gradle')
        selection('tools').outsideGroupFiles.isEmpty()
    }

    void 'the per-project plugin without any aggregator records and applies, and nothing aggregates'() {
        given:
        write('settings.gradle', "rootProject.name = 'alone'\n")
        project('.', [PER_PROJECT_PLUGIN])
        groovyClass('src/main/groovy', 'com.example.Shelf', 'static int size() { 3 }')
        spockSpec('src/test/groovy', 'com.example.ShelfSpec', 'assert Shelf.size() == 3')
        initRepository()

        when:
        BuildResult indexing = run('test', '-Pgrails.test.index')

        then:
        outcome(indexing, ':test') == TaskOutcome.SUCCESS
        indexing.task(':testIndex') == null
        new File(projectDir, 'build/test-index/test').list().sort() == ['classpath.txt', 'com.example.ShelfSpec.exec', 'com.example.ShelfSpec.startup']

        when:
        clearRan()
        BuildResult applying = run('test', '-Pgrails.test.selection')

        then:
        ran() == ['ShelfSpec'] as Set
        applying.output.contains('build/test-selection.json does not exist; every test of : runs')

        when:
        BuildResult selecting = runAndFail('selectTests')

        then:
        selecting.output.contains("'selectTests' not found")
    }
}
