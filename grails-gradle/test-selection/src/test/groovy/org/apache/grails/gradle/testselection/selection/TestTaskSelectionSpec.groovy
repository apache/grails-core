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

import java.util.function.Predicate

import spock.lang.Specification
import spock.lang.Unroll

class TestTaskSelectionSpec extends Specification {

    static final Predicate<String> SOURCE_PRESENT = { String test -> test != 'com.example.GoneSpec' } as Predicate<String>

    TestSelection selection = new TestSelection(mode: TestSelection.MODE_SELECTED, reason: 'selected from the test index')

    void setup() {
        selection.select(':app:integrationTest', 'com.example.ASpec', 'executes A')
        selection.select(':app:integrationTest', 'com.example.GoneSpec', 'executes A')
        selection.select(':app:test', 'com.example.BookSpec', 'executes A')
    }

    @Unroll
    void '#taskPath with units #units, its own filter #ownFilter and shadow #shadow is #outcome'() {
        given:
        selection.units = units

        when:
        TestTaskSelection decision = TestTaskSelection.decide(selection, taskPath, SOURCE_PRESENT, ownFilter, shadow)

        then:
        decision.taskPath == taskPath
        decision.outcome == outcome
        decision.narrowed == narrowed
        decision.tests == tests
        decision.runs() == runs

        where:
        taskPath               | units | ownFilter | shadow || outcome                           | narrowed | tests                 | runs
        ':app:integrationTest' | true  | false     | false  || TestTaskSelection.Outcome.NARROWED | true     | ['com.example.ASpec'] | true
        ':app:gebTest'         | true  | false     | false  || TestTaskSelection.Outcome.SKIPPED  | true     | []                    | false
        ':app:test'            | true  | false     | false  || TestTaskSelection.Outcome.NARROWED | true     | ['com.example.BookSpec'] | true
        ':app:test'            | false | false     | false  || TestTaskSelection.Outcome.FULL     | false    | []                    | true
        ':app:integrationTest' | true  | true      | false  || TestTaskSelection.Outcome.FULL     | false    | []                    | true
        ':app:integrationTest' | true  | false     | true   || TestTaskSelection.Outcome.SHADOW   | true     | ['com.example.ASpec'] | true
        ':app:gebTest'         | true  | false     | true   || TestTaskSelection.Outcome.SHADOW   | true     | []                    | true
        ':app:integrationTest' | true  | true      | true   || TestTaskSelection.Outcome.SHADOW   | false    | []                    | true
    }

    void 'a full selection leaves every task whole, and without known source directories nothing is dropped'() {
        expect:
        TestTaskSelection.decide(new TestSelection(reason: 'no test index'), ':app:test', SOURCE_PRESENT, false, false).with {
            outcome == TestTaskSelection.Outcome.FULL && reason == 'no test index' && !narrowed
        }
        TestTaskSelection.decide(selection, ':app:integrationTest', null, false, false).tests == ['com.example.ASpec', 'com.example.GoneSpec']
    }

    void 'the logged lines are stable'() {
        given:
        TestTaskSelection narrowed = TestTaskSelection.decide(selection, ':app:integrationTest', SOURCE_PRESENT, false, false)

        expect:
        narrowed.describe() == 'Test selection: :app:integrationTest narrowed to 1 selected test classes'
        narrowed.describeDropped() == 'Test selection: :app:integrationTest drops 1 selected test classes with no source on this branch: com.example.GoneSpec'
        TestTaskSelection.decide(selection, ':app:gebTest', SOURCE_PRESENT, false, false).describe() ==
                'Test selection: :app:gebTest has no selected test classes, skipping'
        TestTaskSelection.decide(selection, ':app:gebTest', SOURCE_PRESENT, false, false).describeDropped() == null
        TestTaskSelection.decide(new TestSelection(reason: 'no test index'), ':app:test', null, false, false).describe() ==
                'Test selection: :app:test runs every test class (no test index)'
        TestTaskSelection.decide(selection, ':app:integrationTest', SOURCE_PRESENT, false, true).describe() ==
                'Test selection: :app:integrationTest runs every test class in shadow mode; the selection would run 1'
        TestTaskSelection.decide(selection, ':app:gebTest', SOURCE_PRESENT, false, true).describe() ==
                'Test selection: :app:gebTest runs every test class in shadow mode; the selection would skip it'
        TestTaskSelection.decide(new TestSelection(reason: 'no test index'), ':app:test', null, false, true).describe() ==
                'Test selection: :app:test runs every test class in shadow mode; the selection would run every test class too (no test index)'
    }

    void 'a task outside the selection\'s scope runs every test class instead of being skipped'() {
        given: 'a selection made for the group of :app, which selects nothing in :app:gebTest'
        selection.aggregator = ':app'
        selection.scope = [':app:integrationTest', ':app:test', ':app:gebTest'] as Set

        expect: 'a task of the group with nothing selected is skipped'
        TestTaskSelection.decide(selection, ':app:gebTest', SOURCE_PRESENT, false, false).outcome == TestTaskSelection.Outcome.SKIPPED

        when: 'a task of another group is given the selection'
        TestTaskSelection outside = TestTaskSelection.decide(selection, ':tools:test', SOURCE_PRESENT, false, false)

        then:
        outside.outcome == TestTaskSelection.Outcome.FULL
        !outside.narrowed
        outside.tests.isEmpty()
        outside.runs()
        outside.describe() == 'Test selection: :tools:test runs every test class (the task is outside the selection, which was made for the group of :app)'

        and: 'in shadow mode the selection would run every test class of it too'
        TestTaskSelection.decide(selection, ':tools:test', SOURCE_PRESENT, false, true).describe() ==
                'Test selection: :tools:test runs every test class in shadow mode; the selection would run every test class too ' +
                '(the task is outside the selection, which was made for the group of :app)'
    }

    void 'a selection without a scope, as written before it had one, decides for every task as before'() {
        expect:
        selection.scope == null
        TestTaskSelection.decide(selection, ':tools:test', SOURCE_PRESENT, false, false).outcome == TestTaskSelection.Outcome.SKIPPED
    }

    void 'a copy shares no state'() {
        given:
        TestTaskSelection decision = TestTaskSelection.decide(selection, ':app:integrationTest', SOURCE_PRESENT, false, false)

        when:
        TestTaskSelection copy = decision.copy()
        copy.tests.clear()

        then:
        copy == TestTaskSelection.decide(selection, ':app:integrationTest', SOURCE_PRESENT, false, false).with { tests = []; it }
        decision.tests == ['com.example.ASpec']
    }
}
