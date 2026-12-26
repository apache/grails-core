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
        ['a', 'a', 'b', 'b', 'c', 'c'].eachWithIndex { String city, int i ->
            new DetachedCriteriaGroupedItem(name: "item$i", city: city, region: 'same').save(failOnError: true)
        }
        manager.session.flush()
        manager.session.clear()
    }

    void "totalCount preserves grouped tuples when equal counts are the last projection"() {
        given:
        def criteria = new DetachedCriteria(DetachedCriteriaGroupedItem).projections {
            groupProperty('city')
            count()
        }

        when:
        def results = criteria.list(max: 2, sort: 'city')

        then:
        results == [['a', 2L], ['b', 2L]]
        criteria.count() == 3
        results.totalCount == 3
    }

    void "totalCount preserves grouped tuples when equal counts are the first projection"() {
        given:
        def criteria = new DetachedCriteria(DetachedCriteriaGroupedItem).projections {
            count()
            groupProperty('city')
        }

        when:
        def results = criteria.list(max: 2, sort: 'city')

        then:
        results == [[2L, 'a'], [2L, 'b']]
        results.totalCount == 3
    }

    void "totalCount preserves groups whose last projected value is equal"() {
        given:
        def criteria = new DetachedCriteria(DetachedCriteriaGroupedItem).projections {
            groupProperty('city')
            groupProperty('region')
        }

        when:
        def results = criteria.list(max: 2, sort: 'city')

        then:
        results == [['a', 'same'], ['b', 'same']]
        results.totalCount == 3
    }

    void "totalCount of a grouped detached criteria suppresses mapped default sorting"() {
        given:
        def criteria = new DetachedCriteria(DetachedCriteriaGroupedItem).projections {
            groupProperty('city')
        }

        when:
        def results = criteria.list(max: 2, sort: 'city')

        then:
        results == ['a', 'b']
        results.totalCount == 3
    }

    void "totalCount of a distinct detached criteria is the number of projected results"() {
        when:
        def results = new DetachedCriteria(DetachedCriteriaGroupedItem).distinct('city').list(max: 2, sort: 'city')

        then:
        results == ['a', 'b']
        results.totalCount == 3
    }

    void "totalCount of an aggregate detached criteria is the number of projected results"() {
        when:
        def results = new DetachedCriteria(DetachedCriteriaGroupedItem).projections {
            rowCount()
        }.list(max: 2)

        then:
        results == [6L]
        results.totalCount == 1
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
    String region

    static mapping = {
        sort 'name'
    }
}
