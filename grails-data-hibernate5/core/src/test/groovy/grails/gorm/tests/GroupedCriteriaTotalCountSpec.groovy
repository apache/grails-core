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

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

@Issue('https://github.com/apache/grails-core/issues/14431')
class GroupedCriteriaTotalCountSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(GroupedCountItem)
    }

    static pageOfCities() {
        GroupedCountItem.createCriteria().list(max: 2) {
            projections {
                groupProperty('city')
            }
            order('city')
        }
    }

    void setup() {
        ['a', 'a', 'a', 'b', 'b', 'c'].eachWithIndex { String city, int i ->
            new GroupedCountItem(name: "item$i", city: city).save(failOnError: true)
        }
        manager.session.flush()
        manager.session.clear()
    }

    void "totalCount of a grouped criteria is the number of groups"() {
        when:
        def results = GroupedCountItem.createCriteria().list(max: 2) {
            projections {
                groupProperty('city')
            }
            order('city')
        }

        then: 'the page holds the first two groups and the total counts all three'
        results == ['a', 'b']
        results.totalCount == 3
    }

    void "totalCount of a grouped criteria counts a change of a managed instance that is not flushed yet"() {
        given: 'a session that flushes by itself, and the only instance of the group c, loaded and managed by it'
        manager.hibernateSession.setHibernateFlushMode(org.hibernate.FlushMode.AUTO)
        GroupedCountItem item = GroupedCountItem.findByCity('c')

        when: 'a page of the groups is read, the instance moves to the group a, and the total is read with no other query and no explicit flush'
        def page = pageOfCities()
        item.city = 'a'
        int total = page.totalCount

        then: 'the automatic flush ran before the count, so the groups are a and b'
        total == 2
    }

    @spock.lang.Unroll
    void "totalCount of a grouped criteria in a session with the flush mode #mode does not flush a change of a managed instance"() {
        given: 'a session that flushes only as the mode says, and the only instance of the group c, loaded and managed by it'
        manager.hibernateSession.setHibernateFlushMode(mode)
        GroupedCountItem item = GroupedCountItem.findByCity('c')

        when: 'a page of the groups is read, the instance moves to the group a, and the total is read'
        def page = pageOfCities()
        item.city = 'a'
        int total = page.totalCount

        then: 'the page does not flush in this mode, so neither does the count: the groups are still a, b and c'
        total == 3

        where:
        mode << [org.hibernate.FlushMode.COMMIT, org.hibernate.FlushMode.MANUAL]
    }

    void "totalCount of a grouped criteria outside a transaction does not write a change of a managed instance"() {
        given: 'rows that a transaction of their own committed'
        int total = -1
        int movedStillThere = -1

        when: 'the instance of the group nt-b is loaded, a page is read, the instance moves to nt-a, and the total is read'
        GroupedCountItem.withNewTransaction {
            ['nt-a', 'nt-a', 'nt-b'].eachWithIndex { String city, int i ->
                new GroupedCountItem(name: "nt$i", city: city).save(failOnError: true)
            }
        }
        GroupedCountItem.withNewSession { org.hibernate.Session session ->
            session.setHibernateFlushMode(org.hibernate.FlushMode.AUTO)
            try {
                GroupedCountItem item = GroupedCountItem.findByCity('nt-b')
                def page = GroupedCountItem.createCriteria().list(max: 2) {
                    like('city', 'nt-%')
                    projections {
                        groupProperty('city')
                    }
                    order('city')
                }
                item.city = 'nt-a'
                total = page.totalCount
                movedStillThere = session.createQuery("select count(*) from GroupedCountItem where city = 'nt-b'").uniqueResult() as int
                session.clear()
            } finally {
                session.clear()
            }
        }

        then: 'the change was not written, so the database still holds the groups nt-a and nt-b'
        total == 2
        movedStillThere == 1

        cleanup: 'the rows were committed'
        GroupedCountItem.withNewTransaction {
            GroupedCountItem.executeUpdate("delete from GroupedCountItem where name like 'nt%'")
        }
    }

    void "totalCount of a grouped native criteria with a named root alias is the number of groups"() {
        given:
        def template = new org.grails.orm.hibernate.GrailsHibernateTemplate(manager.sessionFactory, manager.hibernateDatastore, 0)
        org.hibernate.Criteria criteria = manager.hibernateSession.createCriteria(GroupedCountItem, 'i')
        criteria.setProjection(org.hibernate.criterion.Projections.groupProperty('i.city'))
        criteria.addOrder(org.hibernate.criterion.Order.asc('i.city'))
        criteria.setMaxResults(2)

        when:
        def paged = new grails.orm.PagedResultList(template, criteria)

        then: 'the page works with the alias, and so does the total'
        paged.size() == 2
        paged.totalCount == 3
    }

    void "totalCount of a grouped criteria honours the restrictions"() {
        when:
        def results = GroupedCountItem.createCriteria().list(max: 1) {
            ne('city', 'c')
            projections {
                groupProperty('city')
            }
            order('city')
        }

        then:
        results == ['a']
        results.totalCount == 2
    }

    void "the null values of the grouped property are one group of the total"() {
        given:
        new GroupedCountItem(name: 'none1', city: null).save(failOnError: true)
        new GroupedCountItem(name: 'none2', city: null).save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        def results = GroupedCriteriaTotalCountSpec.pageOfCities()

        then: 'a, b, c and the group of the nulls'
        results.totalCount == 4
    }

    void "totalCount of a criteria grouped by two properties is the number of their combinations"() {
        when:
        def results = GroupedCountItem.createCriteria().list(max: 2) {
            projections {
                groupProperty('city')
                groupProperty('name')
            }
            order('name')
        }

        then: 'every item has its own name, so every row is a group'
        results.size() == 2
        results.totalCount == 6
    }

    void "totalCount of an ungrouped criteria still counts the rows"() {
        when:
        def results = GroupedCountItem.createCriteria().list(max: 2) {
            order('name')
        }

        then:
        results.size() == 2
        results.totalCount == 6
    }
}

@Entity
class GroupedCountItem {
    String name
    String city

    static constraints = {
        city nullable: true
    }
}
