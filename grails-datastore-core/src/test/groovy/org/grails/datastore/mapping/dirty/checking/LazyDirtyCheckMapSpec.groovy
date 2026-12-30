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
package org.grails.datastore.mapping.dirty.checking

import spock.lang.Specification

class LazyDirtyCheckMapSpec extends Specification {

    def 'a map without changes behaves as an empty map'() {
        given:
        def map = new LazyDirtyCheckMap()

        expect:
        map.isEmpty()
        map.size() == 0
        !map.containsKey('name')
        !map.containsValue('foo')
        map.get('name') == null
        map.remove('name') == null
        map.equals([:])
        [:].equals(map)
        map.hashCode() == [:].hashCode()
        map.toString() == '{}'

        when:
        map.clear()

        then:
        map.isEmpty()
    }

    def 'a map with changes behaves as the map of them, in the order they were made'() {
        given:
        def map = new LazyDirtyCheckMap()

        when:
        map.put('name', 'foo')
        map.putAll([age: null])
        def expected = [name: 'foo', age: null]

        then:
        map.size() == 2
        !map.isEmpty()
        map.containsKey('age')
        map.containsValue('foo')
        map.get('name') == 'foo'
        map.keySet() as List == ['name', 'age']
        map.values() as List == ['foo', null]
        map.equals(expected)
        expected.equals(map)
        map.hashCode() == expected.hashCode()
        map.toString() == '{name=foo, age=null}'

        when:
        def removed = map.remove('name')

        then:
        removed == 'foo'
        map.keySet() as List == ['age']

        when:
        map.clear()

        then:
        map.isEmpty()
    }

    def 'views taken before the first change show it'() {
        given:
        def map = new LazyDirtyCheckMap()
        def keys = map.keySet()
        def values = map.values()
        def entries = map.entrySet()

        when:
        map.put('name', 'foo')

        then:
        keys == ['name'] as Set
        values as List == ['foo']
        entries*.key == ['name']
    }

    def 'a map can be serialized'() {
        given:
        def map = new LazyDirtyCheckMap()
        map.put('name', 'foo')
        def bytes = new ByteArrayOutputStream()

        when:
        new ObjectOutputStream(bytes).writeObject(map)
        def copy = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject()

        then:
        copy instanceof LazyDirtyCheckMap
        copy.equals(map)
    }
}
