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

import jakarta.persistence.criteria.JoinType

import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A paged criteria list that fetches the members, a bag, with {@code join} and declares an alias of them, of team A
 * with the members a1 and a2, team B with b1 and team C without members, each member with a badge named after it. Each row records the names
 * of the page, its {@code totalCount}, the {@code count} of the same criteria and how often each team of the page holds
 * each member. The count of a criteria query that orders through the alias fails: H2 refuses its order, a column
 * that is not in its GROUP BY list.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the base specification is the one of the Hibernate 5 module, with the same configuration but the proxy factory
 *     of Hibernate 7, given the identity generator that the Hibernate 7 TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinAliasBagTotalSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinAliasBagTotalTeam, RequestedJoinAliasBagTotalMember, RequestedJoinAliasBagTotalBadge)
    }

    void setup() {
        RequestedJoinAliasBagTotalTeam a = new RequestedJoinAliasBagTotalTeam(name: 'A')
        a.addToMembers(member('a1'))
        a.addToMembers(member('a2'))
        a.save(failOnError: true)
        new RequestedJoinAliasBagTotalTeam(name: 'B').addToMembers(member('b1')).save(failOnError: true)
        new RequestedJoinAliasBagTotalTeam(name: 'C').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    @Unroll
    void 'max #max and offset #offset of #criteria read #expected'() {
        when:
        Map observed = observe(criteria, max, offset)

        then:
        observed == expected

        where:
        criteria                                                                        | max | offset || expected
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')"  | 2   | 0      || [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')"  | 2   | 2      || [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')"  | 2   | 4      || [page: [], members: [], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: [], members: [], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')"  | 1   | 0      || [page: ['C'], members: [[:]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C'], members: [[:]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')"  | 1   | 1      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')"  | 1   | 2      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')"  | 1   | 3      || [page: ['B'], members: [[b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['B'], members: [[b1: 1]], totalCount: 4, count: 4]
        "join('members'); createAlias('members', 'm', 1); order('m.badge.name')"        | 2   | 0      || [page: ['C', 'A'], members: [[:], [a1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members'); createAlias('members', 'm', 1); order('m.badge.name')"        | 2   | 2      || [page: ['A', 'B'], members: [[a2: 1], [b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, count: 4]
        "join('members'); createAlias('members', 'm', 1); order('m.badge.name')"        | 2   | 4      || [page: [], members: [], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: [], members: [], totalCount: 4, count: 4]
        "join('members'); createAlias('members', 'm', 1); order('m.badge.name')"        | 1   | 0      || [page: ['C'], members: [[:]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C'], members: [[:]], totalCount: 4, count: 4]
        "join('members'); createAlias('members', 'm', 1); order('m.badge.name')"        | 1   | 1      || [page: ['A'], members: [[a1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members'); createAlias('members', 'm', 1); order('m.badge.name')"        | 1   | 2      || [page: ['A'], members: [[a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members'); createAlias('members', 'm', 1); order('m.badge.name')"        | 1   | 3      || [page: ['B'], members: [[b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['B'], members: [[b1: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')"     | 2   | 0      || [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')"     | 2   | 2      || [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')"     | 2   | 4      || [page: [], members: [], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: [], members: [], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')"     | 1   | 0      || [page: ['C'], members: [[:]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C'], members: [[:]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')"     | 1   | 1      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')"     | 1   | 2      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')"     | 1   | 3      || [page: ['B'], members: [[b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['B'], members: [[b1: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')"        | 2   | 0      || [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')"        | 2   | 2      || [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')"        | 2   | 4      || [page: [], members: [], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: [], members: [], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')"        | 1   | 0      || [page: ['C'], members: [[:]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C'], members: [[:]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')"        | 1   | 1      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')"        | 1   | 2      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')"        | 1   | 3      || [page: ['B'], members: [[b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['B'], members: [[b1: 1]], totalCount: 4, count: 4]
        "createAlias('members', 'm', 1); order('m.badge.name')"                         | 2   | 0      || [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C', 'A'], members: [[:], [a1: 1, a2: 1]], totalCount: 4, count: 4]
        "createAlias('members', 'm', 1); order('m.badge.name')"                         | 2   | 2      || [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A', 'B'], members: [[a1: 1, a2: 1], [b1: 1]], totalCount: 4, count: 4]
        "createAlias('members', 'm', 1); order('m.badge.name')"                         | 2   | 4      || [page: [], members: [], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: [], members: [], totalCount: 4, count: 4]
        "createAlias('members', 'm', 1); order('m.badge.name')"                         | 1   | 0      || [page: ['C'], members: [[:]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['C'], members: [[:]], totalCount: 4, count: 4]
        "createAlias('members', 'm', 1); order('m.badge.name')"                         | 1   | 1      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "createAlias('members', 'm', 1); order('m.badge.name')"                         | 1   | 2      || [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 4, count: 4]
        "createAlias('members', 'm', 1); order('m.badge.name')"                         | 1   | 3      || [page: ['B'], members: [[b1: 1]], totalCount: 4, countFailure: 'SQLGrammarException'] // Hibernate 7: [page: ['B'], members: [[b1: 1]], totalCount: 4, count: 4]
        "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')"    | 2   | 0      || [page: ['A', 'A'], members: [[a1: 1, a2: 1], [a1: 1, a2: 1]], totalCount: 3, count: 3] // Hibernate 7: [page: ['A'], members: [[a1: 2, a2: 2]], totalCount: 3, count: 3]
        "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')"    | 2   | 2      || [page: ['B'], members: [[b1: 1]], totalCount: 3, count: 3]
        "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')"    | 2   | 4      || [page: [], members: [], totalCount: 3, count: 3]
        "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')"    | 1   | 0      || [page: ['A'], members: [[a1: 1]], totalCount: 3, count: 3] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 3, count: 3]
        "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')"    | 1   | 1      || [page: ['A'], members: [[a2: 1]], totalCount: 3, count: 3] // Hibernate 7: [page: ['A'], members: [[a1: 1, a2: 1]], totalCount: 3, count: 3]
        "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')"    | 1   | 2      || [page: ['B'], members: [[b1: 1]], totalCount: 3, count: 3]
        "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')"    | 1   | 3      || [page: [], members: [], totalCount: 3, count: 3]
    }

    private static RequestedJoinAliasBagTotalMember member(String name) {
        new RequestedJoinAliasBagTotalMember(name: name,
                badge: new RequestedJoinAliasBagTotalBadge(name: "badge-${name}").save(failOnError: true))
    }

    private static Closure criteriaOf(String criteria) {
        switch (criteria) {
            case "join('members', LEFT); createAlias('members', 'm', 1); order('m.badge.name')":
                return { join('members', JoinType.LEFT); createAlias('members', 'm', 1); order('m.badge.name') }
            case "join('members'); createAlias('members', 'm', 1); order('m.badge.name')":
                return { join('members'); createAlias('members', 'm', 1); order('m.badge.name') }
            case "join('members', LEFT); createAlias('members', 'm'); order('m.badge.name')":
                return { join('members', JoinType.LEFT); createAlias('members', 'm'); order('m.badge.name') }
            case "join('members', LEFT); createAlias('members', 'm', 1); order('m.name')":
                return { join('members', JoinType.LEFT); createAlias('members', 'm', 1); order('m.name') }
            case "createAlias('members', 'm', 1); order('m.badge.name')":
                return { createAlias('members', 'm', 1); order('m.badge.name') }
            case "join('members', LEFT); createAlias('members', 'm', 1); like('m.name', '%')":
                return { join('members', JoinType.LEFT); createAlias('members', 'm', 1); like('m.name', '%') }
            default:
                throw new IllegalArgumentException("Unknown criteria: ${criteria}")
        }
    }

    private Map observe(String criteria, int max, int offset) {
        Map observed = [:]
        try {
            def page = RequestedJoinAliasBagTotalTeam.createCriteria().list([max: max, offset: offset], criteriaOf(criteria))
            observed.page = page*.name
            observed.members = page.collect { RequestedJoinAliasBagTotalTeam team -> team.members.countBy { it.name } }
            observed.totalCount = page.totalCount
        }
        catch (Exception e) {
            observed.failure = e.class.simpleName
        }
        manager.session.clear()
        try {
            observed.count = RequestedJoinAliasBagTotalTeam.createCriteria().count(criteriaOf(criteria))
        }
        catch (Exception e) {
            observed.countFailure = e.class.simpleName
        }
        observed
    }
}

@Entity
class RequestedJoinAliasBagTotalTeam {
    String name
    Collection<RequestedJoinAliasBagTotalMember> members
    static hasMany = [members: RequestedJoinAliasBagTotalMember]
}

@Entity
class RequestedJoinAliasBagTotalMember {
    String name
    RequestedJoinAliasBagTotalBadge badge
    static belongsTo = [team: RequestedJoinAliasBagTotalTeam]
}

@Entity
class RequestedJoinAliasBagTotalBadge {
    String name
}
