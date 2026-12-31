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

import grails.gorm.DetachedCriteria
import org.apache.grails.data.simple.core.GrailsDataCoreTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.TestEntity
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.springframework.context.ApplicationListener

class DetachedCriteriaPagedCountSpec extends GrailsDataTckSpec<GrailsDataCoreTckManager> {

    void "a datastore that drops projections on clone uses a scalar count for a distinct page"() {
        given:
        ['a', 'a', 'a', 'b', 'b', 'c'].each { new TestEntity(name: it).save(failOnError: true) }
        manager.session.flush()
        def queryResults = []
        def listener = { event ->
            if (event instanceof PostQueryEvent) {
                queryResults << event.results
            }
        } as ApplicationListener
        def context = manager.session.datastore.applicationContext
        context.addApplicationListener(listener)

        when:
        def page = new DetachedCriteria(TestEntity).distinct('name').list(max: 1, sort: 'name')

        then:
        page == ['a']

        when:
        queryResults.clear()
        int total = page.totalCount

        then:
        total == 6
        queryResults == [[6]]

        cleanup:
        context?.removeApplicationListener(listener)
    }
}
