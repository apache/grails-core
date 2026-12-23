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

package org.grails.datastore.mapping.config

import spock.lang.Specification
import spock.lang.Unroll

class UniqueNullsSpec extends Specification {

    @Unroll
    void 'the value "#value" names the #expected reading'() {
        expect:
        UniqueNulls.of(value) == expected

        where:
        value                | expected
        null                 | null
        UniqueNulls.SKIP     | UniqueNulls.SKIP
        'wildcard'           | UniqueNulls.WILDCARD
        'Skip'               | UniqueNulls.SKIP
        ' value '            | UniqueNulls.VALUE
        'DATABASE'           | UniqueNulls.DATABASE
        "data${'base'}"      | UniqueNulls.DATABASE
    }

    @Unroll
    void 'the value "#value" names no reading'() {
        when:
        UniqueNulls.of(value)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains("'${value}'")

        where:
        value << ['', 'nulls', 'val ue', true]
    }
}
