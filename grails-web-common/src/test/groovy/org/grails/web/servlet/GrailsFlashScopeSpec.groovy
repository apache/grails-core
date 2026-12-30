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
package org.grails.web.servlet

import spock.lang.Specification

class GrailsFlashScopeSpec extends Specification {

    void 'views of an empty flash scope are mutable and leave backing maps unallocated'() {
        given:
        def flash = new GrailsFlashScope(false)
        def keys = flash.keySet()
        def values = flash.values()
        def entries = flash.entrySet()

        when:
        boolean keyAdded = keys.add('x')
        boolean valueAdded = values.add('x')
        boolean entryAdded = entries.add(new AbstractMap.SimpleEntry<>('x', 'y'))

        then:
        keyAdded
        valueAdded
        entryAdded
        keys == ['x'] as Set
        values == ['x']
        entries == [new AbstractMap.SimpleEntry<>('x', 'y')] as Set
        flash.isEmpty()
        flash.size() == 0
        flash.keySet().isEmpty()
        flash.values().isEmpty()
        flash.entrySet().isEmpty()
        flash.@current == null
        flash.@next == null
    }
}
