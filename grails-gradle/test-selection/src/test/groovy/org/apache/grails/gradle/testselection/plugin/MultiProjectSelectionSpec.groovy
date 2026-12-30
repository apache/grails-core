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

import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.shadow.ShadowReport
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome

/**
 * The round trip in a multi-project build that is one group: a library in a nested project directory, an application
 * that depends on it, and a root project that only aggregates. The root project applies the Grails aggregate plugin and
 * the other projects the generic per-project plugin, so the root project counts as their aggregator through the generic
 * aggregate plugin the Grails one applies. Also proves the reporting hooks run inside the task actions, with the
 * configuration cache stored and reused.
 *
 * <p>The application's {@code ServiceTest} is a JUnit Jupiter test, so its {@code OtherSpec} is the first test class of
 * the application's test JVM, and {@code HelperSpec} of the library's (see {@link TestSelectionFunctionalSpec}).</p>
 */
class MultiProjectSelectionSpec extends TestSelectionFunctionalSpec {

    void setup() {
        write('settings.gradle', '''\
            rootProject.name = 'multi'
            include 'app'
            include 'libs-geb'
            include 'docs'
            project(':libs-geb').projectDir = file('libs/testing/geb')
            ''')
        write('build.gradle', '''\
            plugins {
                id 'org.apache.grails.gradle.grails-test-selection-aggregate'
            }
            testSelection {
                onSelection { selection ->
                    println "SELECTION-HOOK mode=${selection.mode} selected=${selection.selectedCount()} base=${selection.base}"
                }
                onIndex { index ->
                    println "INDEX-HOOK tests=${index.tests.size()} classes=${index.classes.size()}"
                }
            }
            subprojects {
                pluginManager.withPlugin('org.apache.grails.gradle.test-selection') {
                    testSelection {
                        onTestTask { task ->
                            println "TASK-HOOK ${task.taskPath} ${task.outcome} ${task.tests}"
                        }
                    }
                }
            }
            ''')
        // a JVM project that does not apply the plugin, which the root project's aggregation leaves out. Its
        // mainSourceElements variant has no usage attribute, and its source and resource directories, with a JSON file
        // in them, must not reach the aggregate tasks
        write('docs/build.gradle', '''\
            plugins {
                id 'java'
            }
            ''')
        write('docs/src/main/resources/notes.json', '["not a test selection file"]\n')
        write('libs/testing/geb/build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.test-selection'
            }
            ''' + fixtureWiring())
        write('app/build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.test-selection'
            }
            dependencies {
                implementation project(':libs-geb')
            }
            ''' + fixtureWiring())
        groovyClass('libs/testing/geb/src/main/groovy', 'com.example.lib.Helper', "static String help() { 'help' }")
        spockSpec('libs/testing/geb/src/test/groovy', 'com.example.lib.HelperSpec', "assert Helper.help() == 'help'")
        groovyClass('app/src/main/groovy', 'com.example.app.Service', "static String serve() { com.example.lib.Helper.help() + '!' }")
        groovyClass('app/src/main/groovy', 'com.example.app.Other', "static String other() { 'other' }")
        jupiterTest('app/src/test/java', 'com.example.app.ServiceTest', 'Service.serve().equals("help!")')
        spockSpec('app/src/test/groovy', 'com.example.app.OtherSpec', "assert Other.other() == 'other'")
        initRepository()
    }

    void 'the index covers classes of the projects a test depends on, and a change in the library selects tests of both projects'() {
        when:
        BuildResult indexing = run('test', '-Pgrails.test.index')

        then:
        outcome(indexing, ':app:test') == TaskOutcome.SUCCESS
        outcome(indexing, ':libs-geb:test') == TaskOutcome.SUCCESS
        outcome(indexing, ':testIndex') == TaskOutcome.SUCCESS
        indexing.output.contains('INDEX-HOOK tests=3 classes=3')
        index().tests == ['com.example.app.OtherSpec': [':app:test'] as Set, 'com.example.app.ServiceTest': [':app:test'] as Set,
                          'com.example.lib.HelperSpec': [':libs-geb:test'] as Set]
        index().classes['com.example.lib.Helper'] == ['com.example.lib.HelperSpec', 'com.example.app.ServiceTest'] as Set
        index().classes['com.example.app.Service'] == ['com.example.app.ServiceTest'] as Set
        index().startupTests == ['com.example.app.OtherSpec', 'com.example.lib.HelperSpec'] as Set

        when:
        file('libs/testing/geb/src/main/groovy/com/example/lib/Helper.groovy') << '// changed\n'
        BuildResult select = run('selectTests', '-Pgrails.test.index.file=build/test-index.json')

        then:
        selection().tasks == [':app:test': ['com.example.app.ServiceTest'] as Set, ':libs-geb:test': ['com.example.lib.HelperSpec'] as Set]
        select.output.contains("SELECTION-HOOK mode=selected selected=2 base=${head()}")

        and: 'the whole build is the root project\'s group'
        selection().aggregator == ':'
        selection().scope == [':app:test', ':libs-geb:test'] as Set
        selection().outsideGroupFiles.isEmpty()

        and: 'the layout names the nested project directory, and leaves out the project without the plugin'
        BuildLayout layout = BuildLayout.load(new File(projectDir, 'build/test-selection-layout.json'))
        layout.projects*.path == [':', ':app', ':libs-geb']
        layout.project(':libs-geb').dir == 'libs/testing/geb'
        layout.project(':libs-geb').testTasks*.sourceDirs.flatten().contains('libs/testing/geb/src/test/groovy')

        when:
        clearRan('app')
        clearRan('libs/testing/geb')
        BuildResult narrowed = run('test', '-Pgrails.test.selection=build/test-selection.json')

        then:
        ran('app') == ['ServiceTest'] as Set
        ran('libs/testing/geb') == ['HelperSpec'] as Set
        narrowed.output.contains('TASK-HOOK :app:test NARROWED [com.example.app.ServiceTest]')
    }

    void 'a change in the application skips the library tests, and the hooks run again when the configuration cache is reused'() {
        given:
        run('test', '-Pgrails.test.index')
        file('app/src/main/groovy/com/example/app/Service.groovy') << '// changed\n'

        when:
        BuildResult stored = run('selectTests', '-Pgrails.test.index.file=build/test-index.json')
        BuildResult reused = run('selectTests', '-Pgrails.test.index.file=build/test-index.json')

        then:
        selection().tasks == [':app:test': ['com.example.app.ServiceTest'] as Set]
        stored.output.contains('Configuration cache entry stored')
        stored.output.contains('SELECTION-HOOK mode=selected selected=1')
        reused.output.contains('Configuration cache entry reused')
        reused.output.contains('SELECTION-HOOK mode=selected selected=1')

        when:
        clearRan('app')
        clearRan('libs/testing/geb')
        BuildResult first = run('test', '-Pgrails.test.selection=build/test-selection.json')
        BuildResult second = run('test', '-Pgrails.test.selection=build/test-selection.json')

        then:
        ran('app') == ['ServiceTest'] as Set
        ran('libs/testing/geb').isEmpty()
        outcome(first, ':libs-geb:test') == TaskOutcome.SKIPPED
        first.output.contains('Test selection: :libs-geb:test has no selected test classes, skipping')
        first.output.contains('TASK-HOOK :libs-geb:test SKIPPED []')
        first.output.contains('TASK-HOOK :app:test NARROWED [com.example.app.ServiceTest]')

        and: 'on reuse the test task is up to date, and the decision is still logged and reported'
        second.output.contains('Configuration cache entry reused')
        outcome(second, ':app:test') == TaskOutcome.UP_TO_DATE
        second.output.contains('Test selection: :app:test narrowed to 1 selected test classes')
        second.output.contains('TASK-HOOK :app:test NARROWED [com.example.app.ServiceTest]')
        second.output.contains('TASK-HOOK :libs-geb:test SKIPPED []')
    }

    void 'a selected test whose source is gone on the branch is dropped'() {
        given: 'a selection made for a test that no longer exists'
        run('test', '-Pgrails.test.index')
        file('app/src/main/groovy/com/example/app/Service.groovy') << '// changed\n'
        run('selectTests', '-Pgrails.test.index.file=build/test-index.json')
        assert file('app/src/test/java/com/example/app/ServiceTest.java').delete()

        when:
        BuildResult result = run('test', '-Pgrails.test.selection=build/test-selection.json')

        then:
        result.output.contains('Test selection: :app:test drops 1 selected test classes with no source on this branch: com.example.app.ServiceTest')
        outcome(result, ':app:test') == TaskOutcome.SKIPPED
    }

    void 'the shadow report aggregates the projects with the plugin, and a JVM project without it reaches no aggregate task'() {
        given:
        run('test', '-Pgrails.test.index')
        file('app/src/main/groovy/com/example/app/Service.groovy') << '// changed\n'
        run('selectTests', '-Pgrails.test.index.file=build/test-index.json')

        when:
        BuildResult result = run('test', '-Pgrails.test.selection=build/test-selection.json', '-Pgrails.test.selection.shadow')

        then: 'the layout and the shadow report hold the projects with the plugin, and nothing of the other project'
        BuildLayout.load(new File(projectDir, 'build/test-selection-layout.json')).projects*.path == [':', ':app', ':libs-geb']
        outcome(result, ':testSelectionShadowReport') == TaskOutcome.SUCCESS
        ShadowReport report = ShadowReport.load(new File(projectDir, 'build/test-selection-shadow.json'))
        report.tasks.keySet() == [':app:test', ':libs-geb:test'] as Set
        report.executedCount() == 3
        report.tasks[':app:test'].outside() == ['com.example.app.OtherSpec'] as Set
        report.tasks[':libs-geb:test'].outside() == ['com.example.lib.HelperSpec'] as Set
    }
}
