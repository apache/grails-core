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

package org.grails.datastore.gorm.internal

import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSources
import org.grails.datastore.mapping.core.connections.ConnectionSourcesProvider
import spock.lang.Specification

class ValidationConnectionSpec extends Specification {

    private static final Object BOOK = new Object()
    private static final Object OTHER = new Object()

    void 'no connection is named outside a call'() {
        expect:
        ValidationConnection.current() == null
    }

    void 'a named connection is current inside the call and gone after it'() {
        when:
        String inside = ValidationConnection.callNamed('second', BOOK) { ValidationConnection.current() }

        then:
        inside == 'second'
        ValidationConnection.current() == null
    }

    void 'the connection of a datastore is the one the call names, and the default connection names none'() {
        expect:
        ValidationConnection.call(datastoreOf(name), BOOK) { ValidationConnection.current() } == expected

        where:
        name                     | expected
        'third'                  | 'third'
        ConnectionSource.DEFAULT | null
    }

    void 'a datastore that has no connection sources names none'() {
        expect:
        ValidationConnection.call(Stub(Datastore), BOOK) { ValidationConnection.current() } == null
    }

    void 'a call made on the default connection inside a call on another one names none, and the outer one is restored'() {
        when:
        List seen = ValidationConnection.callNamed('third', BOOK) {
            [ValidationConnection.call(datastoreOf(ConnectionSource.DEFAULT), BOOK) { ValidationConnection.current() },
             ValidationConnection.current()]
        }

        then:
        seen == [null, 'third']
    }

    void 'the connection is restored when the call throws'() {
        when:
        ValidationConnection.callNamed('second', BOOK) { throw new IllegalStateException('boom') }

        then:
        thrown(IllegalStateException)
        ValidationConnection.current() == null
    }

    void 'a pinned call keeps its connection against the calls of the validation it runs'() {
        when:
        List seen = ValidationConnection.callPinned('second', BOOK) {
            [ValidationConnection.call(datastoreOf(ConnectionSource.DEFAULT), BOOK) { ValidationConnection.current() },
             ValidationConnection.call(datastoreOf('third'), BOOK) { ValidationConnection.current() },
             ValidationConnection.current()]
        }

        then: 'neither the default connection nor another one replaces it'
        seen == ['second', 'second', 'second']

        and: 'a call made after it is no longer pinned'
        ValidationConnection.call(datastoreOf('third'), BOOK) { ValidationConnection.current() } == 'third'
        ValidationConnection.current() == null
    }

    void 'a pinned call inside another one leaves the pin of the outer call in place'() {
        when:
        List seen = ValidationConnection.callPinned('second', BOOK) {
            ValidationConnection.callPinned('second', BOOK) { }
            [ValidationConnection.call(datastoreOf('third'), BOOK) { ValidationConnection.current() },
             ValidationConnection.call(datastoreOf(ConnectionSource.DEFAULT), BOOK) { ValidationConnection.current() }]
        }

        then: 'the calls the outer validation makes after the inner one are still pinned'
        seen == ['second', 'second']

        and: 'nothing stays pinned after the outer call'
        ValidationConnection.call(datastoreOf('third'), BOOK) { ValidationConnection.current() } == 'third'
    }

    void 'a pinned call without a connection runs as an ordinary call'() {
        expect:
        ValidationConnection.callPinned(null, BOOK) {
            ValidationConnection.call(datastoreOf('third'), BOOK) { ValidationConnection.current() }
        } == 'third'
    }

    void 'a validation of another instance made inside a pinned call names its own connection, and the pinned one is restored'() {
        when:
        List seen = ValidationConnection.callPinned('second', BOOK) {
            [ValidationConnection.call(datastoreOf('third'), OTHER) { ValidationConnection.current() },
             ValidationConnection.call(datastoreOf(ConnectionSource.DEFAULT), OTHER) { ValidationConnection.current() },
             ValidationConnection.current()]
        }

        then:
        seen == ['third', null, 'second']
    }

    void 'the pinned instance keeps its connection when it is validated again inside the validation of another one'() {
        expect:
        ValidationConnection.callPinned('second', BOOK) {
            ValidationConnection.call(datastoreOf('third'), OTHER) {
                ValidationConnection.call(datastoreOf(ConnectionSource.DEFAULT), BOOK) { ValidationConnection.current() }
            }
        } == 'second'
    }

    void 'two instances pinned one inside the other keep their own connections'() {
        when:
        List seen = ValidationConnection.callPinned('second', BOOK) {
            ValidationConnection.callPinned('third', OTHER) {
                [ValidationConnection.call(datastoreOf(ConnectionSource.DEFAULT), BOOK) { ValidationConnection.current() },
                 ValidationConnection.call(datastoreOf(ConnectionSource.DEFAULT), OTHER) { ValidationConnection.current() }]
            }
        }

        then:
        seen == ['second', 'third']
        ValidationConnection.call(datastoreOf('third'), BOOK) { ValidationConnection.current() } == 'third'
    }

    private Datastore datastoreOf(String connection) {
        ConnectionSource source = Stub(ConnectionSource) { getName() >> connection }
        ConnectionSources sources = Stub(ConnectionSources) { getDefaultConnectionSource() >> source }
        return Stub(TestDatastore) { getConnectionSources() >> sources }
    }

    interface TestDatastore extends Datastore, ConnectionSourcesProvider {
    }
}
