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

import jakarta.persistence.criteria.JoinType

import grails.gorm.annotation.Entity
import spock.lang.Unroll

/**
 * A sort that ends before the end of a nested collection fetch, next to criteria on another collection: the count
 * and the total count the instances that the list returns.
 *
 * <p>The same rows with Hibernate 5, with the values that Hibernate 5 returns. Hibernate 5 cannot resolve
 * {@code trophies.name}, the property of the sort through the nested collection fetch: the list, each page and the
 * count fail with a {@code QueryException} in every row, where Hibernate 7 returns {@code expected}, which the
 * feature still computes. The list, each page and the count are observed by themselves, so that each failure is
 * asserted.
 */
class RequestedJoinPrefixCountSpec extends HibernateGormDatastoreSpec {

    private static final String SORT_FAILURE = 'QueryException: could not resolve property: trophies.name of: grails.gorm.tests.RequestedJoinPrefixCountSquad'

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinPrefixCountSquad, RequestedJoinPrefixCountMember, RequestedJoinPrefixCountBadge, RequestedJoinPrefixCountTrophy)
    }

    void setup() {
        def badge = new RequestedJoinPrefixCountBadge(name: 'badge').save(failOnError: true)
        new RequestedJoinPrefixCountSquad(name: 'A')
                .addToTrophies(name: 'trophy-a')
                .save(failOnError: true)
        new RequestedJoinPrefixCountSquad(name: 'B')
                .addToMembers(name: 'member-b', badge: badge)
                .addToTrophies(name: 'trophy-b')
                .save(failOnError: true)
        new RequestedJoinPrefixCountSquad(name: 'C')
                .addToMembers(name: 'member-c', badge: badge)
                .save(failOnError: true)
        manager.session.flush()
        manager.session.clear()
    }

    @Unroll
    void 'nested fetch prefix count: #request, #scope'() {
        when:
        def listedNames = attempt { RequestedJoinPrefixCountSquad.createCriteria().list(criteriaFor(request, squadName))*.name }
        manager.session.clear()
        def pages = (0..2).collect { int pageOffset ->
            def snapshot = attempt {
                def page = RequestedJoinPrefixCountSquad.createCriteria().list(
                        [max: 1, offset: pageOffset], criteriaFor(request, squadName))
                [names: page*.name, total: page.totalCount]
            }
            manager.session.clear()
            snapshot
        }
        def count = attempt { RequestedJoinPrefixCountSquad.createCriteria().count(criteriaFor(request, squadName)) }
        def actual = [list: listedNames, pages: pages, count: count]
        def expected = [
                list: expectedNames,
                pages: (0..2).collect { int pageOffset ->
                    [names: pageOffset < expectedNames.size() ? [expectedNames[pageOffset]] : [], total: expectedTotal]
                },
                count: expectedTotal
        ]

        then: 'Hibernate 5 cannot resolve trophies.name, the property of the sort, for the list, the pages and the count'
        actual == [list: SORT_FAILURE, pages: [SORT_FAILURE] * 3, count: SORT_FAILURE] // Hibernate 7: actual == expected

        where:
        request   | scope                  | squadName || expectedNames | expectedTotal
        'untyped' | 'empty squad only'     | 'A'       || ['A']         | 1
        'left'    | 'empty squad only'     | 'A'       || ['A']         | 1
        'none'    | 'empty squad only'     | 'A'       || []            | 0
        'untyped' | 'all matching squads'  | null      || ['A', 'B']    | 2
        'left'    | 'all matching squads'  | null      || ['A', 'B']    | 2
        'none'    | 'all matching squads'  | null      || ['B']         | 1
    }

    /**
     * The value of a call, or, when it fails, the simple name of its exception and the first sentence of the message
     * of the exception that caused it.
     */
    private static Object attempt(Closure call) {
        try {
            return call.call()
        }
        catch (Exception e) {
            Throwable root = e
            while (root.cause != null && !root.cause.is(root)) {
                root = root.cause
            }
            return "${e.class.simpleName}: ${root.message.split(';')[0]}".toString()
        }
    }

    private static Closure criteriaFor(String request, String squadName) {
        return {
            if (squadName != null) {
                eq('name', squadName)
            }
            if (request == 'untyped') {
                join('members.badge')
            }
            else if (request == 'left') {
                join('members.badge', JoinType.LEFT)
            }
            like('trophies.name', 'trophy-%')
            // Root ordering makes the pages deterministic without relying on database null ordering.
            order('name', 'asc')
            order('members.name', 'asc')
        }
    }
}

@Entity
class RequestedJoinPrefixCountSquad {
    String name
    Collection<RequestedJoinPrefixCountMember> members
    Set<RequestedJoinPrefixCountTrophy> trophies

    static hasMany = [members: RequestedJoinPrefixCountMember, trophies: RequestedJoinPrefixCountTrophy]
}

@Entity
class RequestedJoinPrefixCountMember {
    String name
    RequestedJoinPrefixCountBadge badge

    static belongsTo = [squad: RequestedJoinPrefixCountSquad]
}

@Entity
class RequestedJoinPrefixCountBadge {
    String name
}

@Entity
class RequestedJoinPrefixCountTrophy {
    String name

    static belongsTo = [squad: RequestedJoinPrefixCountSquad]
}
