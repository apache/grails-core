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

class GroupingDestinationSpec extends Specification {

    @Unroll
    void 'a destination whose property is #container is a list: #expected'() {
        expect:
        new GroupingDestination(container, null, '0', 'name').list == expected

        where:
        container  | expected
        List       | true
        ArrayList  | true
        Set        | false
        Map        | false
        Object[]   | false
        Object     | false
        null       | false
    }

    void 'a destination keeps what it was made from and equals one made from the same'() {
        given:
        GroupingDestination destination = new GroupingDestination(List, Map, '2', 'data')

        expect:
        destination.containerType == List
        destination.elementType == Map
        destination.index == '2'
        destination.entry == 'data'
        destination == new GroupingDestination(List, Map, '2', 'data')
        destination != new GroupingDestination(List, Map, '3', 'data')
    }
}
