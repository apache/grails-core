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

class GroupingRulesSpec extends Specification {

    private static GroupingDestination destination(Class container, Class element = null, String index = '0', String entry = 'name') {
        new GroupingDestination(container, element, index, entry)
    }

    @Unroll
    void 'the list rule on #container: #expected'() {
        expect:
        GroupingRules.list().accepts(destination(container)) == expected

        where:
        container  | expected
        List       | true
        ArrayList  | true
        LinkedList | true
        Set        | false
        SortedSet  | false
        Collection | false
        Map        | false
        TreeMap    | false
        String[]   | false
        Integer[]  | false
        Object     | false
        String     | false
        null       | false
    }

    @Unroll
    void 'the valid position rule with the index #index: #expected'() {
        expect:
        GroupingRules.validPosition().accepts(destination(List, null, index)) == expected

        where:
        index                  | expected
        '0'                    | true
        '12'                   | true
        '2147483647'           | true
        ''                     | false
        'abc'                  | false
        '-1'                   | false
        '+1'                   | false
        '1.5'                  | false
        '2147483648'           | false
        '99999999999999999999' | false
    }

    @Unroll
    void 'the element rule on a list of #element: #expected'() {
        expect:
        GroupingRules.elementOfGroupedMap().accepts(destination(List, element)) == expected

        where:
        element           | expected
        null              | true
        Map               | true
        Object            | true
        LinkedHashMap     | true
        HashMap           | true
        TreeMap           | false
        RuleBean          | true
        List              | false
        BigDecimal        | false
        String            | false
        Integer           | false
        int               | false
        Date              | false
        RuleEnum          | false
        String[]          | false
        RuleAbstract      | false
        RuleInterface     | false
        RuleNoDefault     | false
        RulePrivate       | false
        RulePackageBean   | false
    }

    @Unroll
    void 'the entry rule on #element with the entry #entry: #expected'() {
        expect:
        GroupingRules.knownEntry().accepts(destination(List, element, '0', entry)) == expected

        where:
        element  | entry        | expected
        RuleBean | 'name'       | true
        RuleBean | 'name.first' | true
        RuleBean | 'name[x]'    | true
        RuleBean | 'bogus'      | false
        RuleBean | ''           | false
        RuleBean | '.name'      | false
        Map      | 'anything'   | true
        Map      | ''           | false
        null     | 'anything'   | true
        null     | ''           | false
        Object   | 'anything'   | true
    }

    void 'a rule that follows another one is asked only when the one before accepts'() {
        given:
        List<String> asked = []
        GroupingRule first = { GroupingDestination d -> asked << 'first'; false } as GroupingRule
        GroupingRule second = { GroupingDestination d -> asked << 'second'; true } as GroupingRule

        expect:
        !first.and(second).accepts(destination(List))
        asked == ['first']
        !second.and(first).accepts(destination(List))
        asked == ['first', 'second', 'first']
        second.and(second).accepts(destination(List))
    }

    @Unroll
    void 'the standard chain on #container of #element with the index #index and the entry #entry: #expected'() {
        expect:
        GroupingRules.standard().accepts(destination(container, element, index, entry)) == expected

        where:
        container | element  | index | entry   | expected
        List      | Map      | '0'   | 'data'  | true
        List      | null     | '0'   | 'data'  | true
        List      | RuleBean | '0'   | 'name'  | true
        List      | RuleBean | 'abc' | 'name'  | false
        List      | RuleBean | '-1'  | 'name'  | false
        List      | RuleBean | '0'   | 'bogus' | false
        List      | List     | '0'   | 'name'  | false
        Map       | RuleBean | 'a'   | 'name'  | false
        Map       | null     | 'a'   | 'name'  | false
        Set       | RuleBean | '0'   | 'name'  | false
        String[]  | null     | '0'   | 'name'  | false
        Object    | null     | '0'   | 'name'  | false
    }
}

class RuleBean {
    String name
}

enum RuleEnum { ONE }

abstract class RuleAbstract { }

interface RuleInterface { }

class RuleNoDefault {
    RuleNoDefault(String name) { }
}

class RulePrivate {
    private RulePrivate() { }
}

class RulePackageBean {
    protected RulePackageBean() { }
}
