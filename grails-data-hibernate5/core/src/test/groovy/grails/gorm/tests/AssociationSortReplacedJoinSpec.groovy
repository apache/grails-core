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
 * A sort through an association whose join a query requested and then replaced with a fetch mode, and a scroll that
 * sorts through a collection, return the same instances, and load the same collections, with and without the
 * {@code grails.gorm.leftJoinAssociationSort} setting, apart from what the left join of the sort keeps.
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

    void 'with the setting #leftJoinSort, a scroll with #join sorted through the members leaves the members to be read'() {
        given: 'a team with a member with a contract and one without, a team with a member with a contract, and a team without members'
        startDatastore(leftJoinSort)
        saveSquads()

        when: 'the squads are scrolled, sorted by the contracts of their members'
        final rows = ReplacedJoinSortSquad.withNewSession {
            final List<Map> scrolled = []
            final cursor = ReplacedJoinSortSquad.createCriteria().scroll(criteria)
            try {
                while (cursor.next()) {
                    final squad = (ReplacedJoinSortSquad) cursor.get(0)
                    final initialized = Hibernate.isInitialized(squad.members)
                    scrolled << [squad: squad.name, initialized: initialized, members: squad.members*.name.sort()]
                }
            }
            finally {
                cursor.close()
            }
            scrolled
        }

        then: 'the members of each squad are left to be read, and hold all of its members when they are read'
        rows == expected

        where:
        leftJoinSort | join                         | criteria                                                                                            || expected
        false        | "join('members.badge', INNER)" | { join('members.badge', JoinType.INNER); order('members.contract.name') }                         || [A_TO_READ, B_TO_READ]
        true         | "join('members.badge', INNER)" | { join('members.badge', JoinType.INNER); order('members.contract.name') }                         || [A_TO_READ, A_READ, B_TO_READ]
        false        | "join('members')"              | { join('members'); order('members.contract.name') }                                               || [A_TO_READ, B_TO_READ]
        true         | "join('members')"              | { join('members'); order('members.contract.name') }                                               || [A_TO_READ, C_TO_READ, A_READ, B_TO_READ]
    }

    void 'with the setting #leftJoinSort, a scroll with #join sorted through the players fills the reserves with the reserves'() {
        given: 'two rosters with a player and a reserve each, and a roster with a reserve only'
        startDatastore(leftJoinSort)
        ReplacedJoinSortRoster.withTransaction {
            new ReplacedJoinSortRoster(name: 'A').addToPlayers(name: 'a-player').addToReserves(name: 'a-reserve').save(failOnError: true)
            new ReplacedJoinSortRoster(name: 'B').addToPlayers(name: 'b-player').addToReserves(name: 'b-reserve').save(failOnError: true)
            new ReplacedJoinSortRoster(name: 'C').addToReserves(name: 'c-reserve').save(failOnError: true, flush: true)
        }

        when: 'the rosters are scrolled, sorted by the names of their players'
        final rows = scrollRosters(criteria)

        then: 'the reserves of each roster hold its reserves, not its players'
        rows == expected

        where:
        leftJoinSort | join                                                                 | criteria                                                                                                                   || expected
        false        | "join('reserves')"                                                   | { join('reserves'); order('players.name') }                                                                                || [A_ROSTER, B_ROSTER]
        true         | "join('reserves')"                                                   | { join('reserves'); order('players.name') }                                                                                || [C_ROSTER, A_ROSTER, B_ROSTER]
        false        | "fetchMode('reserves', JOIN)"                                        | { fetchMode('reserves', FetchMode.JOIN); order('players.name') }                                                           || [A_ROSTER, B_ROSTER]
        true         | "fetchMode('reserves', JOIN)"                                        | { fetchMode('reserves', FetchMode.JOIN); order('players.name') }                                                           || [C_ROSTER, A_ROSTER, B_ROSTER]
        false        | "join('players') and join('reserves')"                               | { join('players'); join('reserves'); order('players.name') }                                                               || [A_ROSTER, B_ROSTER]
        true         | "join('players') and join('reserves')"                               | { join('players'); join('reserves'); order('players.name') }                                                               || [C_ROSTER, A_ROSTER, B_ROSTER]
        false        | "createAlias('reserves', LEFT_JOIN) and join('players')"             | { createAlias('reserves', 'r', CriteriaSpecification.LEFT_JOIN); join('players'); order('players.name') }                  || [A_ROSTER, B_ROSTER]
        true         | "createAlias('reserves', LEFT_JOIN) and join('players')"             | { createAlias('reserves', 'r', CriteriaSpecification.LEFT_JOIN); join('players'); order('players.name') }                  || [C_ROSTER, A_ROSTER, B_ROSTER]
        false        | "createAlias('reserves', LEFT_OUTER_JOIN, null) and join('players')" | { createAlias('reserves', 'r', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN, null); join('players'); order('players.name') } || [A_ROSTER, B_ROSTER]
        true         | "createAlias('reserves', LEFT_OUTER_JOIN, null) and join('players')" | { createAlias('reserves', 'r', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN, null); join('players'); order('players.name') } || [C_ROSTER, A_ROSTER, B_ROSTER]
        false        | "createCriteria('reserves', LEFT_OUTER_JOIN) and join('players')"    | { createCriteria('reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') }         || [A_ROSTER, B_ROSTER]
        true         | "createCriteria('reserves', LEFT_OUTER_JOIN) and join('players')"    | { createCriteria('reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') }         || [C_ROSTER, A_ROSTER, B_ROSTER]
    }

    void 'with the setting #leftJoinSort, a scroll with #join sorted through the players fills the reserves of the bench with the reserves'() {
        given: 'two lineups with a player and a bench with a reserve each, and a lineup with a bench with a reserve only'
        startDatastore(leftJoinSort)
        ReplacedJoinSortLineup.withTransaction {
            new ReplacedJoinSortLineup(name: 'A', bench: bench('a-reserve')).addToPlayers(name: 'a-player').save(failOnError: true)
            new ReplacedJoinSortLineup(name: 'B', bench: bench('b-reserve')).addToPlayers(name: 'b-player').save(failOnError: true)
            new ReplacedJoinSortLineup(name: 'C', bench: bench('c-reserve')).save(failOnError: true, flush: true)
        }

        when: 'the lineups are scrolled, sorted by the names of their players'
        final rows = ReplacedJoinSortLineup.withNewSession {
            final List<Map> scrolled = []
            final cursor = ReplacedJoinSortLineup.createCriteria().scroll(criteria)
            try {
                while (cursor.next()) {
                    final lineup = (ReplacedJoinSortLineup) cursor.get(0)
                    scrolled << [lineup: lineup.name, players: lineup.players*.name.sort(), reserves: lineup.bench.reserves*.name.sort()]
                }
            }
            finally {
                cursor.close()
            }
            scrolled
        }

        then: 'the reserves of the bench of each lineup hold its reserves, not its players'
        rows == expected

        where:
        leftJoinSort | join                                                                      | criteria                                                                                                                                                                                    || expected
        false        | "createCriteria('bench') and createCriteria('reserves') of its join"      | { createCriteria('bench', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN).createCriteria('reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') }      || [A_LINEUP, B_LINEUP]
        true         | "createCriteria('bench') and createCriteria('reserves') of its join"      | { createCriteria('bench', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN).createCriteria('reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') }      || [C_LINEUP, A_LINEUP, B_LINEUP]
        false        | "createCriteria('this.bench') and createCriteria('reserves') of its join" | { createCriteria('this.bench', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN).createCriteria('reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') } || [A_LINEUP, B_LINEUP]
        true         | "createCriteria('this.bench') and createCriteria('reserves') of its join" | { createCriteria('this.bench', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN).createCriteria('reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') } || [C_LINEUP, A_LINEUP, B_LINEUP]
        false        | "createAlias('bench', 'b', LEFT_JOIN) and createCriteria('b.reserves')"   | { createAlias('bench', 'b', CriteriaSpecification.LEFT_JOIN); createCriteria('b.reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') }            || [A_LINEUP, B_LINEUP]
        true         | "createAlias('bench', 'b', LEFT_JOIN) and createCriteria('b.reserves')"   | { createAlias('bench', 'b', CriteriaSpecification.LEFT_JOIN); createCriteria('b.reserves', org.hibernate.sql.JoinType.LEFT_OUTER_JOIN); join('players'); order('players.name') }            || [C_LINEUP, A_LINEUP, B_LINEUP]
    }

    void 'with the setting #leftJoinSort, a scroll with #join sorted through the #sorted fills each collection with all of its own elements'() {
        given: 'a roster with two players and a reserve, a roster with a player and a reserve, and a roster with a reserve only'
        startDatastore(leftJoinSort)
        ReplacedJoinSortRoster.withTransaction {
            new ReplacedJoinSortRoster(name: 'A').addToPlayers(name: 'a-player-1').addToPlayers(name: 'a-player-2').addToReserves(name: 'a-reserve').save(failOnError: true)
            new ReplacedJoinSortRoster(name: 'B').addToPlayers(name: 'b-player').addToReserves(name: 'b-reserve').save(failOnError: true)
            new ReplacedJoinSortRoster(name: 'C').addToReserves(name: 'c-reserve').save(failOnError: true, flush: true)
        }

        when: 'the rosters are scrolled, sorted by the names of their players and of their reserves'
        final rows = scrollRosters(criteria)

        then: 'the players and the reserves of each roster hold all of its players and all of its reserves'
        rows == expected

        where:
        leftJoinSort | join                                   | sorted                     | criteria                                                                             || expected
        false        | "join('players')"                      | 'players and the reserves' | { join('players'); order('players.name'); order('reserves.name') }                   || [A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
        true         | "join('players')"                      | 'players and the reserves' | { join('players'); order('players.name'); order('reserves.name') }                   || [C_ROSTER, A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
        false        | "join('players')"                      | 'reserves and the players' | { join('players'); order('reserves.name'); order('players.name') }                   || [A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
        true         | "join('players')"                      | 'reserves and the players' | { join('players'); order('reserves.name'); order('players.name') }                   || [A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER, C_ROSTER]
        false        | "join('reserves')"                     | 'players and the reserves' | { join('reserves'); order('players.name'); order('reserves.name') }                  || [A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
        true         | "join('reserves')"                     | 'players and the reserves' | { join('reserves'); order('players.name'); order('reserves.name') }                  || [C_ROSTER, A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
        false        | "join('reserves')"                     | 'reserves and the players' | { join('reserves'); order('reserves.name'); order('players.name') }                  || [A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
        true         | "join('reserves')"                     | 'reserves and the players' | { join('reserves'); order('reserves.name'); order('players.name') }                  || [A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER, C_ROSTER]
        false        | "join('players') and join('reserves')" | 'players and the reserves' | { join('players'); join('reserves'); order('players.name'); order('reserves.name') } || [A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
        true         | "join('players') and join('reserves')" | 'players and the reserves' | { join('players'); join('reserves'); order('players.name'); order('reserves.name') } || [C_ROSTER, A_TWO_PLAYERS, A_TWO_PLAYERS, B_ROSTER]
    }

    private static final Map A_TWO_PLAYERS = [roster: 'A', players: ['a-player-1', 'a-player-2'], reserves: ['a-reserve']]
    private static final Map A_ROSTER = [roster: 'A', players: ['a-player'], reserves: ['a-reserve']]
    private static final Map B_ROSTER = [roster: 'B', players: ['b-player'], reserves: ['b-reserve']]
    private static final Map C_ROSTER = [roster: 'C', players: [], reserves: ['c-reserve']]
    private static final Map A_LINEUP = [lineup: 'A', players: ['a-player'], reserves: ['a-reserve']]
    private static final Map B_LINEUP = [lineup: 'B', players: ['b-player'], reserves: ['b-reserve']]
    private static final Map C_LINEUP = [lineup: 'C', players: [], reserves: ['c-reserve']]
    private static final Map A_TO_READ = [squad: 'A', initialized: false, members: ['a1', 'a2']]
    private static final Map A_READ = [squad: 'A', initialized: true, members: ['a1', 'a2']]
    private static final Map B_TO_READ = [squad: 'B', initialized: false, members: ['b1']]
    private static final Map C_TO_READ = [squad: 'C', initialized: false, members: []]

    private void startDatastore(boolean leftJoinSort) {
        datastore = new HibernateDatastore([(Settings.SETTING_DB_CREATE): 'create-drop', 'grails.gorm.leftJoinAssociationSort': leftJoinSort],
                ReplacedJoinSortClub, ReplacedJoinSortTeam, ReplacedJoinSortSquad, ReplacedJoinSortMember, ReplacedJoinSortBadge, ReplacedJoinSortContract,
                ReplacedJoinSortRoster, ReplacedJoinSortPlayer, ReplacedJoinSortLineup, ReplacedJoinSortBench, ReplacedJoinSortLineupPlayer)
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

    private static List<Map> scrollRosters(Closure criteria) {
        ReplacedJoinSortRoster.withNewSession {
            final List<Map> scrolled = []
            final cursor = ReplacedJoinSortRoster.createCriteria().scroll(criteria)
            try {
                while (cursor.next()) {
                    final roster = (ReplacedJoinSortRoster) cursor.get(0)
                    scrolled << [roster: roster.name, players: roster.players*.name.sort(), reserves: roster.reserves*.name.sort()]
                }
            }
            finally {
                cursor.close()
            }
            scrolled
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

    private static ReplacedJoinSortBench bench(String reserve) {
        new ReplacedJoinSortBench(name: "bench-${reserve}").addToReserves(name: reserve).save(failOnError: true)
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
    ReplacedJoinSortRoster roster
    ReplacedJoinSortRoster reserveRoster

    static constraints = {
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

@Entity
class ReplacedJoinSortLineup {

    String name
    // declared before the bench, so that Hibernate joins the players before the reserves of the bench
    Set<ReplacedJoinSortLineupPlayer> players
    ReplacedJoinSortBench bench

    static hasMany = [players: ReplacedJoinSortLineupPlayer]
    static mappedBy = [players: 'lineup']
}

@Entity
class ReplacedJoinSortBench {

    String name

    static hasMany = [reserves: ReplacedJoinSortLineupPlayer]
    static mappedBy = [reserves: 'bench']
}

@Entity
class ReplacedJoinSortLineupPlayer {

    String name
    ReplacedJoinSortLineup lineup
    ReplacedJoinSortBench bench

    static constraints = {
        lineup(nullable: true)
        bench(nullable: true)
    }
}
