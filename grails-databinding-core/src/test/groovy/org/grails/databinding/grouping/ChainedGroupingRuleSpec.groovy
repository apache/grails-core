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

class ChainedGroupingRuleSpec extends Specification {

    private static final GroupingDestination DESTINATION = new GroupingDestination(List, null, '0', 'name')

    @Unroll
    void 'a chain of a rule that #first and one that #second accepts: #expected'() {
        given:
        GroupingRule firstRule = { GroupingDestination d -> firstAnswer } as GroupingRule
        GroupingRule secondRule = { GroupingDestination d -> secondAnswer } as GroupingRule

        expect:
        new ChainedGroupingRule(firstRule, secondRule).accepts(DESTINATION) == expected

        where:
        first      | second     | firstAnswer | secondAnswer | expected
        'accepts'  | 'accepts'  | true        | true         | true
        'accepts'  | 'refuses'  | true        | false        | false
        'refuses'  | 'accepts'  | false       | true         | false
        'refuses'  | 'refuses'  | false       | false        | false
    }

    void 'the second rule is not asked when the first refuses, and the first is always asked'() {
        given:
        List<String> asked = []
        GroupingRule refuses = { GroupingDestination d -> asked << 'refuses'; false } as GroupingRule
        GroupingRule accepts = { GroupingDestination d -> asked << 'accepts'; true } as GroupingRule

        when:
        new ChainedGroupingRule(refuses, accepts).accepts(DESTINATION)
        new ChainedGroupingRule(accepts, refuses).accepts(DESTINATION)

        then:
        asked == ['refuses', 'accepts', 'refuses']
    }

    void 'and chains rules in order and a chain of chains accepts only what all accept'() {
        given:
        GroupingRule accepts = { GroupingDestination d -> true } as GroupingRule
        GroupingRule refuses = { GroupingDestination d -> false } as GroupingRule

        expect:
        accepts.and(accepts).and(accepts).accepts(DESTINATION)
        !accepts.and(accepts).and(refuses).accepts(DESTINATION)
        !refuses.and(accepts).and(accepts).accepts(DESTINATION)
        accepts.and(refuses) instanceof ChainedGroupingRule
    }
}
