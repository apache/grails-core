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
package org.grails.gradle.plugin.core

import org.gradle.api.GradleException
import spock.lang.Specification
import spock.lang.TempDir

/**
 * What {@code checkTestFilterMatched} makes of the numbers of tests the test tasks wrote: a filter is
 * matched when a test task that ran in this build ran a test, whatever the others wrote.
 */
class TestFilterMatchCheckSpec extends Specification {

    @TempDir
    File directory

    def "without a filter nothing is checked, whatever the test tasks ran"() {
        when:
        TestFilterMatchCheck.check([], [':test', ':integrationTest'], [] as Set, [:])

        then:
        noExceptionThrown()
    }

    def "a filter that a task which ran counted tests for is matched: #counted"() {
        given:
        Map<String, File> counts = [':test': count('test', unit), ':integrationTest': count('integrationTest', integration)]

        when:
        TestFilterMatchCheck.check(['BookSpec'], [':test', ':integrationTest'], [':test', ':integrationTest'] as Set, counts)

        then:
        noExceptionThrown()

        where:
        unit | integration
        '3'  | '0'
        null | '2'
        'x'  | ' 1 '

        counted = "unit tests ${unit}, integration tests ${integration}"
    }

    def "a count that is not there or is no number counts no test: #what"() {
        given:
        Map<String, File> counts = named ? [':test': count('test', written)] : [:]

        when:
        TestFilterMatchCheck.check(['BookSpec'], [':test'], [':test'] as Set, counts)

        then:
        GradleException e = thrown()
        e.message.startsWith('No tests found for the given filter (BookSpec) in the test task :test: ')

        where:
        what                           | named | written
        'a task without test classes'  | true  | null
        'a task without a count file'  | false | null
        'a file that holds no number'  | true  | 'seven'
        'a file that holds nothing'    | true  | ''
    }

    def "a task that did not run is not counted, whatever an earlier build left for it"() {
        given:
        Map<String, File> counts = [':test': count('test', '0'), ':integrationTest': count('integrationTest', '5')]

        when:
        TestFilterMatchCheck.check(['BookSpec', '*AuthorSpec'], [':test', ':integrationTest'], [':test'] as Set, counts)

        then:
        GradleException e = thrown()
        e.message.startsWith('No tests found for the given filter (BookSpec, *AuthorSpec) in the test task :test; :integrationTest was skipped: ')
    }

    // the number of tests a task wrote, or no file at all
    private File count(String task, String text) {
        File file = new File(directory, "${task}.count")
        if (text != null) {
            file.setText(text, 'UTF-8')
        }
        file
    }
}
