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
package org.grails.datastore.mapping.mongo.engine

import spock.lang.Specification

class UnconfirmedInstancesSpec extends Specification {

    void 'an added instance is contained until it is removed'() {
        given:
        Object instance = new Object()

        expect:
        !UnconfirmedInstances.contains(instance)

        when:
        UnconfirmedInstances.add(instance)
        UnconfirmedInstances.add(instance)

        then:
        UnconfirmedInstances.contains(instance)

        when:
        UnconfirmedInstances.remove(instance)

        then:
        !UnconfirmedInstances.contains(instance)
    }

    void 'instances are told apart by identity, not by equals'() {
        given:
        Object instance = new AlwaysEqual()
        Object other = new AlwaysEqual()

        when:
        UnconfirmedInstances.add(instance)

        then:
        !UnconfirmedInstances.contains(other)

        when:
        UnconfirmedInstances.remove(other)

        then:
        UnconfirmedInstances.contains(instance)

        cleanup:
        UnconfirmedInstances.remove(instance)
    }

    void 'an instance that changes its hash code is still found'() {
        given:
        List<String> instance = ['a']
        UnconfirmedInstances.add(instance)

        when:
        instance.add('b')

        then:
        UnconfirmedInstances.contains(instance)

        cleanup:
        UnconfirmedInstances.remove(instance)
    }

    private static final class AlwaysEqual {

        @Override
        boolean equals(Object other) {
            true
        }

        @Override
        int hashCode() {
            1
        }
    }
}
