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
import grails.gorm.PagedResultList
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.Hibernate

import jakarta.persistence.criteria.JoinType
import java.util.regex.Pattern

/**
 * The lists of a review of the requested join types, each with its call and what it returns in one row: the pages
 * and the total of a criteria list that fetches a collection, sorts by an association of its elements and has
 * criteria on the collection; the order of a static {@code list} by a name without regard to case, which its HQL
 * takes from the upper case of the name; and the fetch of a path through a collection, which loads the association
 * at its end for every element. A member has a badge that is lazy, so a row says whether the query loaded it. Each
 * row was measured on 8.0.x as well: a feature says where its rows differ there.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is {@code GrailsDataTckSpec} with the Hibernate 5 TCK manager, which is given the default
 *     mapping {@code id generator: 'identity'} that the Hibernate 7 TCK manager configures; the
 *     {@code ByteBuddyGroovyProxyFactory} proxy factory of the Hibernate 7 TCK manager does not exist for Hibernate 5;</li>
 * <li>an error row records the first 90 characters of the message of the root cause after the classes of the
 *     exception and of the root cause, which is all that the Hibernate 7 specification records; a row that fails
 *     with the same exceptions on Hibernate 7 says so in its comment.</li>
 * </ul>
 */
class RequestedJoinCaseAndPageSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinCaseAndPageSquad, RequestedJoinCaseAndPageMember, RequestedJoinCaseAndPageBadge, RequestedJoinCaseAndPageContract, RequestedJoinCaseAndPageTeam, RequestedJoinCaseAndPageTeamMember, RequestedJoinCaseAndPageClub)
    }

    void setup() {
        RequestedJoinCaseAndPageContract k1 = new RequestedJoinCaseAndPageContract(name: 'k1').save(failOnError: true)
        RequestedJoinCaseAndPageContract k2 = new RequestedJoinCaseAndPageContract(name: 'k2').save(failOnError: true)
        RequestedJoinCaseAndPageContract k3 = new RequestedJoinCaseAndPageContract(name: 'k3').save(failOnError: true)
        List<RequestedJoinCaseAndPageBadge> badges = ['a', 'b', 'c', 'd'].collect { new RequestedJoinCaseAndPageBadge(name: it).save(failOnError: true) }
        new RequestedJoinCaseAndPageSquad(name: 'A').addToMembers(name: 'a1', contract: k1, badge: badges[0]).addToMembers(name: 'a2', contract: k2, badge: badges[1])
                .addToMembers(name: 'a3', badge: badges[2]).save(failOnError: true)
        new RequestedJoinCaseAndPageSquad(name: 'B').addToMembers(name: 'b1', contract: k3, badge: badges[3]).save(failOnError: true)
        new RequestedJoinCaseAndPageSquad(name: 'C').save(failOnError: true)
        RequestedJoinCaseAndPageClub club = new RequestedJoinCaseAndPageClub(name: 'club').save(failOnError: true)
        new RequestedJoinCaseAndPageTeam(name: 'b-Team', kind: 'x', club: club).addToMembers(name: 't1').save(failOnError: true)
        new RequestedJoinCaseAndPageTeam(name: '_Team', kind: 'x', club: club).save(failOnError: true)
        new RequestedJoinCaseAndPageTeam(name: 'A-Team', kind: 'x', club: club).save(failOnError: true, flush: true)
        manager.session.clear()
    }

    /** The squads with their members, and the total of a page. */
    static String show(Object result) {
        result.collect { it == null ? 'null' : "${it.name}[${Hibernate.isInitialized(it.members) ? it.members.collect { m -> m?.name }.sort().join(',') : 'lazy'}]" }.join('+') +
                (result instanceof PagedResultList ? " T=${result.totalCount}" : '')
    }

    /** The squads with their members, each with whether its badge was loaded before it is read. */
    static String badges(Object result) {
        result.collect { squad ->
            if (!Hibernate.isInitialized(squad.members)) {
                return "${squad.name}[lazy]"
            }
            List<String> members = squad.members.collect { m -> "${m.name}:${Hibernate.isInitialized(m.badge) ? 'badge' : 'no badge'}".toString() }.sort()
            "${squad.name}[${members.join(',')}]"
        }.join('+')
    }

    private String attempt(Closure body) {
        String result
        try {
            result = String.valueOf(body.call())
        }
        catch (Throwable e) {
            Throwable root = e
            while (root.cause != null && root.cause != root) {
                root = root.cause
            }
            result = "ERR:${e.class.simpleName}/${root.class.simpleName}:${root.message?.take(90)}"
        }
        manager.session.clear()
        result
    }

    void 'the pages of a criteria list that fetches the members and sorts by their contract name what its total counts: #description'() {
        expect: 'on 8.0.x the fetch argument of a criteria list fetched nothing, and the sort joined the contract with an inner join, which left out the member without a contract and the squad without members; on a page, a join fetch mode fills the members, which the sort goes through, from the rows of the page only, and a left join in the fetch argument loads them completely'
        expected instanceof Pattern ? attempt(query) ==~ expected : attempt(query) == expected

        where:
        description | query || expected
        'criteria page max 1 offset 0 sorted by members.contract.name, members.badge LEFT, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, members.badge LEFT, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, members.badge LEFT, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 0 sorted by members.contract.name, members.badge LEFT, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, members.badge LEFT, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, members.badge LEFT, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        // A row with a pattern is a second page of one row: the row of a3 of A, which has no contract, and the row of C both sort by a null contract name, and H2 takes a page after the first from a partial sort with a random pivot, so the page holds A or C
        'criteria page max 1 offset 0 sorted by members.contract.name, members.badge LEFT, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) {  }) } || 'A[lazy] T=5' // Hibernate 7: 'A[a1,a2,a3] T=3'
        'criteria page max 1 offset 1 sorted by members.contract.name, members.badge LEFT, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) {  }) } || ~/[AC]\[lazy\] T=5/ // Hibernate 7: 'C[] T=3'
        'criteria page max 1 offset 2 sorted by members.contract.name, members.badge LEFT, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) {  }) } || 'A[lazy] T=5' // Hibernate 7: 'B[b1] T=3'
        'criteria page max 1 offset 0 sorted by members.contract.name, members LEFT, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, members LEFT, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, members LEFT, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 0 sorted by members.contract.name, members LEFT, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, members LEFT, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, members LEFT, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 0 sorted by members.contract.name, members LEFT, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) {  }) } || 'A[lazy] T=5' // Hibernate 7: 'A[a1,a2,a3] T=3'
        'criteria page max 1 offset 1 sorted by members.contract.name, members LEFT, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) {  }) } || ~/[AC]\[lazy\] T=5/ // Hibernate 7: 'C[] T=3'
        'criteria page max 1 offset 2 sorted by members.contract.name, members LEFT, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) {  }) } || 'A[lazy] T=5' // Hibernate 7: 'B[b1] T=3'
        'criteria page max 1 offset 0 sorted by members.contract.name, members join, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: 'join']) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, members join, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: 'join']) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, members join, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: 'join']) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 0 sorted by members.contract.name, members join, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: 'join']) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, members join, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: 'join']) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, members join, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: 'join']) { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 0 sorted by members.contract.name, members join, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: 'join']) {  }) } || 'A[a3] T=5' // Hibernate 7: 'A[a1,a2,a3] T=3'
        'criteria page max 1 offset 1 sorted by members.contract.name, members join, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: 'join']) {  }) } || ~/(A\[a3\]|C\[\]) T=5/ // Hibernate 7: 'C[] T=3'
        'criteria page max 1 offset 2 sorted by members.contract.name, members join, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: 'join']) {  }) } || 'A[a1] T=5' // Hibernate 7: 'B[b1] T=3'
        'criteria page max 1 offset 0 sorted by members.contract.name, no fetch, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name') { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[lazy] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, no fetch, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name') { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[lazy] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, no fetch, like members.name' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name') { like('members.name', '%') }) } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: 'A[lazy] T=4'
        'criteria count without a join or an order, as a control, like members.name' | { -> RequestedJoinCaseAndPageSquad.createCriteria().count { like('members.name', '%') } } || 'ERR:QueryException/QueryException:could not resolve property: members.name of: grails.gorm.tests.RequestedJoinCaseAndPageSqu' // Hibernate 7: '4'
        'criteria page max 1 offset 0 sorted by members.contract.name, no fetch, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name') { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 1 sorted by members.contract.name, no fetch, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name') { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria page max 1 offset 2 sorted by members.contract.name, no fetch, members block' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name') { members { like('name', '%') } }) } || 'A[lazy] T=4' // Hibernate 7: 'A[a1,a2,a3] T=4'
        'criteria count without a join or an order, as a control, members block' | { -> RequestedJoinCaseAndPageSquad.createCriteria().count { members { like('name', '%') } } } || '4'
        'criteria page max 1 offset 0 sorted by members.contract.name, no fetch, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name') {  }) } || 'A[lazy] T=5' // Hibernate 7: 'A[lazy] T=3'
        'criteria page max 1 offset 1 sorted by members.contract.name, no fetch, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name') {  }) } || ~/[AC]\[lazy\] T=5/ // Hibernate 7: 'A[lazy] T=3'
        'criteria page max 1 offset 2 sorted by members.contract.name, no fetch, no criteria' | { -> RequestedJoinCaseAndPageSpec.show(RequestedJoinCaseAndPageSquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name') {  }) } || 'A[lazy] T=5' // Hibernate 7: 'B[lazy] T=3'
        'criteria count without a join or an order, as a control, no criteria' | { -> RequestedJoinCaseAndPageSquad.createCriteria().count {  } } || '3'
    }

    void 'a static list sorts by a name without regard to case as its HQL does, with and without a join type: #description'() {
        expect: 'as on 8.0.x, which sorts by the upper case of the name'
        attempt(query) == expected

        where:
        description | query || expected
        'static list sorted by name, default, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, default, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase false, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: false, fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'A-Team _Team b-Team'
        'static list max 1 sorted by name, ignoreCase false, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: false, fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase true, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: true, fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, ignoreCase true, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: true, fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, desc, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || '_Team b-Team A-Team'
        'static list max 1 sorted by name, desc, club LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || '_Team'
        'static list sorted by name, default, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, default, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, fetch: [club: JoinType.INNER])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase false, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: false, fetch: [club: JoinType.INNER])*.name.join(' ') } || 'A-Team _Team b-Team'
        'static list max 1 sorted by name, ignoreCase false, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: false, fetch: [club: JoinType.INNER])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase true, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: true, fetch: [club: JoinType.INNER])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, ignoreCase true, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: true, fetch: [club: JoinType.INNER])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, desc, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || '_Team b-Team A-Team'
        'static list max 1 sorted by name, desc, club INNER' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || '_Team'
        'static list sorted by name, default, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', fetch: [club: 'join'])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, default, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, fetch: [club: 'join'])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase false, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: false, fetch: [club: 'join'])*.name.join(' ') } || 'A-Team _Team b-Team'
        'static list max 1 sorted by name, ignoreCase false, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: false, fetch: [club: 'join'])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase true, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: true, fetch: [club: 'join'])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, ignoreCase true, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: true, fetch: [club: 'join'])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, desc, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || '_Team b-Team A-Team'
        'static list max 1 sorted by name, desc, club join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || '_Team'
        'static list sorted by name, default, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', fetch: [members: 'join'])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, default, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, fetch: [members: 'join'])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase false, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: false, fetch: [members: 'join'])*.name.join(' ') } || 'A-Team _Team b-Team'
        'static list max 1 sorted by name, ignoreCase false, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: false, fetch: [members: 'join'])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase true, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: true, fetch: [members: 'join'])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, ignoreCase true, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: true, fetch: [members: 'join'])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, desc, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || '_Team b-Team A-Team'
        'static list max 1 sorted by name, desc, bag join' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || '_Team'
        'static list sorted by name, default, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, default, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase false, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: false, fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'A-Team _Team b-Team'
        'static list max 1 sorted by name, ignoreCase false, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: false, fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase true, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: true, fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, ignoreCase true, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: true, fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'A-Team'
        'static list sorted by name, desc, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || '_Team b-Team A-Team'
        'static list max 1 sorted by name, desc, bag LEFT' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || '_Team'
        'static list sorted by name, default, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name')*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, default, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1)*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase false, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: false)*.name.join(' ') } || 'A-Team _Team b-Team'
        'static list max 1 sorted by name, ignoreCase false, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: false)*.name.join(' ') } || 'A-Team'
        'static list sorted by name, ignoreCase true, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', ignoreCase: true)*.name.join(' ') } || 'A-Team b-Team _Team'
        'static list max 1 sorted by name, ignoreCase true, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, ignoreCase: true)*.name.join(' ') } || 'A-Team'
        'static list sorted by name, desc, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', order: 'desc')*.name.join(' ') } || '_Team b-Team A-Team'
        'static list max 1 sorted by name, desc, no fetch' | { -> RequestedJoinCaseAndPageTeam.list(sort: 'name', max: 1, order: 'desc')*.name.join(' ') } || '_Team'
        'criteria list sorted by name' | { -> RequestedJoinCaseAndPageTeam.createCriteria().list(sort: 'name') { }*.name.join(' ') } || '_Team A-Team b-Team'
        'finder sorted by name' | { -> RequestedJoinCaseAndPageTeam.findAllByNameLike('%', [sort: 'name'])*.name.join(' ') } || '_Team A-Team b-Team'
        'findAllWhere sorted by name' | { -> RequestedJoinCaseAndPageTeam.findAllWhere([kind: 'x'], [sort: 'name'])*.name.join(' ') } || '_Team A-Team b-Team'
        'findAllWhere club LEFT sorted by name' | { -> RequestedJoinCaseAndPageTeam.findAllWhere([kind: 'x'], [sort: 'name', fetch: [club: JoinType.LEFT]])*.name.join(' ') } || '_Team A-Team b-Team'
        'where query sorted by name' | { -> RequestedJoinCaseAndPageTeam.where { }.list(sort: 'name')*.name.join(' ') } || '_Team A-Team b-Team'
    }

    void 'the fetch of the badge of the members loads the badge of every member: #description'() {
        expect: 'on 8.0.x a join type and the fetch argument of a criteria list fetched nothing, and the sort joined the contract with an inner join, which left out the squad without members'
        attempt(query) == expected

        where:
        description | query || expected
        'static list sorted by members.contract.name, members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT])) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'criteria list sorted by members.contract.name, members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { }) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+B[b1:badge]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'finder sorted by members.contract.name, members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]])) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'static list sorted by name, members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'name', fetch: ['members.badge': JoinType.LEFT])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'criteria list sorted by name, members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'name', fetch: ['members.badge': JoinType.LEFT]) { }) } || 'A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'finder sorted by name, members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'name', fetch: ['members.badge': JoinType.LEFT]])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'static list sorted by members.contract.name, members.badge INNER' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'members.contract.name', fetch: ['members.badge': JoinType.INNER])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]'
        'criteria list sorted by members.contract.name, members.badge INNER' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'members.contract.name', fetch: ['members.badge': JoinType.INNER]) { }) } || 'A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+B[b1:badge]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]'
        'finder sorted by members.contract.name, members.badge INNER' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'members.contract.name', fetch: ['members.badge': JoinType.INNER]])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]'
        'static list sorted by name, members.badge INNER' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'name', fetch: ['members.badge': JoinType.INNER])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]'
        'criteria list sorted by name, members.badge INNER' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'name', fetch: ['members.badge': JoinType.INNER]) { }) } || 'A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+B[b1:badge]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]'
        'finder sorted by name, members.badge INNER' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'name', fetch: ['members.badge': JoinType.INNER]])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]'
        'static list sorted by members.contract.name, members.badge join' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'members.contract.name', fetch: ['members.badge': 'join'])) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'criteria list sorted by members.contract.name, members.badge join' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'members.contract.name', fetch: ['members.badge': 'join']) { }) } || 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'finder sorted by members.contract.name, members.badge join' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'members.contract.name', fetch: ['members.badge': 'join']])) } || 'A[lazy]+C[lazy]+B[lazy]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'static list sorted by name, members.badge join' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'name', fetch: ['members.badge': 'join'])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'criteria list sorted by name, members.badge join' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'name', fetch: ['members.badge': 'join']) { }) } || 'A[lazy]+B[lazy]+C[lazy]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'finder sorted by name, members.badge join' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'name', fetch: ['members.badge': 'join']])) } || 'A[lazy]+B[lazy]+C[lazy]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'static list sorted by members.contract.name, members LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'members.contract.name', fetch: [members: JoinType.LEFT])) } || 'A[a1:no badge,a2:no badge,a3:no badge]+C[]+B[b1:no badge]'
        'criteria list sorted by members.contract.name, members LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { }) } || 'A[a1:no badge,a2:no badge,a3:no badge]+C[]+A[a1:no badge,a2:no badge,a3:no badge]+A[a1:no badge,a2:no badge,a3:no badge]+B[b1:no badge]' // Hibernate 7: 'A[a1:no badge,a2:no badge,a3:no badge]+C[]+B[b1:no badge]'
        'finder sorted by members.contract.name, members LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'members.contract.name', fetch: [members: JoinType.LEFT]])) } || 'A[a1:no badge,a2:no badge,a3:no badge]+C[]+B[b1:no badge]'
        'static list sorted by name, members LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'name', fetch: [members: JoinType.LEFT])) } || 'A[a1:no badge,a2:no badge,a3:no badge]+B[b1:no badge]+C[]'
        'criteria list sorted by name, members LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'name', fetch: [members: JoinType.LEFT]) { }) } || 'A[a1:no badge,a2:no badge,a3:no badge]+A[a1:no badge,a2:no badge,a3:no badge]+A[a1:no badge,a2:no badge,a3:no badge]+B[b1:no badge]+C[]' // Hibernate 7: 'A[a1:no badge,a2:no badge,a3:no badge]+B[b1:no badge]+C[]'
        'finder sorted by name, members LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'name', fetch: [members: JoinType.LEFT]])) } || 'A[a1:no badge,a2:no badge,a3:no badge]+B[b1:no badge]+C[]'
        'static list sorted by members.contract.name, members and members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'members.contract.name', fetch: [members: JoinType.LEFT, 'members.badge': JoinType.LEFT])) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'criteria list sorted by members.contract.name, members and members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'members.contract.name', fetch: [members: JoinType.LEFT, 'members.badge': JoinType.LEFT]) { }) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+B[b1:badge]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'finder sorted by members.contract.name, members and members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'members.contract.name', fetch: [members: JoinType.LEFT, 'members.badge': JoinType.LEFT]])) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'static list sorted by name, members and members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'name', fetch: [members: JoinType.LEFT, 'members.badge': JoinType.LEFT])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'criteria list sorted by name, members and members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'name', fetch: [members: JoinType.LEFT, 'members.badge': JoinType.LEFT]) { }) } || 'A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'finder sorted by name, members and members.badge LEFT' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'name', fetch: [members: JoinType.LEFT, 'members.badge': JoinType.LEFT]])) } || 'A[a1:badge,a2:badge,a3:badge]+B[b1:badge]+C[]'
        'static list sorted by members.contract.name, no fetch' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'members.contract.name')) } || 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: 'A[lazy]+A[lazy]+B[lazy]'
        'criteria list sorted by members.contract.name, no fetch' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'members.contract.name') { }) } || 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy]' // Hibernate 7: 'A[lazy]+A[lazy]+B[lazy]'
        'finder sorted by members.contract.name, no fetch' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'members.contract.name'])) } || 'A[lazy]+C[lazy]+B[lazy]' // Hibernate 7: 'A[lazy]+B[lazy]'
        'static list sorted by name, no fetch' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.list(sort: 'name')) } || 'A[lazy]+B[lazy]+C[lazy]'
        'criteria list sorted by name, no fetch' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list(sort: 'name') { }) } || 'A[lazy]+B[lazy]+C[lazy]'
        'finder sorted by name, no fetch' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.findAllByNameLike('%', [sort: 'name'])) } || 'A[lazy]+B[lazy]+C[lazy]'
        'criteria join members.badge LEFT ordered by members.contract.name' | { -> RequestedJoinCaseAndPageSpec.badges(RequestedJoinCaseAndPageSquad.createCriteria().list { join('members.badge', JoinType.LEFT); order('members.contract.name') }) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+A[a1:badge,a2:badge,a3:badge]+A[a1:badge,a2:badge,a3:badge]+B[b1:badge]' // Hibernate 7: 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
        'detached join members.badge LEFT sorted by members.contract.name' | { -> RequestedJoinCaseAndPageSpec.badges(new DetachedCriteria(RequestedJoinCaseAndPageSquad).join('members.badge', JoinType.LEFT).sort('members.contract.name').list()) } || 'A[a1:badge,a2:badge,a3:badge]+C[]+B[b1:badge]'
    }
}

@Entity
class RequestedJoinCaseAndPageBadge {
    String name
}

@Entity
class RequestedJoinCaseAndPageContract {
    String name
}

@Entity
class RequestedJoinCaseAndPageSquad {
    String name
    Collection<RequestedJoinCaseAndPageMember> members
    static hasMany = [members: RequestedJoinCaseAndPageMember]
}

@Entity
class RequestedJoinCaseAndPageMember {
    String name
    RequestedJoinCaseAndPageBadge badge
    RequestedJoinCaseAndPageContract contract
    static belongsTo = [squad: RequestedJoinCaseAndPageSquad]
    static mapping = {
        badge lazy: true
    }
    static constraints = {
        badge nullable: true
        contract nullable: true
    }
}

@Entity
class RequestedJoinCaseAndPageClub {
    String name
}

@Entity
class RequestedJoinCaseAndPageTeam {
    String name
    String kind
    RequestedJoinCaseAndPageClub club
    Collection<RequestedJoinCaseAndPageTeamMember> members
    static hasMany = [members: RequestedJoinCaseAndPageTeamMember]
    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinCaseAndPageTeamMember {
    String name
    static belongsTo = [team: RequestedJoinCaseAndPageTeam]
}
