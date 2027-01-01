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
package org.grails.datastore.gorm

import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.apache.grails.data.simple.core.GrailsDataCoreTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

class SortDirectionSpec extends GrailsDataTckSpec<GrailsDataCoreTckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([DirectionThing])
    }

    void setup() {
        ['b', 'c', 'a'].each { new DirectionThing(name: it).save(flush: true, failOnError: true) }
        manager.session.clear()
    }

    @Unroll
    void 'the criteria builder reads the direction #direction as #expected'() {
        expect:
        DirectionThing.createCriteria().list { order('name', direction) }*.name.join('') == expected

        where:
        direction | expected
        'asc'     | 'abc'
        'ASC'     | 'abc'
        'desc'    | 'cba'
        'DESC'    | 'cba'
        null      | 'abc'
        ''        | 'abc'
    }

    void 'the criteria builder refuses a direction that is not asc or desc'() {
        when:
        DirectionThing.createCriteria().list { order('name', 'sideways') }

        then:
        IllegalArgumentException e = thrown()
        e.message == "The direction of the sort on [name] must be 'asc' or 'desc', not [sideways]"
    }
}

@Entity
class DirectionThing {
    String name
}
