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
import org.hibernate.QueryException
import spock.lang.PendingFeature
import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A {@code scroll} that requests a join of {@code members.badge} and sorts by the names of the contracts of the members,
 * of team A with the members a1 and a2, team B with b1 and team C without members. Every member has a badge, and only
 * a1 and b1 have a contract. Each row records the team of each row of the cursor, whether its members were loaded when
 * the row was read, and the names of the members that the team holds when they are read, and the same for the
 * {@code list} of the same criteria.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is the {@code HibernateGormDatastoreSpec} of the Hibernate 5 module, which has the
 *     configuration of the Hibernate 7 one without the {@code ByteBuddyGroovyProxyFactory} proxy factory, which does
 *     not exist for Hibernate 5, and the manager is given the default mapping {@code id generator: 'identity'} that
 *     the Hibernate 7 TCK manager configures;</li>
 * <li>the cursor reads its instance with {@code get(0)}, as the {@code get()} of a Hibernate 5
 *     {@code ScrollableResults} returns the row as an array;</li>
 * <li>a call that fails records the class and the message of its {@code QueryException} in place of the rows;</li>
 * <li>the cursors with an inner join of {@code members.badge} and with {@code join('members')} that sort through the
 *     members are a pending feature of their own, as Hibernate 5 fetches their members where Hibernate 7 leaves them
 *     to be read.</li>
 * </ul>
 */
class RequestedJoinScrollSortPathSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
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

    @Unroll
    void '#api of #criteria reads #expected'() {
        when:
        List<Map> observed
        try {
            observed = api == 'scroll' ? scrolled(criteria) : listed(criteria)
        }
        catch (QueryException e) {
            observed = [[failure: "${e.class.simpleName}: ${e.message}".toString()]]
        }

        then:
        observed == expected

        where:
        api      | criteria                                                         || expected
        'scroll' | "join('members.badge', LEFT); order('members.contract.name')"    || [A_SECOND, C_NONE, A_SECOND, B_ONE]
        'scroll' | "join('members.badge'); order('members.contract.name')"          || [A_TO_READ, C_TO_READ, A_BOTH, B_TO_READ] // Hibernate 7: [A_TO_READ, B_TO_READ]
        'list'   | "join('members.badge', LEFT); order('members.contract.name')"    || [A_BOTH, C_NONE, A_BOTH, B_ONE] // Hibernate 7: [A_BOTH, C_NONE, B_ONE]
        'list'   | "join('members.badge', INNER); order('members.contract.name')"   || [A_BOTH, A_BOTH, B_ONE] // Hibernate 7: [A_BOTH, B_ONE]
        'list'   | "join('members.badge'); order('members.contract.name')"          || [A_TO_READ, C_TO_READ, A_TO_READ, B_TO_READ] // Hibernate 7: [A_BOTH, C_NONE, B_ONE]
        'scroll' | "join('members.badge', LEFT)"                                    || [A_ONE, A_ONE, B_ONE, C_NONE] // Hibernate 7: [A_BOTH, B_ONE, C_NONE]
        'scroll' | "join('members.badge', LEFT); order('name')"                     || [A_ONE, A_ONE, B_ONE, C_NONE] // Hibernate 7: [A_BOTH, B_ONE, C_NONE]
        'scroll' | "join('members.badge', LEFT); like('members.contract.name', '%')" || [CONTRACT_NAME_UNRESOLVED] // Hibernate 7: [A_BOTH, B_ONE]
        'scroll' | "join('members', LEFT); order('members.contract.name')"         || [A_SECOND, C_NONE, A_SECOND, B_ONE]
    }

    /**
     * A cursor that sorts through the contracts of the members, with an inner join of {@code members.badge} or with
     * {@code join('members')}, should leave the members to be read, so that the team holds all of its members, as GORM
     * for Hibernate 7 does. The left join of the contract that the sort makes keeps the row of a2, which comes first
     * without a contract, so the cursor returns A twice, the second time with the members that its first row read;
     * with {@code join('members')} the left join of the members keeps the row of C as well, which the inner join of
     * {@code members.badge} leaves out. GORM for Hibernate 5 fetches the members through the left join of the members
     * that the sort makes instead, and the cursor builds the collection of A from the first row of A that it reaches,
     * which holds a2 only.
     */
    @PendingFeature(reason = 'a scroll fetches the members through the left join of the sort, which leaves out elements, where Hibernate 7 leaves them to be read, see #17368')
    @Unroll
    void 'scroll of #criteria leaves the members to be read'() {
        when:
        List<Map> observed = scrolled(criteria)

        then:
        observed == expected

        where:
        criteria                                                         || expected
        "join('members.badge', INNER); order('members.contract.name')"   || [A_TO_READ, A_BOTH, B_TO_READ]
        "join('members'); order('members.contract.name')"               || [A_TO_READ, C_TO_READ, A_BOTH, B_TO_READ]
    }

    private static final Map A_ONE = [team: 'A', initialized: true, members: ['a1']]
    private static final Map A_SECOND = [team: 'A', initialized: true, members: ['a2']]
    private static final Map A_BOTH = [team: 'A', initialized: true, members: ['a1', 'a2']]
    private static final Map B_ONE = [team: 'B', initialized: true, members: ['b1']]
    private static final Map C_NONE = [team: 'C', initialized: true, members: []]
    private static final Map A_TO_READ = [team: 'A', initialized: false, members: ['a1', 'a2']]
    private static final Map B_TO_READ = [team: 'B', initialized: false, members: ['b1']]
    private static final Map C_TO_READ = [team: 'C', initialized: false, members: []]
    private static final Map CONTRACT_NAME_UNRESOLVED = [failure: 'QueryException: could not resolve property: members.contract.name of: ' +
            'grails.gorm.tests.RequestedJoinScrollSortPathTeam']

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
                RequestedJoinScrollSortPathTeam team = (RequestedJoinScrollSortPathTeam) cursor.get(0)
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
