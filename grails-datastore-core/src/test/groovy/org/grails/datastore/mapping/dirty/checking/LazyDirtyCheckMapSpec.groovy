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

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.reflect.EntityReflector

/**
 * The map that holds the changes of a tracked instance is created when it is first needed, which the state of the
 * instance does not show.
 */
class LazyDirtyCheckMapSpec extends Specification {

    EntityReflector reflector = new KeyValueMappingContext('test').addPersistentEntity(LazilyTrackedItem).reflector
    LazilyTrackedItem item = new LazilyTrackedItem(name: 'foo')

    def setup() {
        item.trackChanges()
    }

    def 'the state of an instance without changes behaves as an empty map'() {
        given:
        def state = reflector.getDirtyCheckingState(item)

        expect:
        state.isEmpty()
        state.size() == 0
        !state.containsKey('name')
        !state.containsValue('foo')
        state.get('name') == null
        state.remove('name') == null
        state.equals([:])
        [:].equals(state)
        state.hashCode() == [:].hashCode()
        state.toString() == '{}'

        when:
        state.clear()

        then:
        state.isEmpty()
        !item.hasChanged()
    }

    def 'the state of an instance with changes behaves as the map of them, in the order they were made'() {
        given:
        def state = reflector.getDirtyCheckingState(item)

        when:
        item.markDirty('name', 'bar')
        item.markDirty('age', 5)
        def expected = [name: 'foo', age: null]

        then:
        state.size() == 2
        !state.isEmpty()
        state.containsKey('age')
        state.containsValue('foo')
        state.get('name') == 'foo'
        state.keySet() as List == ['name', 'age']
        state.values() as List == ['foo', null]
        state.equals(expected)
        expected.equals(state)
        state.hashCode() == expected.hashCode()
        state.toString() == '{name=foo, age=null}'

        when:
        def removed = state.remove('name')

        then:
        removed == 'foo'
        item.listDirtyPropertyNames() == ['age']

        when:
        state.clear()

        then:
        !item.hasChanged()
    }

    def 'changes added to the state are changes of the instance'() {
        when:
        reflector.getDirtyCheckingState(item).putAll([name: 'original', age: null])

        then:
        item.listDirtyPropertyNames() == ['name', 'age']
        item.getOriginalValue('name') == 'original'
    }

    def 'views taken before the first change show it'() {
        given:
        def state = reflector.getDirtyCheckingState(item)
        def keys = state.keySet()
        def values = state.values()
        def entries = state.entrySet()

        when:
        item.markDirty('name')

        then:
        keys == ['name'] as Set
        values as List == ['foo']
        entries*.key == ['name']
    }

    def 'the state can be serialized, with changes of #changes'() {
        given:
        changes.each { item.markDirty(it) }
        def state = reflector.getDirtyCheckingState(item)
        def bytes = new ByteArrayOutputStream()

        when:
        new ObjectOutputStream(bytes).withCloseable { it.writeObject(state) }
        def copy = new ByteArrayInputStream(bytes.toByteArray())
                .withObjectInputStream(LazyDirtyCheckMapSpec.classLoader) { it.readObject() as Map }

        then:
        copy.equals(state)
        copy.keySet() as List == changes

        where:
        changes << [[], ['name']]
    }
}

class LazilyTrackedItem implements DirtyCheckable {
    Long id
    String name
    Integer age
}
