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
package org.apache.grails.gradle.testselection.shadow

import spock.lang.Specification

class ShadowReportSpec extends Specification {

    ShadowTaskResult narrowed = new ShadowTaskResult(taskPath: ':app:integrationTest', narrowed: true,
            selected: ['a.SelectedSpec', 'a.NotRunSpec'] as Set,
            executed: ['a.SelectedSpec', 'a.OtherSpec', 'a.EscapedSpec'] as Set,
            failed: ['a.SelectedSpec', 'a.EscapedSpec'] as Set)

    ShadowTaskResult whole = new ShadowTaskResult(taskPath: ':app:test', narrowed: false,
            executed: ['a.WholeSpec'] as Set, failed: ['a.WholeSpec'] as Set)

    void 'a task result tells the test classes outside the selection, and the failures among them from those inside'() {
        expect:
        narrowed.outside() == ['a.OtherSpec', 'a.EscapedSpec'] as Set
        narrowed.escapes() == ['a.EscapedSpec'] as Set
        narrowed.caught() == ['a.SelectedSpec'] as Set

        and: 'a task the selection leaves whole has nothing outside it'
        whole.outside().isEmpty()
        whole.escapes().isEmpty()
        whole.caught() == ['a.WholeSpec'] as Set
    }

    void 'a nested class counts as its outermost class'() {
        expect:
        ShadowTaskResult.outermost('com.example.OuterTest$Inner$Deeper') == 'com.example.OuterTest'
        ShadowTaskResult.outermost('com/example/OuterTest') == 'com.example.OuterTest'
    }

    void 'a task result round-trips through json, and another version is refused'() {
        expect:
        ShadowTaskResult.fromJson(narrowed.toJson()) == narrowed

        when:
        ShadowTaskResult.fromJson('{"version": 9}')

        then:
        thrown(IllegalArgumentException)
    }

    void 'the report adds up the tasks'() {
        given:
        ShadowReport report = new ShadowReport()
        report.add(narrowed)
        report.add(whole)

        expect:
        report.executedCount() == 4
        report.outsideCount() == 2
        report.escapeCount() == 1
        report.caughtCount() == 2
        report.savings() == 0.5d
        report.escapes() == [':app:integrationTest': ['a.EscapedSpec'] as Set]

        and:
        String md = report.toMarkdown()
        md.contains('- Test classes run: 4 in 2 tasks')
        md.contains('- Outside the selection: 2 (50.0% would not have run)')
        md.contains('- Escapes, failed outside the selection: 1')
        md.contains('- :app:integrationTest a.EscapedSpec')
        md.contains('| :app:integrationTest | yes | 3 | 1 | 2 | 1 |')
        md.contains('| :app:test | no | 1 | all | 0 | 0 |')

        and:
        ShadowReport loaded = ShadowReport.fromJson(report.toJson())
        loaded.tasks == report.tasks
        loaded.toJson() == report.toJson()
    }

    void 'an empty report saves nothing'() {
        expect:
        new ShadowReport().savings() == 0d
        new ShadowReport().toMarkdown().contains('- Test classes run: 0 in 0 tasks')
    }
}
