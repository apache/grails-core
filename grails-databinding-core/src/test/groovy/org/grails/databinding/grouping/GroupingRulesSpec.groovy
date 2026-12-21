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

    @Unroll
    void 'the collection or map rule on #container: #expected'() {
        expect:
        GroupingRules.collectionOrMap().accepts(new GroupingDestination(container, null, '0')) == expected

        where:
        container | expected
        List      | true
        Set       | true
        Collection| true
        Map       | true
        TreeMap   | true
        String[]  | false
        Integer[] | false
        Object    | false
        String    | false
        null      | false
    }

    @Unroll
    void 'the valid position rule on #container with the index #index: #expected'() {
        expect:
        GroupingRules.validPosition().accepts(new GroupingDestination(container, null, index)) == expected

        where:
        container | index                 | expected
        List      | '0'                   | true
        List      | '12'                  | true
        List      | '2147483647'          | true
        Set       | '3'                   | true
        List      | ''                    | false
        List      | 'abc'                 | false
        List      | '-1'                  | false
        List      | '+1'                  | false
        List      | '1.5'                 | false
        List      | '2147483648'          | false
        List      | '99999999999999999999'| false
        Map       | ''                    | true
        Map       | 'abc'                 | true
        Map       | '-1'                  | true
        Map       | '2147483648'          | true
    }

    @Unroll
    void 'the element rule on #container of #element: #expected'() {
        expect:
        GroupingRules.elementOfGroupedMap().accepts(new GroupingDestination(container, element, '0')) == expected

        where:
        container | element       | expected
        List      | null          | true
        Map       | null          | true
        List      | Map           | true
        List      | Object        | true
        List      | LinkedHashMap | true
        List      | HashMap       | true
        List      | TreeMap       | false
        List      | RuleBean      | true
        Map       | RuleBean      | true
        Map       | Map           | false
        Map       | Object        | false
        List      | List          | false
        Map       | List          | false
        List      | BigDecimal    | false
        List      | String        | false
        List      | Integer       | false
        List      | int           | false
        List      | Date          | false
        List      | RuleEnum      | false
        List      | String[]      | false
        List      | RuleAbstract  | false
        List      | RuleInterface | false
        List      | RuleNoDefault | false
    }

    void 'the standard chain asks the next rule only when the one before accepts'() {
        given:
        List<String> asked = []
        GroupingRule first = { GroupingDestination d -> asked << 'first'; false } as GroupingRule
        GroupingRule second = { GroupingDestination d -> asked << 'second'; true } as GroupingRule

        expect:
        !first.and(second).accepts(new GroupingDestination(List, null, '0'))
        asked == ['first']
        second.and(first).accepts(new GroupingDestination(List, null, '0')) == false
        asked == ['first', 'second', 'first']
    }

    @Unroll
    void 'the standard chain on #container of #element with the index #index: #expected'() {
        expect:
        GroupingRules.standard().accepts(new GroupingDestination(container, element, index)) == expected

        where:
        container | element  | index        | expected
        List      | Map      | '0'          | true
        List      | RuleBean | '0'          | true
        List      | RuleBean | 'abc'        | false
        List      | RuleBean | '-1'         | false
        Map       | RuleBean | 'abc'        | true
        Map       | Map      | 'a'          | false
        String[]  | null     | '0'          | false
        Object    | null     | '0'          | false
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
