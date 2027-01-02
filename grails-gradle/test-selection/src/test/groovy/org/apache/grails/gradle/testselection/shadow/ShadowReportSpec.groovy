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

import spock.lang.Shared
import spock.lang.Specification

class ShadowReportSpec extends Specification {

    @Shared
    ShadowTaskResult narrowed = new ShadowTaskResult(taskPath: ':app:integrationTest', narrowed: true,
            selected: ['a.SelectedSpec', 'a.NotRunSpec'] as Set,
            executed: ['a.SelectedSpec', 'a.OtherSpec', 'a.EscapedSpec'] as Set,
            failed: ['a.SelectedSpec', 'a.EscapedSpec'] as Set,
            durations: ['a.SelectedSpec': 1000L, 'a.OtherSpec': 3000L, 'a.EscapedSpec': 500L])

    @Shared
    ShadowTaskResult whole = new ShadowTaskResult(taskPath: ':app:test', narrowed: false,
            executed: ['a.WholeSpec'] as Set, failed: ['a.WholeSpec'] as Set, durations: ['a.WholeSpec': 2000L])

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

    void 'the time of the test classes: #which'() {
        expect:
        result.millis(tests(result)) == millis

        where:
        which                                          | result                                   | tests                                          || millis
        'every class that ran'                         | narrowed                                 | { ShadowTaskResult r -> r.executed }           || 4500L
        'the classes the selection would have run'     | narrowed                                 | { ShadowTaskResult r -> r.wouldRun() }         || 1000L
        'the classes outside the selection'            | narrowed                                 | { ShadowTaskResult r -> r.outside() }          || 3500L
        'the escapes'                                  | narrowed                                 | { ShadowTaskResult r -> r.escapes() }          || 500L
        'a task the selection leaves whole'            | whole                                    | { ShadowTaskResult r -> r.wouldRun() }         || 2000L
        'a result written before durations existed'    | ShadowTaskResult.fromJson(LEGACY_RESULT) | { ShadowTaskResult r -> r.executed }           || 0L
    }

    static final String LEGACY_RESULT = '{"version": 1, "taskPath": ":app:test", "narrowed": true, "selected": ["a.ASpec"], ' +
            '"executed": ["a.ASpec", "a.BSpec"], "failed": []}'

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

        and: 'the time of all test classes, of those the selection would have run, of those outside it and of the escapes'
        report.executedMillis() == 6500L
        report.wouldRunMillis() == 3000L
        report.outsideMillis() == 3500L
        report.escapesMillis() == 500L
        Math.round(report.timeSavings() * 1000) == 538L

        and:
        String md = report.toMarkdown()
        md.contains('- Test classes run: 4 in 2 tasks')
        md.contains('- Outside the selection: 2 (50.0% would not have run)')
        md.contains('- Escapes, failed outside the selection: 1')
        md.contains('- :app:integrationTest a.EscapedSpec')
        md.contains('| :app:integrationTest | yes | 3 | 1 | 2 | 1 |')
        md.contains('| :app:test | no | 1 | all | 0 | 0 |')
        md.contains('- Test classes run: 4 in 2 tasks, 6.5 s\n')
        md.contains('- Outside the selection: 2 (50.0% would not have run), 3.5 s (53.8% of the time)\n')
        md.contains('- The selection would have run: 2, 3.0 s\n')
        md.contains('- Escapes, failed outside the selection: 1, 0.5 s\n')
        md.contains('- :app:integrationTest a.EscapedSpec (0.5 s)\n')
        md.contains('| :app:integrationTest | yes | 3 | 1 | 2 | 1 | 4.5 s | 1.0 s |\n')
        md.contains('| :app:test | no | 1 | all | 0 | 0 | 2.0 s | 2.0 s |\n')

        and:
        ShadowReport loaded = ShadowReport.fromJson(report.toJson())
        loaded.tasks == report.tasks
        loaded.toJson() == report.toJson()
        report.toJson().contains('"escapesMillis": 500')
        report.toJson().contains('"wouldRunMillis": 3000')
    }

    void 'an empty report saves nothing'() {
        expect:
        new ShadowReport().savings() == 0d
        new ShadowReport().toMarkdown().contains('- Test classes run: 0 in 0 tasks')
    }
}
