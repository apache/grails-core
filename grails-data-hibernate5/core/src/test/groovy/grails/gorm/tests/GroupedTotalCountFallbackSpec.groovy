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
import org.hibernate.criterion.Restrictions
import spock.lang.Issue
import spock.lang.Unroll

/**
 * A grouped page whose grouping the count of groups does not cover, a grouping of a subcriteria and a root that is an interface of mapped
 * classes, gives the total it gave before, and does not give a wrong one or throw.
 */
@Issue('https://github.com/apache/grails-core/issues/14431')
class GroupedTotalCountFallbackSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([FallbackOwner, FallbackItem, FallbackAddress, FallbackCustomer, FallbackShipment])
    }

    void setup() {
        FallbackOwner x = new FallbackOwner(city: 'X').save(failOnError: true)
        FallbackOwner y = new FallbackOwner(city: 'Y').save(failOnError: true)
        new FallbackItem(city: 'A', owner: x).save(failOnError: true)
        new FallbackItem(city: 'A', owner: y).save(failOnError: true)
        FallbackAddress home = new FallbackAddress(city: 'A').save(failOnError: true)
        FallbackAddress cx = new FallbackAddress(city: 'X').save(failOnError: true)
        FallbackAddress cy = new FallbackAddress(city: 'Y').save(failOnError: true)
        new FallbackShipment(address: home, customer: new FallbackCustomer(address: cx).save(failOnError: true)).save(failOnError: true)
        new FallbackShipment(address: home, customer: new FallbackCustomer(address: cy).save(failOnError: true)).save(failOnError: true)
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

        then: 'the items are in city A twice and the owners in X and Y: the total is 2, and the groups of the root would say 1'
        page.totalCount == 2
    }

    @Unroll
    void "the total of a page grouped on the root, with a restriction on the owner, counts the groups of the restricted rows: #extras"() {
        given: 'the items (A, X) and (A, Y) of the setup, and more, as (city of the item, city of the owner)'
        extras.each { List<String> pair ->
            new FallbackItem(city: pair[0], owner: FallbackOwner.findByCity(pair[1])).save(failOnError: true)
        }
        manager.session.flush()
        manager.session.clear()
        Closure restricted = {
            def criteria = manager.hibernateSession.createCriteria(FallbackItem, 'root')
            criteria.createCriteria('owner', 'o').add(Restrictions.eq('city', 'X'))
            criteria.setProjection(Projections.groupProperty('city'))
            criteria
        }

        when:
        PagedResultList page = pageOf(restricted())

        then: 'the restriction is on the owner, as in the list of the groups, and not on the city of the item'
        restricted().list().size() == groups
        page.totalCount == groups

        where:
        extras                                          || groups
        [['X', 'X'], ['X', 'Y'], ['Y', 'X']]            || 3
        [['B', 'X']]                                    || 2
        [['X', 'X'], ['X', 'X'], ['Y', 'X'], ['X', 'Y']] || 3
    }

    void "the total of a page grouped on the address of a customer is the groups of that address, not of the address of the root"() {
        given: 'both shipments have the address A of their own, and customers whose addresses are in X and Y'
        def criteria = manager.hibernateSession.createCriteria(FallbackShipment)
        criteria.createCriteria('customer', 'cu').createCriteria('address', 'a')
        criteria.setProjection(Projections.groupProperty('a.city'))

        when:
        PagedResultList page = pageOf(criteria)

        then: 'the path of the nested criteria is relative to the customer: attached to the root it would group by A and say 1'
        page.totalCount == 2
    }

    void "the total of a page grouped on the address of the root is the groups of that address, with a customer joined"() {
        given:
        def criteria = manager.hibernateSession.createCriteria(FallbackShipment)
        criteria.createAlias('address', 'ra')
        criteria.createCriteria('customer', 'cu').createCriteria('address', 'a')
        criteria.setProjection(Projections.groupProperty('ra.city'))

        when:
        PagedResultList page = pageOf(criteria)

        then: 'one group, A, whatever the customers'
        page.totalCount == 1
    }

    void "the total of a page whose root is an interface of a mapped class does not throw"() {
        given:
        def criteria = manager.hibernateSession.createCriteria(FallbackLocated)
        criteria.setProjection(Projections.groupProperty('city'))

        when:
        PagedResultList page = pageOf(criteria)

        then: 'the root is not a mapped entity: the count of rows is the total, as on 7.0.x, and the groups would say 1'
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

@Entity
class FallbackAddress {
    String city
}

@Entity
class FallbackCustomer {
    FallbackAddress address
}

@Entity
class FallbackShipment {
    FallbackAddress address
    FallbackCustomer customer
}
