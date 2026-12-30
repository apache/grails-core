/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.grails.datastore.gorm.mongo

import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/**
 * Without {@code grails.mongodb.requireEmbeddedValueForNegation}, a negated condition on an embedded value also
 * matches an owner that has no embedded value, as before. The other fixes to embedded blocks need no setting.
 */
class EmbeddedNegationSettingOffSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([NegationOwner])
    }

    void setup() {
        new NegationOwner(name: 'Amelie', address: new NegationAddress(city: 'Paris', country: 'FR')).save(flush: true, failOnError: true)
        new NegationOwner(name: 'Bob', address: new NegationAddress(city: 'Rome', country: 'IT')).save(flush: true, failOnError: true)
        new NegationOwner(name: 'Nina').save(flush: true, failOnError: true)
        manager.session.clear()
    }

    void 'an owner without an embedded value still matches a negated condition on it: #form'() {
        expect:
        query.call()*.name.sort() == ['Bob', 'Nina']

        where:
        form             | query
        'ne in a block'  | { -> NegationOwner.createCriteria().list { address { ne('city', 'Paris') } } }
        'not of a block' | { -> NegationOwner.createCriteria().list { not { address { eq('city', 'Paris') } } } }
        'a where query'  | { -> NegationOwner.where { address.city != 'Paris' }.list() }
    }

    void 'a not inside an embedded block finds the owners that satisfy it'() {
        expect:
        NegationOwner.createCriteria().list { address { not { eq('city', 'Paris') } } }*.name.sort() == ['Bob', 'Nina']
    }

    void 'an or inside an embedded block finds the owners that satisfy it'() {
        expect:
        NegationOwner.createCriteria().list { address { or { eq('city', 'Paris'); eq('city', 'Rome') } } }*.name.sort() ==
                ['Amelie', 'Bob']
    }
}
