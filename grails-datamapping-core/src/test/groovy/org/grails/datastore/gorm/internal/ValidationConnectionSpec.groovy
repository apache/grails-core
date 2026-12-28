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

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.function.Predicate

import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSources
import org.grails.datastore.mapping.core.connections.ConnectionSourcesProvider

class ValidationConnectionSpec extends Specification {

    static final Predicate<String> MAPPED = { String name -> true } as Predicate<String>
    static final Predicate<String> NOT_MAPPED = { String name -> false } as Predicate<String>

    Object saved = new Object()
    Object other = new Object()

    void 'without a call there is no connection'() {
        expect:
        ValidationConnection.ofInstance(saved) == null
        ValidationConnection.ofCheck(saved, MAPPED) == null
    }

    @Unroll
    void 'inside a call that names #named, the instance of the call is on #expected'() {
        expect:
        ValidationConnection.call((String) named, saved) { ValidationConnection.ofInstance(saved) } == expected
        ValidationConnection.call((String) named, saved) { ValidationConnection.ofCheck(saved, NOT_MAPPED) } == expected

        where:
        named                    || expected
        'second'                 || 'second'
        'third'                  || 'third'
        ConnectionSource.DEFAULT || null
        null                     || null
    }

    @Unroll
    void 'a call for #described is a call for #expected'() {
        given:
        Datastore datastore = null
        if (kind == 'named') {
            Object source = answering([getName: name], ConnectionSource)
            Object sources = answering([getDefaultConnectionSource: source], ConnectionSources)
            datastore = (Datastore) answering([getConnectionSources: sources], Datastore, ConnectionSourcesProvider)
        } else if (kind == 'no sources') {
            datastore = (Datastore) answering([:], Datastore, ConnectionSourcesProvider)
        } else if (kind == 'no provider') {
            datastore = Stub(Datastore)
        }

        expect:
        ValidationConnection.call(datastore, saved) { ValidationConnection.ofInstance(saved) } == expected

        where:
        described                                     | kind          | name                     || expected
        'the datastore of the second connection'      | 'named'       | 'second'                 || 'second'
        'the datastore of the default connection'     | 'named'       | ConnectionSource.DEFAULT || null
        'a datastore whose connections are not there' | 'no sources'  | null                     || null
        'a datastore that has no connections'         | 'no provider' | null                     || null
        'no datastore'                                | 'none'        | null                     || null
    }

    private static Object answering(Map<String, Object> answers, Class... types) {
        Proxy.newProxyInstance(ValidationConnectionSpec.classLoader, types, { Object proxy, Method method, Object[] args ->
            answers[method.name]
        } as InvocationHandler)
    }

    void 'a call for one instance answers for that instance and for no other one'() {
        expect:
        ValidationConnection.callForInstance('second', saved) { ValidationConnection.ofInstance(saved) } == 'second'
        ValidationConnection.callForInstance('second', saved) { ValidationConnection.ofCheck(saved, NOT_MAPPED) } == 'second'
        ValidationConnection.callForInstance('second', saved) { ValidationConnection.ofCheck(other, MAPPED) } == null
    }

    void 'another instance is not the instance of the call'() {
        expect:
        ValidationConnection.call('second', saved) { ValidationConnection.ofInstance(other) } == null
    }

    @Unroll
    void 'the check of another instance, whose class #mapping the connection of the call, runs on #expected'() {
        expect:
        ValidationConnection.call('second', saved) { ValidationConnection.ofCheck(other, mapped) } == expected

        where:
        mapping               | mapped     || expected
        'is mapped to'        | MAPPED     || 'second'
        'is not mapped to'    | NOT_MAPPED || null
    }

    void 'the check of another instance is asked about the connection of the call'() {
        given:
        List<String> asked = []

        when:
        ValidationConnection.call('second', saved) {
            ValidationConnection.ofCheck(other, { String name -> asked << name; true } as Predicate<String>)
        }

        then:
        asked == ['second']
    }

    @Unroll
    void 'a call for #inner made inside a call for second answers #expected, and second again after it'() {
        given:
        Object nested = sameInstance ? saved : other
        String during = null
        String after = null

        when:
        ValidationConnection.call('second', saved) {
            ValidationConnection.call((String) inner, nested) {
                during = ValidationConnection.ofInstance(nested)
            }
            after = ValidationConnection.ofInstance(saved)
        }

        then:
        during == expected
        after == 'second'

        where:
        inner                    | sameInstance || expected
        'third'                  | false        || 'third'
        'third'                  | true         || 'third'
        ConnectionSource.DEFAULT | false        || null
        ConnectionSource.DEFAULT | true         || null
        null                     | false        || null
    }

    void 'a call for the default connection hides the connection of the call around it from a check'() {
        expect:
        ValidationConnection.call('second', saved) {
            ValidationConnection.call(ConnectionSource.DEFAULT, other) { ValidationConnection.ofCheck(saved, MAPPED) }
        } == null
    }

    void 'the outer instance is not the instance of an inner call'() {
        expect:
        ValidationConnection.call('second', saved) {
            ValidationConnection.call('third', other) { ValidationConnection.ofInstance(saved) }
        } == null
    }

    @Unroll
    void 'the connection of the call is gone after work that #outcome'() {
        when:
        try {
            ValidationConnection.call('second', saved, work)
        } catch (IllegalStateException ignored) {
        }

        then:
        ValidationConnection.ofInstance(saved) == null
        ValidationConnection.ofCheck(other, MAPPED) == null

        where:
        outcome   | work
        'returns' | { 'done' }
        'throws'  | { throw new IllegalStateException('refused') }
    }

    void 'the result of the work is returned'() {
        expect:
        ValidationConnection.call('second', saved) { 42 } == 42
    }

    void 'two instances that are equal are still two instances'() {
        given:
        String one = new String('same')
        String two = new String('same')

        expect:
        one == two
        ValidationConnection.call('second', one) { ValidationConnection.ofInstance(two) } == null
    }

    void 'a call on another thread does not answer for this one'() {
        given:
        String seenHere = 'unset'
        Thread started = null

        when:
        ValidationConnection.call('second', saved) {
            started = Thread.start { seenHere = ValidationConnection.ofInstance(saved) }
            started.join()
        }

        then:
        seenHere == null
    }
}
