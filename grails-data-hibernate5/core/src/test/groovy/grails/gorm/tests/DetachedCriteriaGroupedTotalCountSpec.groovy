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
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

@Issue('https://github.com/apache/grails-core/issues/17572')
class DetachedCriteriaGroupedTotalCountSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.add(DetachedCriteriaGroupedItem)
    }

    void setup() {
        ['a', 'a', 'a', 'b', 'b', 'c'].eachWithIndex { String city, int i ->
            new DetachedCriteriaGroupedItem(name: "item$i", city: city).save(failOnError: true)
        }
        manager.session.flush()
        manager.session.clear()
    }

    void "totalCount of a grouped detached criteria is the number of groups"() {
        given:
        def criteria = new DetachedCriteria(DetachedCriteriaGroupedItem).projections {
            groupProperty('city')
        }

        when:
        def results = criteria.list(max: 2, sort: 'city')

        then:
        results == ['a', 'b']
        criteria.count() == 3
        results.totalCount == 3
    }

    void "totalCount of an ungrouped detached criteria remains the number of rows"() {
        when:
        def results = new DetachedCriteria(DetachedCriteriaGroupedItem).list(max: 2, sort: 'name')

        then:
        results.size() == 2
        results.totalCount == 6
    }
}

@Entity
class DetachedCriteriaGroupedItem {
    String name
    String city
}
