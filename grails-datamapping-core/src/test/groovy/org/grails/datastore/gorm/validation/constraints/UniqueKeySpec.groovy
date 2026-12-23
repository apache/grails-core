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

package org.grails.datastore.gorm.validation.constraints

import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.gorm.validation.constraints.builtin.UniqueKey
import org.grails.datastore.mapping.config.NullKeyStrategy

import static org.grails.datastore.mapping.config.NullKeyStrategy.SKIP
import static org.grails.datastore.mapping.config.NullKeyStrategy.VALUE
import static org.grails.datastore.mapping.config.NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
import static org.grails.datastore.mapping.config.NullKeyStrategy.WILDCARD

class UniqueKeySpec extends Specification {

    @Unroll
    void '#strategy looks up (#language, #country) as #expected'() {
        expect:
        UniqueKey.conditions(strategy, 'language', [language: language, country: country]) == expected

        where:
        strategy                   | language | country || expected
        WILDCARD                   | 'en'     | 'US'    || [language: 'en', country: 'US']
        WILDCARD                   | 'en'     | null    || [language: 'en']
        WILDCARD                   | null     | 'US'    || null
        WILDCARD                   | null     | null    || null
        SKIP                       | 'en'     | 'US'    || [language: 'en', country: 'US']
        SKIP                       | 'en'     | null    || null
        SKIP                       | null     | 'US'    || null
        SKIP                       | null     | null    || null
        VALUE                      | 'en'     | 'US'    || [language: 'en', country: 'US']
        VALUE                      | 'en'     | null    || [language: 'en', country: null]
        VALUE                      | null     | 'US'    || [language: null, country: 'US']
        VALUE                      | null     | null    || [language: null, country: null]
        VALUE_UNLESS_ENTIRELY_NULL | 'en'     | 'US'    || [language: 'en', country: 'US']
        VALUE_UNLESS_ENTIRELY_NULL | 'en'     | null    || [language: 'en', country: null]
        VALUE_UNLESS_ENTIRELY_NULL | null     | 'US'    || [language: null, country: 'US']
        VALUE_UNLESS_ENTIRELY_NULL | null     | null    || null
    }

    void 'the conditions keep the order of the key'() {
        expect:
        UniqueKey.conditions(NullKeyStrategy.VALUE, 'name', [name: null, b: 1, a: null]).keySet().toList() == ['name', 'b', 'a']
    }
}
