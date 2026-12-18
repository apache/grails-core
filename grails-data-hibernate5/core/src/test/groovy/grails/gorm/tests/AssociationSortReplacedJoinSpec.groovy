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

import org.hibernate.FetchMode
import org.hibernate.Hibernate
import spock.lang.AutoCleanup
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings

/**
 * A sort through an association whose right join a query requested and then replaced with a fetch mode keeps the rows
 * of the right join, unless the association is a collection, with and without the
 * {@code grails.gorm.leftJoinAssociationSort} setting, and leaves a collection that the query fetches before it on the
 * path of the sort to be read, with the setting also when a left join is requested for the collection or for a path
 * through it.
 */
class AssociationSortReplacedJoinSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    void 'with the setting #leftJoinSort, #query sorted through a right join that a fetch mode replaced keeps its null row'() {
        given: 'two clubs with a team, two clubs without a team, and a team without a club'
        startDatastore(leftJoinSort)
        ReplacedJoinSortTeam.withTransaction {
            new ReplacedJoinSortTeam(name: 'Arsenal First Team', club: new ReplacedJoinSortClub(name: 'Arsenal').save(failOnError: true)).save(failOnError: true)
            new ReplacedJoinSortTeam(name: 'Chelsea First Team', club: new ReplacedJoinSortClub(name: 'Chelsea').save(failOnError: true)).save(failOnError: true)
            new ReplacedJoinSortClub(name: 'Teamless Club').save(failOnError: true)
            new ReplacedJoinSortClub(name: 'Another Teamless Club').save(failOnError: true)
            new ReplacedJoinSortTeam(name: 'Unattached First Team').save(failOnError: true, flush: true)
        }

        when: 'the query sorts by the name of the club'
        final rows = ReplacedJoinSortTeam.withNewSession { list.call()*.name }
        final total = ReplacedJoinSortTeam.withNewSession { page.call().totalCount }

        then: 'the right join keeps each club without a team as a null row and leaves out the team without a club, which a left join would count'
        rows.sort { it ?: '' } == [null, null, 'Arsenal First Team', 'Chelsea First Team']
        total == 4

        where:
        [leftJoinSort, query] << [[false, true], ['a detached criteria with select', 'a detached criteria with join', 'a criteria query with select', 'a criteria query with fetchMode']].combinations()
        list = replacedRightJoin(query, [:])
        page = replacedRightJoin(query, [max: 10])
    }

    void 'with the setting #leftJoinSort, #query sorted through a collection whose right join a fetch mode replaced joins the collection as without the right join'() {
        given: 'a squad with two members, a squad with one member, and a squad without members'
        startDatastore(leftJoinSort)
        saveSquads()

        expect: 'the squad without members is listed with the setting only, as when no join type is requested for the members'
        ReplacedJoinSortSquad.withNewSession { list.call()*.name } == expected

        where:
        leftJoinSort | query                             | list                                                                                                                          || expected
        false        | 'a detached criteria with select' | { new DetachedCriteria(ReplacedJoinSortSquad).join('members', JoinType.RIGHT).select('members').list(sort: 'members.name') }  || ['A', 'B']
        true         | 'a detached criteria with select' | { new DetachedCriteria(ReplacedJoinSortSquad).join('members', JoinType.RIGHT).select('members').list(sort: 'members.name') }  || ['C', 'A', 'B']
        false        | 'a detached criteria with join'   | { new DetachedCriteria(ReplacedJoinSortSquad).join('members', JoinType.RIGHT).join('members').list(sort: 'members.name') }    || ['A', 'B']
        true         | 'a detached criteria with join'   | { new DetachedCriteria(ReplacedJoinSortSquad).join('members', JoinType.RIGHT).join('members').list(sort: 'members.name') }    || ['C', 'A', 'B']
        false        | 'a criteria query with select'    | { ReplacedJoinSortSquad.createCriteria().list { join('members', JoinType.RIGHT); select('members'); order('members.name') } } || ['A', 'A', 'B']
        true         | 'a criteria query with select'    | { ReplacedJoinSortSquad.createCriteria().list { join('members', JoinType.RIGHT); select('members'); order('members.name') } } || ['C', 'A', 'A', 'B']
    }

    void 'with the setting #leftJoinSort, #query sorted through a right join that a fetch mode replaced after a fetched collection leaves the collection to be read'() {
        given: 'a squad with a member with a contract and one without, a squad with a member with a contract, a squad without members, and a contract without a member'
        startDatastore(leftJoinSort)
        saveSquads()
        ReplacedJoinSortContract.withTransaction {
            new ReplacedJoinSortContract(name: 'contract-spare').save(failOnError: true, flush: true)
        }

        when: 'the query fetches the members and sorts by the names of their contracts'
        final rows = ReplacedJoinSortSquad.withNewSession { describeSquads(list.call()) }

        then: 'the right join keeps the contract without a member as a null row, and the members of each squad are left to be read and hold all of its members'
        rows == [A_TO_READ, B_TO_READ, null]

        where:
        leftJoinSort | query                 | list
        false        | 'a detached criteria' | { new DetachedCriteria(ReplacedJoinSortSquad).join('members').join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: 'members.contract.name') }
        true         | 'a detached criteria' | { new DetachedCriteria(ReplacedJoinSortSquad).join('members').join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: 'members.contract.name') }
        false        | 'a criteria query'    | { ReplacedJoinSortSquad.createCriteria().list { join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name') } }
        true         | 'a criteria query'    | { ReplacedJoinSortSquad.createCriteria().list { join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name') } }
    }

    void 'with the setting #leftJoinSort, #query sorted by the members and through a right join that a fetch mode replaced after a fetched collection, #sequence, leaves the collection to be read'() {
        given: 'a squad with a member with a contract and one without, a squad with a member with a contract, a squad without members, and a contract without a member'
        startDatastore(leftJoinSort)
        saveSquads()
        ReplacedJoinSortContract.withTransaction {
            new ReplacedJoinSortContract(name: 'contract-spare').save(failOnError: true, flush: true)
        }

        when: 'the query fetches the members and sorts by their names and by the names of their contracts'
        final rows = ReplacedJoinSortSquad.withNewSession { describeSquads(list.call()) }

        then: 'the right join keeps the contract without a member as a null row, and the members of each squad are left to be read and hold all of its members'
        rows == expected

        where:
        leftJoinSort | query                 | sequence              | list                                                                                                                                                                                                    || expected
        false        | 'a criteria query'    | 'the members first'   | { ReplacedJoinSortSquad.createCriteria().list { join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.name'); order('members.contract.name') } }        || [null, A_TO_READ, B_TO_READ]
        true         | 'a criteria query'    | 'the members first'   | { ReplacedJoinSortSquad.createCriteria().list { join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.name'); order('members.contract.name') } }        || [null, A_TO_READ, B_TO_READ]
        false        | 'a criteria query'    | 'the contracts first' | { ReplacedJoinSortSquad.createCriteria().list { join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name'); order('members.name') } }        || [A_TO_READ, B_TO_READ, null]
        true         | 'a criteria query'    | 'the contracts first' | { ReplacedJoinSortSquad.createCriteria().list { join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name'); order('members.name') } }        || [A_TO_READ, B_TO_READ, null]
        false        | 'a detached criteria' | 'the members first'   | { new DetachedCriteria(ReplacedJoinSortSquad).join('members').join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: ['members.name': 'asc', 'members.contract.name': 'asc']) } || [null, A_TO_READ, B_TO_READ]
        true         | 'a detached criteria' | 'the members first'   | { new DetachedCriteria(ReplacedJoinSortSquad).join('members').join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: ['members.name': 'asc', 'members.contract.name': 'asc']) } || [null, A_TO_READ, B_TO_READ]
        false        | 'a detached criteria' | 'the contracts first' | { new DetachedCriteria(ReplacedJoinSortSquad).join('members').join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: ['members.contract.name': 'asc', 'members.name': 'asc']) } || [A_TO_READ, B_TO_READ, null]
        true         | 'a detached criteria' | 'the contracts first' | { new DetachedCriteria(ReplacedJoinSortSquad).join('members').join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: ['members.contract.name': 'asc', 'members.name': 'asc']) } || [A_TO_READ, B_TO_READ, null]
    }

    void 'with the setting, #query sorted through a right join that a fetch mode replaced, with a left join requested #requested, leaves the members to be read'() {
        given: 'a squad with a member with a contract and one without, a squad with a member with a contract, a squad without members, and a contract without a member'
        startDatastore(true)
        saveSquads()
        ReplacedJoinSortContract.withTransaction {
            new ReplacedJoinSortContract(name: 'contract-spare').save(failOnError: true, flush: true)
        }

        when: 'the query sorts by the names of the contracts of the members'
        final rows = ReplacedJoinSortSquad.withNewSession { describeSquads(list.call()) }

        then: 'the rows are those of the right join, and the members of each squad are left to be read and hold all of its members'
        rows == expected

        where:
        query                                  | requested             | list                                                                                                                                                                                                                         || expected
        'a detached criteria'                  | "for 'members.badge'" | { new DetachedCriteria(ReplacedJoinSortSquad).join('members.badge', JoinType.LEFT).join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: 'members.contract.name') }                                 || [A_TO_READ, B_TO_READ, null]
        'a detached criteria, by the members,' | "for 'members.badge'" | { new DetachedCriteria(ReplacedJoinSortSquad).join('members.badge', JoinType.LEFT).join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: ['members.name': 'asc', 'members.contract.name': 'asc']) } || [null, A_TO_READ, B_TO_READ]
        'a where query'                        | "for 'members.badge'" | { ReplacedJoinSortSquad.where { name != 'X' }.join('members.badge', JoinType.LEFT).join('members.contract', JoinType.RIGHT).select('members.contract').list(sort: 'members.contract.name') }                                 || [A_TO_READ, B_TO_READ]
        'a criteria query'                     | "for 'members.badge'" | { ReplacedJoinSortSquad.createCriteria().list { join('members.badge', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name') } }                                 || [A_TO_READ, B_TO_READ, null]
        'a criteria query, by the members,'    | "for 'members.badge'" | { ReplacedJoinSortSquad.createCriteria().list { join('members.badge', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.name'); order('members.contract.name') } }          || [null, A_TO_READ, B_TO_READ]
        'a criteria query'                     | "for 'members'"       | { ReplacedJoinSortSquad.createCriteria().list { join('members', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name') } }                                       || [A_TO_READ, B_TO_READ, null]
    }

    private static final Map A_TO_READ = [squad: 'A', initialized: false, members: ['a1', 'a2']]
    private static final Map B_TO_READ = [squad: 'B', initialized: false, members: ['b1']]

    private void startDatastore(boolean leftJoinSort) {
        datastore = new HibernateDatastore([(Settings.SETTING_DB_CREATE): 'create-drop', 'grails.gorm.leftJoinAssociationSort': leftJoinSort],
                ReplacedJoinSortClub, ReplacedJoinSortTeam, ReplacedJoinSortSquad, ReplacedJoinSortMember, ReplacedJoinSortBadge, ReplacedJoinSortContract)
    }

    private static void saveSquads() {
        ReplacedJoinSortSquad.withTransaction {
            final a = new ReplacedJoinSortSquad(name: 'A')
            a.addToMembers(member('a1', true))
            a.addToMembers(member('a2', false))
            a.save(failOnError: true)
            new ReplacedJoinSortSquad(name: 'B').addToMembers(member('b1', true)).save(failOnError: true)
            new ReplacedJoinSortSquad(name: 'C').save(failOnError: true, flush: true)
        }
    }

    private static List<Map> describeSquads(List<ReplacedJoinSortSquad> squads) {
        // whether the query fetched the members of each squad, before the members of any squad are read
        final initialized = squads.collect { squad -> squad != null && Hibernate.isInitialized(squad.members) }
        squads.indexed().collect { index, squad ->
            squad == null ? null : [squad: squad.name, initialized: initialized[index], members: squad.members*.name.sort()]
        }
    }

    private static Closure replacedRightJoin(String query, Map arguments) {
        switch (query) {
            case 'a detached criteria with select':
                return { new DetachedCriteria(ReplacedJoinSortTeam).join('club', JoinType.RIGHT).select('club').list(arguments + [sort: 'club.name']) }
            case 'a detached criteria with join':
                return { new DetachedCriteria(ReplacedJoinSortTeam).join('club', JoinType.RIGHT).join('club').list(arguments + [sort: 'club.name']) }
            case 'a criteria query with select':
                return { ReplacedJoinSortTeam.createCriteria().list(arguments) { join('club', JoinType.RIGHT); select('club'); order('club.name') } }
            case 'a criteria query with fetchMode':
                return { ReplacedJoinSortTeam.createCriteria().list(arguments) { join('club', JoinType.RIGHT); fetchMode('club', FetchMode.SELECT); order('club.name') } }
            default:
                throw new IllegalArgumentException("Unknown query: ${query}")
        }
    }

    private static ReplacedJoinSortMember member(String name, boolean contract) {
        new ReplacedJoinSortMember(name: name,
                badge: new ReplacedJoinSortBadge(name: "badge-${name}").save(failOnError: true),
                contract: contract ? new ReplacedJoinSortContract(name: "contract-${name}").save(failOnError: true) : null)
    }
}

@Entity
class ReplacedJoinSortClub {

    String name
}

@Entity
class ReplacedJoinSortTeam {

    String name
    ReplacedJoinSortClub club

    static constraints = {
        club(nullable: true)
    }
}

@Entity
class ReplacedJoinSortSquad {

    String name

    static hasMany = [members: ReplacedJoinSortMember]
}

@Entity
class ReplacedJoinSortMember {

    String name
    ReplacedJoinSortBadge badge
    ReplacedJoinSortContract contract

    static belongsTo = [squad: ReplacedJoinSortSquad]

    static constraints = {
        contract(nullable: true)
    }
}

@Entity
class ReplacedJoinSortBadge {

    String name
}

@Entity
class ReplacedJoinSortContract {

    String name
}
