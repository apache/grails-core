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

class MultipleIndexerNameSpec extends Specification {

    @Unroll
    void 'the name #name is taken apart after its first indexer'() {
        when:
        MultipleIndexerName parsed = MultipleIndexerName.parse(name, prefix)

        then:
        parsed.property == property
        parsed.index == index
        parsed.element == element
        parsed.entry == entry

        where:
        name                        | prefix          | property | index | element              | entry
        'columns[0][data]'          | ''              | 'columns'| '0'   | 'columns[0]'         | 'data'
        "cells['a'][data]"          | ''              | 'cells'  | 'a'   | 'cells[a]'           | 'data'
        'cells["a"][data]'          | ''              | 'cells'  | 'a'   | 'cells[a]'           | 'data'
        'cells[ a ][ data ]'        | ''              | 'cells'  | 'a'   | 'cells[a]'           | 'data'
        "cells[a]['data']"          | ''              | 'cells'  | 'a'   | 'cells[a]'           | 'data'
        'columns[0][data].name'      | ''              | 'columns'| '0'   | 'columns[0]'         | 'data.name'
        'columns[0][a][b]'          | ''              | 'columns'| '0'   | 'columns[0]'         | 'a[b]'
        'selected[0].columns[1][d]' | 'selected[0].'  | 'columns'| '1'   | 'selected[0].columns[1]' | 'd'
        'columns[][data]'           | ''              | 'columns'| ''    | 'columns[]'          | 'data'
    }

    @Unroll
    void 'the name #name has no more than one indexer after the prefix #prefix'() {
        expect:
        MultipleIndexerName.parse(name, prefix) == null

        where:
        name                | prefix
        'columns[0]'        | ''
        'columns[0].data'   | ''
        'columns'           | ''
        'columns[0][data]'  | 'other.'
        'a[0].b[1]'         | ''
        '[0][data]'         | ''
        'columns[0]data[1]' | ''
    }

    void 'a source has multiple indexers when one name has them after the prefix'() {
        expect:
        MultipleIndexerName.hasMultipleIndexers(['a', 'columns[0][x]'], '')
        MultipleIndexerName.hasMultipleIndexers(['f.columns[0][x]'], 'f.')
        !MultipleIndexerName.hasMultipleIndexers(['columns[0][x]'], 'f.')
        !MultipleIndexerName.hasMultipleIndexers(['columns[0]', 'a.b'], '')
    }

    @Unroll
    void 'the key #key has its last index unquoted: #expected'() {
        expect:
        MultipleIndexerName.unquotedLastIndex(key) == expected

        where:
        key              | expected
        "cells['a']"     | 'cells[a]'
        'cells["a"]'     | 'cells[a]'
        'cells[a]'       | 'cells[a]'
        'cells[ a ]'     | 'cells[a]'
        'cells'          | 'cells'
        "x['a'].y['b']"  | 'x[\'a\'].y[b]'
    }
}
