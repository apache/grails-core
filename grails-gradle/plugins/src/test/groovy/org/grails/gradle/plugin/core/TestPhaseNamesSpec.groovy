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

import spock.lang.Specification

/**
 * The names of the test phases of a project, which {@code grails test-app} and the catalog of the tools
 * know them by: the phase of each {@code Test} task, the unit tests and the integration tests first.
 */
class TestPhaseNamesSpec extends Specification {

    def "the Test tasks #tasks are the phases #phases, in this order"() {
        expect:
        TestPhaseNames.phases(tasks).collect { String phase, String task -> "${phase}=${task}".toString() } == phases

        where:
        tasks                                                         || phases
        ['endToEndTest', 'functionalTest', 'integrationTest', 'test'] || ['unit=test', 'integration=integrationTest', 'end-to-end=endToEndTest', 'functional=functionalTest']
        ['smokeTests', 'smoke']                                       || ['smoke=smoke', 'smoke-tests=smokeTests']
        ['functionalTest', 'integrationTest']                         || ['integration=integrationTest', 'functional=functionalTest']
        []                                                            || []
    }

    def "a task whose phase another task has is the phase of its whole name, or none where that is taken too: #tasks"() {
        expect:
        TestPhaseNames.phases(tasks).collect { String phase, String task -> "${phase}=${task}".toString() } == phases

        where:
        tasks                              || phases
        ['functional', 'functionalTest']   || ['functional=functionalTest']
        ['integration', 'integrationTest'] || ['integration=integrationTest']
        ['test', 'unitTest']               || ['unit=test', 'unit-test=unitTest']
        ['test', 'Test']                   || ['unit=test', 'test=Test']
    }

    def "a phase is asked for by its name, also in camel case: #asked"() {
        given:
        Map<String, String> phases = TestPhaseNames.phases(['test', 'integrationTest', 'endToEndTest'])

        expect:
        TestPhaseNames.find(phases, asked) == found

        where:
        asked         || found
        'unit'        || 'unit'
        'integration' || 'integration'
        'endToEnd'    || 'end-to-end'
        'end-to-end'  || 'end-to-end'
        'functional'  || null
        'test'        || null
    }

    def "a name in camel case is written in lower case with hyphens: #name"() {
        expect:
        TestPhaseNames.hyphenated(name) == hyphenated

        where:
        name        || hyphenated
        'endToEnd'  || 'end-to-end'
        'Smoke'     || 'smoke'
        'end-To'    || 'end-to'
        'aB'        || 'a-b'
        'plain'     || 'plain'
    }
}
