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
import org.hibernate.FetchMode
import org.hibernate.Hibernate
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * {@code join} inside {@code and}, {@code or} and {@code not} of a criteria query, the {@code ignoreCase} argument of a
 * static {@code list} that has a join type in its {@code fetch} argument, and a collection that a query fetches when
 * the query sorts by an association of the elements that only some of them have.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the specification runs on the Hibernate 5 TCK manager, given the identity generator that the Hibernate 7
 *     TCK manager configures for every entity</li>
 *     <li>a criteria query that cannot be built, because Hibernate 5 has no {@code createAlias} with a
 *     {@code JoinType}, reads as {@code ERR:} and the class of the exception</li>
 * </ul>
 */
class RequestedJoinJunctionSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinJunctionTeam, RequestedJoinJunctionClub, RequestedJoinJunctionMember, RequestedJoinJunctionContract)
    }

    void setup() {
        final RequestedJoinJunctionClub club = new RequestedJoinJunctionClub(name: 'c1').save(failOnError: true)
        final RequestedJoinJunctionContract contract = new RequestedJoinJunctionContract(name: 'k1').save(failOnError: true)
        new RequestedJoinJunctionClub(name: 'c2').save(failOnError: true)
        new RequestedJoinJunctionTeam(name: 'alpha First Team', club: club).addToMembers(name: 'm1', contract: contract).addToMembers(name: 'm2').save(failOnError: true)
        new RequestedJoinJunctionTeam(name: 'Beta First Team', club: club).addToMembers(name: 'm3').save(failOnError: true)
        new RequestedJoinJunctionTeam(name: 'Unattached First Team').addToMembers(name: 'm4').save(failOnError: true)
        new RequestedJoinJunctionTeam(name: 'gamma Reserves', club: club).save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private static String names(Collection<RequestedJoinJunctionTeam> teams) {
        teams.collect { it.name.split(' ')[0] }.join(' ')
    }

    private String measured(Closure criteria) {
        try {
            return measuredQueries(criteria)
        }
        catch (MissingMethodException e) {
            return "ERR:${e.class.simpleName}"
        }
    }

    private String measuredQueries(Closure criteria) {
        final List<RequestedJoinJunctionTeam> list = RequestedJoinJunctionTeam.createCriteria().list(criteria).sort(false) { it.name }
        final String club = list.any { it.club != null && Hibernate.isInitialized(it.club) } ? 'fetched' : 'lazy'
        manager.session.clear()
        final def page = RequestedJoinJunctionTeam.createCriteria().list([max: 10], criteria)
        final String paged = "${names(page.sort(false) { it.name })} of ${page.totalCount}"
        manager.session.clear()
        final Number count = RequestedJoinJunctionTeam.createCriteria().count(criteria)
        "${names(list)}; page ${paged}; count ${count}; club ${club}"
    }

    @Unroll
    void 'a criteria query with #description returns #expected'() {
        expect:
        measured(criteria) == expected

        where:
        description                                                        | criteria                                                                                                        || expected
        'an inner join and a criterion'                                    | { join('club', JoinType.INNER); like('name', '%First Team') }                                                   || 'Beta alpha; page Beta alpha of 2; count 2; club fetched'
        'an inner join inside and'                                         | { and { join('club', JoinType.INNER); like('name', '%First Team') } }                                           || 'Beta alpha; page Beta alpha of 2; count 2; club fetched' // Hibernate 7: Beta alpha; page Beta alpha of 2; count 2; club lazy
        'an inner join inside or'                                          | { or { join('club', JoinType.INNER); like('name', '%First Team') } }                                            || 'Beta alpha; page Beta alpha of 2; count 2; club fetched' // Hibernate 7: Beta alpha; page Beta alpha of 2; count 2; club lazy
        'an inner join inside not'                                         | { not { join('club', JoinType.INNER); like('name', '%Reserves') } }                                             || 'Beta alpha; page Beta alpha of 2; count 2; club fetched' // Hibernate 7: Beta alpha; page Beta alpha of 2; count 2; club lazy
        'an inner join inside and, and a criterion outside'                | { and { join('club', JoinType.INNER) }; like('name', '%First Team') }                                           || 'Beta alpha; page Beta alpha of 2; count 2; club fetched' // Hibernate 7: Beta alpha; page Beta alpha of 2; count 2; club lazy
        'only an inner join inside and'                                    | { and { join('club', JoinType.INNER) } }                                                                        || 'Beta alpha gamma; page Beta alpha gamma of 3; count 3; club fetched' // Hibernate 7: Beta alpha gamma; page Beta alpha gamma of 3; count 3; club lazy
        'an inner join inside and inside and'                              | { and { and { join('club', JoinType.INNER) }; like('name', '%First Team') } }                                   || 'Beta alpha; page Beta alpha of 2; count 2; club fetched' // Hibernate 7: Beta alpha; page Beta alpha of 2; count 2; club lazy
        'an inner join and a block inside and'                             | { and { join('club', JoinType.INNER); club { eq('name', 'c1') } } }                                             || 'Beta alpha gamma; page Beta alpha gamma of 3; count 3; club fetched' // Hibernate 7: Beta alpha gamma; page Beta alpha gamma of 3; count 3; club lazy
        'a left join inside and'                                           | { and { join('club', JoinType.LEFT); like('name', '%First Team') } }                                            || 'Beta Unattached alpha; page Beta Unattached alpha of 3; count 3; club fetched' // Hibernate 7: Beta Unattached alpha; page Beta Unattached alpha of 3; count 3; club lazy
        'a right join inside and'                                          | { and { join('club', JoinType.RIGHT); like('name', '%First Team') } }                                           || 'Beta alpha; page Beta alpha of 2; count 2; club fetched' // Hibernate 7: Beta Unattached alpha; page Beta Unattached alpha of 3; count 3; club lazy
        'an inner join of a bag inside and'                                | { and { join('members', JoinType.INNER); like('name', '%') } }                                                  || 'Beta Unattached alpha alpha; page Beta Unattached alpha of 3; count 3; club lazy' // Hibernate 7: Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club lazy
        'an alias with an inner join inside and'                           | { and { createAlias('club', 'c', JoinType.INNER); like('name', '%First Team') } }                               || 'ERR:MissingMethodException' // Hibernate 7: Beta Unattached alpha; page Beta Unattached alpha of 3; count 3; club lazy; Hibernate 5 message: No signature of method: createAlias is applicable for argument types: (String, String, JoinType)
        'an inner join, and join inside or'                                | { join('club', JoinType.INNER); or { join('club'); eq('name', 'Unattached First Team') } }                      || 'Unattached; page Unattached of 1; count 1; club lazy'
        'an inner join, and join inside and'                               | { join('club', JoinType.INNER); and { join('club'); eq('name', 'Unattached First Team') } }                     || 'Unattached; page Unattached of 1; count 1; club lazy'
        'an inner join, and join inside not'                               | { join('club', JoinType.INNER); not { join('club'); eq('name', 'alpha First Team') } }                          || 'Beta Unattached gamma; page Beta Unattached gamma of 3; count 3; club fetched'
        'an inner join, and a fetch mode inside or'                        | { join('club', JoinType.INNER); or { fetchMode('club', FetchMode.JOIN); eq('name', 'Unattached First Team') } } || 'Unattached; page Unattached of 1; count 1; club lazy'
        'an inner join, and a left join inside or'                         | { join('club', JoinType.INNER); or { join('club', JoinType.LEFT); eq('name', 'Unattached First Team') } }       || 'Unattached; page Unattached of 1; count 1; club lazy'
        'an inner join and a criterion that no team with a club matches'   | { join('club', JoinType.INNER); eq('name', 'Unattached First Team') }                                           || '; page  of 0; count 0; club lazy'
        'join inside or, and an inner join after it'                       | { or { join('club'); eq('name', 'Unattached First Team') }; join('club', JoinType.INNER) }                      || '; page  of 0; count 0; club lazy'
        'join, and an inner join inside or'                                | { join('club'); or { join('club', JoinType.INNER); eq('name', 'Unattached First Team') } }                      || '; page  of 0; count 0; club lazy'
        'an inner join, and an inner join inside and'                      | { join('club', JoinType.INNER); and { join('club', JoinType.INNER) } }                                          || 'Beta alpha gamma; page Beta alpha gamma of 3; count 3; club fetched'
        'only join inside or'                                              | { or { join('club'); like('name', '%') } }                                                                      || 'Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club fetched' // Hibernate 7: Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club lazy
        'an inner join of a bag, and join of the bag inside or'            | { join('members', JoinType.INNER); or { join('members'); like('name', '%') } }                                  || 'Beta Unattached alpha alpha gamma; page Beta Unattached alpha alpha gamma of 4; count 4; club lazy' // Hibernate 7: Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club lazy
        'an inner join of a bag and a criterion'                           | { join('members', JoinType.INNER); like('name', '%') }                                                          || 'Beta Unattached alpha alpha; page Beta Unattached alpha of 3; count 3; club lazy' // Hibernate 7: Beta Unattached alpha; page Beta Unattached alpha of 3; count 3; club lazy
        'a fetch mode inside and'                                          | { and { fetchMode('club', FetchMode.JOIN); like('name', '%First Team') } }                                      || 'Beta Unattached alpha; page Beta Unattached alpha of 3; count 3; club fetched'
        'an inner join, and join after it'                                 | { join('club', JoinType.INNER); join('club'); eq('name', 'Unattached First Team') }                             || 'Unattached; page Unattached of 1; count 1; club lazy'
        'an inner join inside and, and a left join inside an empty or'     | { and { join('club', JoinType.INNER) }; or { join('club', JoinType.LEFT) } }                                    || 'Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club fetched' // Hibernate 7: ; page  of 0; count 0; club lazy
        'an inner join inside and, and join after it'                      | { and { join('club', JoinType.INNER) }; join('club') }                                                          || 'Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club fetched'
        'an inner join inside and, and join inside or'                     | { and { join('club', JoinType.INNER) }; or { join('club'); like('name', '%') } }                                || 'Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club fetched' // Hibernate 7: Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club lazy
        'an inner join inside and, and a left join after it'               | { and { join('club', JoinType.INNER) }; join('club', JoinType.LEFT) }                                           || 'Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club fetched'
        'an inner join inside and, and the select fetch mode after it'     | { and { join('club', JoinType.INNER) }; fetchMode('club', FetchMode.SELECT) }                                   || 'Beta Unattached alpha gamma; page Beta Unattached alpha gamma of 4; count 4; club lazy'
        'join inside or, and an inner join inside and after it'            | { or { join('club'); like('name', '%') }; and { join('club', JoinType.INNER) } }                                || 'Beta alpha gamma; page Beta alpha gamma of 3; count 3; club fetched' // Hibernate 7: Beta alpha gamma; page Beta alpha gamma of 3; count 3; club lazy
    }

    @Unroll
    void 'a static list with #fetch and ignoreCase #ignoreCase.inspect() sorts #expected'() {
        expect:
        names(RequestedJoinJunctionTeam.list([sort: 'name', fetch: fetch] + ignoreCase)) == expected
        names(RequestedJoinJunctionTeam.list([sort: 'name', max: 1, fetch: fetch] + ignoreCase)) == expected.split(' ')[0]

        where:
        fetch                    | ignoreCase            || expected
        [club: JoinType.LEFT]    | [:]                   || 'alpha Beta gamma Unattached'
        [club: JoinType.LEFT]    | [ignoreCase: null]    || 'alpha Beta gamma Unattached'
        [club: JoinType.LEFT]    | [ignoreCase: true]    || 'alpha Beta gamma Unattached'
        [club: JoinType.LEFT]    | [ignoreCase: false]   || 'Beta Unattached alpha gamma'
        [club: JoinType.LEFT]    | [ignoreCase: 'true']  || 'alpha Beta gamma Unattached' // Hibernate 7: 'Beta Unattached alpha gamma'
        [club: JoinType.LEFT]    | [ignoreCase: 'false'] || 'alpha Beta gamma Unattached' // Hibernate 7: 'Beta Unattached alpha gamma'
        [club: JoinType.INNER]   | [:]                   || 'alpha Beta gamma'
        [club: JoinType.INNER]   | [ignoreCase: null]    || 'alpha Beta gamma'
        [club: JoinType.INNER]   | [ignoreCase: true]    || 'alpha Beta gamma'
        [club: JoinType.INNER]   | [ignoreCase: false]   || 'Beta alpha gamma'
        [club: JoinType.INNER]   | [ignoreCase: 'true']  || 'alpha Beta gamma' // Hibernate 7: 'Beta alpha gamma'
        [club: JoinType.INNER]   | [ignoreCase: 'false'] || 'alpha Beta gamma' // Hibernate 7: 'Beta alpha gamma'
        [club: 'join']           | [ignoreCase: null]    || 'alpha Beta gamma Unattached'
        [club: 'join']           | [ignoreCase: 'true']  || 'alpha Beta gamma Unattached' // Hibernate 7: 'Beta Unattached alpha gamma'
    }

    @Unroll
    void 'a static list that fetches a bag with a join type and ignoreCase #ignoreCase.inspect() sorts #expected'() {
        expect:
        names(RequestedJoinJunctionTeam.list([sort: 'name', fetch: [members: JoinType.LEFT]] + ignoreCase)) == expected

        where:
        ignoreCase            || expected
        [:]                   || 'alpha Beta gamma Unattached'
        [ignoreCase: null]    || 'alpha Beta gamma Unattached'
        [ignoreCase: true]    || 'alpha Beta gamma Unattached'
        [ignoreCase: false]   || 'Beta Unattached alpha gamma'
        [ignoreCase: 'true']  || 'alpha Beta gamma Unattached' // Hibernate 7: 'Beta Unattached alpha gamma'
        [ignoreCase: 'false'] || 'alpha Beta gamma Unattached' // Hibernate 7: 'Beta Unattached alpha gamma'
    }

    @Unroll
    void 'a #description that sorts by the contract of the members keeps the member without a contract'() {
        when:
        final List<RequestedJoinJunctionTeam> teams = query.call()

        then: 'the sort joins the contract with a left join, which keeps the teams without a member with a contract, and the team of the member with a contract holds both of its members'
        names(teams) == listed
        Hibernate.isInitialized(teams[0].members) == initialized
        teams[0].members*.name == members

        where:
        description                                       | query                                                                                                                   || listed                              | initialized | members
        'static list with a left join in fetch'           | { RequestedJoinJunctionTeam.list(sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) }                      || 'alpha Beta Unattached gamma'       | true        | ['m1', 'm2']
        'static page with a left join in fetch'           | { RequestedJoinJunctionTeam.list(max: 10, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) }             || 'alpha Beta Unattached gamma'       | true        | ['m1', 'm2']
        'static list with an inner join in fetch'         | { RequestedJoinJunctionTeam.list(sort: 'members.contract.name', fetch: [members: JoinType.INNER]) }                     || 'alpha Beta Unattached'             | true        | ['m1', 'm2']
        'criteria list with a fetch mode in fetch'        | { RequestedJoinJunctionTeam.createCriteria().list(sort: 'members.contract.name', fetch: [members: 'join']) { } }        || 'alpha Beta Unattached gamma alpha' | true        | ['m1', 'm2'] // Hibernate 7: 'alpha Beta Unattached gamma'
        'criteria list with a left join in fetch'         | { RequestedJoinJunctionTeam.createCriteria().list(sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { } } || 'alpha Beta Unattached gamma alpha' | true        | ['m1', 'm2'] // Hibernate 7: 'alpha Beta Unattached gamma'
        'criteria list with join'                         | { RequestedJoinJunctionTeam.createCriteria().list { join('members'); order('members.contract.name') } }                 || 'alpha Beta Unattached gamma alpha' | true        | ['m1', 'm2'] // Hibernate 7: 'alpha Beta Unattached gamma'
        'criteria list with a left join'                  | { RequestedJoinJunctionTeam.createCriteria().list(sort: 'members.contract.name') { join('members', JoinType.LEFT) } }   || 'alpha Beta Unattached gamma alpha' | true        | ['m1', 'm2'] // Hibernate 7: 'alpha Beta Unattached gamma'
        'detached criteria with join'                     | { new DetachedCriteria(RequestedJoinJunctionTeam).join('members').sort('members.contract.name').list() }                || 'alpha Beta Unattached gamma'       | true        | ['m1', 'm2']
        'where query with join'                           | { RequestedJoinJunctionTeam.where { }.join('members').sort('members.contract.name').list() }                            || 'alpha Beta Unattached gamma'       | true        | ['m1', 'm2']
        'dynamic finder with a fetch mode in fetch'       | { RequestedJoinJunctionTeam.findAllByNameLike('%', [fetch: [members: 'join'], sort: 'members.contract.name']) }         || 'alpha Beta Unattached gamma'       | true        | ['m1', 'm2']
    }
}

@Entity
class RequestedJoinJunctionTeam {

    String name
    RequestedJoinJunctionClub club
    List<RequestedJoinJunctionMember> members

    static hasMany = [members: RequestedJoinJunctionMember]

    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinJunctionClub {

    String name
}

@Entity
class RequestedJoinJunctionMember {

    String name
    RequestedJoinJunctionContract contract

    static belongsTo = [team: RequestedJoinJunctionTeam]

    static constraints = {
        contract nullable: true
    }
}

@Entity
class RequestedJoinJunctionContract {

    String name
}
