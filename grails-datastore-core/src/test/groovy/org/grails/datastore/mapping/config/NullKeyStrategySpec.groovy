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

import static org.grails.datastore.mapping.config.NullKeyStrategy.SKIP
import static org.grails.datastore.mapping.config.NullKeyStrategy.VALUE
import static org.grails.datastore.mapping.config.NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
import static org.grails.datastore.mapping.config.NullKeyStrategy.WILDCARD

class NullKeyStrategySpec extends Specification {

    @Unroll
    void '#strategy compares nulls: #matches, looks up a partly null key: #partly, an entirely null one: #entirely'() {
        expect:
        strategy.matchesNull() == matches
        strategy.looksUpNullKey(false) == partly
        strategy.looksUpNullKey(true) == entirely

        where:
        strategy                   || matches | partly | entirely
        WILDCARD                   || false   | true   | false
        SKIP                       || false   | false  | false
        VALUE                      || true    | true   | true
        VALUE_UNLESS_ENTIRELY_NULL || true    | true   | false
    }

    @Unroll
    void 'the #reading reading is the #strategy strategy'() {
        expect:
        NullKeyStrategy.of(reading) == strategy

        where:
        reading              || strategy
        UniqueNulls.WILDCARD || WILDCARD
        UniqueNulls.SKIP     || SKIP
        UniqueNulls.VALUE    || VALUE
    }

    void 'the database reading has no strategy of its own'() {
        when:
        NullKeyStrategy.of(UniqueNulls.DATABASE)

        then:
        thrown(IllegalArgumentException)
    }
}
