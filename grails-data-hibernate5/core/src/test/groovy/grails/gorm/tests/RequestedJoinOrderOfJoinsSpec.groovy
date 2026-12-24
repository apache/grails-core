/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * The total of a page joins as its list does when right joins are declared in either order.
 *
 * <p>The same rows with Hibernate 5, with the values that Hibernate 5 returns; a row whose value differs from Hibernate
 * 7 gives the Hibernate 7 value in a comment. The static list with Hibernate 5 does not apply the right join of the
 * fetch argument: it lists and counts the one entry for each order. The detached criteria with the right join of
 * {@code b} and then of {@code a} lists and counts three rows, two of them without an entry, as with the order
 * {@code a} and then {@code b}.
 */
class RequestedJoinOrderOfJoinsSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinOrderOfJoinsEntry, RequestedJoinOrderOfJoinsAlpha, RequestedJoinOrderOfJoinsBeta)
    }

    void setup() {
        final alpha = new RequestedJoinOrderOfJoinsAlpha(name: 'Linked alpha').save(failOnError: true)
        new RequestedJoinOrderOfJoinsAlpha(name: 'Unmatched alpha').save(failOnError: true)
        final beta = new RequestedJoinOrderOfJoinsBeta(name: 'Linked beta').save(failOnError: true)
        new RequestedJoinOrderOfJoinsBeta(name: 'Unmatched beta one').save(failOnError: true)
        new RequestedJoinOrderOfJoinsBeta(name: 'Unmatched beta two').save(failOnError: true)
        new RequestedJoinOrderOfJoinsEntry(name: 'Linked entry', a: alpha, b: beta)
                .save(failOnError: true, flush: true)
        manager.session.clear()
    }

    @Unroll
    void '#api RIGHT joins #associationOrder return and count #expected'() {
        given:
        Map<String, JoinType> fetch = new LinkedHashMap<>()
        associationOrder.each { String association ->
            fetch.put(association, JoinType.RIGHT)
        }

        when:
        def page
        if (api == 'static list') {
            page = RequestedJoinOrderOfJoinsEntry.list(max: 10, fetch: fetch)
        }
        else {
            final criteria = new DetachedCriteria<RequestedJoinOrderOfJoinsEntry>(RequestedJoinOrderOfJoinsEntry)
            fetch.each { String association, JoinType joinType ->
                criteria.join(association, joinType)
            }
            page = criteria.list(max: 10)
        }
        final actual = [listSize: page.size(), nullCount: page.count { it == null }, total: page.totalCount]

        then:
        assert actual == expected : "api=${api}, order=${associationOrder}, actual=${actual}, expected=${expected}"

        where:
        api                | associationOrder || expected
        'static list'      | ['b', 'a']       || [listSize: 1, nullCount: 0, total: 1] // Hibernate 7: [listSize: 2, nullCount: 1, total: 2]
        'static list'      | ['a', 'b']       || [listSize: 1, nullCount: 0, total: 1] // Hibernate 7: [listSize: 3, nullCount: 2, total: 3]
        'static list'      | ['a']            || [listSize: 1, nullCount: 0, total: 1] // Hibernate 7: [listSize: 2, nullCount: 1, total: 2]
        'static list'      | ['b']            || [listSize: 1, nullCount: 0, total: 1] // Hibernate 7: [listSize: 3, nullCount: 2, total: 3]
        'static list'      | []               || [listSize: 1, nullCount: 0, total: 1]
        'DetachedCriteria' | ['b', 'a']       || [listSize: 3, nullCount: 2, total: 3] // Hibernate 7: [listSize: 2, nullCount: 1, total: 2]
        'DetachedCriteria' | ['a', 'b']       || [listSize: 3, nullCount: 2, total: 3]
        'DetachedCriteria' | ['a']            || [listSize: 2, nullCount: 1, total: 2]
        'DetachedCriteria' | ['b']            || [listSize: 3, nullCount: 2, total: 3]
        'DetachedCriteria' | []               || [listSize: 1, nullCount: 0, total: 1]
    }
}

@Entity
class RequestedJoinOrderOfJoinsEntry {
    String name
    RequestedJoinOrderOfJoinsAlpha a
    RequestedJoinOrderOfJoinsBeta b

    static constraints = {
        a nullable: true
        b nullable: true
    }
}

@Entity
class RequestedJoinOrderOfJoinsAlpha {
    String name
}

@Entity
class RequestedJoinOrderOfJoinsBeta {
    String name
}
