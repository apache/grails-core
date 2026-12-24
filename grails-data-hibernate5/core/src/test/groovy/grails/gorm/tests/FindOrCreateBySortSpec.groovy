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

package grails.gorm.tests

import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.TestEntity
import spock.lang.Unroll

/**
 * findOrCreateBy and findOrSaveBy apply the sort and order arguments when they look for a match, as findBy does.
 */
class FindOrCreateBySortSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(TestEntity)
    }

    @Unroll
    void "#finder with order #order finds #expected among several matches"() {
        given:
        new TestEntity(name: 'cat', age: 30).save(failOnError: true)
        new TestEntity(name: 'ann', age: 30).save(failOnError: true)
        new TestEntity(name: 'bob', age: 30).save(flush: true, failOnError: true)

        expect:
        TestEntity."$finder"(*arguments, [sort: 'name', order: order]).name == expected

        where:
        finder                         | arguments | order  || expected
        'findOrCreateByAgeInList'      | [[30]]    | 'asc'  || 'ann'
        'findOrCreateByAgeInList'      | [[30]]    | 'desc' || 'cat'
        'findOrSaveByAgeInList'        | [[30]]    | 'asc'  || 'ann'
        'findOrSaveByAgeInList'        | [[30]]    | 'desc' || 'cat'
        'findOrCreateByAge'            | [30]      | 'asc'  || 'ann'
        'findOrCreateByAge'            | [30]      | 'desc' || 'cat'
        'findOrSaveByAge'              | [30]      | 'asc'  || 'ann'
        'findOrSaveByAge'              | [30]      | 'desc' || 'cat'
    }
}
