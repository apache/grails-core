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
package org.apache.grails.gradle.plugin.aot

import spock.lang.Specification
import spock.lang.TempDir

/** Covers reading which actions a traced run left out from what it printed. */
class TracedActionsSpec extends Specification {

    /** Spring Boot's console pattern, which puts a level, a thread and a shortened logger before the message. */
    private static final String PREFIX = '2026-01-01T10:00:00.000Z DEBUG 1 --- [           main] .m.m.Logger : '

    @TempDir
    File temporaryFolder

    private TracedActions printed(String... messages) {
        File log = new File(temporaryFolder, 'trace.log')
        log.setText(messages.collect { String message -> PREFIX + message + '\n' }.join(''), 'UTF-8')
        new TracedActions(log)
    }

    void 'an action that was registered and never invoked was missed'() {
        when:
            TracedActions actions = printed(
                    'Registering controller: namespace=null, name=book, plugin=null, actions=[show, save, index]',
                    'Registering controller: namespace=null, name=author, plugin=null, actions=[index]',
                    'Invoking controller: namespace=null, name=book, plugin=null, action=[index]',
                    'Invoking controller: namespace=null, name=book, plugin=null, action=[index]')

        then: 'in an order that does not change from one trace to the next'
            actions.total == 4
            actions.missed.collect { String controller, Set<String> names -> [controller, names as List] } ==
                    [['author', ['index']], ['book', ['save', 'show']]]
    }

    void 'controllers of one name in two namespaces are told apart'() {
        when:
            TracedActions actions = printed(
                    'Registering controller: namespace=null, name=book, plugin=null, actions=[index]',
                    'Registering controller: namespace=admin, name=book, plugin=null, actions=[index]',
                    'Invoking controller: namespace=null, name=book, plugin=null, action=[index]')

        then:
            actions.total == 2
            actions.missed == ['admin/book': ['index'] as Set]
    }

    void 'the controllers of plugins are left out'() {
        when:
            TracedActions actions = printed(
                    'Registering controller: namespace=null, name=login, plugin=springSecurityCore, actions=[auth, denied]')

        then:
            actions.total == 0
            actions.missed.isEmpty()
    }

    void 'a controller registered again is counted once, and one without actions not at all'() {
        when:
            TracedActions actions = printed(
                    'Registering controller: namespace=null, name=book, plugin=null, actions=[index]',
                    'Registering controller: namespace=null, name=book, plugin=null, actions=[index]',
                    'Registering controller: namespace=null, name=empty, plugin=null, actions=[]')

        then:
            actions.total == 1
            actions.missed == [book: ['index'] as Set]
    }

    void 'what a console pattern puts around a message is not taken for a part of the action'() {
        when:
            TracedActions actions = printed(
                    '[Registering controller: namespace=null, name=book, plugin=null, actions=[index, save$draft]]',
                    '[Invoking controller: namespace=null, name=book, plugin=null, action=[index]]',
                    '"Invoking controller: namespace=null, name=book, plugin=null, action=[save$draft]"}')

        then:
            actions.total == 2
            actions.missed.isEmpty()
    }

    void 'an action named as the URL converter of the application names it is read whole'() {
        when:
            TracedActions actions = printed(
                    'Registering controller: namespace=null, name=book, plugin=null, actions=[show, show-book]',
                    'Invoking controller: namespace=null, name=book, plugin=null, action=[show-book]')

        then:
            actions.missed == [book: ['show'] as Set]
    }

    void 'whether the application printed what it ran is known, also when that was an action of a plugin'() {
        expect:
            printed('Registering controller: namespace=null, name=book, plugin=null, actions=[index]', *more).invocationsPrinted == known

        where:
            more                                                                                 | known
            []                                                                                   | false
            ['Invoking controller: namespace=null, name=login, plugin=security, action=[auth]']   | true
    }

    void 'an application that printed neither message has no known actions'() {
        expect:
            printed('Started Application in 0.05 seconds').total == 0
    }
}
