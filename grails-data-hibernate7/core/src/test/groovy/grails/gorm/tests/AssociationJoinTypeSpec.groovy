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
import grails.gorm.tests.entities.Club
import grails.gorm.tests.entities.Contract
import grails.gorm.tests.entities.Player
import grails.gorm.tests.entities.Team
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.datastore.mapping.query.Query
import org.grails.orm.hibernate.query.HibernatePagedResultList
import org.hibernate.FetchMode
import org.hibernate.Hibernate
import org.hibernate.loader.MultipleBagFetchException
import spock.lang.Shared

import jakarta.persistence.criteria.JoinType

class AssociationJoinTypeSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    private static final List<String> TEAMS_WITH_A_CLUB = ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Playerless First Team']
    private static final List<String> TEAMS_WITH_PLAYERS = ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Unattached First Team']
    private static final List<String> ALL_TEAMS = (TEAMS_WITH_A_CLUB + 'Unattached First Team').sort()
    private static final List<String> PLAYERS_WITH_A_TEAM = ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']

    @Shared
    final AssociationSortSqlCapture sqlCapture = new AssociationSortSqlCapture()

    void setupSpec() {
        manager.grailsConfig.hibernate.session_factory.statement_inspector = sqlCapture
        manager.registerDomainClasses(Club, Team, Player, Contract, AssociationJoinTypeCategory, AssociationJoinTypeShelf, AssociationJoinTypeTag,
                                      AssociationJoinTypeFace, AssociationJoinTypeNose, AssociationJoinTypePost, AssociationJoinTypeAuthor,
                                      AssociationJoinTypeBook, AssociationJoinTypeSquad, AssociationJoinTypeSquadMember, AssociationJoinTypeTrophy, AssociationJoinTypeMedal,
                                       AssociationJoinTypePrize, AssociationJoinTypeRibbon,
                                       RequestedJoinBagTeam, RequestedJoinBagMember, RequestedJoinBagTrophy,
                                       RequestedJoinNestedBagOwner, RequestedJoinNestedBagChild, RequestedJoinNestedBagLeaf,
                                       RequestedJoinCompositeItem, RequestedJoinCompositeTag,
                                       RequestedJoinTwoBagTeam, RequestedJoinTwoBagMember, RequestedJoinTwoBagCoach,
                                       AssociationSortBook, AssociationSortAuthor, RequestedJoinSortedTeam,
                                       RequestedJoinSerialTeam, RequestedJoinSerialMember, RequestedJoinTreeNode, RequestedJoinTreeOwner)
    }

    void 'a join type requested for a path through an embedded component is left alone by #description, as with Hibernate 5'() {
        given: 'a book with an author, and one whose component has none'
        final king = new AssociationSortAuthor(name: 'King').save(failOnError: true)
        new AssociationSortBook(title: 'It', details: new AssociationSortBookDetails(isbn: '1', author: king)).save(failOnError: true)
        new AssociationSortBook(title: 'Anonymous', details: new AssociationSortBookDetails(isbn: '3')).save(failOnError: true, flush: true)
        manager.session.clear()

        expect:
        query.call() == expected

        where:
        description                  | query                                                                                                                       || expected
        'a where query'              | { AssociationSortBook.where { title ==~ '%' }.join('details.author', JoinType.INNER).list(sort: 'title')*.title }           || ['Anonymous', 'It']
        'the count of a where query' | { AssociationSortBook.where { title ==~ '%' }.join('details.author', JoinType.INNER).count() }                              || 2
        'a criteria query'           | { AssociationSortBook.createCriteria().list { join('details.author', JoinType.INNER); order('title') }*.title }             || ['Anonymous', 'It']
        'list'                       | { AssociationSortBook.list(fetch: ['details.author': JoinType.INNER], sort: 'title')*.title }                               || ['Anonymous', 'It']
        'a paged list'               | { AssociationSortBook.list(fetch: ['details.author': JoinType.INNER], max: 10).totalCount }                                 || 2
        'deleteAll'                  | { AssociationSortBook.where { title ==~ '%' }.join('details.author', JoinType.INNER).deleteAll() }                          || 2
    }

    void setup() {
        final manUtd = new Club(name: 'Manchester United').save()
        final arsenal = new Club(name: 'Arsenal').save()
        final chelsea = new Club(name: 'Chelsea').save()
        savePlayer('MU Player', new Team(club: manUtd, name: 'MU First Team').save())
        savePlayer('Arsenal Player', new Team(club: arsenal, name: 'Arsenal First Team').save())
        savePlayer('Chelsea Player', new Team(club: chelsea, name: 'Chelsea First Team').save())
        savePlayer('Unattached Player', new Team(name: 'Unattached First Team').save(failOnError: true))
        new Team(club: arsenal, name: 'Playerless First Team').save(failOnError: true)
        manager.session.flush()
        manager.session.clear()
    }

    void '#api with an empty map returns #expected when the fetch argument requests a join type'() {
        expect: 'as without the join type, a query by no property finds nothing'
        query.call() == expected

        where:
        api            | query                                                                       || expected
        'findWhere'    | { Team.findWhere([:], [fetch: [club: JoinType.LEFT]]) }                     || null
        'findAllWhere' | { Team.findAllWhere([:], [fetch: [club: JoinType.LEFT]]) }                  || null
        'findWhere'    | { Team.findWhere(null, [fetch: [club: JoinType.INNER]]) }                   || null
        'findAllWhere' | { Team.findAllWhere(null, [fetch: [club: JoinType.INNER]]) }                || null
    }

    void 'findAllWhere with a join type in the fetch argument and max returns a list, as without the join type'() {
        when:
        final results = Team.findAllWhere([club: Club.findByName('Arsenal')], [fetch: [club: JoinType.INNER], max: 1, sort: 'name'])

        then: 'a list, as the HQL and the sorted query of findAllWhere return, and as with Hibernate 5'
        !(results instanceof PagedResultList)
        results*.name == ['Arsenal First Team']
    }

    void 'findWhere with a join type in the fetch argument selects one team when several match'() {
        given:
        final arsenal = Club.findByName('Arsenal')
        sqlCapture.statements.clear()

        when:
        final team = Team.findWhere([club: arsenal], [fetch: [club: JoinType.INNER], sort: 'name', order: 'desc'])

        then: 'with one query, which is limited to one row, as with Hibernate 5'
        team.name == 'Playerless First Team'
        sqlCapture.statements.size() == 1
    }

    void 'list with a join type in the fetch argument sorts by the default sort of the mapping'() {
        given: 'teams saved out of the order of their names, one of them without a club'
        final club = Club.findByName('Arsenal')
        new RequestedJoinSortedTeam(name: 'Charlie', club: club).save(failOnError: true)
        new RequestedJoinSortedTeam(name: 'Alpha').save(failOnError: true)
        new RequestedJoinSortedTeam(name: 'Bravo', club: club).save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'the same order, and the same first page, as without the join type'
        RequestedJoinSortedTeam.list()*.name == ['Alpha', 'Bravo', 'Charlie']
        RequestedJoinSortedTeam.list(fetch: [club: JoinType.LEFT])*.name == ['Alpha', 'Bravo', 'Charlie']
        RequestedJoinSortedTeam.list(fetch: [club: JoinType.INNER])*.name == ['Bravo', 'Charlie']
        RequestedJoinSortedTeam.list(max: 2, fetch: [club: JoinType.LEFT])*.name == RequestedJoinSortedTeam.list(max: 2)*.name
        RequestedJoinSortedTeam.list(fetch: [club: JoinType.LEFT], order: 'desc')*.name == RequestedJoinSortedTeam.list(order: 'desc')*.name
    }

    void 'list rejects an invalid direction in the order argument where #description gives the directions, as the HQL of list does'() {
        when:
        query.call()

        then:
        thrown(IllegalArgumentException)

        where:
        description                                       | query
        'the sort of the mapping, without a join type'    | { RequestedJoinSortedTeam.list(order: 'sideways') }
        'the sort of the mapping'                         | { RequestedJoinSortedTeam.list(order: 'sideways', fetch: [club: JoinType.LEFT]) }
        'the sort of the mapping of a page'               | { RequestedJoinSortedTeam.list(max: 10, order: 'sideways', fetch: [club: JoinType.LEFT]) }
        'the sort of the mapping of a page of max 0'      | { RequestedJoinSortedTeam.list(max: 0, order: 'sideways', fetch: [club: JoinType.INNER]).totalCount }
        'a sort map'                                      | { Team.list(sort: [name: 'asc'], order: 'sideways', fetch: [club: JoinType.INNER]) }
        'a sort map next to a fetch of a bag'             | { RequestedJoinBagTeam.list(sort: [name: 'asc'], order: 'sideways', fetch: [members: 'join']) }
    }

    void '#api with #fetch in the fetch argument returns the instances, as without the join type'() {
        given: 'a team with a member'
        new RequestedJoinBagTeam(name: 'Full team').addToMembers(name: 'Member A').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List results = query.call(fetch)

        then: 'the fetch mode select leaves a path to be loaded when it is read and selects nothing, as the HQL query does, and as with Hibernate 5'
        results.every { type.isInstance(it) }
        results*.name.sort() == expected

        where:
        api                     | fetch                                   | type                 | query                                                                       || expected
        'list'                  | [club: JoinType.INNER, name: 'select']  | Team                 | { Map f -> Team.list(fetch: f) }                                            || TEAMS_WITH_A_CLUB
        'list'                  | [club: JoinType.INNER, bogus: 'select'] | Team                 | { Map f -> Team.list(fetch: f) }                                            || TEAMS_WITH_A_CLUB
        'a page of list'        | [club: JoinType.LEFT, name: 'lazy']     | Team                 | { Map f -> Team.list(max: 10, fetch: f) }                                   || ALL_TEAMS
        'list'                  | [members: 'join', name: 'select']       | RequestedJoinBagTeam | { Map f -> RequestedJoinBagTeam.list(sort: 'name', fetch: f) }              || ['Full team']
        'findAllWhere'          | [club: JoinType.INNER, name: 'select']  | Team                 | { Map f -> Team.findAllWhere([name: 'Arsenal First Team'], [fetch: f]) }    || ['Arsenal First Team']
        'findWhere'             | [club: JoinType.INNER, name: 'select']  | Team                 | { Map f -> [Team.findWhere([name: 'Arsenal First Team'], [fetch: f])] }     || ['Arsenal First Team']
        'findAll of an example' | [club: JoinType.INNER, name: 'select']  | Team                 | { Map f -> Team.findAll(new Team(name: 'Arsenal First Team'), [fetch: f]) } || ['Arsenal First Team']
    }

    void 'list with #fetch in the fetch argument and readOnly #paging returns a team whose change is not written'() {
        when:
        final arguments = [fetch: fetch, readOnly: true]
        if (paging == 'paged') {
            arguments.max = 10
        }
        final Team team = Team.list(arguments).find { it.name == 'Arsenal First Team' }
        team.name = 'Renamed Team'
        manager.session.flush()
        manager.session.clear()

        then: 'as without the fetch argument'
        Team.findByName('Renamed Team') == null
        Team.findByName('Arsenal First Team') != null

        where:
        [fetch, paging] << [[[club: JoinType.LEFT], [club: JoinType.INNER], ['players.contract': 'join']], ['unpaged', 'paged']].combinations()
    }

    void 'list with #fetch in the fetch argument and flushMode ALWAYS #paging flushes the session before it runs'() {
        given: 'the team without a club is given one in the session, which is not flushed'
        Team.findByName('Unattached First Team').club = Club.findByName('Chelsea')

        when:
        final arguments = [fetch: fetch, flushMode: 'ALWAYS']
        if (paging == 'paged') {
            arguments.max = 10
        }

        then: 'the inner join finds the club that the flush wrote, as without the fetch argument'
        Team.list(arguments)*.name.sort() == ALL_TEAMS

        where:
        [fetch, paging] << [[[club: JoinType.INNER], [club: JoinType.INNER, 'players.contract': 'join']], ['unpaged', 'paged']].combinations()
    }

    void 'list with a join type in the fetch argument reads #argument as without one, and rejects a value that is not a number, #paging'() {
        when:
        final arguments = [(argument): 'soon', fetch: [club: JoinType.LEFT]]
        if (paging == 'with max 0') {
            arguments.max = 0
        }
        Team.list(arguments)

        then:
        thrown(NumberFormatException)

        where:
        [argument, paging] << [['timeout', 'fetchSize'], ['unpaged', 'with max 0']].combinations()
    }

    void 'list with #fetch in the fetch argument lists a team once for each player that it sorts by, as without a join type'() {
        given: 'a team with two players'
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when:
        final results = Team.list(max: 10, sort: 'players.name', fetch: fetch)

        then: 'as a criteria query lists them, and the total counts those rows'
        results*.name == expected
        results.totalCount == expected.size()

        where:
        fetch                  || expected
        [club: 'join']         || ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Arsenal First Team', 'Unattached First Team']
        [club: JoinType.LEFT]  || ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Arsenal First Team', 'Unattached First Team']
        [club: JoinType.INNER] || ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Arsenal First Team']
    }

    /**
     * The bag is loaded after the query, so the first page of two rows holds the two rows of the trophies of the first
     * team. A static {@code list} that fetches a collection lists each team of those rows once, as with Hibernate 5 on
     * 7.0.x (f3e134d2445), and a criteria query lists a team for each row, as with Hibernate 5.
     */
    void 'a page of list with a bag fetch sorted by another collection lists each team of the rows of the page once, where a page of a criteria query has a row for each element'() {
        given: 'a team with a member and two trophies'
        final full = new RequestedJoinBagTeam(name: 'Full')
        full.addToMembers(name: 'M1').addToTrophies(name: 'T1').addToTrophies(name: 'T2')
        full.save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Trophies').addToTrophies(name: 'T3').save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'the bag is loaded after the query, so the first page goes through the two rows of the trophies of the first team'
        RequestedJoinBagTeam.list(max: 2, sort: 'trophies.name', fetch: [members: 'join'])*.name == ['Full']
        RequestedJoinBagTeam.createCriteria().list(max: 2, sort: 'trophies.name', fetch: [members: 'join']) { }*.name == ['Full', 'Full']
    }

    void 'list with max 0 and a join type in the fetch argument lists no team and counts the teams that the join keeps'() {
        when:
        final page = Team.list(max: 0, fetch: [club: joinType])

        then: 'as without the join type, max 0 lists nothing, and the total counts what the query would list'
        page.empty
        page.totalCount == total
        Team.list(max: 0).empty

        where:
        joinType       || total
        JoinType.LEFT  || ALL_TEAMS.size()
        JoinType.INNER || TEAMS_WITH_A_CLUB.size()
    }

    void 'list with #description in the fetch argument and a null max returns a page of every instance that the query lists, as with Hibernate 5'() {
        given: 'a bag team with a member, and one without'
        new RequestedJoinBagTeam(name: 'Full team').addToMembers(name: 'Member A').save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Empty team').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List results = query.call()

        then: 'a null max limits nothing, and the total of the page counts what it lists'
        results instanceof HibernatePagedResultList
        results*.name.sort() == names
        results.totalCount == names.size()

        where:
        description                    | query                                                                            || names
        'an inner join'                | { Team.list(max: null, fetch: [club: JoinType.INNER]) }                          || TEAMS_WITH_A_CLUB
        'a left join'                  | { Team.list(max: null, fetch: [club: JoinType.LEFT]) }                           || ALL_TEAMS
        'a bag fetched next to a sort' | { RequestedJoinBagTeam.list(max: null, sort: 'name', fetch: [members: 'join']) } || ['Empty team', 'Full team']
    }

    void 'a page of list that #description is a HibernatePagedResultList, which serializes with its max, offset and total'() {
        given: 'three teams, two of them with members'
        final alpha = new RequestedJoinSerialTeam(name: 'Alpha')
        alpha.addToMembers(name: 'A1').addToMembers(name: 'A2')
        alpha.save(failOnError: true)
        new RequestedJoinSerialTeam(name: 'Bravo').addToMembers(name: 'B1').save(failOnError: true)
        new RequestedJoinSerialTeam(name: 'Charlie').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final PagedResultList page = query.call()
        final copy = serializedCopy(page)

        then: 'as the page of list without a join type or such a fetch'
        page instanceof HibernatePagedResultList
        page*.name == names
        [page.max, page.offset, page.totalCount] == [max, offset, total]

        and:
        copy instanceof HibernatePagedResultList
        copy*.name == names
        [copy.max, copy.offset, copy.totalCount] == [max, offset, total]

        where:
        description                       | query                                                                                               || names                | max | offset | total
        'requests a join type'            | { RequestedJoinSerialTeam.list(max: 2, sort: 'name', fetch: [members: JoinType.INNER]) }            || ['Alpha', 'Bravo']   | 2   | 0      | 2
        'fetches a bag next to a sort'    | { RequestedJoinSerialTeam.list(max: 2, offset: 1, sort: 'name', fetch: [members: 'join']) }         || ['Bravo', 'Charlie'] | 2   | 1      | 3
        'fetches a nested path'           | { RequestedJoinSerialMember.list(max: 2, sort: 'name', fetch: ['team.members': 'join']) }           || ['A1', 'A2']         | 2   | 0      | 3
        'requests a join type with max 0' | { RequestedJoinSerialTeam.list(max: 0, offset: 1, sort: 'name', fetch: [members: JoinType.INNER]) } || []                   | 0   | 1      | 2
    }

    private static Object serializedCopy(Object value) {
        final bytes = new ByteArrayOutputStream()
        new ObjectOutputStream(bytes).withCloseable { it.writeObject(value) }
        new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).withCloseable { it.readObject() }
    }

    protected static void savePlayer(String name, Team team) {
        final player = new Player(name: name, team: team)
        player.contract = new Contract(salary: 1000G, player: player)
        player.save(failOnError: true, flush: true)
    }

    protected void saveTeamWithAPlayerWithoutContract() {
        final squad = new Team(club: Club.findByName('Arsenal'), name: 'Squad Team').save(failOnError: true)
        savePlayer('Squad Player A', squad)
        savePlayer('Squad Player B', squad)
        new Player(name: 'Squad Player without contract', team: squad).save(validate: false, flush: true)
        manager.session.clear()
    }

    void 'a bulk #operation honors a subquery requested join inside a junction'() {
        given:
        new Team(name: 'Bulk linked', club: Club.findByName('Arsenal')).save(failOnError: true)
        new Team(name: 'Bulk unlinked').save(failOnError: true, flush: true)
        manager.session.clear()
        final subquery = Team.where { name ==~ 'Bulk%' }.join('club', JoinType.INNER).id()
        final query = new DetachedCriteria(Team).build {
            or {
                inList('id', subquery)
                eq('name', 'No matching team')
            }
        }

        expect:
        query.list()*.name == ['Bulk linked']

        when:
        final changed = operation == 'update' ? query.updateAll(name: 'Bulk updated') : query.deleteAll()
        manager.session.clear()

        then:
        changed == 1
        Team.findAllByNameLike('Bulk%')*.name.sort() == (operation == 'update' ? ['Bulk unlinked', 'Bulk updated'] : ['Bulk unlinked'])

        where:
        operation << ['update', 'delete']
    }

    void 'a copied query retains its replacement fetch mode when the original requests an inner join'() {
        given:
        final original = new DetachedCriteria(Team).join('club', JoinType.INNER).join('club')
        final copy = original.clone()

        when:
        original.join('club', JoinType.INNER)

        then:
        copy.list()*.name.sort() == ALL_TEAMS
        copy.count() == ALL_TEAMS.size()
        original.list()*.name.sort() == TEAMS_WITH_A_CLUB
        original.count() == TEAMS_WITH_A_CLUB.size()
    }

    void 'a join requested inside an association block uses the complete path'() {
        expect:
        Player.createCriteria().list {
            team { join('club', JoinType.INNER) }
        }*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player']
    }

    void 'a join type requested inside an association block of #api is left alone, as on 8.0.x and with Hibernate 5'() {
        given: 'a player without a team'
        new Player(name: 'No team').save(validate: false, flush: true)
        manager.session.clear()

        expect: 'the block joins the team, and the player of the team without a club stays, as without the join type'
        query.call() == expected

        where:
        api                                           | query                                                                                                                                         || expected
        'a detached criteria'                         | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER) } }.list()*.name.sort() }                                         || PLAYERS_WITH_A_TEAM
        'a detached criteria with criteria in it'     | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER); like('name', '%') } }.list()*.name.sort() }                      || PLAYERS_WITH_A_TEAM
        'a detached criteria inside or'               | { new DetachedCriteria(Player).build { or { team { join('club', JoinType.INNER) }; like('name', '%') } }.list()*.name.sort() }               || PLAYERS_WITH_A_TEAM
        'a detached criteria inside or next to eq'    | { new DetachedCriteria(Player).build { or { team { join('club', JoinType.INNER) }; eq('name', 'Unattached Player') } }.list()*.name.sort() } || ['Unattached Player']
        'a where query'                               | { Player.where { name == 'Unattached Player' || team { join('club', JoinType.INNER) } }.list()*.name.sort() }                                || ['Unattached Player']
        'the count of a detached criteria'            | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER) } }.count() }                                                     || PLAYERS_WITH_A_TEAM.size()
        'the total of a page of a detached criteria'  | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER) } }.list(max: 10).totalCount }                                    || PLAYERS_WITH_A_TEAM.size()
    }

    void 'a requested left join applies to an existing criteria #associationForm regardless of #request'() {
        when:
        final arguments = request == 'fetch' ? [fetch: [club: JoinType.LEFT]] : [:]
        final results = Team.createCriteria().list(arguments) {
            if (request == 'before') {
                join('club', JoinType.LEFT)
            }
            if (associationForm == 'alias') {
                createAlias('club', 'c')
                or {
                    eq('c.name', 'Chelsea')
                    eq('name', 'Unattached First Team')
                }
            }
            else {
                or {
                    club { eq('name', 'Chelsea') }
                    eq('name', 'Unattached First Team')
                }
            }
            if (request == 'after') {
                join('club', JoinType.LEFT)
            }
        }

        then:
        results*.name.sort() == ['Chelsea First Team', 'Unattached First Team']

        where:
        [associationForm, request] << [['block', 'alias'], ['before', 'after', 'fetch']].combinations()
    }

    void 'a requested left join supplied #request the block belongs only to that builder call'() {
        given:
        final criteria = Team.createCriteria()
        final arguments = request == 'fetch' ? [max: 10, fetch: [club: JoinType.LEFT]] : [max: 10]
        final page = criteria.list(arguments) {
            if (request == 'before') {
                join('club', JoinType.LEFT)
            }
            club { order('name') }
            if (request == 'after') {
                join('club', JoinType.LEFT)
            }
        }

        when:
        final next = criteria.list { club { order('name') } }

        then:
        page*.name.sort() == ALL_TEAMS
        page.totalCount == ALL_TEAMS.size()
        next*.name.sort() == TEAMS_WITH_A_CLUB

        where:
        request << ['before', 'after', 'fetch']
    }

    void 'a block-local association sort honors a root #joinType request supplied #request the block'() {
        when:
        final arguments = request == 'fetch' ? [max: 10, fetch: ['team.club': joinType]] : [max: 10]
        final results = Player.createCriteria().list(arguments) {
            if (request == 'before') {
                join('team.club', joinType)
            }
            team { order('club.name') }
            if (request == 'after') {
                join('team.club', joinType)
            }
        }

        then:
        results*.name.contains('Unattached Player') == (joinType == JoinType.LEFT)
        results*.name - 'Unattached Player' == ['Arsenal Player', 'Chelsea Player', 'MU Player']
        results.totalCount == (joinType == JoinType.LEFT ? 4 : 3)

        where:
        [joinType, request] << [[JoinType.LEFT, JoinType.INNER], ['before', 'after', 'fetch']].combinations()
    }

    void 'a nested left join supplied #request the blocks keeps the alternative without a club'() {
        given:
        final equivalent = Player.where { team.club.name == 'Chelsea' || name == 'Unattached Player' }
                .join('team.club', JoinType.LEFT)

        when:
        final arguments = request == 'fetch' ? [max: 10, fetch: ['team.club': JoinType.LEFT]] : [max: 10]
        final results = Player.createCriteria().list(arguments) {
            if (request == 'before') {
                join('team.club', JoinType.LEFT)
            }
            or {
                team { club { eq('name', 'Chelsea') } }
                eq('name', 'Unattached Player')
            }
            if (request == 'after') {
                join('team.club', JoinType.LEFT)
            }
        }

        then:
        results*.name.sort() == ['Chelsea Player', 'Unattached Player']
        results.totalCount == 2

        and: 'the equivalent where query has the same rows'
        equivalent.list()*.name.sort() == results*.name.sort()

        where:
        request << ['before', 'after', 'fetch']
    }

    void 'an explicit nested inner block inside a junction #outcome with a left request #request the blocks'() {
        when:
        final arguments = request == 'fetch' ? [fetch: ['team.club': JoinType.LEFT]] : [:]
        final results = Player.createCriteria().list(arguments) {
            if (request == 'before') {
                join('team.club', JoinType.LEFT)
            }
            or {
                team { club(0) { eq('name', 'Chelsea') } }
                eq('name', 'Unattached Player')
            }
            if (request == 'after') {
                join('team.club', JoinType.LEFT)
            }
        }

        then: 'a request with join takes the place of the join type of the block, as at the root, and the fetch argument does not'
        results*.name.sort() == expected

        where:
        request  | outcome                    || expected
        'before' | 'takes the left join'      || ['Chelsea Player', 'Unattached Player']
        'after'  | 'takes the left join'      || ['Chelsea Player', 'Unattached Player']
        'fetch'  | 'retains its restriction'  || ['Chelsea Player']
    }

    void 'an explicit inner #declaration of the queried class keeps its restriction with a left join in the fetch argument'() {
        when:
        final results = Team.createCriteria().list(max: 10, fetch: [club: JoinType.LEFT]) {
            if (declaration == 'block') {
                club(0) {
                    or {
                        eq('name', 'Arsenal')
                        isNull('id')
                    }
                }
            }
            else {
                createAlias('club', 'c', 0)
                or {
                    eq('c.name', 'Arsenal')
                    isNull('c.id')
                }
            }
        }

        then: 'the team without a club, which the inner join leaves out, is not returned or counted, as without the fetch argument'
        results*.name.sort() == ['Arsenal First Team', 'Playerless First Team']
        results.totalCount == 2

        where:
        declaration << ['block', 'alias']
    }

    void 'a left join followed by #mode and a default block keeps its criteria join type'() {
        when:
        final results = Team.createCriteria().list(max: 10) {
            join('club', JoinType.LEFT)
            "$mode"('club')
            or {
                club { eq('name', 'Chelsea') }
                eq('name', 'Unattached First Team')
            }
        }

        then:
        results*.name.sort() == ['Chelsea First Team', 'Unattached First Team']
        results.totalCount == 2

        where:
        mode << ['join', 'select']
    }

    void 'a left join followed only by an untyped join remains nonrestricting'() {
        expect:
        Team.createCriteria().list {
            join('club', JoinType.LEFT)
            join('club')
        }*.name.sort() == ALL_TEAMS
    }

    void 'an explicit parent #parentType wins over a nested fetch through #api with parent first #parentFirst'() {
        given:
        new Player(name: 'No team').save(validate: false, flush: true)
        manager.session.clear()
        final fetches = parentFirst ? [team: parentType, 'team.club': JoinType.LEFT] : ['team.club': JoinType.LEFT, team: parentType]
        final arguments = [fetch: fetches, max: 10]

        when:
        final results = api == 'criteria' ? Player.createCriteria().list(arguments) { } :
                api == 'static' ? Player.list(arguments) :
                api == 'where' ? Player.where { name != 'Missing' }.list(arguments) :
                new DetachedCriteria(Player).list(arguments)

        then:
        results*.name.sort() == (parentType == JoinType.LEFT ?
                ['Arsenal Player', 'Chelsea Player', 'MU Player', 'No team', 'Unattached Player'] :
                ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player'])
        results.totalCount == results.size()
        results.findAll { it.team != null }.every { Hibernate.isInitialized(it.team) && Hibernate.isInitialized(it.team.club) }

        where:
        [parentType, parentFirst, api] << [[JoinType.INNER, JoinType.LEFT], [false, true], ['criteria', 'static', 'where', 'detached']].combinations()
    }

    void 'a parent type replaced by #mode stays replaced with a nested fetch and parent first #parentFirst'() {
        given:
        new Player(name: 'No team').save(validate: false, flush: true)
        manager.session.clear()
        final query = new DetachedCriteria(Player)
        if (!parentFirst) {
            query.join('team.club', JoinType.LEFT)
        }
        query.join('team', JoinType.INNER)
        query."$mode"('team')
        if (parentFirst) {
            query.join('team.club', JoinType.LEFT)
        }

        when:
        final results = query.list(max: 10)

        then:
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'No team', 'Unattached Player']
        results.totalCount == 5
        query.count() == 5

        where:
        [mode, parentFirst] << [['join', 'select'], [false, true]].combinations()
    }

    void 'a parent #parentType requested by join agrees across list count and projection with parent first #parentFirst'() {
        given:
        new Player(name: 'No team').save(validate: false, flush: true)
        manager.session.clear()
        final query = new DetachedCriteria(Player)
        if (parentFirst) {
            query.join('team', parentType)
        }
        query.join('team.club', JoinType.LEFT)
        if (!parentFirst) {
            query.join('team', parentType)
        }
        final expected = parentType == JoinType.LEFT ?
                ['Arsenal Player', 'Chelsea Player', 'MU Player', 'No team', 'Unattached Player'] :
                ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']

        expect:
        query.list()*.name.sort() == expected
        query.count() == expected.size()
        query.property('name').list().sort() == expected
        Player.createCriteria().list {
            if (parentFirst) {
                join('team', parentType)
            }
            join('team.club', JoinType.LEFT)
            if (!parentFirst) {
                join('team', parentType)
            }
        }*.name.sort() == expected

        where:
        [parentType, parentFirst] << [[JoinType.INNER, JoinType.LEFT], [false, true]].combinations()
    }

    void 'a nested right join has the same rows in its list count and paged total'() {
        given: 'a playerless team already refers to Arsenal, and two clubs have no teams'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true, flush: true)
        manager.session.clear()
        final query = new DetachedCriteria(Player).join('team.club', JoinType.RIGHT)

        when:
        final results = query.list()
        final page = query.list(max: 10)

        then:
        results.findAll { it != null }*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player']
        results.count { it == null } == 2
        page.size() == results.size()
        query.count() == results.size()
        page.totalCount == results.size()
    }

    void 'a right join keeps unmatched null rows with collection fetch #fetch and paging #paged'() {
        given:
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()
        final query = new DetachedCriteria(Team).join('club', JoinType.RIGHT)
        final arguments = [fetch: [players: fetch]]
        if (paged) {
            arguments.max = 10
        }

        when:
        final results = query.list(arguments)

        then:
        results.findAll { it != null }*.name.sort() == TEAMS_WITH_A_CLUB
        results.count { it == null } == 2
        query.count() == results.size()
        !paged || results.totalCount == results.size()
        results.findAll { it != null }.every { Hibernate.isInitialized(it.players) }
        results.find { it?.name == 'Arsenal First Team' }.players*.name.sort() == ['Arsenal Player', 'Second Arsenal Player']

        where:
        [fetch, paged] << [[JoinType.LEFT, 'join'], [false, true]].combinations()
    }

    void 'right join pages retain each unmatched row when a collection is fetched'() {
        given:
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true, flush: true)
        manager.session.clear()
        final query = new DetachedCriteria(Team).join('club', JoinType.RIGHT)

        when:
        final pages = (0..<6).collect { offset ->
            query.list(max: 1, offset: offset, sort: 'id', fetch: [players: JoinType.LEFT])
        }
        final rows = pages.collectMany { it.toList() }

        then:
        pages.every { it.size() == 1 && it.totalCount == 6 }
        rows.findAll { it != null }*.name.sort() == TEAMS_WITH_A_CLUB
        rows.count { it == null } == 2
    }

    void 'right join pages sorted by a fetched collection count the rows without a team'() {
        given: 'two clubs without a team, and a team with two players'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()
        final query = new DetachedCriteria(Team).join('club', JoinType.RIGHT)

        when: 'a page of one row for each row that the total counts, in the order of the players and then of the teams'
        final sort = ['players.name': 'asc', id: 'asc']
        final total = query.list(max: 1, sort: sort, fetch: [players: JoinType.LEFT]).totalCount
        final pages = (0..<total).collect { offset ->
            query.list(max: 1, offset: offset, sort: sort, fetch: [players: JoinType.LEFT])
        }
        final rows = pages.collectMany { it.toList() }

        then: 'a row for each player of a team with a club, one for the team without players, and one for each club without a team'
        total == 7
        pages.every { it.size() == 1 && it.totalCount == total }
        rows.findAll { it != null }*.name.unique().sort() == TEAMS_WITH_A_CLUB
        rows.count { it?.name == 'Arsenal First Team' } == 2
        rows.count { it == null } == 2
    }

    void 'a sort by a collection that #api fetches and loads after the query joins it as a requested left join does'() {
        given: 'two clubs without a team, a bag team with a member and a trophy, one with a trophy only, and one with neither'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        final full = new RequestedJoinBagTeam(name: 'Full')
        full.addToMembers(name: 'M1').addToTrophies(name: 'T1')
        full.save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Trophies').addToTrophies(name: 'T2').save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = query.call()
        final leftJoined = leftJoin.call()

        then: 'the sort joins the collection with a left join, as the fetch would, so the instances without one are kept, in the list and its total'
        results.findAll { it != null }*.name.sort() == names
        results.collect { it?.name } == leftJoined.collect { it?.name }
        results.totalCount == leftJoined.totalCount

        where:
        api                                  | query                                                                                                                                                                         | leftJoin                                                                                                                                                     || names
        'a right join and the fetch mode'    | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).list(max: 10, sort: ['players.name': 'asc', id: 'asc'], fetch: [players: 'join']) }                                 | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).list(max: 10, sort: ['players.name': 'asc', id: 'asc'], fetch: [players: JoinType.LEFT]) }         || TEAMS_WITH_A_CLUB
        'a right join and an untyped join'   | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).join('players').list(max: 10, sort: ['players.name': 'asc', id: 'asc']) }                                           | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).join('players', JoinType.LEFT).list(max: 10, sort: ['players.name': 'asc', id: 'asc']) }           || TEAMS_WITH_A_CLUB
        'a bag fetched next to a collection' | { RequestedJoinBagTeam.where { name ==~ '%' }.list(max: 10, sort: ['members.name': 'asc', name: 'asc'], fetch: [members: 'join', trophies: 'join']) }                         | { RequestedJoinBagTeam.where { name ==~ '%' }.list(max: 10, sort: ['members.name': 'asc', name: 'asc'], fetch: [members: JoinType.LEFT, trophies: 'join']) } || ['Empty', 'Full', 'Trophies']
        'fetchMode of a criteria query'      | { RequestedJoinBagTeam.createCriteria().list(max: 10) { fetchMode('members', FetchMode.JOIN); fetchMode('trophies', FetchMode.JOIN); order('members.name'); order('name') } } | { RequestedJoinBagTeam.createCriteria().list(max: 10) { join('members', JoinType.LEFT); join('trophies'); order('members.name'); order('name') } }           || ['Empty', 'Full', 'Trophies']
    }

    void 'fetchMode #mode of a criteria query leaves the association to be loaded when it is read, as on 8.0.x and with Hibernate 5'() {
        given: 'a team with two members and two coaches, which are both bags, and a team with two players'
        final full = new RequestedJoinTwoBagTeam(name: 'Full')
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true, flush: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when: 'the query names the fetch mode for both bags'
        final List teams = RequestedJoinTwoBagTeam.createCriteria().list { fetchMode('members', mode); fetchMode('coaches', mode) }

        then: 'neither bag is fetched, so Hibernate has no two bags to refuse'
        teams*.name == ['Full']
        !Hibernate.isInitialized(teams.first().members)
        !Hibernate.isInitialized(teams.first().coaches)

        when: 'a page is sorted by the players, with the fetch mode for them'
        manager.session.clear()
        final page = Team.createCriteria().list(max: 10) { fetchMode('players', mode); order('players.name') }

        then: 'the sort joins the players with an inner join, as without a fetch mode, so the page has a row for each player and leaves out the team without players'
        page*.name == ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Arsenal First Team', 'Unattached First Team']
        page.totalCount == 5
        page.every { !Hibernate.isInitialized(it.players) }

        where:
        mode << [FetchMode.DEFAULT, FetchMode.SELECT]
    }

    void 'the total of #api counts each instance once when the list fetches a collection behind an association'() {
        given: 'a team with three players, so that the join of the players of a player has nine rows for them'
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = query.call()

        then: 'each player once, and a total that counts the players'
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Squad Player A', 'Squad Player B', 'Squad Player without contract', 'Unattached Player']
        results.totalCount == results.size()

        where:
        api                  | query
        'a detached criteria' | { new DetachedCriteria(Player).join('team.players', JoinType.LEFT).list(max: 10, sort: 'team.players.name') }
        'a where query'       | { Player.where { name ==~ '%' }.list(max: 10, sort: 'team.players.name', fetch: ['team.players': JoinType.LEFT]) }
        'a criteria query'    | { Player.createCriteria().list(max: 10, sort: 'team.players.name', fetch: ['team.players': JoinType.LEFT]) { } }
        'list'                | { Player.list(max: 10, sort: 'team.players.name', fetch: ['team.players': JoinType.LEFT]) }
    }

    void 'the total of #api sorted by one collection that fetches another counts the instances that the list returns'() {
        given: 'S1 with two players and two reserves, S2 with one player, S3 with neither'
        final s1 = new AssociationJoinTypeSquad(name: 'S1').save(failOnError: true)
        final s2 = new AssociationJoinTypeSquad(name: 'S2').save(failOnError: true)
        new AssociationJoinTypeSquad(name: 'S3').save(failOnError: true)
        new AssociationJoinTypeSquadMember(name: 'P1', squad: s1).save(failOnError: true)
        new AssociationJoinTypeSquadMember(name: 'P2', squad: s1).save(failOnError: true)
        new AssociationJoinTypeSquadMember(name: 'R1', reserveSquad: s1).save(failOnError: true)
        new AssociationJoinTypeSquadMember(name: 'R2', reserveSquad: s1).save(failOnError: true)
        new AssociationJoinTypeSquadMember(name: 'P3', squad: s2).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = query.call()

        then: 'the fetch of the reserves makes the list return each squad with a player once, and the total counts those squads'
        results*.name.sort() == ['S1', 'S2']
        results.totalCount == 2
        results.find { it.name == 'S1' }.reserves*.name.sort() == ['R1', 'R2']

        where:
        api                    | query
        'a criteria query'     | { AssociationJoinTypeSquad.createCriteria().list(max: 10, sort: 'players.name', fetch: [reserves: 'join']) { } }
        'a requested left join' | { AssociationJoinTypeSquad.createCriteria().list(max: 10, sort: 'players.name', fetch: [reserves: JoinType.LEFT]) { } }
        'a where query'        | { AssociationJoinTypeSquad.where { name ==~ 'S%' }.join('reserves').list(max: 10, sort: 'players.name') }
        'list'                 | { AssociationJoinTypeSquad.list(max: 10, sort: 'players.name', fetch: [reserves: 'join']) }
    }

    void 'the total of #api sorted by one collection whose bag fetch it defers counts the rows that its pages go through'() {
        given: 'Full with two members and two trophies, Members with one member, Trophies with one trophy, and Empty with neither'
        final full = new RequestedJoinBagTeam(name: 'Full')
        full.addToMembers(name: 'M1').addToMembers(name: 'M2').addToTrophies(name: 'T1').addToTrophies(name: 'T2')
        full.save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Members').addToMembers(name: 'M3').save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Trophies').addToTrophies(name: 'T3').save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the pages of two rows that a pager asks for, which stops at the total'
        final first = query.call(0)
        final names = [] as Set
        for (int offset = 0; offset < first.totalCount; offset += 2) {
            names.addAll(query.call(offset)*.name)
        }

        then: 'the bag is loaded after the query, so the rows are those of the sort, a row for each trophy'
        first.totalCount == 3
        names == ['Full', 'Trophies'] as Set
        first.find { it.name == 'Full' }.members*.name.sort() == ['M1', 'M2']

        where:
        api                | query
        'list'             | { int offset -> RequestedJoinBagTeam.list(max: 2, offset: offset, sort: 'trophies.name', fetch: [members: 'join']) }
        'a where query'    | { int offset -> RequestedJoinBagTeam.where { name ==~ '%' }.list(max: 2, offset: offset, sort: 'trophies.name', fetch: [members: 'join']) }
        'a criteria query' | { int offset -> RequestedJoinBagTeam.createCriteria().list(max: 2, offset: offset, sort: 'trophies.name', fetch: [members: 'join']) { } }
    }

    void 'static list fetches a nested collection together with its owner'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Player.list(fetch: ['team.players': 'join'], max: 2, sort: 'name', order: 'desc')

        then: 'the query fetched the team of each player and its players, before anything read them'
        results.size() == 2
        results.every { Hibernate.isInitialized(it.team) && Hibernate.isInitialized(it.team.players) }

        and:
        results*.team*.name.sort() == ['Squad Team', 'Unattached First Team']
        results*.team.find { it.name == 'Squad Team' }.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']
    }

    void '#api fetches a complete bag without multiplying its elements by another collection'() {
        given:
        final team = new RequestedJoinBagTeam(name: 'Full team')
        team.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        team.addToTrophies(name: 'Trophy A').addToTrophies(name: 'Trophy B')
        team.save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = query.call()

        then: 'the team is listed once, as with Hibernate 5, with each member and each trophy once'
        results*.name == rows
        Hibernate.isInitialized(results.first().members)
        results.first().members*.name.sort() == ['Member A', 'Member B']
        results.first().trophies*.name.sort() == ['Trophy A', 'Trophy B']

        where:
        api        | query                                                                                                                   || rows
        'criteria' | { RequestedJoinBagTeam.where { members { name == 'Member A' } }.join('members', JoinType.LEFT).join('trophies').list() } || ['Full team']
        'list'     | { RequestedJoinBagTeam.list(sort: 'trophies.name', fetch: [members: 'join']) }                                          || ['Full team']
    }

    void '#api loads a bag after the query, also when the fetch argument names #ignored, which is no association'() {
        given: 'a team of Arsenal with two members and two coaches, which are both bags'
        final full = new RequestedJoinTwoBagTeam(name: 'Full', club: Club.findByName('Arsenal'))
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List results = query.call([members: 'join', (ignored): 'join'])

        then: 'as without the path, the join of the coaches or of the clubs repeats neither the members nor the team'
        results.findAll { it != null }*.name == ['Full']
        results.count { it == null } == nulls
        results.find { it != null }.members*.name.sort() == ['Member A', 'Member B']
        !(results instanceof PagedResultList) || results.totalCount == results.size()

        where:
        api                    | ignored         | query                                                                                                                   || nulls
        'a sorted where query' | 'coaches.bogus' | { Map fetch -> RequestedJoinTwoBagTeam.where { name ==~ '%' }.list(sort: 'coaches.name', fetch: fetch) }                 || 0
        'a sorted where query' | 'coaches.'      | { Map fetch -> RequestedJoinTwoBagTeam.where { name ==~ '%' }.list(sort: 'coaches.name', fetch: fetch) }                 || 0
        'a paged right join'   | 'coaches.bogus' | { Map fetch -> new DetachedCriteria(RequestedJoinTwoBagTeam).join('club', JoinType.RIGHT).list(max: 10, fetch: fetch) } || 2
        'a paged right join'   | 'coaches.'      | { Map fetch -> new DetachedCriteria(RequestedJoinTwoBagTeam).join('club', JoinType.RIGHT).list(max: 10, fetch: fetch) } || 2
    }

    void 'a criteria query loads a bag that it fetches next to an alias of another collection after the query, without repeated elements: #description'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when:
        final List<RequestedJoinTwoBagTeam> teams = query.call()

        then: 'the members are loaded before anything reads them, and the join of the coaches does not repeat them'
        teams*.name.sort() == names
        teams.every { Hibernate.isInitialized(it.members) }
        teams.find { it.name == 'Full' }.members*.name.sort() == ['Member A', 'Member B']

        where:
        description                     | query                                                                                                                                  || names
        'a left join alias'             | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1) } }                        || ['Full', 'Small']
        'a requested left join'         | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: JoinType.LEFT]) { createAlias('coaches', 'c', 1) } }                 || ['Full', 'Small']
        'a page'                        | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) { createAlias('coaches', 'c', 1) } }               || ['Full', 'Small']
        'criteria on the team'          | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1); eq('name', 'Full') } }    || ['Full']
        'criteria on the alias'         | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1); like('c.name', '%') } }   || ['Full']
        'an alias without a join type'  | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c') } }                           || ['Full']
        'join'                          | { RequestedJoinTwoBagTeam.withCriteria { join('members'); createAlias('coaches', 'c', 1) } }                                            || ['Full', 'Small']
    }

    void 'a criteria list loads a bag that the fetch argument fetches next to an association block of another collection after the query: #description'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when:
        final List<RequestedJoinTwoBagTeam> teams = query.call()

        then: 'the block fetches the coaches, so the members are loaded after the query, and its join does not repeat them'
        teams*.name == ['Full']
        Hibernate.isInitialized(teams.first().members)
        teams.first().members*.name.sort() == ['Member A', 'Member B']

        and: 'the total counts the rows of the join of the block, as on 8.0.x, also when an alias joins the coaches as well'
        !(teams instanceof PagedResultList) || teams.totalCount == total

        and: 'the join of the requested bag does not repeat the coaches that the block fetches'
        teams.first().coaches*.name.unique().sort() == ['Coach A', 'Coach B']
        teams.first().coaches.size() <= coachesWithoutTheRequestedBag()

        where:
        description              | query || total
        'a fetch mode'           | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { coaches { like('name', '%') } } } || 2
        'a requested left join'  | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: JoinType.LEFT]) { coaches { like('name', '%') } } } || 2
        'a page'                 | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) { coaches { like('name', '%') } } } || 2
        'a block with a join type' | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { coaches(1) { like('name', '%') } } } || 2
        'join'                   | { RequestedJoinTwoBagTeam.withCriteria { join('members'); coaches { like('name', '%') } } } || 2
        'an alias after the block'  | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { coaches { like('name', '%') }; createAlias('coaches', 'c', 1) } } || 2
        'an alias before the block' | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1); coaches { like('name', '%') } } } || 2
    }

    void 'a criteria list loads a bag that the fetch argument fetches next to an association block of another collection with a criterion that leaves out an element'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when:
        final List<RequestedJoinTwoBagTeam> teams = RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) {
            coaches { eq('name', 'Coach A') }
        }

        then:
        teams*.name == ['Full']
        Hibernate.isInitialized(teams.first().members)
        teams.first().members*.name.sort() == ['Member A', 'Member B']
    }

    void 'a criteria list loads a bag that it fetches next to a collection that only its criteria join after the query: #description'() {
        given: 'a team with coaches and no members'
        saveTwoBagTeamsWithCoaches()
        new RequestedJoinTwoBagTeam(name: 'No members').addToCoaches(name: 'Coach C').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List<RequestedJoinTwoBagTeam> teams = query.call()

        then: 'the join of the coaches fetches nothing, and does not repeat the members'
        teams*.name.sort() == ['Full', 'No members']
        teams.every { Hibernate.isInitialized(it.members) }
        teams.find { it.name == 'Full' }.members*.name.sort() == ['Member A', 'Member B']

        and: 'the total counts the rows of the join of the coaches, as on 8.0.x'
        !(teams instanceof PagedResultList) || teams.totalCount == 3

        where:
        description                  | query
        'a block inside or'          | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { or { coaches { like('name', '%') }; eq('name', 'none') } } }
        'a requested left join'      | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: JoinType.LEFT]) { or { coaches { like('name', '%') }; eq('name', 'none') } } }
        'a page'                     | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) { or { coaches { like('name', '%') }; eq('name', 'none') } } }
        'a block inside and'         | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { and { coaches { like('name', '%') }; like('name', '%') } } }
        'a block inside not'         | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { not { coaches { eq('name', 'none') } } } }
        'a property of a collection' | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { like('coaches.name', '%') } }
        'join'                       | { RequestedJoinTwoBagTeam.withCriteria { join('members'); or { coaches { like('name', '%') }; eq('name', 'none') } } }
    }

    void 'a criteria query with an association block of a collection counts the rows of the join of the block, as on 8.0.x: #description'() {
        given: 'a team with two coaches and two members, a team without coaches, and a team with a set of players'
        saveTwoBagTeamsWithCoaches()
        saveTeamWithAPlayerWithoutContract()

        expect:
        query.call() == 2

        where:
        description                              | query
        'count'                                  | { RequestedJoinTwoBagTeam.createCriteria().count { coaches { like('name', '%') } } }
        'count with another criterion'           | { RequestedJoinTwoBagTeam.createCriteria().count { coaches { like('name', '%') }; eq('name', 'Full') } }
        'count of a block with a join type'      | { RequestedJoinTwoBagTeam.createCriteria().count { coaches(1) { like('name', '%') } } }
        'count with a join of the collection'    | { RequestedJoinTwoBagTeam.createCriteria().count { join('coaches'); coaches { like('name', '%') } } }
        'the row count projection'               | { RequestedJoinTwoBagTeam.createCriteria().get { projections { rowCount() }; coaches { like('name', '%') } } }
        'the total of a page'                    | { RequestedJoinTwoBagTeam.createCriteria().list(max: 10) { coaches { like('name', '%') } }.totalCount }
        'the total of a page that fetches a bag' | { RequestedJoinTwoBagTeam.createCriteria().list(max: 10, fetch: [members: 'join']) { coaches { like('name', '%') } }.totalCount }
        'the total of a page of a set'           | { Team.createCriteria().list(max: 10) { eq('name', 'Squad Team'); players { like('name', 'Squad Player _') } }.totalCount }
    }

    private int coachesWithoutTheRequestedBag() {
        manager.session.clear()
        RequestedJoinTwoBagTeam.createCriteria().list { coaches { like('name', '%') } }.first().coaches.size()
    }

    void 'a sort through a bag that a criteria query loads after the query next to an association block keeps a team without elements, in the list and the count'() {
        given: 'a team with coaches and no members'
        saveTwoBagTeamsWithCoaches()
        new RequestedJoinTwoBagTeam(name: 'No members').addToCoaches(name: 'Coach C').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final teams = RequestedJoinTwoBagTeam.createCriteria().list(max: 10) {
            join('members')
            coaches { like('name', '%') }
            order('members.name')
        }
        final count = RequestedJoinTwoBagTeam.createCriteria().count {
            join('members')
            coaches { like('name', '%') }
            order('members.name')
        }

        then: 'the sort reads the left join of the fetch, and the count counts its rows, which the pages go through'
        teams*.name.unique().sort() == ['Full', 'No members']
        count == 5
        teams.totalCount == 5
    }

    void 'the pages of a criteria list sorted by a bag that it loads after the query next to an association block go through the rows that the total counts'() {
        given: 'a team with two coaches and two members, and a team with a coach and no members'
        saveTwoBagTeamsWithCoaches()
        new RequestedJoinTwoBagTeam(name: 'No members').addToCoaches(name: 'Coach C').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'each page of one row'
        final List<PagedResultList> pages = (0..5).collect { int offset ->
            RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: offset) {
                coaches { like('name', '%') }
            }
        }

        then: 'a row for each coach and member of a team, and one for the team without members'
        pages*.totalCount.unique() == [5]
        pages.take(5).collectMany { it*.name }.sort() == ['Full', 'Full', 'Full', 'Full', 'No members']
        pages.last().empty
    }

    void 'two bags that #api fetches next to an association block still fail, as on 8.0.x'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when:
        query.call()

        then:
        final e = thrown(Exception)
        e instanceof MultipleBagFetchException || e.cause instanceof MultipleBagFetchException

        where:
        api                   | query
        'a where query'       | { RequestedJoinTwoBagTeam.where { coaches { name ==~ 'Coach%' } }.join('coaches').join('members').list() }
        'a detached criteria' | { new DetachedCriteria(RequestedJoinTwoBagTeam).build { coaches { like('name', 'Coach%') } }.join('coaches').join('members').list() }
        'a criteria scroll'   | { RequestedJoinTwoBagTeam.createCriteria().scroll { join('members'); coaches { like('name', '%') } } }
    }

    void 'a criteria scroll fetches a bag that join requests next to an alias of another collection with the query, as on 8.0.x'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when: 'the cursor returns each team'
        final List<RequestedJoinTwoBagTeam> teams = []
        final results = RequestedJoinTwoBagTeam.createCriteria().scroll {
            join('members')
            createAlias('coaches', 'c', 1)
        }
        try {
            while (results.next()) {
                teams << (RequestedJoinTwoBagTeam) results.get()
            }
        }
        finally {
            results.close()
        }

        then: 'each team once, with the members that the query fetches, which the join of the coaches repeats, as on 8.0.x'
        teams*.name.sort() == ['Full', 'Small']
        teams.every { Hibernate.isInitialized(it.members) }
        teams.find { it.name == 'Full' }.members*.name.sort() == ['Member A', 'Member A', 'Member B', 'Member B']
    }

    void 'the total of a criteria page that fetches a bag next to an alias of another collection and a right join alias counts the rows of the joins of the aliases, as without the fetch argument'() {
        given: 'two teams with a club, and a club without such a team'
        saveTwoBagTeamsWithCoaches()
        RequestedJoinTwoBagTeam.findByName('Full').club = Club.findByName('Arsenal')
        RequestedJoinTwoBagTeam.findByName('Small').club = Club.findByName('Chelsea')
        manager.session.flush()
        manager.session.clear()

        when:
        final results = RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) {
            createAlias('coaches', 'c', 1)
            createAlias('club', 'k', 2)
        }
        final withoutFetch = RequestedJoinTwoBagTeam.createCriteria().list(max: 10) {
            createAlias('coaches', 'c', 1)
            createAlias('club', 'k', 2)
        }

        then: 'a row for each coach of the team with coaches, one for the team without coaches, and one for the club without a team'
        results.totalCount == 4
        results.totalCount == withoutFetch.totalCount
    }

    private void saveTwoBagTeamsWithCoaches() {
        final full = new RequestedJoinTwoBagTeam(name: 'Full')
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true)
        new RequestedJoinTwoBagTeam(name: 'Small').addToMembers(name: 'Member C').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    void 'a fetch mode for a path through a collection that names no association does not make a query load a bag after it'() {
        given: 'the statements of the query without that path'
        new RequestedJoinBagTeam(name: 'Full team').addToMembers(name: 'Member A').addToTrophies(name: 'Trophy A').save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Second team').addToMembers(name: 'Member B').save(failOnError: true, flush: true)
        manager.session.clear()
        sqlCapture.statements.clear()
        RequestedJoinBagTeam.where { name ==~ '%' }.list(sort: 'name', fetch: [members: 'join'])
        final statements = sqlCapture.statements.size()
        manager.session.clear()
        sqlCapture.statements.clear()

        when:
        final results = RequestedJoinBagTeam.where { name ==~ '%' }.list(sort: 'name', fetch: [members: 'join', 'trophies.bogus': 'join'])

        then: 'the path joins no collection, so the query fetches the members itself'
        results*.name == ['Full team', 'Second team']
        sqlCapture.statements.size() == statements
        results.every { Hibernate.isInitialized(it.members) }
    }

    void '#api keeps the restriction on fetching two bags for a path through two bags'() {
        given: 'an owner whose child has two leaves, and an owner without children'
        final owner = new RequestedJoinNestedBagOwner(name: 'Full')
        final child = new RequestedJoinNestedBagChild(name: 'Child')
        child.addToLeaves(name: 'Leaf A').addToLeaves(name: 'Leaf B')
        owner.addToChildren(child)
        owner.save(failOnError: true)
        new RequestedJoinNestedBagOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'both bags on the path are counted, so neither is loaded after the query'
        query.call()

        then: 'Hibernate refuses to fetch two bags together, as for two requested bags of the queried class'
        final IllegalArgumentException e = thrown()
        e.cause instanceof MultipleBagFetchException

        where:
        api              | query
        'list'           | { RequestedJoinNestedBagOwner.list(fetch: ['children.leaves': JoinType.INNER]) }
        'a where query'  | { RequestedJoinNestedBagOwner.where { name ==~ '%' }.join('children.leaves', JoinType.INNER).list() }
        'a left join'    | { RequestedJoinNestedBagOwner.where { name ==~ '%' }.join('children.leaves', JoinType.LEFT).list() }
    }

    void 'createAlias inside an association block joins its path without fetching it, as on 8.0.x'() {
        given: 'a team with two members and two coaches, which are both bags'
        final full = new RequestedJoinTwoBagTeam(name: 'Full')
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the aliases of the block name both bags'
        final results = RequestedJoinTwoBagMember.createCriteria().list {
            team {
                createAlias('members', 'm')
                createAlias('coaches', 'c')
            }
        }

        then: 'the query joins them for the aliases and fetches neither, so Hibernate has no two bags to refuse'
        results*.name.unique().sort() == ['Member A', 'Member B']
        !Hibernate.isInitialized(results.first().team.members)

        when: 'a club has no team, and an alias in a block right joins the clubs'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()
        final rows = Player.createCriteria().list { team { createAlias('club', 'c', 2) } }

        then: 'the list has a null row for that club, and count and the total of a page count it'
        rows.count { it == null } == 1
        Player.createCriteria().count { team { createAlias('club', 'c', 2) } } == rows.size()
        Player.createCriteria().list(max: 10) { team { createAlias('club', 'c', 2) } }.totalCount == rows.size()
    }

    void 'count and the total of a page count the null rows of the right join that criteria on an association make when #description'() {
        given: 'a club without a team'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the criteria on the club keep the right join that was requested for it'
        final List rows = Team.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a null row for that club, and every count counts it'
        rows.count { it == null } == 1
        Team.createCriteria().count((Closure) criteria.clone()) == rows.size()
        Team.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()
        new DetachedCriteria(Team).build((Closure) criteria.clone()).list().size() == rows.size()
        new DetachedCriteria(Team).build((Closure) criteria.clone()).count() == rows.size()

        where:
        description                           | criteria
        'select replaces the join type'       | { join('club', JoinType.RIGHT); select('club'); club { like('name', '%') } }
        'a fetch mode replaces the join type' | { join('club', JoinType.RIGHT); join('club'); club { like('name', '%') } }
    }

    void 'count and the total of a page count the null rows of the right join that only an order makes when #description'() {
        given: 'a club without a team'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the order joins the club with the right join that was requested for it'
        final List rows = Team.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a null row for that club, and count and the total of a page count it'
        rows.count { it == null } == 1
        Team.createCriteria().count((Closure) criteria.clone()) == rows.size()
        Team.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()

        where:
        description                        | criteria
        'select replaces the join type'    | { join('club', JoinType.RIGHT); select('club'); order('club.name') }
        'fetchMode replaces the join type' | { join('club', JoinType.RIGHT); fetchMode('club', FetchMode.SELECT); order('club.name') }
    }

    void 'the total of a page of a detached criteria sorted through a right join that select replaced counts its null rows'() {
        given: 'a club without a team'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()
        final query = new DetachedCriteria(Team).join('club', JoinType.RIGHT).select('club')

        when: 'the sort joins the club with the right join that was requested for it'
        final List rows = query.list(sort: 'club.name')
        final page = query.list(max: 10, sort: 'club.name')

        then: 'the list has a null row for that club, and the total of a page and a count with the order count it'
        rows.count { it == null } == 1
        page.size() == rows.size()
        page.totalCount == rows.size()
        query.build { order('club.name') }.count() == rows.size()
    }

    void 'a right join that #description keeps each null row next to a fetched collection, in the list, count and the total of a page'() {
        given: 'two clubs without a team, and a team with two players'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when: 'the query fetches the players of the teams'
        final List rows = Team.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a null row for each of those clubs, the players are loaded, and every count counts the rows'
        rows.findAll { it != null }*.name.sort() == TEAMS_WITH_A_CLUB
        rows.count { it == null } == 2
        rows.find { it?.name == 'Arsenal First Team' }.players*.name.sort() == ['Arsenal Player', 'Second Arsenal Player']
        Team.createCriteria().count((Closure) criteria.clone()) == rows.size()
        Team.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()

        where:
        description                                       | criteria
        'select replaced makes for criteria on the club'  | { join('club', JoinType.RIGHT); select('club'); club { like('name', '%') }; join('players', JoinType.LEFT) }
        'join replaced makes for criteria on the club'    | { join('club', JoinType.RIGHT); join('club'); club { like('name', '%') }; join('players', JoinType.LEFT) }
        'select replaced makes for an order by the club'  | { join('club', JoinType.RIGHT); select('club'); order('club.name'); join('players', JoinType.LEFT) }
        'an alias makes after select replaced its fetch'  | { createAlias('club', 'c', 2); select('club'); join('players', JoinType.LEFT) }
    }

    void 'a where query with a right join that join replaced keeps each null row next to a fetched collection, in a page, its total and the count'() {
        given: 'two clubs without a team, and a team with two players'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when: 'the criteria of the query join the clubs through the right join, and the query fetches the players of the teams'
        final query = Team.where { club.name ==~ '%' }.join('club', JoinType.RIGHT).join('club').join('players', JoinType.LEFT)
        final page = query.list(max: 10)

        then: 'the page has a null row for each of those clubs, as with Hibernate 5, and its total and the count count them'
        page.findAll { it != null }*.name.sort() == TEAMS_WITH_A_CLUB
        page.count { it == null } == 2
        page.totalCount == page.size()
        query.count() == page.size()
    }

    void 'a right join that #replacement replaced and nothing else makes leaves the fetched players to the query, sorted by them, and its total counts the teams'() {
        given: 'a team with two players'
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()
        sqlCapture.statements.clear()

        when: 'a page sorted by the players'
        final page = query.call()
        final List<String> playerLoads = sqlCapture.statements.findAll { it.contains('from player') }

        then: 'the query has no right join, so it fetches the players and lists each team once, as without the right join'
        page*.name.sort() == ALL_TEAMS
        page.totalCount == page.size()
        page.every { Hibernate.isInitialized(it.players) }
        playerLoads.isEmpty()

        where:
        replacement                       | query
        'join of a criteria query'        | { Team.createCriteria().list(max: 10, sort: 'players.name') { join('club', JoinType.RIGHT); join('club'); join('players', JoinType.LEFT) } }
        'select of a detached criteria'   | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).select('club').join('players', JoinType.LEFT).list(max: 10, sort: 'players.name') }
        'an order through the fetch'      | { Team.createCriteria().list(max: 10, sort: 'players.name') { join('club', JoinType.RIGHT); join('club'); join('players', JoinType.LEFT); order('club.name') } }
    }

    void 'a page of players sorted by the players of their team, which it fetches next to a right join of the team that select replaced and a fetch of the club of the team, fetches them with the query and counts the players'() {
        given: 'a team with two players'
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when: 'the right join of the team is replaced, and the club of the team is fetched with a left join'
        final page = Player.createCriteria().list(max: 10, sort: 'team.players.name') {
            join('team', JoinType.RIGHT)
            select('team')
            join('team.club', JoinType.LEFT)
            join('team.players', JoinType.LEFT)
        }

        then: 'the left join that fetches the club joins the team, so the query has no right join: it fetches the players of the teams itself, lists each player once and counts the players'
        page*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player', 'Unattached Player']
        page.totalCount == 5
        page.every { Hibernate.isInitialized(it.team.players) }
    }

    void 'a right join that select replaced keeps each null row next to a fetched collection when #through joins through it'() {
        given: 'two clubs without a team, and a team with two players'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when: 'the query of the players right joins the clubs of their teams and fetches the players of the teams'
        final List rows = Player.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a null row for each of those clubs, the players of the teams are loaded, and every count counts the rows'
        rows.findAll { it != null }*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player']
        rows.count { it == null } == 2
        rows.findAll { it != null }.every { Hibernate.isInitialized(it.team.players) }
        Player.createCriteria().count((Closure) criteria.clone()) == rows.size()
        Player.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()

        where:
        through                                         | criteria
        'a criterion on the path of the club'           | { join('team.club', JoinType.RIGHT); select('team.club'); like('team.club.name', '%'); join('team.players', JoinType.LEFT) }
        'a criterion through an alias of the team'      | { join('team.club', JoinType.RIGHT); select('team.club'); createAlias('team', 't'); like('t.club.name', '%'); join('team.players', JoinType.LEFT) }
        'an order through an alias of the team'         | { join('team.club', JoinType.RIGHT); select('team.club'); createAlias('team', 't'); order('t.club.name'); join('team.players', JoinType.LEFT) }
    }

    void 'a bag fetched next to the join of another collection that an order through #through makes is loaded after the query, without repeated elements'() {
        given: 'a team with two members, which are a bag, and two trophies'
        final full = new RequestedJoinBagTeam(name: 'Full')
        full.addToMembers(name: 'M1').addToMembers(name: 'M2').addToTrophies(name: 'T1').addToTrophies(name: 'T2')
        full.save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List teams = query.call()

        then: 'the members of the team are loaded before anything reads them, and the join of the trophies does not repeat them'
        teams*.name.unique() == ['Full']
        teams.every { Hibernate.isInitialized(it.members) }
        teams.every { it.members*.name.sort() == ['M1', 'M2'] }

        where:
        through                                  | query
        'the collection'                         | { RequestedJoinBagTeam.createCriteria().list { join('members', JoinType.LEFT); order('trophies.name') } }
        'an alias of the collection'             | { RequestedJoinBagTeam.createCriteria().list { createAlias('trophies', 't'); join('members', JoinType.LEFT); order('t.name') } }
        'an alias of the collection that select replaced' | { RequestedJoinBagTeam.createCriteria().list { createAlias('trophies', 't'); select('trophies'); join('members', JoinType.LEFT); order('t.name') } }
    }

    void 'a criteria scroll loads a bag fetched next to the join of another collection that an order through #through makes as it returns each row'() {
        given: 'a team with two members, which are a bag, and two trophies'
        final full = new RequestedJoinBagTeam(name: 'Full')
        full.addToMembers(name: 'M1').addToMembers(name: 'M2').addToTrophies(name: 'T1').addToTrophies(name: 'T2')
        full.save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the cursor returns each team, and the session is cleared after it is closed'
        final List<RequestedJoinBagTeam> teams = []
        final List<Boolean> loaded = []
        final results = RequestedJoinBagTeam.createCriteria().scroll((Closure) criteria.clone())
        try {
            while (results.next()) {
                final RequestedJoinBagTeam team = (RequestedJoinBagTeam) results.get()
                loaded << Hibernate.isInitialized(team.members)
                teams << team
            }
        }
        finally {
            results.close()
        }
        manager.session.clear()

        then: 'the members of each team are loaded before anything reads them, and the join of the trophies does not repeat them'
        teams*.name.unique() == ['Full']
        loaded.every()
        teams.every { it.members*.name.sort() == ['M1', 'M2'] }

        where:
        through                       | criteria
        'the collection'              | { join('members', JoinType.LEFT); order('trophies.name') }
        'an alias of the collection'  | { createAlias('trophies', 't'); join('members', JoinType.LEFT); order('t.name') }
    }

    void 'association blocks inside an association block of a criteria query join their collections without fetching them, as on 8.0.x'() {
        given: 'a team with two members and two coaches, which are both bags'
        final full = new RequestedJoinTwoBagTeam(name: 'Full')
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the team block has a block for each bag'
        final results = RequestedJoinTwoBagMember.createCriteria().list {
            team {
                members { eq('name', 'Member A') }
                coaches { eq('name', 'Coach A') }
            }
        }

        then: 'the query joins both bags for their criteria and fetches neither, so Hibernate has no two bags to refuse'
        results*.name.sort() == ['Member A', 'Member B']
        !Hibernate.isInitialized(results.first().team.members)

        when: 'a page has the block of one bag'
        manager.session.clear()
        final page = RequestedJoinTwoBagMember.createCriteria().list(max: 10) {
            team {
                members { eq('name', 'Member A') }
            }
        }

        then: 'the bag is not fetched either, and holds all of its elements when it is read'
        page*.name.sort() == ['Member A', 'Member B']
        page.totalCount == 2
        !Hibernate.isInitialized(page.first().team.members)
        page.first().team.members*.name.sort() == ['Member A', 'Member B']
    }

    void 'association blocks with the join type #joinType inside an association block of a criteria query join their collections without fetching them, as on 8.0.x'() {
        given: 'a team with two members and two coaches, which are both bags'
        final full = new RequestedJoinTwoBagTeam(name: 'Full')
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the team block has a block with the join type for each bag'
        final results = RequestedJoinTwoBagMember.createCriteria().list {
            team {
                members(joinType) { eq('name', 'Member A') }
                coaches(joinType) { eq('name', 'Coach A') }
            }
        }

        then: 'the query joins both bags for their criteria and fetches neither, so Hibernate has no two bags to refuse'
        results*.name.sort() == ['Member A', 'Member B']
        !Hibernate.isInitialized(results.first().team.members)

        when: 'a page has the block of one bag'
        manager.session.clear()
        final page = RequestedJoinTwoBagMember.createCriteria().list(max: 10) {
            team {
                members(joinType) { eq('name', 'Member A') }
            }
        }

        then: 'the bag is not fetched either, and holds all of its elements when it is read'
        page*.name.sort() == ['Member A', 'Member B']
        page.totalCount == 2
        !Hibernate.isInitialized(page.first().team.members)
        page.first().team.members*.name.sort() == ['Member A', 'Member B']

        when: 'the team block also requests a fetch of the members'
        manager.session.clear()
        final fetched = RequestedJoinTwoBagMember.createCriteria().list {
            team {
                join('members')
                members(joinType) { eq('name', 'Member A') }
            }
        }

        then: 'the members are still fetched'
        fetched*.name.sort() == ['Member A', 'Member B']
        Hibernate.isInitialized(fetched.first().team.members)

        where:
        joinType << [0, 1]
    }

    void 'the block of a self-referencing collection inside an association block of a criteria query joins it without fetching it, as on 8.0.x: #description'() {
        given: 'a node with three children, two of which match the block, and the owner of that node'
        final root = new RequestedJoinTreeNode(name: 'Root').save(failOnError: true)
        ['c1', 'c2', 'x3'].each { new RequestedJoinTreeNode(name: it, parent: root).save(failOnError: true) }
        new RequestedJoinTreeOwner(name: 'Owner', node: root).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List owners = RequestedJoinTreeOwner.createCriteria().list((Closure) criteria.clone())

        then: 'the children of the node are not fetched, and hold each child once when they are read'
        owners*.name == ['Owner']
        !Hibernate.isInitialized(owners.first().node.children)
        owners.first().node.children*.name.sort() == ['c1', 'c2', 'x3']

        where:
        description                | criteria
        'a block without a type'   | { node { children { like('name', 'c%') } } }
        'a block with a join type' | { node { children(0) { like('name', 'c%') } } }
    }

    void 'a right join that a block inside an association block makes keeps each null row next to a fetched collection'() {
        given: 'a node with three children, and owners of two of them, so that no owner has a node below the children'
        final root = new RequestedJoinTreeNode(name: 'Root').save(failOnError: true)
        final children = ['c1', 'c2', 'x3'].collect { new RequestedJoinTreeNode(name: it, parent: root).save(failOnError: true) }
        new RequestedJoinTreeOwner(name: 'Owner C1', node: children[0]).save(failOnError: true)
        new RequestedJoinTreeOwner(name: 'Owner C2', node: children[1]).save(failOnError: true, flush: true)
        manager.session.clear()
        final Closure criteria = {
            node { parent(2) { like('name', '%') } }
            join('node.children', JoinType.LEFT)
        }

        when: 'the block of the parent right joins the parents, and the query fetches the children of the nodes'
        final List rows = RequestedJoinTreeOwner.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a null row for each node that is the parent of no owner\'s node, and every count counts the rows'
        rows.findAll { it != null }*.name.sort() == ['Owner C1', 'Owner C2']
        rows.count { it == null } == 3
        RequestedJoinTreeOwner.createCriteria().count((Closure) criteria.clone()) == rows.size()
        RequestedJoinTreeOwner.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()
    }

    void 'a right join that a block inside an association block makes keeps each null row next to a nested collection that the query fetches, as on 8.0.x'() {
        given: 'two clubs without a team, and a team with two players'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()
        final Closure criteria = {
            join('team.club', JoinType.LEFT)
            join('team.club')
            team { club(2) { like('name', '%') } }
            join('team.players', JoinType.LEFT)
        }

        when: 'the block of the club inside the block of the team right joins the clubs, and the query fetches the players of the teams'
        final List rows = Player.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a null row for each club without a team, as on 8.0.x, the players of the teams are loaded, and every count counts the rows'
        rows.findAll { it != null }*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player']
        rows.count { it == null } == 2
        rows.findAll { it != null }.every { Hibernate.isInitialized(it.team.players) }
        Player.createCriteria().count((Closure) criteria.clone()) == rows.size()
        Player.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()
    }

    void 'deleteAll of an entity with a composite identifier fails with a message for a requested join through a join table'() {
        given:
        new RequestedJoinCompositeItem(code: 'A', region: 'EU').addToTags(name: 'red').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the instances are deleted by their identifiers, which a composite identifier is not'
        RequestedJoinCompositeItem.where { code == 'A' }.join('tags', JoinType.INNER).deleteAll()

        then:
        final UnsupportedOperationException e = thrown()
        e.message.contains('composite identifier')
    }

    void 'updateAll of an entity with a composite identifier applies a requested join through a join table'() {
        given:
        new RequestedJoinCompositeItem(code: 'A', region: 'EU').addToTags(name: 'red').save(failOnError: true)
        new RequestedJoinCompositeItem(code: 'A', region: 'US').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final changed = RequestedJoinCompositeItem.where { code == 'A' }.join('tags', JoinType.INNER).updateAll(label: 'changed')
        manager.session.clear()

        then: 'only the item with a tag is changed'
        changed == 1
        RequestedJoinCompositeItem.list(sort: 'region').collect { it.region + ':' + it.label } == ['EU:changed', 'US:null']
    }

    void 'deleteAll of an entity with a composite identifier ignores a join type for a path through a join table that names no association'() {
        given: 'an item with a favorite tag, and one without'
        final red = new RequestedJoinCompositeTag(name: 'red').save(failOnError: true)
        new RequestedJoinCompositeItem(code: 'A', region: 'EU', favorite: red).save(failOnError: true)
        new RequestedJoinCompositeItem(code: 'A', region: 'US').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the name of a tag is no association, so only the inner join of the favorite tag is applied'
        final deleted = RequestedJoinCompositeItem.where { code == 'A' }.join('favorite', JoinType.INNER).join('tags.name', JoinType.INNER).deleteAll()
        manager.session.clear()

        then: 'the delete restricts by the favorite tag, without selecting the identifiers first'
        deleted == 1
        RequestedJoinCompositeItem.list()*.region == ['US']
    }

    void '#write of an entity with a composite identifier ignores a join type that a subquery requests for #description'() {
        given: 'two red items and a green one'
        new RequestedJoinCompositeTag(name: 'red').save(failOnError: true)
        new RequestedJoinCompositeItem(code: 'A', region: 'EU', label: 'red').save(failOnError: true)
        new RequestedJoinCompositeItem(code: 'A', region: 'US', label: 'green').save(failOnError: true)
        new RequestedJoinCompositeItem(code: 'B', region: 'EU', label: 'red').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the subquery leaves the path alone, so the items are not changed by their identifiers, which a composite identifier is not'
        final DetachedCriteria<RequestedJoinCompositeItem> query = new DetachedCriteria(RequestedJoinCompositeItem).build {
            inList('label', subquery.call())
        }
        final changed = write == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll()
        manager.session.clear()

        then: 'the red items are changed'
        changed == 2
        RequestedJoinCompositeItem.list().collect { it.code + it.region + ':' + it.label }.sort() == expected

        where:
        write       | description                                    | subquery                                                                                                                            || expected
        'updateAll' | 'a property'                                   | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('name', JoinType.INNER); eq('name', 'red') }.property('name') }      || ['AEU:changed', 'AUS:green', 'BEU:changed']
        'deleteAll' | 'a property'                                   | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('name', JoinType.INNER); eq('name', 'red') }.property('name') }      || ['AUS:green']
        'updateAll' | 'a property of a collection with a join table' | { new DetachedCriteria(RequestedJoinCompositeItem).build { join('tags.name', JoinType.INNER); eq('code', 'B') }.property('label') } || ['AEU:changed', 'AUS:green', 'BEU:changed']
        'deleteAll' | 'a property of a collection with a join table' | { new DetachedCriteria(RequestedJoinCompositeItem).build { join('tags.name', JoinType.INNER); eq('code', 'B') }.property('label') } || ['AUS:green']
        'updateAll' | 'a path that names no property'                | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('bogus', JoinType.INNER); eq('name', 'red') }.property('name') }     || ['AEU:changed', 'AUS:green', 'BEU:changed']
        'deleteAll' | 'a path that names no property'                | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('bogus', JoinType.INNER); eq('name', 'red') }.property('name') }     || ['AUS:green']
    }

    void 'a where query joins an association with the join type that fetch requests'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(fetch: [club: fetch])

        then:
        results*.name.sort() == expected

        and: 'the association is fetched'
        results.findAll { it.club != null }.every { Hibernate.isInitialized(it.club) }

        where:
        fetch          || expected
        'join'         || ALL_TEAMS
        JoinType.LEFT  || ALL_TEAMS
        JoinType.INNER || TEAMS_WITH_A_CLUB
        JoinType.RIGHT || TEAMS_WITH_A_CLUB
    }

    void 'an inner join that fetch requests returns the same rows with and without a sort'() {
        given:
        final query = Team.where {
            name ==~ '%First%'
        }

        when:
        final unsorted = query.list(fetch: [club: JoinType.INNER])
        final sorted = query.list(fetch: [club: JoinType.INNER], sort: sort)

        then:
        unsorted*.name.sort() == TEAMS_WITH_A_CLUB
        sorted*.name.sort() == TEAMS_WITH_A_CLUB

        where:
        sort << ['name', 'club.name']
    }

    void 'the total count of a paged list counts the rows of an inner join that fetch requests'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(max: 2, fetch: [club: JoinType.INNER])

        then:
        results.size() == 2
        results.totalCount == 4
    }

    void 'a join type requested with the join method applies to list and to count'() {
        given:
        final query = Team.where {
            name ==~ '%First%'
        }.join('club', JoinType.INNER)

        expect:
        query.list()*.name.sort() == TEAMS_WITH_A_CLUB
        query.count() == 4
    }

    void 'updateAll updates the teams that list returns when the query requests #description'() {
        given:
        final uncontracted = new Team(name: 'Uncontracted First Team').save(failOnError: true)
        new Player(name: 'Player without contract', team: uncontracted).save(validate: false, flush: true)
        manager.session.clear()
        final allTeams = (ALL_TEAMS + 'Uncontracted First Team').sort()

        when:
        final listed = query.call().list()*.name.sort()
        final updated = query.call().updateAll(name: 'Updated Team')
        manager.session.clear()

        then:
        listed == expected
        updated == expected.size()

        and: 'the other teams keep their name'
        (Team.list()*.name - 'Updated Team').sort() == allTeams - expected

        where:
        description                                       | query                                                                                                           || expected
        'an inner join of an association'                 | { Team.where { name ==~ '%First%' }.join('club', JoinType.INNER) }                                              || TEAMS_WITH_A_CLUB
        'a right join of an association'                  | { Team.where { name ==~ '%First%' }.join('club', JoinType.RIGHT) }                                              || TEAMS_WITH_A_CLUB
        'an inner join, without criteria'                 | { new DetachedCriteria(Team).join('club', JoinType.INNER) }                                                     || TEAMS_WITH_A_CLUB
        'an inner join of a collection'                   | { Team.where { name ==~ '%First%' }.join('players', JoinType.INNER) }                                           || (TEAMS_WITH_PLAYERS + 'Uncontracted First Team').sort()
        'an inner join of an association of a collection' | { Team.where { name ==~ '%First%' }.join('players.contract', JoinType.INNER) }                                  || TEAMS_WITH_PLAYERS
        'inner joins of an association and a collection'  | { Team.where { name ==~ '%First%' }.join('club', JoinType.INNER).join('players', JoinType.INNER) }              || ['Arsenal First Team', 'Chelsea First Team', 'MU First Team']
        'a left join of an association'                   | { Team.where { name ==~ '%First%' }.join('club', JoinType.LEFT) }                                               || (ALL_TEAMS + 'Uncontracted First Team').sort()
        'a join without a join type'                      | { Team.where { name ==~ '%First%' }.join('club') }                                                              || (ALL_TEAMS + 'Uncontracted First Team').sort()
    }

    void 'updateAll updates the players that list returns when the query requests an inner join of #description'() {
        given:
        new Player(name: 'Player without contract', team: Team.findByName('Playerless First Team')).save(validate: false, flush: true)
        manager.session.clear()
        final allPlayers = ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Player without contract', 'Unattached Player']

        when:
        final listed = query.call().list()*.name.sort()
        final updated = query.call().updateAll(name: 'Updated')
        manager.session.clear()

        then:
        listed == expected
        updated == expected.size()

        and: 'the other players keep their name'
        (Player.list()*.name - 'Updated').sort() == allPlayers - expected

        where:
        description                                               | query                                                                         || expected
        'an association whose key the associated class has'       | { Player.where { name ==~ '%Player%' }.join('contract', JoinType.INNER) }     || ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']
        'an association of an association'                        | { Player.where { name ==~ '%Player%' }.join('team.club', JoinType.INNER) }    || ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Player without contract']
    }

    void 'updateAll applies an inner join that the query requests for an association to the queried class itself'() {
        given:
        final root = new AssociationJoinTypeCategory(name: 'Root category').save(failOnError: true)
        new AssociationJoinTypeCategory(name: 'Child category', parent: root).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final updated = AssociationJoinTypeCategory.where {
            name ==~ '%category'
        }.join('parent', JoinType.INNER).updateAll(name: 'Updated')
        manager.session.clear()

        then:
        updated == 1
        AssociationJoinTypeCategory.list()*.name.sort() == ['Root category', 'Updated']
    }

    void 'deleteAll deletes the instances that list returns when the query requests an inner join'() {
        given: 'no contract refers to a player any more'
        Contract.where { salary > 0G }.deleteAll()

        when:
        final deleted = Player.where { name ==~ '%Player' }.join('team.club', JoinType.INNER).deleteAll()
        manager.session.clear()

        then: 'the player whose team has no club is left'
        deleted == 3
        Player.list()*.name == ['Unattached Player']
    }

    void 'a right join has a row without a team for a club that no team refers to'() {
        given:
        new Club(name: 'Teamless').save(flush: true)
        manager.session.clear()

        when:
        final query = new DetachedCriteria(Team).join('club', JoinType.RIGHT)
        final results = query.list()

        then: 'the team without a club is left out, and the club without a team adds a row without a team'
        results.findAll { it != null }*.name.sort() == TEAMS_WITH_A_CLUB
        results.count { it == null } == 1
        query.count() == 5
    }

    void 'a fetch mode that list requests replaces a join type that the query requested before'() {
        given:
        final query = Team.where {
            name ==~ '%First%'
        }.join('club', JoinType.INNER)

        expect:
        query.list(fetch: [club: fetch])*.name.sort() == ALL_TEAMS

        where:
        fetch << ['lazy', 'join']
    }

    void 'deleteAll deletes the instances that list returns when the query requests an inner join of a collection that has a join table'() {
        given:
        saveShelves()

        when:
        final query = AssociationJoinTypeShelf.where { name ==~ 'First%' }.join('tags', JoinType.INNER)
        final listed = query.list()*.name
        final deleted = query.deleteAll()
        manager.session.flush()
        manager.session.clear()

        then:
        listed == ['First tagged shelf']
        deleted == 1

        and: 'the other shelves keep their tags'
        AssociationJoinTypeShelf.list().collect { "${it.name}: ${it.tags*.name.sort()}" }.sort() == ['First untagged shelf: []', 'Other shelf: [y]']
    }

    void 'updateAll updates the instances that list returns when the query requests an inner join of a collection that has a join table'() {
        given:
        saveShelves()

        when:
        final updated = AssociationJoinTypeShelf.where { name ==~ 'First%' }.join('tags', JoinType.INNER).updateAll(name: 'Updated shelf')
        manager.session.clear()

        then:
        updated == 1
        AssociationJoinTypeShelf.list().collect { "${it.name}: ${it.tags*.name.sort()}" }.sort() == ['First untagged shelf: []', 'Other shelf: [y]', 'Updated shelf: [x]']
    }

    protected void saveShelves() {
        new AssociationJoinTypeShelf(name: 'First tagged shelf').addToTags(new AssociationJoinTypeTag(name: 'x')).save(failOnError: true)
        new AssociationJoinTypeShelf(name: 'First untagged shelf').save(failOnError: true)
        new AssociationJoinTypeShelf(name: 'Other shelf').addToTags(new AssociationJoinTypeTag(name: 'y')).save(failOnError: true, flush: true)
        manager.session.clear()
    }

    void 'updateAll applies an inner join of the side of a one-to-one that the other class has the foreign key of'() {
        given: 'one nose of a face, and noses of no face'
        final noses = (1..3).collect { new AssociationJoinTypeNose(freckles: true).save(validate: false) }
        new AssociationJoinTypeFace(name: 'Face with a nose', nose: noses.last()).save(failOnError: true)
        new AssociationJoinTypeFace(name: 'Face without a nose').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final listed = AssociationJoinTypeNose.where { freckles == true }.join('face', JoinType.INNER).list()*.id
        final updated = AssociationJoinTypeNose.where { freckles == true }.join('face', JoinType.INNER).updateAll(freckles: false)
        manager.session.clear()

        then:
        listed == [noses.last().id]
        updated == 1
        AssociationJoinTypeNose.findAllByFreckles(false)*.id == [noses.last().id]
    }

    void '#description applies an inner join requested for a collection of a basic type'() {
        given:
        new AssociationJoinTypePost(title: 'Tagged post', tags: ['x', 'y']).save(failOnError: true)
        new AssociationJoinTypePost(title: 'Untagged post').save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'each query returns the tagged post once, although it fetches the post with a row for each tag'
        query.call()*.title == ['Tagged post']

        where:
        description           | query
        'a where query'       | { AssociationJoinTypePost.where { title ==~ '%post' }.join('tags', JoinType.INNER).list() }
        'the fetch argument'  | { AssociationJoinTypePost.where { title ==~ '%post' }.list(fetch: [tags: JoinType.INNER]) }
        'a criteria query'    | { AssociationJoinTypePost.createCriteria().list { like('title', '%post'); join('tags', JoinType.INNER) } }
        'a dynamic finder'    | { AssociationJoinTypePost.findAllByTitleLike('%post', [fetch: [tags: JoinType.INNER]]) }
        'findAll by example'  | { ['Tagged post', 'Untagged post'].collectMany { title -> AssociationJoinTypePost.findAll(new AssociationJoinTypePost(title: title), [fetch: [tags: JoinType.INNER]]) } }
        'list'                | { AssociationJoinTypePost.list(fetch: [tags: JoinType.INNER]) }
    }

    void 'count and updateAll apply an inner join requested for a collection of a basic type'() {
        given:
        new AssociationJoinTypePost(title: 'Tagged post', tags: ['x']).save(failOnError: true)
        new AssociationJoinTypePost(title: 'Untagged post').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final counted = AssociationJoinTypePost.where { title ==~ '%post' }.join('tags', JoinType.INNER).count()
        final updated = AssociationJoinTypePost.where { title ==~ '%post' }.join('tags', JoinType.INNER).updateAll(title: 'Updated post')
        manager.session.clear()

        then:
        counted == 1
        updated == 1
        AssociationJoinTypePost.list()*.title.sort() == ['Untagged post', 'Updated post']
    }

    void 'deleteAll applies a requested join of basic values before deleting their collection rows'() {
        given:
        new AssociationJoinTypePost(title: 'First tagged post', tags: ['x', 'y']).save(failOnError: true)
        new AssociationJoinTypePost(title: 'First untagged post').save(failOnError: true)
        new AssociationJoinTypePost(title: 'Other post', tags: ['z']).save(failOnError: true, flush: true)
        manager.session.clear()
        final query = AssociationJoinTypePost.where { title ==~ 'First%' }.join('tags', joinType)

        when:
        final listed = query.list()*.title
        final deleted = query.deleteAll()
        manager.session.clear()

        then:
        listed == ['First tagged post']
        deleted == 1
        AssociationJoinTypePost.list(sort: 'title')*.title == ['First untagged post', 'Other post']
        AssociationJoinTypePost.findByTitle('Other post').tags as Set == ['z'] as Set

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void '#api joins and fetches the associations before a collection on a path that it requests an inner join for'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final lonelyTeam = new Team(name: 'Lonely Team').save(failOnError: true)
        new Player(name: 'Lonely Player', team: lonelyTeam).save(validate: false, flush: true)
        manager.session.clear()

        when:
        final List<Player> players = query.call()

        then: 'a player whose team has no player with a contract is left out'
        players*.name.unique().sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Squad Player A', 'Squad Player B', 'Squad Player without contract', 'Unattached Player']

        and: 'each player is returned once'
        players.size() == 7

        and: 'the team of each player is fetched, with all of its players'
        players.every { Hibernate.isInitialized(it.team) && Hibernate.isInitialized(it.team.players) }
        players.find { it.name == 'Squad Player A' }.team.players.size() == 3

        where:
        api                | query
        'a where query'    | { Player.where { name ==~ '%Player%' }.join('team.players.contract', JoinType.INNER).list() }
        'a criteria query' | { Player.createCriteria().list { like('name', '%Player%'); join('team.players.contract', JoinType.INNER) } }
    }

    void 'a right join requested for a collection that criteria on the collection join returns the instances that an inner join returns'() {
        given: 'a book without an author'
        final author = new AssociationJoinTypeAuthor(name: 'Author').save(failOnError: true)
        new AssociationJoinTypeBook(title: 'The book', author: author).save(failOnError: true)
        new AssociationJoinTypeBook(title: 'The book without an author').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final query = AssociationJoinTypeAuthor.where { books { title ==~ 'The%' } }.join('books', JoinType.RIGHT)

        then:
        query.list()*.name == ['Author']
        query.count() == 1
    }

    void 'a fetch mode requested after a join type keeps the join type for the join that criteria on the association make: #description'() {
        expect:
        query.call()*.name.sort() == ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']

        where:
        description                  | query
        'the fetch argument of list' | { Team.where { club.name == 'Arsenal' || name == 'Unattached First Team' }.join('club', JoinType.LEFT).list(fetch: [club: 'join']) }
        'join without a join type'   | { Team.where { club.name == 'Arsenal' || name == 'Unattached First Team' }.join('club', JoinType.LEFT).join('club').list() }
        'select'                     | { Team.where { club.name == 'Arsenal' || name == 'Unattached First Team' }.join('club', JoinType.LEFT).select('club').list() }
    }

    void 'a fetch mode that a criteria query requests after a join type keeps the join type for the join that criteria on the association make: #description'() {
        expect:
        query.call()*.name.sort() == expected

        where:
        description                                  | query                                                                                                                                                               || expected
        'join without a join type'                   | { Team.createCriteria().list { join('club', JoinType.LEFT); join('club'); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } }          || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'select'                                     | { Team.createCriteria().list { join('club', JoinType.LEFT); select('club'); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } }        || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'fetchMode'                                  | { Team.createCriteria().list { join('club', JoinType.LEFT); fetchMode('club', FetchMode.JOIN); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } } || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'the fetch argument of list'                 | { Team.createCriteria().list(fetch: [club: 'join']) { join('club', JoinType.LEFT); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } } || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'join without a join type after the block'   | { Team.createCriteria().list { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') }; join('club', JoinType.LEFT); join('club') } }          || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'an alias'                                   | { Team.createCriteria().list { join('club', JoinType.LEFT); join('club'); createAlias('club', 'c'); or { eq('c.name', 'Arsenal'); eq('name', 'Unattached First Team') } } } || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'a paged list'                               | { Team.createCriteria().list(max: 10) { join('club', JoinType.LEFT); join('club'); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } } || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'a nested block'                             | { Player.createCriteria().list { join('team.club', JoinType.LEFT); join('team.club'); or { team { club { eq('name', 'Arsenal') } }; eq('name', 'Unattached Player') } } } || ['Arsenal Player', 'Unattached Player']
        'a block with a join type'                   | { Team.createCriteria().list { join('club', JoinType.LEFT); join('club'); or { club(0) { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } } || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team']
        'a nested block with a join type'            | { Player.createCriteria().list { join('team.club', JoinType.LEFT); join('team.club'); or { team { club(0) { eq('name', 'Arsenal') } }; eq('name', 'Unattached Player') } } } || ['Arsenal Player', 'Unattached Player']
        'a block with a join type in a nested junction' | { Player.createCriteria().list { join('team.club', JoinType.LEFT); join('team.club'); team { or { club(0) { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Arsenal Player', 'Unattached Player']
        'an inner join and a nested block with a left join type' | { Player.createCriteria().list { join('team.club', JoinType.INNER); join('team.club'); team { or { club(1) { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Arsenal Player']
        'an inner join, fetchMode and a nested block with a left join type' | { Player.createCriteria().list { join('team.club', JoinType.INNER); fetchMode('team.club', FetchMode.SELECT); team { or { club(1) { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Arsenal Player']
        'an inner join, fetchMode and a block with a left join type in a junction of a page' | { Team.createCriteria().list(max: 10) { join('club', JoinType.INNER); fetchMode('club', FetchMode.SELECT); or { club(1) { eq('name', 'Arsenal') }; isNull('club') } } } || ['Arsenal First Team', 'Playerless First Team']
        'an alias made through another alias'        | { Player.createCriteria().list { join('team.club', JoinType.LEFT); select('team.club'); createAlias('team', 't'); createAlias('t.club', 'c'); or { eq('c.name', 'Arsenal'); eq('name', 'Unattached Player') } } } || ['Arsenal Player', 'Unattached Player']
        'a join type requested after the fetch mode' | { Team.createCriteria().list { join('club', JoinType.LEFT); join('club'); join('club', JoinType.INNER); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } } || ['Arsenal First Team', 'Playerless First Team']
        'a join type in the fetch argument of list'  | { Team.createCriteria().list(fetch: [club: JoinType.INNER]) { join('club', JoinType.LEFT); join('club'); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') } } } || ['Arsenal First Team', 'Playerless First Team']
    }

    void 'a criteria query fetches the #association that join requests also for the path of an alias, as on 8.0.x: #description'() {
        when:
        final List<Team> results = query.call()

        then: 'the association of each team is loaded with the query, before anything reads it'
        results.every { Hibernate.isInitialized(it."${association}") }
        results*.name.sort() == expected

        where:
        description                                       | association | query                                                                                                || expected
        'an alias with a left join, then join'            | 'players'   | { Team.createCriteria().list { createAlias('players', 'p', 1); join('players', JoinType.LEFT) } }   || ALL_TEAMS
        'join, then an alias with a left join'            | 'players'   | { Team.createCriteria().list { join('players', JoinType.LEFT); createAlias('players', 'p', 1) } }   || ALL_TEAMS
        'join, then an alias with an inner join'          | 'players'   | { Team.createCriteria().list { join('players', JoinType.LEFT); createAlias('players', 'p', 0) } }   || TEAMS_WITH_PLAYERS
        'an alias with a left join, then a fetch mode'    | 'players'   | { Team.createCriteria().list { createAlias('players', 'p', 1); join('players') } }                  || ALL_TEAMS
        'an alias with an inner join, then an inner join' | 'players'   | { Team.createCriteria().list { createAlias('players', 'p', 0); join('players', JoinType.INNER) } }  || TEAMS_WITH_PLAYERS
        'an alias of the club with a left join'           | 'club'      | { Team.createCriteria().list { createAlias('club', 'c', 1); join('club', JoinType.LEFT) } }         || ALL_TEAMS
        'an alias of the club with an inner join'         | 'club'      | { Team.createCriteria().list { createAlias('club', 'c', 0); join('club', JoinType.INNER) } }        || TEAMS_WITH_A_CLUB
    }

    void 'a criteria query that fetches the path of an alias with a right join keeps its null rows, in the list, count and the total of a page, when #description'() {
        given: 'a club without a team'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the query fetches the club that the alias joins with a right join, and has a criterion on the alias'
        final List<Team> rows = Team.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a null row for that club, every count counts it, and the club of each team is loaded with the query'
        rows.count { it == null } == 1
        rows.findAll().every { Hibernate.isInitialized(it.club) }
        Team.createCriteria().count((Closure) criteria.clone()) == rows.size()
        Team.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()

        where:
        description                                                     | criteria
        'join comes first'                                              | { join('club'); createAlias('club', 'c', 2); like('c.name', '%') }
        'the right join is requested first'                             | { join('club', JoinType.RIGHT); createAlias('club', 'c', 2); like('c.name', '%') }
        'join replaced a right join that comes first'                   | { join('club', JoinType.RIGHT); join('club'); createAlias('club', 'c', 2); like('c.name', '%') }
        'the query fetches a collection too'                            | { join('club', JoinType.RIGHT); join('club'); createAlias('club', 'c', 2); like('c.name', '%'); join('players', JoinType.LEFT) }
        'the alias comes first'                                         | { createAlias('club', 'c', 2); join('club'); like('c.name', '%') }
        'join requests a right join after an alias without a join type' | { createAlias('club', 'c'); join('club', JoinType.RIGHT); like('c.name', '%') }
        'join requests a right join after an alias with an inner join'  | { createAlias('club', 'c', 0); join('club', JoinType.RIGHT); like('c.name', '%') }
    }

    void 'a criteria query keeps the null rows of a right join that the fetch argument requests after an alias without a join type, in the list and the total of a page'() {
        given: 'a club without a team'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()
        final Closure criteria = { createAlias('club', 'c'); like('c.name', '%') }

        when: 'the alias takes the right join that the fetch argument requests, which also fetches the club'
        final List<Team> rows = Team.createCriteria().list(fetch: [club: JoinType.RIGHT], (Closure) criteria.clone())

        then: 'the list has a null row for that club, as the total of a page counts it, and the club of each team is loaded with the query'
        rows.count { it == null } == 1
        rows.findAll().every { Hibernate.isInitialized(it.club) }
        Team.createCriteria().list(max: 10, fetch: [club: JoinType.RIGHT], (Closure) criteria.clone()).totalCount == rows.size()
    }

    void 'an order of a criteria query uses the join that criteria on the association make with the join type that a fetch mode replaced: #description'() {
        when:
        final List<Team> results = query.call()

        then: 'the left join of the criteria keeps the teams without a club, and the order sorts the teams with a club by its name'
        results*.name.sort() == expected
        results*.club.findAll()*.name == clubs

        where:
        description                       | query                                                                                                                                                                                       || expected                                                                    | clubs
        'an order after the block'        | { Team.createCriteria().list { join('club', JoinType.LEFT); join('club'); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached First Team') }; order('club.name') } }                 || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team'] | ['Arsenal', 'Arsenal']
        'an order with a Query.Order'     | { Team.createCriteria().list(max: 10) { join('club', JoinType.LEFT); select('club'); or { club { eq('name', 'Chelsea') }; eq('name', 'Unattached First Team') }; order(Query.Order.desc('club.name')) } }    || ['Chelsea First Team', 'Unattached First Team']                           | ['Chelsea']
        'an order inside the block'       | { Team.createCriteria().list { join('club', JoinType.LEFT); join('club'); club { order('name', 'desc') } } }                                                                              || ALL_TEAMS                                                                   | ['Manchester United', 'Chelsea', 'Arsenal', 'Arsenal']
        'a paged order inside the block'  | { Team.createCriteria().list(max: 10) { join('club', JoinType.LEFT); select('club'); club { order('name', 'desc') } } }                                                                   || ALL_TEAMS                                                                   | ['Manchester United', 'Chelsea', 'Arsenal', 'Arsenal']
        'an order through an alias'       | { Team.createCriteria().list { join('club', JoinType.LEFT); join('club'); createAlias('club', 'c'); or { eq('c.name', 'Arsenal'); eq('name', 'Unattached First Team') }; order('c.name') } } || ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team'] | ['Arsenal', 'Arsenal']
        'the sort argument'               | { Team.createCriteria().list(max: 10, sort: 'club.name', order: 'desc') { join('club', JoinType.LEFT); select('club'); or { club { eq('name', 'Chelsea') }; eq('name', 'Unattached First Team') } } } || ['Chelsea First Team', 'Unattached First Team'] | ['Chelsea']
    }

    void 'a fetch mode that a where query requests with #method replaces a join type that it requested before'() {
        given:
        final query = Team.where {
            name ==~ '%First%'
        }.join('club', JoinType.INNER)

        expect:
        query."$method"('club').list()*.name.sort() == ALL_TEAMS

        where:
        method << ['join', 'select']
    }

    void 'a fetch mode that a criteria query requests with #method replaces a join type that it requested before'() {
        when:
        final results = Team.createCriteria().list {
            like('name', '%First%')
            join('club', JoinType.INNER)
            "$method"('club')
        }

        then:
        results*.name.sort() == ALL_TEAMS

        where:
        method << ['join', 'select']
    }

    void 'the fetch argument of a criteria query replaces a join type that the criteria requested'() {
        when:
        final results = Team.createCriteria().list(max: 10, fetch: [club: fetch]) {
            like('name', '%First%')
            join('club', JoinType.INNER)
        }

        then:
        results*.name.sort() == ALL_TEAMS

        where:
        fetch << ['lazy', 'join', JoinType.LEFT]
    }

    void '#method leaves out a team without a club when fetch requests an inner join'() {
        given:
        final query = Team.where {
            name == 'Unattached First Team'
        }

        expect:
        query."$method"(fetch: [club: JoinType.LEFT])?.name == 'Unattached First Team'
        query."$method"(fetch: [club: JoinType.INNER]) == null

        where:
        method << ['find', 'get']
    }

    void 'a dynamic finder joins an association with the join type that fetch requests'() {
        when:
        final results = Team.findAllByNameLike('%First%', [fetch: [club: fetch]])

        then:
        results*.name.sort() == expected

        where:
        fetch          || expected
        JoinType.LEFT  || ALL_TEAMS
        JoinType.INNER || TEAMS_WITH_A_CLUB
        JoinType.RIGHT || TEAMS_WITH_A_CLUB
    }

    void 'an inner join that fetch requests for a nested association joins every association on the path'() {
        when:
        final results = Player.where {
            name ==~ '%Player%'
        }.list(fetch: ['team.club': JoinType.INNER])

        then: 'the player whose team has no club is left out'
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player']

        and: 'the associations on the path are fetched'
        results.every { Hibernate.isInitialized(it.team) && Hibernate.isInitialized(it.team.club) }
    }

    void 'a where query joins a collection with the join type that fetch requests'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(fetch: [players: fetch])

        then:
        results*.name.sort() == expected

        and: 'the collection is fetched'
        results.every { Hibernate.isInitialized(it.players) }

        where:
        fetch          || expected
        'join'         || ALL_TEAMS
        JoinType.LEFT  || ALL_TEAMS
        JoinType.INNER || TEAMS_WITH_PLAYERS
        JoinType.RIGHT || TEAMS_WITH_PLAYERS
    }

    void 'a join type requested for a collection with the join method fetches the collection'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.join('players', joinType).list()

        then:
        results*.name.sort() == TEAMS_WITH_PLAYERS
        results.every { Hibernate.isInitialized(it.players) }

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'a join type requested for a collection applies to the total count and to count'() {
        given:
        final query = Team.where {
            name ==~ '%First%'
        }

        when:
        final results = query.list(max: 2, fetch: [players: joinType])

        then:
        results.size() == 2
        results.totalCount == 4
        results.every { Hibernate.isInitialized(it.players) }
        query.join('players', joinType).count() == 4

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'a join type requested for a collection fetches the collection when the query is sorted by it'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(fetch: [players: joinType], sort: 'players.name')

        then:
        results*.name == TEAMS_WITH_PLAYERS
        results.every { Hibernate.isInitialized(it.players) }

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'an inner join requested for an association of a collection fetches the collection with all of its elements'() {
        given: 'a team with a player that has no contract'
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.where {
            name ==~ '%Team%'
        }.list(fetch: ['players.contract': JoinType.INNER])
        final squad = results.find { it.name == 'Squad Team' }

        then: 'the team without players is left out'
        results*.name.sort() == (TEAMS_WITH_PLAYERS + 'Squad Team').sort()

        and: 'the inner join does not leave the player without a contract out of the fetched collection'
        Hibernate.isInitialized(squad.players)
        squad.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']
    }

    void 'a join type requested for an association of a collection returns and counts each instance once'() {
        given: 'a team with two players that have a contract'
        saveTeamWithAPlayerWithoutContract()
        final query = Team.where {
            name ==~ '%Team%'
        }

        when:
        final results = query.list(max: 10, fetch: ['players.contract': joinType])

        then:
        results*.name.sort() == (TEAMS_WITH_PLAYERS + 'Squad Team').sort()
        results.totalCount == 5
        query.join('players.contract', joinType).count() == 5

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'an inner join requested for an association of a collection of an association counts each instance once'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final query = Player.where {
            name ==~ '%Player%'
        }.join('team.players.contract', JoinType.INNER)

        expect: 'every player is in a team that has a player with a contract'
        query.list().size() == 7
        query.count() == 7
    }

    void 'an inner join requested for a collection and for an association of that collection applies to both'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.where {
            name ==~ '%Team%'
        }.list(fetch: [players: JoinType.INNER, 'players.contract': JoinType.INNER])
        final squad = results.find { it.name == 'Squad Team' }

        then:
        results*.name.sort() == (TEAMS_WITH_PLAYERS + 'Squad Team').sort()

        and: 'the collection is fetched, with the player that has no contract'
        Hibernate.isInitialized(squad.players)
        squad.players.size() == 3
    }

    void 'a fetch requested for a collection is kept when an inner join is requested for an association of the collection'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.where {
            name == 'Squad Team'
        }.list(fetch: [players: 'join', 'players.contract': JoinType.INNER])

        then: 'the collection is fetched, with the player that has no contract'
        results*.name == ['Squad Team']
        Hibernate.isInitialized(results.first().players)
        results.first().players.size() == 3
    }

    void 'a join type that fetch requests is used for the join that the criteria of the query make'() {
        given:
        final query = Team.where {
            club.name == 'Chelsea' || name == 'Unattached First Team'
        }

        when:
        final results = query.list(fetch: [club: fetch], sort: 'club.name', max: 10)

        then:
        results*.name.sort() == expected
        results.totalCount == expected.size()

        where:
        fetch          || expected
        JoinType.INNER || ['Chelsea First Team']
        JoinType.LEFT  || ['Chelsea First Team', 'Unattached First Team']
    }

    void 'an inner join that fetch requests is used for the join that a projection of the query makes'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.property('club.name').list(fetch: [club: fetch])

        then:
        results.contains(null) == containsNull

        and: 'the name of the club of each team that has one'
        results.findAll { it != null }.sort() == ['Arsenal', 'Arsenal', 'Chelsea', 'Manchester United']

        where:
        fetch          || containsNull
        JoinType.LEFT  || true
        JoinType.INNER || false
    }

    void 'a join type requested for a nested association is used for the join that the criteria of the query make'() {
        given:
        final query = Player.where {
            team.club.name == 'Arsenal' || name == 'Unattached Player'
        }

        expect:
        query.list(fetch: ['team.club': joinType])*.name.sort() == expected
        query.join('team.club', joinType).list()*.name.sort() == expected

        where:
        joinType       || expected
        JoinType.INNER || ['Arsenal Player']
        JoinType.LEFT  || ['Arsenal Player', 'Unattached Player']
    }

    void 'a join type requested for an association is not used for a nested association of the same name'() {
        when:
        final results = Player.where {
            team.club.name == 'Arsenal' || name == 'Unattached Player'
        }.join('club', JoinType.LEFT).list()

        then:
        results*.name == ['Arsenal Player']
    }

    void 'a join type requested for a collection at the end of a path fetches the collection'() {
        when:
        final results = Player.where {
            name ==~ '%Player%'
        }.list(fetch: ['team.players': joinType])

        then:
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']
        results.every { Hibernate.isInitialized(it.team) && Hibernate.isInitialized(it.team.players) }

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'an inner join requested for an association and for a collection applies to both'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(fetch: [club: JoinType.INNER, players: JoinType.INNER])

        then:
        results*.name.sort() == ['Arsenal First Team', 'Chelsea First Team', 'MU First Team']
        results.every { Hibernate.isInitialized(it.club) && Hibernate.isInitialized(it.players) }
    }

    void 'an inner join requested by a subquery applies to the subquery'() {
        given:
        final teamsWithAClub = Team.where {
            name ==~ '%First%'
        }.join('club', JoinType.INNER).id()

        when:
        final results = new DetachedCriteria(Team).inList('id', teamsWithAClub).list()

        then:
        results*.name.sort() == TEAMS_WITH_A_CLUB
    }

    void 'a subquery can have criteria on an association that it requests a join type for'() {
        given:
        final arsenalPlayers = Player.where {
            team {
                club {
                    name == 'Arsenal'
                }
            }
        }.join('team.club', joinType).id()

        when:
        final results = new DetachedCriteria(Player).inList('id', arsenalPlayers).list()

        then:
        results*.name == ['Arsenal Player']

        where:
        joinType << [JoinType.LEFT, JoinType.INNER, JoinType.RIGHT]
    }

    void 'a subquery applies a requested inner join to the associations that its criteria do not join'() {
        given:
        final playersOfATeamWithAClub = Player.where {
            team {
                name ==~ '%First%'
            }
        }.join('team.club', JoinType.INNER).id()

        when:
        final results = new DetachedCriteria(Player).inList('id', playersOfATeamWithAClub).list()

        then: 'the player whose team has no club is left out'
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player']
    }

    void 'a criteria query can embed a subquery that has criteria on an association that it requests a join type for'() {
        given:
        final arsenalPlayers = Player.where {
            team {
                club {
                    name == 'Arsenal'
                }
            }
        }.join('team.club', JoinType.INNER).id()

        when:
        final results = Player.createCriteria().list {
            inList('id', arsenalPlayers)
        }

        then:
        results*.name == ['Arsenal Player']
    }

    void 'an inner join that fetch requests applies to a projection'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.property('name').list(fetch: [club: JoinType.INNER])

        then:
        results.sort() == TEAMS_WITH_A_CLUB
    }

    void 'a criteria query joins an association with the join type that join requests'() {
        when:
        final results = Team.createCriteria().list {
            like('name', '%First%')
            join('club', joinType)
        }

        then:
        results*.name.sort() == expected

        and: 'the association is fetched'
        results.findAll { it.club != null }.every { Hibernate.isInitialized(it.club) }

        where:
        joinType       || expected
        JoinType.LEFT  || ALL_TEAMS
        JoinType.INNER || TEAMS_WITH_A_CLUB
        JoinType.RIGHT || TEAMS_WITH_A_CLUB
    }

    void 'count and get apply an inner join that a criteria query requests'() {
        when:
        final count = Team.createCriteria().count {
            like('name', '%First%')
            join('club', JoinType.INNER)
        }
        final team = Team.createCriteria().get {
            eq('name', 'Unattached First Team')
            join('club', JoinType.INNER)
        }

        then:
        count == 4
        team == null
    }

    void 'a criteria query joins an association with the join type that the fetch argument requests'() {
        when:
        final results = Team.createCriteria().list(fetch: [club: joinType]) {
            like('name', '%First%')
        }

        then:
        results*.name.sort() == expected

        and: 'the association is fetched'
        results.findAll { it.club != null }.every { Hibernate.isInitialized(it.club) }

        where:
        joinType       || expected
        JoinType.LEFT  || ALL_TEAMS
        JoinType.INNER || TEAMS_WITH_A_CLUB
        JoinType.RIGHT || TEAMS_WITH_A_CLUB
    }

    void 'the total count of a paged criteria query counts the rows of an inner join that fetch requests'() {
        when:
        final results = Team.createCriteria().list(max: 2, fetch: [club: JoinType.INNER]) {
            like('name', '%First%')
        }

        then:
        results.size() == 2
        results.totalCount == 4
    }

    void 'a criteria query with an inner join that fetch requests returns the same rows with a sort'() {
        when:
        final results = Team.createCriteria().list(sort: 'club.name', fetch: [club: JoinType.INNER]) {
            like('name', '%First%')
        }

        then:
        results*.name.sort() == TEAMS_WITH_A_CLUB
    }

    void 'a criteria query ordered by an association applies the join type that #description for the association'() {
        when:
        final List<Team> results = query.call()

        then: 'the order does not bring back the team without a club'
        results*.name.sort() == TEAMS_WITH_A_CLUB
        results*.club*.name == ['Arsenal', 'Arsenal', 'Chelsea', 'Manchester United']

        where:
        description                           | query
        'join requests before the order'      | { Team.createCriteria().list { like('name', '%First%'); join('club', JoinType.INNER); order('club.name') } }
        'join requests after the order'       | { Team.createCriteria().list { like('name', '%First%'); order('club.name'); join('club', JoinType.INNER) } }
        'join requests with a right join'     | { Team.createCriteria().list { like('name', '%First%'); join('club', JoinType.RIGHT); order('club.name') } }
        'the fetch argument requests'         | { Team.createCriteria().list(fetch: [club: JoinType.INNER]) { like('name', '%First%'); order('club.name') } }
        'join requests in a paged list'       | { Team.createCriteria().list(max: 10) { like('name', '%First%'); join('club', JoinType.INNER); order('club.name') } }
    }

    void 'the total count and get of a criteria query ordered by an association apply an inner join that it requests'() {
        when:
        final results = Team.createCriteria().list(max: 2) {
            like('name', '%First%')
            join('club', JoinType.INNER)
            order('club.name')
        }
        final unattached = Team.createCriteria().get {
            eq('name', 'Unattached First Team')
            join('club', JoinType.INNER)
            order('club.name')
        }

        then:
        results.size() == 2
        results.totalCount == 4
        unattached == null
    }

    void 'a criteria query ordered by a nested association applies an inner join that it requests #description'() {
        when:
        final results = Player.createCriteria().list(criteria)

        then:
        results*.name == ['Arsenal Player', 'Chelsea Player', 'MU Player']

        where:
        description                              | criteria
        'for the path'                           | { join('team.club', JoinType.INNER); order('team.club.name') }
        'for the path, after the order'          | { order('team.club.name'); join('team.club', JoinType.INNER) }
        'inside the criteria of the association' | { team { join('club', JoinType.INNER); order('club.name') } }
    }

    void 'a criteria query joins a collection with the join type that join requests'() {
        when:
        final results = Team.createCriteria().list {
            like('name', '%First%')
            join('players', joinType)
        }
        final count = Team.createCriteria().count {
            like('name', '%First%')
            join('players', joinType)
        }

        then:
        results*.name.sort() == expected
        count == expected.size()

        and: 'the collection is fetched'
        results.every { Hibernate.isInitialized(it.players) }

        where:
        joinType       || expected
        JoinType.LEFT  || ALL_TEAMS
        JoinType.INNER || TEAMS_WITH_PLAYERS
        JoinType.RIGHT || TEAMS_WITH_PLAYERS
    }

    void 'a criteria query joins a collection with the join type that the fetch argument requests'() {
        when:
        final results = Team.createCriteria().list(max: 2, fetch: [players: joinType]) {
            like('name', '%First%')
        }

        then:
        results.size() == 2
        results.totalCount == expectedTotal

        and: 'the collection is fetched'
        results.every { Hibernate.isInitialized(it.players) }

        where:
        joinType       || expectedTotal
        JoinType.LEFT  || 5
        JoinType.INNER || 4
        JoinType.RIGHT || 4
    }

    void 'an inner join that a criteria query requests for a nested association joins every association on the path'() {
        when:
        final results = Player.createCriteria().list {
            join('team.club', JoinType.INNER)
        }

        then: 'the player whose team has no club is left out'
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player']

        and: 'the associations on the path are fetched'
        results.every { Hibernate.isInitialized(it.team) && Hibernate.isInitialized(it.team.club) }
    }

    void 'a fetch that a criteria query requests for a collection is kept when it requests an inner join for an association of the collection'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.createCriteria().list {
            like('name', '%Team%')
            join('players')
            join('players.contract', JoinType.INNER)
        }
        final squad = results.find { it.name == 'Squad Team' }

        then: 'the collection is fetched, with the player that has no contract'
        Hibernate.isInitialized(squad.players)
        squad.players.size() == 3
    }

    void 'an inner join that a criteria query requests for an association of a collection fetches the collection with all of its elements'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.createCriteria().list {
            like('name', '%Team%')
            join('players.contract', JoinType.INNER)
        }
        final count = Team.createCriteria().count {
            like('name', '%Team%')
            join('players.contract', JoinType.INNER)
        }
        final paged = Team.createCriteria().list(max: 10, fetch: ['players.contract': JoinType.INNER]) {
            like('name', '%Team%')
        }
        final squad = results.find { it.name == 'Squad Team' }

        then: 'each team is counted once'
        results*.name.sort() == (TEAMS_WITH_PLAYERS + 'Squad Team').sort()
        count == 5
        paged.totalCount == 5

        and: 'returned once'
        results.size() == 5
        paged.size() == 5

        and: 'the inner join does not leave the player without a contract out of the fetched collection'
        Hibernate.isInitialized(squad.players)
        squad.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']
    }

    void 'an association that a criteria query joins through an alias keeps its join when join requests a join type'() {
        when:
        final results = Player.createCriteria().list {
            createAlias('team', 't')
            createAlias('t.club', 'c')
            like('c.name', '%e%')
            join('team.club', JoinType.INNER)
        }

        then:
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player']
    }

    void 'an association that a criteria query has criteria on keeps its join when join requests a join type'() {
        when:
        final results = Team.createCriteria().list {
            join('club', JoinType.INNER)
            club {
                like('name', '%e%')
            }
        }

        then:
        results*.name.sort() == TEAMS_WITH_A_CLUB
    }

    void '#api applies the #joinType join that the fetch argument requests to a sort by the association'() {
        when:
        final List<Team> results = query.call(joinType)

        then: 'the join type decides whether the team without a club is listed, and the query fetches the clubs'
        results*.name.sort() == expected
        results.findAll { it.club != null }.every { Hibernate.isInitialized(it.club) }
        results*.club.findAll { it != null }*.name == ['Arsenal', 'Arsenal', 'Chelsea', 'Manchester United']

        where:
        api            | joinType       | query                                                                                  || expected
        'list'         | JoinType.INNER | { JoinType type -> Team.list(sort: 'club.name', fetch: [club: type]) }                 || TEAMS_WITH_A_CLUB
        'list'         | JoinType.LEFT  | { JoinType type -> Team.list(sort: 'club.name', fetch: [club: type]) }                 || ALL_TEAMS
        'a paged list' | JoinType.INNER | { JoinType type -> Team.list(sort: 'club.name', max: 10, fetch: [club: type]) }        || TEAMS_WITH_A_CLUB
        'a paged list' | JoinType.LEFT  | { JoinType type -> Team.list(sort: 'club.name', max: 10, fetch: [club: type]) }        || ALL_TEAMS
    }

    void '#api sorted by a property of the class does not find an instance without an association when the fetch argument requests an inner join of it'() {
        expect: 'a left join finds the team without a club, and the inner join leaves it out'
        [query.call(JoinType.LEFT)].flatten()*.name == ['Unattached First Team']
        query.call(JoinType.INNER) == withInnerJoin

        where:
        api               | query                                                                                                        || withInnerJoin
        'findAllWhere'    | { JoinType type -> Team.findAllWhere([name: 'Unattached First Team'], [sort: 'name', fetch: [club: type]]) } || []
        'findWhere'       | { JoinType type -> Team.findWhere([name: 'Unattached First Team'], [sort: 'name', fetch: [club: type]]) }    || null
        'find by example' | { JoinType type -> Team.find(new Team(name: 'Unattached First Team'), [sort: 'name', fetch: [club: type]]) } || null
    }

    void '#api applies an inner join that the fetch argument requests for #path without a sort'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        expect: 'each team once, also when the fetched collection holds several players of the team'
        query.call()*.name.sort() == expected

        where:
        api                  | path               | query                                                                                         || expected
        'findAll by example' | 'club'             | { Team.findAll(new Team(name: 'Unattached First Team'), [fetch: [club: JoinType.INNER]]) }   || []
        'list'               | 'club'             | { Team.list(fetch: [club: JoinType.INNER]) }                                                 || TEAMS_WITH_A_CLUB + 'Squad Team'
        'findAllWhere'       | 'players'          | { Team.findAllWhere([name: 'Playerless First Team'], [fetch: [players: JoinType.INNER]]) }   || []
        'list'               | 'players'          | { Team.list(fetch: [players: JoinType.INNER]) }                                              || (TEAMS_WITH_PLAYERS + 'Squad Team').sort()
        'list'               | 'players.contract' | { Team.list(fetch: ['players.contract': JoinType.INNER]) }                                   || (TEAMS_WITH_PLAYERS + 'Squad Team').sort()
    }

    void 'the total count of a paged list counts the instances that an inner join the fetch argument requests leaves'() {
        when:
        final results = Team.list(max: 2, fetch: [club: JoinType.INNER])

        then:
        results.size() == 2
        results.totalCount == TEAMS_WITH_A_CLUB.size()
    }

    void 'a #description of a criteria query that requests a join of a collection counts each team once'() {
        given: 'a team with three players'
        saveTeamWithAPlayerWithoutContract()

        expect: 'as on 8.0.x and with Hibernate 5: a count of a property counts the teams, which a join of the collection would repeat'
        new ArrayList(query.call()) == expected

        where:
        description                                          | query                                                                                                           || expected
        'count of a property with a left join'               | { Team.createCriteria().list { join('players', JoinType.LEFT); projections { count('name') } } }                 || [6L]
        'count of a property with a fetch mode'              | { Team.createCriteria().list { join('players'); projections { count('name') } } }                               || [6L]
        'count of a property with the fetch argument'        | { Team.createCriteria().list(fetch: [players: 'join']) { projections { count('name') } } }                       || [6L]
        'count of a property with an inner join'             | { Team.createCriteria().list { join('players', JoinType.INNER); projections { count('name') } } }                || [5L]
        'count of an association with a left join'           | { Team.createCriteria().list { join('players', JoinType.LEFT); projections { count('club') } } }                 || [5L]
        'distinct count of a property with a left join'      | { Team.createCriteria().list { join('players', JoinType.LEFT); projections { countDistinct('name') } } }         || [6L]
        'row count and count of a property with a left join' | { Team.createCriteria().list { join('players', JoinType.LEFT); projections { rowCount(); count('name') } } }     || [[6L, 6L]]
        'row count with a left join'                         | { Team.createCriteria().list { join('players', JoinType.LEFT); projections { rowCount() } } }                    || [6L]
    }

    void '#api of an association through another association is a fetch mode, and the query returns its players'() {
        expect: 'as with Hibernate 5, and as for an association of the queried class'
        query.call()*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']

        where:
        api                                              | query
        'select of a criteria query'                     | { Player.createCriteria().list { select('team.club') } }
        'select of a where query'                        | { Player.where { name ==~ '%Player' }.select('team.club').list() }
        'select in the fetch argument of a where query'  | { Player.where { name ==~ '%Player' }.list(fetch: ['team.club': 'select']) }
        'lazy in the fetch argument of a dynamic finder' | { Player.findAllByNameLike('%Player', [fetch: ['team.club': 'lazy']]) }
    }

    void '#api with #path is not a fetch mode, and the query selects it as on 8.0.x'() {
        given: 'a book with an author, and one whose component has none'
        final king = new AssociationSortAuthor(name: 'King').save(failOnError: true)
        new AssociationSortBook(title: 'It', details: new AssociationSortBookDetails(isbn: '1', author: king)).save(failOnError: true)
        new AssociationSortBook(title: 'Anonymous', details: new AssociationSortBookDetails(isbn: '3')).save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'an embedded component is not an association, and a path that ends with a dot does not name one'
        query.call() == expected

        where:
        api                                              | path              | query                                                                                                      || expected
        'select of a criteria query'                     | 'details'         | { AssociationSortBook.createCriteria().list { select('details') }*.isbn.sort() }                           || ['1', '3']
        'select of a where query'                        | 'details'         | { AssociationSortBook.where { title ==~ '%' }.select('details').list()*.isbn.sort() }                      || ['1', '3']
        'select in the fetch argument of a where query'  | 'details'         | { AssociationSortBook.where { title ==~ '%' }.list(fetch: [details: 'select'])*.isbn.sort() }              || ['1', '3']
        'lazy in the fetch argument of a dynamic finder' | 'details'         | { AssociationSortBook.findAllByTitleLike('%', [fetch: [details: 'lazy']])*.isbn.sort() }                   || ['1', '3']
        'select of a criteria query'                     | 'details.author'  | { AssociationSortBook.createCriteria().list { select('details.author') }*.name }                           || ['King']
        'select of a where query'                        | 'details.author'  | { AssociationSortBook.where { title ==~ '%' }.select('details.author').list()*.name }                      || ['King']
        'select of a criteria query'                     | 'team.'           | { Player.createCriteria().list { select('team.') }*.name.sort() }                                          || TEAMS_WITH_PLAYERS
        'select of a where query'                        | 'team.'           | { Player.where { name ==~ '%Player' }.select('team.').list()*.name.sort() }                                || TEAMS_WITH_PLAYERS
    }

    void 'select inside an association block is not a fetch mode, and the query selects as on 8.0.x: #description'() {
        expect: 'the fetch mode is for a path of the queried class; inside a block, select projects the property as it did'
        query.call() == expected

        where:
        description                                    | query                                                                                                      || expected
        'a property of the queried class'              | { Team.createCriteria().list { players { select('club') } }*.name.sort() }                                 || ['Arsenal', 'Chelsea', 'Manchester United']
        'a property of the queried class with a match' | { Team.createCriteria().list { players { eq('name', 'Arsenal Player'); select('club') } }*.name }          || ['Arsenal']
        'a property of the class of a nested block'    | { Player.createCriteria().list { team { players { select('team') } } }*.name.sort() }                      || TEAMS_WITH_PLAYERS
    }

    void 'list rejects the fetch mode #mode for #path, as without an association before it on the path'() {
        when:
        Player.list(fetch: [(path): mode])

        then:
        thrown(IllegalArgumentException)

        where:
        path          | mode
        'team.bogus'  | 'join'
        'team.name'   | 'join'
        'bogus'       | 'join'
        'team.'       | 'join'
        'team.club.'  | 'join'
        'team.club.'  | 'eager'
    }

    void 'list rejects an invalid fetch mode in #fetch, also next to a fetch or a join type that it runs as a criteria query'() {
        when:
        entity.list(sort: 'name', fetch: fetch)

        then: 'as for the invalid fetch mode alone'
        thrown(IllegalArgumentException)

        where:
        entity               | fetch
        Player               | ['team.club': 'join', 'team.': 'join']
        Player               | ['team.': 'join', 'team.club': 'join']
        Player               | ['team.club': 'join', bogus: 'join']
        RequestedJoinBagTeam | [members: 'join', bogus: 'join']
        RequestedJoinBagTeam | [bogus: 'join', members: 'join']
        Team                 | [club: JoinType.LEFT, bogus: 'join']
        Team                 | [bogus: 'eager', club: JoinType.INNER]
        Player               | [team: JoinType.LEFT, 'team.club.': 'join']
    }

    void 'a join type requested for a property that is not an association is ignored'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(fetch: [name: JoinType.INNER])

        then:
        results*.name.sort() == ALL_TEAMS
    }

    void 'a join type requested for a path that ends with a dot is ignored by #api, as on 8.0.x'() {
        expect: 'such a path names no association, so the teams without a club or without players are kept'
        query.call() == expected

        where:
        api                    | query                                                                                                     || expected
        'a where query'        | { Team.where { name ==~ '%First%' }.join('players.', JoinType.INNER).list()*.name.sort() }                || ALL_TEAMS
        'the count of a query' | { Team.where { name ==~ '%First%' }.join('players.', JoinType.INNER).count() }                            || ALL_TEAMS.size()
        'updateAll'            | { Team.where { name ==~ '%First%' }.join('club.', JoinType.INNER).updateAll(name: 'Updated First Team') } || ALL_TEAMS.size()
    }

    void 'a right join requested for a path that ends with a dot leaves a fetched collection to the query'() {
        given: 'the statements of the query without the right join'
        sqlCapture.statements.clear()
        new DetachedCriteria(Team).list(fetch: [players: 'join'])
        final statements = sqlCapture.statements.size()
        manager.session.clear()
        sqlCapture.statements.clear()

        when:
        final results = new DetachedCriteria(Team).join('club.', JoinType.RIGHT).list(fetch: [players: 'join'])

        then: 'there is no right join, so the query fetches the players itself and does not load them afterwards, as on 8.0.x'
        results*.name.sort() == ALL_TEAMS
        sqlCapture.statements.size() == statements
        results.every { Hibernate.isInitialized(it.players) }
    }

    void 'the total of a paged detached criteria with a root alias is counted with that alias: #description'() {
        when:
        final results = query.call()

        then:
        results.totalCount == total

        where:
        description                                  | query                                                                                                              || total
        'an inner join of a collection'              | { new DetachedCriteria(Team, 't').join('players', JoinType.INNER).list(max: 2) }                                   || 4
        'an inner join of a path through collection' | { new DetachedCriteria(Team, 't').join('players.contract', JoinType.INNER).list(max: 2) }                          || 4
        'an inner join of an association'            | { new DetachedCriteria(Team, 't').join('club', JoinType.INNER).list(max: 2) }                                      || 4
        'an alias that ends like one of a subquery'  | { new DetachedCriteria(Team, 't_sub').join('players', JoinType.INNER).list(max: 2) }                               || 4
        'an alias that a subquery used to have'      | { new DetachedCriteria(Team, 'join_subquery').join('players', JoinType.INNER).list(max: 2) }                       || 4
        'an alias of a join that a subquery had'     | { new DetachedCriteria(Team, 'join_subquery0').join('players', JoinType.INNER).list(max: 2) }                      || 4
    }

    /**
     * A left join requested for a collection that the query has criteria on:
     *
     * <pre>
     * | criteria on the collection | another collection fetched | squads returned                   | fetched collection            |
     * |----------------------------|----------------------------|-----------------------------------|-------------------------------|
     * | need a value               | none                       | those with a matching element     | none                          |
     * | need a value               | of the same class          | those with a matching element     | holds its own elements        |
     * | need a value               | of another class           | those with a matching element     | holds its own elements        |
     * | accept a missing element   | none                       | also those without an element     | none                          |
     * | accept a missing element   | of the same class          | also those without an element     | holds its own elements        |
     * </pre>
     */
    void 'find with a left join of a collection that criteria use returns the instance and loads the collection that it fetches'() {
        given:
        saveSquads()

        when:
        final squad = AssociationJoinTypeSquad.where { players { kind == null } }.join('players', JoinType.LEFT).join('reserves').find()

        then:
        squad.name == 'Bench'
        Hibernate.isInitialized(squad.reserves)
        squad.reserves*.name == ['Bench reserve']
    }

    void 'a paged list with a left join of a collection that criteria use counts the instance without an element'() {
        given:
        saveSquads()

        when:
        final results = AssociationJoinTypeSquad.where { players { kind == null } }.join('players', JoinType.LEFT).join('reserves').list(max: 10)

        then:
        results*.name == ['Bench']
        results.totalCount == 1
        Hibernate.isInitialized(results.first().reserves)
    }

    void 'a left join of a collection that criteria use loads a collection fetched through a map after the query'() {
        given:
        saveSquads()

        when:
        final results = AssociationJoinTypeSquad.where { players { kind == 'Regular' } }.list(fetch: [players: JoinType.LEFT, 'prizes.ribbons': JoinType.LEFT])

        then:
        results*.name == ['Full']
        Hibernate.isInitialized(results.first().prizes)
        Hibernate.isInitialized(results.first().prizes['main'].ribbons)
        results.first().prizes['main'].ribbons*.name == ['Blue']
    }

    void 'a projection with a left join of a collection that criteria use returns its values'() {
        given:
        saveSquads()

        when:
        final names = AssociationJoinTypeSquad.where { players { kind == null } }.join('players', JoinType.LEFT).join('reserves').property('name').list()

        then:
        names == ['Bench']
    }

    protected void saveSquads() {
        final full = new AssociationJoinTypeSquad(name: 'Full').save(failOnError: true)
        new AssociationJoinTypeSquadMember(name: 'Regular', kind: 'Regular', squad: full).save(failOnError: true)
        final reserve = new AssociationJoinTypeSquadMember(name: 'Reserve', kind: 'Reserve', reserveSquad: full).save(failOnError: true)
        new AssociationJoinTypeMedal(name: 'Gold', member: reserve).save(failOnError: true)
        new AssociationJoinTypeTrophy(name: 'Cup', squad: full).save(failOnError: true)
        final prize = new AssociationJoinTypePrize(name: 'Prize').save(failOnError: true)
        new AssociationJoinTypeRibbon(name: 'Blue', prize: prize).save(failOnError: true)
        full.prizes = [main: prize]
        full.save(failOnError: true)
        final bench = new AssociationJoinTypeSquad(name: 'Bench').save(failOnError: true)
        new AssociationJoinTypeSquadMember(name: 'Bench reserve', kind: 'Reserve', reserveSquad: bench).save(failOnError: true, flush: true)
        manager.session.clear()
    }
}

@Entity
class AssociationJoinTypeMedal {
    String name
    static belongsTo = [member: AssociationJoinTypeSquadMember]
}

@Entity
class AssociationJoinTypePrize {
    String name
    static hasMany = [ribbons: AssociationJoinTypeRibbon]
}

@Entity
class AssociationJoinTypeRibbon {
    String name
    static belongsTo = [prize: AssociationJoinTypePrize]
}

@Entity
class AssociationJoinTypeSquad {
    String name
    Map<String, AssociationJoinTypePrize> prizes
    static hasMany = [players: AssociationJoinTypeSquadMember, reserves: AssociationJoinTypeSquadMember, trophies: AssociationJoinTypeTrophy, prizes: AssociationJoinTypePrize]
    static mappedBy = [players: 'squad', reserves: 'reserveSquad']

    static constraints = {
        prizes nullable: true
    }
}

@Entity
class AssociationJoinTypeSquadMember {
    String name
    String kind
    AssociationJoinTypeSquad squad
    AssociationJoinTypeSquad reserveSquad
    static hasMany = [medals: AssociationJoinTypeMedal]

    static constraints = {
        kind nullable: true
        squad nullable: true
        reserveSquad nullable: true
    }
}

@Entity
class AssociationJoinTypeTrophy {
    String name
    static belongsTo = [squad: AssociationJoinTypeSquad]
}

@Entity
class AssociationJoinTypeShelf {
    String name
    static hasMany = [tags: AssociationJoinTypeTag]
}

@Entity
class AssociationJoinTypeTag {
    String name
}

@Entity
class AssociationJoinTypeFace {
    String name
    AssociationJoinTypeNose nose

    static constraints = {
        nose nullable: true
    }
}

@Entity
class AssociationJoinTypeNose {
    boolean freckles
    static belongsTo = [face: AssociationJoinTypeFace]
}

@Entity
class AssociationJoinTypePost {
    String title
    static hasMany = [tags: String]
}

@Entity
class AssociationJoinTypeAuthor {
    String name
    static hasMany = [books: AssociationJoinTypeBook]
}

@Entity
class AssociationJoinTypeBook {
    String title
    AssociationJoinTypeAuthor author

    static constraints = {
        author nullable: true
    }
}

@Entity
class RequestedJoinBagTeam {
    String name
    Collection<RequestedJoinBagMember> members
    static hasMany = [members: RequestedJoinBagMember, trophies: RequestedJoinBagTrophy]
}

@Entity
class RequestedJoinNestedBagOwner {
    String name
    Collection<RequestedJoinNestedBagChild> children
    static hasMany = [children: RequestedJoinNestedBagChild]
}

@Entity
class RequestedJoinNestedBagChild {
    String name
    Collection<RequestedJoinNestedBagLeaf> leaves
    static belongsTo = [owner: RequestedJoinNestedBagOwner]
    static hasMany = [leaves: RequestedJoinNestedBagLeaf]
}

@Entity
class RequestedJoinNestedBagLeaf {
    String name
    static belongsTo = [child: RequestedJoinNestedBagChild]
}

@Entity
class RequestedJoinCompositeItem implements Serializable {
    String code
    String region
    String label
    RequestedJoinCompositeTag favorite
    static hasMany = [tags: RequestedJoinCompositeTag]

    static mapping = {
        id composite: ['code', 'region']
    }

    static constraints = {
        label nullable: true
        favorite nullable: true
    }
}

@Entity
class RequestedJoinCompositeTag {
    String name
}

@Entity
class RequestedJoinBagMember {
    String name
    static belongsTo = [team: RequestedJoinBagTeam]
}

@Entity
class RequestedJoinBagTrophy {
    String name
    static belongsTo = [team: RequestedJoinBagTeam]
}

@Entity
class AssociationJoinTypeCategory {
    String name
    AssociationJoinTypeCategory parent

    static constraints = {
        parent nullable: true
    }
}

@Entity
class RequestedJoinSortedTeam {
    String name
    Club club

    static mapping = {
        sort 'name'
    }
}

@Entity
class RequestedJoinTwoBagTeam {
    String name
    Club club
    Collection<RequestedJoinTwoBagMember> members
    Collection<RequestedJoinTwoBagCoach> coaches
    static hasMany = [members: RequestedJoinTwoBagMember, coaches: RequestedJoinTwoBagCoach]

    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinTwoBagMember {
    String name
    static belongsTo = [team: RequestedJoinTwoBagTeam]
}

@Entity
class RequestedJoinTwoBagCoach {
    String name
    static belongsTo = [team: RequestedJoinTwoBagTeam]
}

@Entity
class RequestedJoinTreeNode {
    String name
    RequestedJoinTreeNode parent
    Collection<RequestedJoinTreeNode> children
    static hasMany = [children: RequestedJoinTreeNode]
    static mappedBy = [children: 'parent']

    static constraints = {
        parent nullable: true
    }
}

@Entity
class RequestedJoinTreeOwner {
    String name
    RequestedJoinTreeNode node
}

@Entity
class RequestedJoinSerialTeam implements Serializable {
    String name
    Collection<RequestedJoinSerialMember> members
    static hasMany = [members: RequestedJoinSerialMember]
}

@Entity
class RequestedJoinSerialMember implements Serializable {
    String name
    static belongsTo = [team: RequestedJoinSerialTeam]
}
