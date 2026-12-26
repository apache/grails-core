/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package grails.gorm.tests

import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.TestEntity
import spock.lang.Unroll

/**
 * The upgrade skill tells applications on MongoDB to look an instance up with findAllBy, sort, order and max: 1, and to take the first
 * element, where findBy, findOrCreateBy and findOrSaveBy do not sort (#17564, #17567). This is the call it recommends.
 */
class FindAllBySortFirstSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.registerDomainClasses(TestEntity)
    }

    @Unroll
    void "#finder with sort name #order and max 1 returns #expected first"() {
        given:
        new TestEntity(name: 'cat', age: 30).save(failOnError: true)
        new TestEntity(name: 'ann', age: 30).save(failOnError: true)
        new TestEntity(name: 'bob', age: 30).save(flush: true, failOnError: true)

        expect:
        TestEntity."$finder"(*arguments, [sort: 'name', order: order, max: 1])*.name == [expected]

        where:
        finder                    | arguments | order  || expected
        'findAllByAgeGreaterThan' | [18]      | 'asc'  || 'ann'
        'findAllByAgeGreaterThan' | [18]      | 'desc' || 'cat'
        'findAllByAgeInList'      | [[30]]    | 'asc'  || 'ann'
        'findAllByAge'            | [30]      | 'asc'  || 'ann'
    }
}
