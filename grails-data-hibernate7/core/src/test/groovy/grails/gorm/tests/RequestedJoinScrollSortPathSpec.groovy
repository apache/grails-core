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

import org.hibernate.Hibernate
import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A {@code scroll} that requests a join of {@code members.badge} and sorts by the names of the contracts of the members,
 * of team A with the members a1 and a2, team B with b1 and team C without members. Every member has a badge, and only
 * a1 and b1 have a contract. Each row records the team of each row of the cursor, whether its members were loaded when
 * the row was read, and the names of the members that the team holds when they are read, and the same for the
 * {@code list} of the same criteria. Measured with GORM for Hibernate 5 on 7.0.x (f3e134d2445) and on 8.0.x
 * (a592b38921c) in round 52.
 */
class RequestedJoinScrollSortPathSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinScrollSortPathTeam, RequestedJoinScrollSortPathMember,
                RequestedJoinScrollSortPathBadge, RequestedJoinScrollSortPathContract)
    }

    void setup() {
        RequestedJoinScrollSortPathTeam a = new RequestedJoinScrollSortPathTeam(name: 'A')
        a.addToMembers(member('a1', true))
        a.addToMembers(member('a2', false))
        a.save(failOnError: true)
        new RequestedJoinScrollSortPathTeam(name: 'B').addToMembers(member('b1', true)).save(failOnError: true)
        new RequestedJoinScrollSortPathTeam(name: 'C').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    /**
     * A cursor that sorts through the contracts of the members leaves the members to be read when join requests them
     * without a join type or with an inner join, also through {@code members.badge}, so the team holds all of its
     * members. GORM for Hibernate 5 does so for {@code join('members.badge')}, and fetches the members for the inner
     * join of {@code members.badge} and for {@code join('members')}. Without a join type only the sort joins the
     * members, and it joins them and their contracts with inner joins, as a sort by a collection does, so the cursor has
     * no row for a2. The inner join of {@code members.badge} joins the members for the sort, which joins the contract
     * with a left join that keeps the row of a2, so the cursor returns A once for each of its members, the second time
     * with the members that the first row read. 8.0.x ignored the join of {@code members.badge} and left the members to
     * be read as well, and fetched them for {@code join('members')}, holding a1 only. A left join still fetches the
     * members with the query, and the team holds only the members of the first of its rows that the cursor reaches, as
     * with Hibernate 5: the left join of the contract puts the row of a2, which has no contract, before the row of a1,
     * so A holds a2 only, and the cursor returns the row of C as well; 8.0.x held a1 only for
     * {@code join('members', LEFT)}, without the row of C, and left them to be read for the left join of
     * {@code members.badge}. The list of the same criteria loads the members after the query and holds a1 and a2, and
     * after a left join or a join without a join type of {@code members.badge} it lists C as well, whose row the left
     * join of the contract keeps; Hibernate 5 lists A once for each of its members, holds a1 and a2 after a left or an
     * inner join and leaves them to be read without a join type, and 8.0.x, whose sort joined the contract with an inner
     * join, leaves them to be read and does not list C. Without a sort through the members, the left join of the cursor
     * returns each team once with all of its members, where Hibernate 5 returns A twice, each time with a1 only, and
     * 8.0.x leaves the members to be read; Hibernate 5 cannot resolve {@code like('members.contract.name', '%')}
     * ({@code QueryException}).
     */
    @Unroll
    void '#api of #criteria reads #expected'() {
        when:
        List<Map> observed = api == 'scroll' ? scrolled(criteria) : listed(criteria)

        then:
        observed == expected

        where:
        api      | criteria                                                         || expected
        'scroll' | "join('members.badge', LEFT); order('members.contract.name')"    || [A_SECOND, C_NONE, A_SECOND, B_ONE]
        'scroll' | "join('members.badge', INNER); order('members.contract.name')"   || [A_TO_READ, A_BOTH, B_TO_READ]
        'scroll' | "join('members.badge'); order('members.contract.name')"          || [A_TO_READ, B_TO_READ]
        'list'   | "join('members.badge', LEFT); order('members.contract.name')"    || [A_BOTH, C_NONE, B_ONE]
        'list'   | "join('members.badge', INNER); order('members.contract.name')"   || [A_BOTH, B_ONE]
        'list'   | "join('members.badge'); order('members.contract.name')"          || [A_BOTH, C_NONE, B_ONE]
        'scroll' | "join('members.badge', LEFT)"                                    || [A_BOTH, B_ONE, C_NONE]
        'scroll' | "join('members.badge', LEFT); order('name')"                     || [A_BOTH, B_ONE, C_NONE]
        'scroll' | "join('members.badge', LEFT); like('members.contract.name', '%')" || [A_BOTH, B_ONE]
        'scroll' | "join('members'); order('members.contract.name')"               || [A_TO_READ, B_TO_READ]
        'scroll' | "join('members', LEFT); order('members.contract.name')"         || [A_SECOND, C_NONE, A_SECOND, B_ONE]
    }

    private static final Map A_SECOND = [team: 'A', initialized: true, members: ['a2']]
    private static final Map A_BOTH = [team: 'A', initialized: true, members: ['a1', 'a2']]
    private static final Map B_ONE = [team: 'B', initialized: true, members: ['b1']]
    private static final Map C_NONE = [team: 'C', initialized: true, members: []]
    private static final Map A_TO_READ = [team: 'A', initialized: false, members: ['a1', 'a2']]
    private static final Map B_TO_READ = [team: 'B', initialized: false, members: ['b1']]

    private static RequestedJoinScrollSortPathMember member(String name, boolean contract) {
        new RequestedJoinScrollSortPathMember(name: name,
                badge: new RequestedJoinScrollSortPathBadge(name: "badge-${name}").save(failOnError: true),
                contract: contract ? new RequestedJoinScrollSortPathContract(name: "contract-${name}").save(failOnError: true) : null)
    }

    private static Closure criteriaOf(String criteria) {
        switch (criteria) {
            case "join('members.badge', LEFT); order('members.contract.name')":
                return { join('members.badge', JoinType.LEFT); order('members.contract.name') }
            case "join('members.badge', INNER); order('members.contract.name')":
                return { join('members.badge', JoinType.INNER); order('members.contract.name') }
            case "join('members.badge'); order('members.contract.name')":
                return { join('members.badge'); order('members.contract.name') }
            case "join('members.badge', LEFT)":
                return { join('members.badge', JoinType.LEFT) }
            case "join('members.badge', LEFT); order('name')":
                return { join('members.badge', JoinType.LEFT); order('name') }
            case "join('members.badge', LEFT); like('members.contract.name', '%')":
                return { join('members.badge', JoinType.LEFT); like('members.contract.name', '%') }
            case "join('members'); order('members.contract.name')":
                return { join('members'); order('members.contract.name') }
            case "join('members', LEFT); order('members.contract.name')":
                return { join('members', JoinType.LEFT); order('members.contract.name') }
            default:
                throw new IllegalArgumentException("Unknown criteria: ${criteria}")
        }
    }

    private static List<Map> scrolled(String criteria) {
        List<Map> rows = []
        def cursor = RequestedJoinScrollSortPathTeam.createCriteria().scroll(criteriaOf(criteria))
        try {
            while (cursor.next()) {
                RequestedJoinScrollSortPathTeam team = (RequestedJoinScrollSortPathTeam) cursor.get()
                boolean initialized = Hibernate.isInitialized(team.members)
                rows << [team: team.name, initialized: initialized, members: team.members*.name.sort()]
            }
        }
        finally {
            cursor.close()
        }
        rows
    }

    private static List<Map> listed(String criteria) {
        List<RequestedJoinScrollSortPathTeam> teams = RequestedJoinScrollSortPathTeam.createCriteria().list(criteriaOf(criteria))
        List<Boolean> initialized = teams.collect { Hibernate.isInitialized(it.members) }
        [teams, initialized].transpose().collect { RequestedJoinScrollSortPathTeam team, Boolean loaded ->
            [team: team.name, initialized: loaded, members: team.members*.name.sort()]
        }
    }
}

@Entity
class RequestedJoinScrollSortPathTeam {
    String name
    static hasMany = [members: RequestedJoinScrollSortPathMember]
}

@Entity
class RequestedJoinScrollSortPathMember {
    String name
    RequestedJoinScrollSortPathBadge badge
    RequestedJoinScrollSortPathContract contract
    static belongsTo = [team: RequestedJoinScrollSortPathTeam]
    static constraints = {
        contract nullable: true
    }
}

@Entity
class RequestedJoinScrollSortPathBadge {
    String name
}

@Entity
class RequestedJoinScrollSortPathContract {
    String name
}
