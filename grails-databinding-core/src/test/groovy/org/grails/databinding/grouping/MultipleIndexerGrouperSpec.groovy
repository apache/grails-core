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

class MultipleIndexerGrouperSpec extends Specification {

    private static MultipleIndexerGrouper grouper(GroupingRule rule = { GroupingDestination d -> true } as GroupingRule,
            Class container = List) {
        new MultipleIndexerGrouper(rule, { MultipleIndexerName n -> new GroupingDestination(container, null, n.index, n.entry) })
    }

    private static Map group(MultipleIndexerGrouper grouper, Map source, String prefix = '') {
        grouper.group(source.keySet(), prefix) { String name -> source[name] }
    }

    void 'a source with no name that has two indexers is not grouped'() {
        expect:
        group(grouper(), ['a': 1, 'b[0]': 2]) == null
    }

    void 'the entries of one element are put in a map under the element, in order'() {
        expect:
        group(grouper(), ['columns[0][data]': 'a', 'x': 1, 'columns[0][other]': 'b', 'columns[1][data]': 'c']) ==
                [x: 1, 'columns[0]': [data: 'a', other: 'b'], 'columns[1]': [data: 'c']]
    }

    void 'a map that the source supplies under either spelling of the index is extended, not replaced'() {
        expect:
        group(grouper(), ["cells['a']": [data: 'id'], 'cells[a][other]': 'title']) == ['cells[a]': [data: 'id', other: 'title']]
        group(grouper(), ['cells[a]': [data: 'id'], "cells['a'][other]": 'title']) == ['cells[a]': [data: 'id', other: 'title']]
        group(grouper(), ['cells[a]': [data: 'id'], 'cells[a][other]': 'title']) == ['cells[a]': [data: 'id', other: 'title']]
    }

    void 'maps supplied under both spellings are merged in the order of the source, and one that is not a map keeps the names'() {
        expect:
        group(grouper(), ['cells[a]': [data: 'first'], "cells['a']": [data: 'second'], 'cells[a][other]': 'x']) ==
                ['cells[a]': [data: 'second', other: 'x']]
        group(grouper(), ["cells['a']": [data: 'first'], 'cells[a]': null, 'cells[a][other]': 'x']) ==
                ["cells['a']": [data: 'first'], 'cells[a]': null, 'cells[a][other]': 'x']
    }

    void 'the entries win over a key of the supplied map'() {
        expect:
        group(grouper(), ['cells[a]': [data: 'old', keep: 'k'], 'cells[a][data]': 'new']) == ['cells[a]': [data: 'new', keep: 'k']]
    }

    void 'an element that the source supplies as something other than a map keeps its names'() {
        expect:
        group(grouper(), ['cells[a]': 'text', 'cells[a][data]': 'x']) == ['cells[a]': 'text', 'cells[a][data]': 'x']
    }

    void 'an element that the source supplies as null keeps its names'() {
        expect:
        group(grouper(), ['cells[a]': null, 'cells[a][data]': 'x']) == ['cells[a]': null, 'cells[a][data]': 'x']
    }

    void 'a name that the rule refuses keeps its name and does not stop the others'() {
        given:
        GroupingRule noAbc = { GroupingDestination d -> d.index != 'abc' } as GroupingRule

        expect:
        group(grouper(noAbc), ['items[abc][x]': 1, 'items[0][x]': 2]) == ['items[abc][x]': 1, 'items[0]': [x: 2]]
    }

    void 'a name whose destination is not known keeps its name'() {
        given:
        MultipleIndexerGrouper unknown = new MultipleIndexerGrouper({ GroupingDestination d -> true } as GroupingRule,
                { MultipleIndexerName n -> null })

        expect:
        group(unknown, ['a[0][x]': 1]) == ['a[0][x]': 1]
    }

    void 'the prefix of the filter is kept in the key of the element, and names outside it keep their names'() {
        expect:
        group(grouper(), ['f.columns[0][data]': 'a', 'g.columns[0][data]': 'b'], 'f.') ==
                ['f.columns[0]': [data: 'a'], 'g.columns[0][data]': 'b']
    }
}
