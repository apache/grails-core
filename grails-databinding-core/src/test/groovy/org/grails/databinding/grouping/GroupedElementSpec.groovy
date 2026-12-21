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

package org.grails.databinding.grouping

import spock.lang.Specification
import spock.lang.Unroll

class GroupedElementSpec extends Specification {

    private static GroupedElement element(String key, Map<String, Object> byName) {
        GroupedElement element = new GroupedElement(key)
        byName.each { String name, Object value -> element.add(MultipleIndexerName.parse(name, ''), name, value) }
        element
    }

    void 'an element with no supplied value is put in the source as a map of its entries, after the other names'() {
        given:
        Map<String, Object> grouped = [x: 1]

        when:
        element('columns[0]', ['columns[0][data]': 'a', 'columns[0][other]': 'b']).putInto(grouped)

        then:
        grouped == [x: 1, 'columns[0]': [data: 'a', other: 'b']]
        grouped.keySet().toList() == ['x', 'columns[0]']
    }

    @Unroll
    void 'a map supplied as #supplied is extended by the entries of #entry'() {
        given:
        Map<String, Object> grouped = [(supplied): [data: 'id']]

        when:
        element('cells[a]', [(entry): 'title']).putInto(grouped)

        then:
        grouped == ['cells[a]': [data: 'id', other: 'title']]

        where:
        supplied     | entry
        "cells['a']" | 'cells[a][other]'
        'cells[a]'   | "cells['a'][other]"
        'cells[a]'   | 'cells[a][other]'
        'cells["a"]' | 'cells[ a ][other]'
    }

    void 'the entries win over a key of the supplied map'() {
        given:
        Map<String, Object> grouped = ['cells[a]': [data: 'old', keep: 'k']]

        when:
        element('cells[a]', ['cells[a][data]': 'new']).putInto(grouped)

        then:
        grouped == ['cells[a]': [data: 'new', keep: 'k']]
    }

    @Unroll
    void 'an element supplied as #description keeps the names of the entries'() {
        given:
        Map<String, Object> grouped = ['cells[a]': value]

        when:
        element('cells[a]', ['cells[a][data]': 'x', 'cells[a][other]': 'y']).putInto(grouped)

        then:
        grouped == ['cells[a]': value, 'cells[a][data]': 'x', 'cells[a][other]': 'y']

        where:
        description | value
        'a text'    | 'text'
        'null'      | null
        'a number'  | 3
        'a list'    | [1, 2]
    }

    void 'a supplied map under another key is left alone'() {
        given:
        Map<String, Object> grouped = ['cells[b]': [data: 'b']]

        when:
        element('cells[a]', ['cells[a][data]': 'x']).putInto(grouped)

        then:
        grouped == ['cells[b]': [data: 'b'], 'cells[a]': [data: 'x']]
    }
}
