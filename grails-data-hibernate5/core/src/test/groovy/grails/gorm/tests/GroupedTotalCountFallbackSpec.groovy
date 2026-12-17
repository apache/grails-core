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

import grails.gorm.annotation.Entity
import grails.orm.PagedResultList
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.orm.hibernate.GrailsHibernateTemplate
import org.hibernate.criterion.Projections
import spock.lang.Issue

/**
 * A grouped page whose grouping the count of groups does not cover, a grouping of a subcriteria and a root that is an interface of mapped
 * classes, gives the total it gave before, and does not give a wrong one or throw.
 */
@Issue('https://github.com/apache/grails-core/issues/14431')
class GroupedTotalCountFallbackSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([FallbackOwner, FallbackItem])
    }

    void setup() {
        FallbackOwner x = new FallbackOwner(city: 'X').save(failOnError: true)
        FallbackOwner y = new FallbackOwner(city: 'Y').save(failOnError: true)
        new FallbackItem(city: 'A', owner: x).save(failOnError: true)
        new FallbackItem(city: 'B', owner: y).save(failOnError: true)
        manager.session.flush()
        manager.session.clear()
    }

    private PagedResultList pageOf(def criteria) {
        criteria.setMaxResults(1)
        new PagedResultList(new GrailsHibernateTemplate(manager.sessionFactory, manager.hibernateDatastore, 0), criteria)
    }

    void "the total of a page grouped on a subcriteria is the total it was, not the groups of the root"() {
        given: 'the projection is set on the criteria of the owner, not on the root'
        def criteria = manager.hibernateSession.createCriteria(FallbackItem, 'root')
        criteria.createCriteria('owner', 'o').setProjection(Projections.groupProperty('city'))

        when:
        PagedResultList page = pageOf(criteria)

        then: 'two owners, two items, two cities: the total is 2, and the count of the root alone would say 1'
        page.totalCount == 2
    }

    void "the total of a page whose root is an interface of a mapped class does not throw"() {
        given:
        def criteria = manager.hibernateSession.createCriteria(FallbackLocated)
        criteria.setProjection(Projections.groupProperty('city'))

        when:
        PagedResultList page = pageOf(criteria)

        then:
        page.totalCount == 2
    }
}

interface FallbackLocated {
    String getCity()
}

@Entity
class FallbackOwner {
    String city
}

@Entity
class FallbackItem implements FallbackLocated {
    String city
    FallbackOwner owner
}
