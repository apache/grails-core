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
import org.hibernate.criterion.CriteriaSpecification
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
 * through it. With the setting, a criteria query joins as without the right join when it already joins such a collection
 * with a left join that fetches it, and for the joins of its {@code sort} argument, so that the collection holds all of
 * its elements, and another collection of the same class that the query sorts by holds its own elements.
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

    void 'with the setting, a criteria query that #query keeps all the members of each squad'() {
        given: 'a squad with a member with a contract and one without, a squad with a member with a contract, a squad without members, and a contract without a member'
        startDatastore(true)
        saveSquads()
        ReplacedJoinSortContract.withTransaction {
            new ReplacedJoinSortContract(name: 'contract-spare').save(failOnError: true, flush: true)
        }

        when: 'the query requests a right join of the contracts of the members, replaces it and sorts through it'
        final squads = ReplacedJoinSortSquad.withNewSession { list.call().collect { squad -> squad == null ? null : [squad.name, squad.members*.name.sort()] } }

        then: 'the query joins as without the right join, so it lists no null row, and the members of each squad that it lists hold all of its members'
        squads.findAll().collectEntries() == expected
        !squads.contains(null)

        where:
        query                                                                                                   | list                                                                                                                                                                                                                                    || expected
        'fetches the members through a left alias before an order through the right join'                       | { ReplacedJoinSortSquad.createCriteria().list { createAlias('members', 'm', CriteriaSpecification.LEFT_JOIN); join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name') } } || ALL_SQUADS
        'fetches the members through a left alias before an order from the alias through the right join'        | { ReplacedJoinSortSquad.createCriteria().list { createAlias('members', 'm', CriteriaSpecification.LEFT_JOIN); join('members'); join('members.contract', JoinType.RIGHT); select('members.contract'); order('m.contract.name') } }       || ALL_SQUADS
        'requests a left join for the members and orders through the right join in a block of the members'      | { ReplacedJoinSortSquad.createCriteria().list { join('members', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract'); members { order('contract.name') } } }                                            || ALL_SQUADS
        'requests a left join for the members and has criteria on them before an order through the right join'  | { ReplacedJoinSortSquad.createCriteria().list { join('members', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract'); members { isNotNull('name') }; order('members.contract.name') } }                 || [A: ['a1', 'a2'], B: ['b1']]
        'is sorted by the members, with a left join requested for them, before an order through the right join' | { ReplacedJoinSortSquad.createCriteria().list(sort: 'members.name') { join('members', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract'); order('members.contract.name') } }                          || ALL_SQUADS
        'is sorted by the members and through the right join, with a left join requested for the members'       | { ReplacedJoinSortSquad.createCriteria().list(sort: ['members.name': 'asc', 'members.contract.name': 'asc']) { join('members', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract') } }                 || ALL_SQUADS
        'is sorted through the right join and by the members, with a left join requested for the members'       | { ReplacedJoinSortSquad.createCriteria().list(sort: ['members.contract.name': 'asc', 'members.name': 'asc']) { join('members', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract') } }                 || ALL_SQUADS
        'is sorted by the members and through the right join, with a left join requested for the badges'        | { ReplacedJoinSortSquad.createCriteria().list(sort: ['members.name': 'asc', 'members.contract.name': 'asc']) { join('members.badge', JoinType.LEFT); join('members.contract', JoinType.RIGHT); select('members.contract') } }           || ALL_SQUADS
    }

    void 'with the setting, #query sorted through a right join of the contracts of the players that a fetch mode replaced and by the reserves, of the same class, keeps the reserves'() {
        given: 'a roster with a player with a contract and a reserve, and a contract without a player'
        startDatastore(true)
        saveRoster()

        when: 'the query requests a left join of the players and a right join of their contracts, replaces the right join and sorts through it and by the reserves'
        final rows = ReplacedJoinSortRoster.withNewSession {
            list.call().collect { roster ->
                roster == null ? null : [roster: roster.name, playersInitialized: Hibernate.isInitialized(roster.players), players: roster.players*.name.sort(), reserves: roster.reserves*.name.sort()]
            }
        }

        then: 'the rows are those of the right join, the players are left to be read, and the reserves hold the reserve, not the player'
        rows == expected

        where:
        query                                           | list                                                                                                                                                                                                                                      || expected
        'a detached criteria'                           | { new DetachedCriteria(ReplacedJoinSortRoster).join('players', JoinType.LEFT).join('players.contract', JoinType.RIGHT).select('players.contract').list(sort: ['players.contract.name': 'asc', 'reserves.name': 'asc']) }                  || [ROSTER_A, null]
        'a detached criteria, by the reserves first,'   | { new DetachedCriteria(ReplacedJoinSortRoster).join('players', JoinType.LEFT).join('players.contract', JoinType.RIGHT).select('players.contract').list(sort: ['reserves.name': 'asc', 'players.contract.name': 'asc']) }                  || [null, ROSTER_A]
        'a detached criteria, fetching the reserves,'   | { new DetachedCriteria(ReplacedJoinSortRoster).join('players', JoinType.LEFT).join('players.contract', JoinType.RIGHT).select('players.contract').join('reserves').list(sort: ['players.contract.name': 'asc', 'reserves.name': 'asc']) } || [ROSTER_A, null]
        'a where query'                                 | { ReplacedJoinSortRoster.where { name != 'X' }.join('players', JoinType.LEFT).join('players.contract', JoinType.RIGHT).select('players.contract').list(sort: ['players.contract.name': 'asc', 'reserves.name': 'asc']) }                  || [ROSTER_A]
        'a criteria query'                              | { ReplacedJoinSortRoster.createCriteria().list { join('players', JoinType.LEFT); join('players.contract', JoinType.RIGHT); select('players.contract'); order('players.contract.name'); order('reserves.name') } }                         || [ROSTER_A, null]
        'a detached criteria, fetching the players,'    | { new DetachedCriteria(ReplacedJoinSortRoster).join('players', JoinType.LEFT).join('players').join('players.contract', JoinType.RIGHT).select('players.contract').list(sort: ['players.contract.name': 'asc', 'reserves.name': 'asc']) }  || [ROSTER_A, null]
        'a where query, fetching the players,'          | { ReplacedJoinSortRoster.where { name != 'X' }.join('players', JoinType.LEFT).join('players').join('players.contract', JoinType.RIGHT).select('players.contract').list(sort: ['players.contract.name': 'asc', 'reserves.name': 'asc']) }  || [ROSTER_A]
        'a criteria query, fetching the players,'       | { ReplacedJoinSortRoster.createCriteria().list { join('players', JoinType.LEFT); join('players'); join('players.contract', JoinType.RIGHT); select('players.contract'); order('players.contract.name'); order('reserves.name') } }        || [ROSTER_A, null]
    }

    void 'with the setting, a criteria query on the players that #query and orders through a right join of the contracts of the players of their roster that a fetch mode replaced #joins'() {
        given: 'a roster with a player with a contract and a reserve, who is on no roster, and a contract without a player'
        startDatastore(true)
        saveRoster()

        when: 'the query orders the players by the names of the contracts of the players of their roster'
        final rows = ReplacedJoinSortPlayer.withNewSession {
            list.call().collect { player ->
                player == null ? null : [player: player.name, roster: player.roster == null ? null : [playersInitialized: Hibernate.isInitialized(player.roster.players), players: player.roster.players*.name.sort()]]
            }
        }

        then: 'the rows are those of the joins of the order, and the players of the roster hold all of its players'
        rows == expected

        where:
        query                                                                 | joins                                                                       | list                                                                                                                                                                                                                                                                                             || expected
        'fetches the players of the roster through a left alias'              | 'joins as without the right join, so it keeps the reserve'                  | { ReplacedJoinSortPlayer.createCriteria().list { createAlias('roster.players', 'm', CriteriaSpecification.LEFT_JOIN); join('roster.players'); join('roster.players.contract', JoinType.RIGHT); select('roster.players.contract'); order('roster.players.contract.name') } }                      || [RESERVE_R, PLAYER_P_FETCHED]
        'fetches the players of the roster through a left alias by fetchMode' | 'joins as without the right join, so it keeps the reserve'                  | { ReplacedJoinSortPlayer.createCriteria().list { createAlias('roster.players', 'm', CriteriaSpecification.LEFT_JOIN); fetchMode('roster.players', FetchMode.JOIN); join('roster.players.contract', JoinType.RIGHT); select('roster.players.contract'); order('roster.players.contract.name') } } || [RESERVE_R, PLAYER_P_FETCHED]
        'joins the players of the roster with a left alias'                   | 'keeps the right join, which lists its null row and leaves out the reserve' | { ReplacedJoinSortPlayer.createCriteria().list { createAlias('roster.players', 'm', CriteriaSpecification.LEFT_JOIN); join('roster.players.contract', JoinType.RIGHT); select('roster.players.contract'); order('roster.players.contract.name') } }                                              || [PLAYER_P_TO_READ, null]
        'requests a left join for the players of the roster'                  | 'keeps the right join, which lists its null row and leaves out the reserve' | { ReplacedJoinSortPlayer.createCriteria().list { join('roster.players', JoinType.LEFT); join('roster.players.contract', JoinType.RIGHT); select('roster.players.contract'); order('roster.players.contract.name') } }                                                                            || [PLAYER_P_TO_READ, null]
    }

    private static final Map ALL_SQUADS = [A: ['a1', 'a2'], B: ['b1'], C: []]
    private static final Map ROSTER_A = [roster: 'A', playersInitialized: false, players: ['p'], reserves: ['r']]
    private static final Map RESERVE_R = [player: 'r', roster: null]
    private static final Map PLAYER_P_FETCHED = [player: 'p', roster: [playersInitialized: true, players: ['p']]]
    private static final Map PLAYER_P_TO_READ = [player: 'p', roster: [playersInitialized: false, players: ['p']]]
    private static final Map A_TO_READ = [squad: 'A', initialized: false, members: ['a1', 'a2']]
    private static final Map B_TO_READ = [squad: 'B', initialized: false, members: ['b1']]

    private void startDatastore(boolean leftJoinSort) {
        datastore = new HibernateDatastore([(Settings.SETTING_DB_CREATE): 'create-drop', 'grails.gorm.leftJoinAssociationSort': leftJoinSort],
                ReplacedJoinSortClub, ReplacedJoinSortTeam, ReplacedJoinSortSquad, ReplacedJoinSortMember, ReplacedJoinSortBadge, ReplacedJoinSortContract,
                ReplacedJoinSortRoster, ReplacedJoinSortPlayer)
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

    private static void saveRoster() {
        ReplacedJoinSortRoster.withTransaction {
            final roster = new ReplacedJoinSortRoster(name: 'A')
            roster.addToPlayers(new ReplacedJoinSortPlayer(name: 'p', contract: new ReplacedJoinSortContract(name: 'contract-p').save(failOnError: true)))
            roster.addToReserves(new ReplacedJoinSortPlayer(name: 'r'))
            roster.save(failOnError: true)
            new ReplacedJoinSortContract(name: 'contract-spare').save(failOnError: true, flush: true)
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
class ReplacedJoinSortRoster {

    String name

    static hasMany = [players: ReplacedJoinSortPlayer, reserves: ReplacedJoinSortPlayer]
    static mappedBy = [players: 'roster', reserves: 'reserveRoster']
}

@Entity
class ReplacedJoinSortPlayer {

    String name
    ReplacedJoinSortContract contract
    ReplacedJoinSortRoster roster
    ReplacedJoinSortRoster reserveRoster

    static constraints = {
        contract(nullable: true)
        roster(nullable: true)
        reserveRoster(nullable: true)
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
