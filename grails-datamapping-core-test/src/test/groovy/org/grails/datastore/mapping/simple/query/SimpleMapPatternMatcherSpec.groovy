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
package org.grails.datastore.mapping.simple.query

import spock.lang.Specification

class SimpleMapPatternMatcherSpec extends Specification {

    void "like matches the whole value, case sensitively: #value like #pattern"() {
        expect:
        SimpleMapPatternMatcher.like(value, pattern) == matches

        where:
        value  | pattern || matches
        'h1'   | 'h%'    || true
        'h1'   | '%1'    || true
        'h1'   | '1%'    || false
        'h1'   | 'H%'    || false
        null   | 'h%'    || false
        21     | '2%'    || true
    }

    void "rlike matches the whole value against the expression: #value rlike #pattern"() {
        expect:
        SimpleMapPatternMatcher.rlike(value, pattern) == matches

        where:
        value | pattern || matches
        'h1'  | 'h\\d'  || true
        'h1'  | 'h'     || false
        null  | 'h'     || false
    }

    void "ilike ignores case and finds the pattern anywhere in the value: #value ilike #pattern"() {
        expect:
        SimpleMapPatternMatcher.ilike(value, pattern) == matches

        where:
        value | pattern || matches
        'h1'  | 'H%'    || true
        'h1'  | '1%'    || true
        'h1'  | 'x'     || false
    }

    void "ilike fails on #value"() {
        when:
        SimpleMapPatternMatcher.ilike(value, 'h%')

        then:
        thrown(failure)

        where:
        value || failure
        null  || NullPointerException
        21    || MissingMethodException
    }
}
