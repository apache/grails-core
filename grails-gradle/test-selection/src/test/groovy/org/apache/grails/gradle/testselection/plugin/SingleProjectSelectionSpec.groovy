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

import org.apache.grails.gradle.testselection.selection.TestSelection
import org.apache.grails.gradle.testselection.shadow.ShadowReport
import org.apache.grails.gradle.testselection.shadow.ShadowTaskResult
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome

/**
 * The round trip in a single-project build, which applies the aggregate plugin, with the real recorder and JaCoCo
 * agent: record, index, select, run the selection.
 */
class SingleProjectSelectionSpec extends TestSelectionFunctionalSpec {

    void setup() {
        write('settings.gradle', "rootProject.name = 'single'\n")
        write('build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.grails-test-selection-aggregate'
            }
            ''' + fixtureWiring())
        groovyClass('src/main/groovy', 'com.example.Alpha', "static String hello() { 'alpha' }")
        groovyClass('src/main/groovy', 'com.example.Beta', "static String hello() { 'beta' }")
        spockSpec('src/test/groovy', 'com.example.AlphaSpec', "assert Alpha.hello() == 'alpha'")
        write('src/test/java/com/example/BetaTest.java', '''\
            package com.example;

            import java.io.File;
            import java.io.FileWriter;
            import java.io.IOException;

            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;

            import static org.junit.jupiter.api.Assertions.assertEquals;
            import static org.junit.jupiter.api.Assertions.assertFalse;

            class BetaTest {

                static void ran(String name) throws IOException {
                    new File("build").mkdirs();
                    try (FileWriter writer = new FileWriter("build/ran.txt", true)) {
                        writer.write(name + "\\n");
                    }
                }

                @Test
                void outer() throws IOException {
                    ran("BetaTest");
                    assertEquals("beta", Beta.hello());
                    assertFalse(new File("fail-BetaTest").exists());
                }

                @Nested
                class Inner {

                    @Test
                    void inner() throws IOException {
                        ran("BetaTest.Inner");
                        assertEquals("beta", Beta.hello());
                    }
                }
            }
            ''')
        initRepository()
    }

    void 'an indexing run records each outermost test class, and testIndex folds the recordings into the index'() {
        when:
        BuildResult result = run('test', '-Pgrails.test.index')

        then: 'testIndex finalizes the test task'
        outcome(result, ':test') == TaskOutcome.SUCCESS
        outcome(result, ':testIndex') == TaskOutcome.SUCCESS
        result.output.contains('Test index: 2 test classes over :test, 2 classes')

        and: 'one execution-data file per outermost test class, the nested JUnit class folded into its outer class'
        new File(projectDir, 'build/test-index/test').list().sort() == ['com.example.AlphaSpec.exec', 'com.example.BetaTest.exec']

        and: 'the JaCoCo file of the task still gets everything the tests ran'
        new File(projectDir, 'build/jacoco/test.exec').length() > 0

        and: 'the index maps each class to the test that executed it, from the commit of the checkout'
        index().commit == head()
        index().tests == ['com.example.AlphaSpec': [':test'] as Set, 'com.example.BetaTest': [':test'] as Set]
        index().classes == ['com.example.Alpha': ['com.example.AlphaSpec'] as Set, 'com.example.Beta': ['com.example.BetaTest'] as Set]
    }

    void 'a selection narrows the test task to the Spock specification of the changed class'() {
        given:
        run('test', '-Pgrails.test.index')
        file('src/main/groovy/com/example/Alpha.groovy') << '// changed\n'

        when:
        run('selectTests', '-Pgrails.test.index.file=build/test-index.json')

        then:
        selection().selective
        selection().tasks == [':test': ['com.example.AlphaSpec'] as Set]
        selection().base == head()
        selection().head == head()
        selection().indexCommit == head()
        new File(projectDir, 'build/test-selection.md').text.contains('com.example.AlphaSpec: executes com.example.Alpha')
        new File(projectDir, 'build/test-selection-layout.json').text.contains('src/test/java')

        when:
        clearRan()
        BuildResult result = run('test', '-Pgrails.test.selection=build/test-selection.json')

        then:
        ran() == ['AlphaSpec'] as Set
        result.output.contains('Test selection: :test narrowed to 1 selected test classes')
    }

    void 'a selected JUnit class runs its nested classes, and a reused configuration cache entry applies the same selection'() {
        given:
        run('test', '-Pgrails.test.index')
        file('src/main/groovy/com/example/Beta.groovy') << '// changed\n'
        run('selectTests', '-Pgrails.test.index.file=build/test-index.json')

        when:
        clearRan()
        BuildResult first = run('cleanTest', 'test', '-Pgrails.test.selection=build/test-selection.json')
        Set<String> firstRan = ran()
        clearRan()
        BuildResult second = run('cleanTest', 'test', '-Pgrails.test.selection=build/test-selection.json')

        then:
        firstRan == ['BetaTest', 'BetaTest.Inner'] as Set
        ran() == firstRan
        first.output.contains('Configuration cache entry stored')
        first.output.contains('Test selection: :test narrowed to 1 selected test classes')
        second.output.contains('Configuration cache entry reused')
        second.output.contains('Test selection: :test narrowed to 1 selected test classes')
    }

    void 'a step between selectTests and the test run can rewrite the selection, and the next run applies the rewritten file'() {
        given:
        run('test', '-Pgrails.test.index')
        file('src/main/groovy/com/example/Alpha.groovy') << '// changed\n'
        run('selectTests', '-Pgrails.test.index.file=build/test-index.json')
        clearRan()
        run('test', '-Pgrails.test.selection=build/test-selection.json')
        assert ran() == ['AlphaSpec'] as Set

        when: 'a reviewer adds a test through the public model, as a step of its own would'
        File selectionFile = new File(projectDir, 'build/test-selection.json')
        TestSelection reviewed = TestSelection.load(selectionFile)
        reviewed.select(':test', 'com.example.BetaTest', 'reviewer: Alpha and Beta share a format')
        selectionFile.text = reviewed.toJson()
        clearRan()
        BuildResult result = run('test', '-Pgrails.test.selection=build/test-selection.json')

        then: 'the changed file invalidates the configuration cache entry, and the added test runs'
        !result.output.contains('Configuration cache entry reused')
        result.output.contains('Test selection: :test narrowed to 2 selected test classes')
        ran() == ['AlphaSpec', 'BetaTest', 'BetaTest.Inner'] as Set

        when: 'the reviewer decides everything must run'
        reviewed.full('reviewer: the change reaches the shared format')
        selectionFile.text = reviewed.toJson()
        clearRan()
        BuildResult full = run('test', '-Pgrails.test.selection=build/test-selection.json')

        then:
        full.output.contains('Test selection: :test runs every test class (reviewer: the change reaches the shared format)')
        ran() == ['AlphaSpec', 'BetaTest', 'BetaTest.Inner'] as Set
    }

    void 'a test task with nothing selected is skipped'() {
        given: 'a new class, which no test executes or is named after'
        run('test', '-Pgrails.test.index')
        groovyClass('src/main/groovy', 'com.example.Gamma')
        run('selectTests', '-Pgrails.test.index.file=build/test-index.json')

        expect:
        selection().selective
        selection().tasks.isEmpty()

        when:
        clearRan()
        BuildResult result = run('test', '-Pgrails.test.selection=build/test-selection.json')

        then:
        outcome(result, ':test') == TaskOutcome.SKIPPED
        result.output.contains('Test selection: :test has no selected test classes, skipping')
        ran().isEmpty()
    }

    void 'shadow mode runs every test, and the report names the failures the selection would have missed'() {
        given: 'a selection of AlphaSpec, and a failing BetaTest outside it'
        run('test', '-Pgrails.test.index')
        file('src/main/groovy/com/example/Alpha.groovy') << '// changed\n'
        run('selectTests', '-Pgrails.test.index.file=build/test-index.json')
        file('fail-BetaTest').text = ''
        file('build.gradle') << '''
            testSelection {
                onShadowReport { report ->
                    println "SHADOW-HOOK escapes=${report.escapeCount()} outside=${report.outsideCount()} executed=${report.executedCount()}"
                }
            }
            '''.stripIndent()

        when:
        clearRan()
        BuildResult result = runAndFail('test', '-Pgrails.test.selection=build/test-selection.json', '-Pgrails.test.selection.shadow')

        then: 'everything ran, and the report ran after the failing test task'
        ran() == ['AlphaSpec', 'BetaTest', 'BetaTest.Inner'] as Set
        outcome(result, ':test') == TaskOutcome.FAILED
        outcome(result, ':testSelectionShadowReport') == TaskOutcome.SUCCESS
        result.output.contains('Test selection: :test runs every test class in shadow mode; the selection would run 1')
        result.output.contains('SHADOW-HOOK escapes=1 outside=1 executed=2')

        and:
        ShadowTaskResult task = ShadowTaskResult.fromJson(new File(projectDir, 'build/test-selection-shadow/test.json').text)
        task.narrowed
        task.selected == ['com.example.AlphaSpec'] as Set
        task.executed == ['com.example.AlphaSpec', 'com.example.BetaTest'] as Set
        task.failed == ['com.example.BetaTest'] as Set
        task.escapes() == ['com.example.BetaTest'] as Set
        ShadowReport.load(new File(projectDir, 'build/test-selection-shadow.json')).escapes() == [':test': ['com.example.BetaTest'] as Set]
        new File(projectDir, 'build/test-selection-shadow.md').text.contains('- :test com.example.BetaTest')
    }

    void 'without a selection nothing changes'() {
        when:
        clearRan()
        BuildResult result = run('test')

        then:
        outcome(result, ':test') == TaskOutcome.SUCCESS
        ran() == ['AlphaSpec', 'BetaTest', 'BetaTest.Inner'] as Set
        !result.output.contains('Test selection:')
        !new File(projectDir, 'build/test-index').exists()
        result.task(':testIndex') == null
    }
}
