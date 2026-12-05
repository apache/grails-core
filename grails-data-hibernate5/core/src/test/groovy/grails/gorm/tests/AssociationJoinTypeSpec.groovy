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
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.datastore.mapping.query.Query
import org.grails.orm.hibernate.cfg.GrailsHibernateUtil
import org.grails.orm.hibernate.query.PagedResultList as HibernatePagedResultList
import org.hibernate.FetchMode
import org.hibernate.Hibernate
import org.hibernate.QueryException
import org.hibernate.ScrollableResults
import org.hibernate.criterion.CriteriaSpecification
import org.hibernate.criterion.Restrictions
import org.hibernate.loader.MultipleBagFetchException
import org.hibernate.resource.jdbc.spi.StatementInspector
import org.springframework.core.convert.ConversionFailedException
import spock.lang.IgnoreIf
import spock.lang.Requires
import spock.lang.Shared

import jakarta.persistence.criteria.JoinType

/**
 * The join types that a query requests for its associations.
 *
 * <p>The features that this specification shares with the Hibernate 7 specification of the same name, and the features
 * of the Hibernate 7 specification that it mirrors, have the same names, entities, data, calls and rows. The value of
 * each mirrored row is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7 specification
 * asserts gives that value in a comment or a column. A call that fails is observed as the simple name of its exception
 * and the first sentence of its message, and the conditions of a feature whose rows fail in some and return in others
 * are observed together, as a list for each row. The mirrored features run only with the setting of the Hibernate 7
 * specification, not in {@link AssociationJoinTypeLeftJoinSortSpec}. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the base specification is the one of the Hibernate 5 TCK manager, without the identity generator and the
 *     proxy factory that the Hibernate 7 TCK manager configures for every entity</li>
 *     <li>the book with an embedded component whose author is an association is
 *     {@link AssociationJoinTypeEmbeddedBook}, with {@link AssociationJoinTypeEmbeddedBookDetails} and
 *     {@link AssociationJoinTypeEmbeddedAuthor}, since {@code AssociationSortBook} and {@code AssociationSortAuthor}
 *     of the Hibernate 5 module have another shape than those of the Hibernate 7 module; the statement inspector is
 *     {@link AssociationJoinTypeSqlCapture} for the same reason</li>
 *     <li>{@code HibernatePagedResultList} is the name under which the specification imports the paged result list of the
 *     Hibernate 5 module, {@code org.grails.orm.hibernate.query.PagedResultList}, whose Hibernate 7 counterpart has
 *     that name</li>
 *     <li>the cursor of a criteria query returns each row as an array in Hibernate 5, so the features that read a cursor
 *     take the first value of each row, with {@code ScrollableResults.get(0)}</li>
 * </ul>
 */
class AssociationJoinTypeSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private static final List<String> TEAMS_WITH_A_CLUB = ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Playerless First Team']
    private static final List<String> TEAMS_WITH_PLAYERS = ['Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Unattached First Team']
    private static final List<String> ALL_TEAMS = (TEAMS_WITH_A_CLUB + 'Unattached First Team').sort()
    private static final List<String> PLAYERS_WITH_A_TEAM = ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']
    // the teams of a criteria list that repeats each team, and the members of Full, for each coach that it joins, whose members are loaded, and whose page counts the rows of the join of the coaches
    private static final List ROWS_OF_THE_COACHES = [['Full', 'Full', 'Full', 'Full', 'No members'], true, ['Member A', 'Member A', 'Member B', 'Member B'], true]
    private static final String TWO_BAGS = 'MultipleBagFetchException: cannot simultaneously fetch multiple bags: [RequestedJoinTwoBagTeam.members, RequestedJoinTwoBagTeam.coaches]'

    @Shared
    final AssociationJoinTypeSqlCapture sqlCapture = new AssociationJoinTypeSqlCapture()

    /**
     * Whether the specification runs with the {@code grails.gorm.leftJoinAssociationSort} setting, with which
     * a sort by a property of an association joins the association with a left join
     */
    protected boolean isLeftJoinSort() {
        false
    }

    void setupSpec() {
        manager.configuration['grails.gorm.leftJoinAssociationSort'] = leftJoinSort
        manager.grailsConfig.hibernate.session_factory.statement_inspector = sqlCapture
        manager.registerDomainClasses(Club, Team, Player, Contract, AssociationJoinTypeCategory, AssociationJoinTypeShelf, AssociationJoinTypeTag,
                                      AssociationJoinTypeFace, AssociationJoinTypeNose, AssociationJoinTypePost, AssociationJoinTypeAuthor,
                                      AssociationJoinTypeBook, AssociationJoinTypeSquad, AssociationJoinTypeSquadMember, AssociationJoinTypeTrophy, AssociationJoinTypeMedal,
                                      AssociationJoinTypePrize, AssociationJoinTypeRibbon, Join0_0,
                                      RequestedJoinBagTeam, RequestedJoinBagMember, RequestedJoinBagTrophy,
                                      RequestedJoinNestedBagOwner, RequestedJoinNestedBagChild, RequestedJoinNestedBagLeaf,
                                      RequestedJoinCompositeItem, RequestedJoinCompositeTag,
                                      RequestedJoinTwoBagTeam, RequestedJoinTwoBagMember, RequestedJoinTwoBagCoach,
                                      AssociationJoinTypeEmbeddedBook, AssociationJoinTypeEmbeddedAuthor, RequestedJoinSortedTeam,
                                      RequestedJoinSerialTeam, RequestedJoinSerialMember, RequestedJoinTreeNode, RequestedJoinTreeOwner)
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'a join type requested for a path through an embedded component is left alone by #description, as with Hibernate 5'() {
        given: 'a book with an author, and one whose component has none'
        final king = new AssociationJoinTypeEmbeddedAuthor(name: 'King').save(failOnError: true)
        new AssociationJoinTypeEmbeddedBook(title: 'It', details: new AssociationJoinTypeEmbeddedBookDetails(isbn: '1', author: king)).save(failOnError: true)
        new AssociationJoinTypeEmbeddedBook(title: 'Anonymous', details: new AssociationJoinTypeEmbeddedBookDetails(isbn: '3')).save(failOnError: true, flush: true)
        manager.session.clear()

        expect:
        query.call() == expected

        where:
        description                  | query                                                                                                                         || expected
        'a where query'              | { AssociationJoinTypeEmbeddedBook.where { title ==~ '%' }.join('details.author', JoinType.INNER).list(sort: 'title')*.title } || ['Anonymous', 'It']
        'the count of a where query' | { AssociationJoinTypeEmbeddedBook.where { title ==~ '%' }.join('details.author', JoinType.INNER).count() }                    || 2
        'a criteria query'           | { AssociationJoinTypeEmbeddedBook.createCriteria().list { join('details.author', JoinType.INNER); order('title') }*.title }   || ['Anonymous', 'It']
        'list'                       | { AssociationJoinTypeEmbeddedBook.list(fetch: ['details.author': JoinType.INNER], sort: 'title')*.title }                     || ['Anonymous', 'It']
        'a paged list'               | { AssociationJoinTypeEmbeddedBook.list(fetch: ['details.author': JoinType.INNER], max: 10).totalCount }                       || 2
        'deleteAll'                  | { AssociationJoinTypeEmbeddedBook.where { title ==~ '%' }.join('details.author', JoinType.INNER).deleteAll() }                || 2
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'findAllWhere with a join type in the fetch argument and max returns a list, as without the join type'() {
        when:
        final results = Team.findAllWhere([club: Club.findByName('Arsenal')], [fetch: [club: JoinType.INNER], max: 1, sort: 'name'])

        then: 'a list, as the HQL and the sorted query of findAllWhere return, and as with Hibernate 5'
        !(results instanceof PagedResultList)
        results*.name == ['Arsenal First Team']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'list with a join type in the fetch argument reads #argument as without one, and rejects a value that is not a number, #paging'() {
        when:
        final arguments = [(argument): 'soon', fetch: [club: JoinType.LEFT]]
        if (paging == 'with max 0') {
            arguments.max = 0
        }
        Team.list(arguments)

        then: 'Hibernate 5 converts the value with the conversion service' // Hibernate 7: NumberFormatException
        final ConversionFailedException e = thrown()
        e.cause instanceof NumberFormatException

        where:
        [argument, paging] << [['timeout', 'fetchSize'], ['unpaged', 'with max 0']].combinations()
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'a page of list with a bag fetch sorted by another collection has a row for each element, as a page of a criteria query has'() {
        given: 'a team with a member and two trophies'
        final full = new RequestedJoinBagTeam(name: 'Full')
        full.addToMembers(name: 'M1').addToTrophies(name: 'T1').addToTrophies(name: 'T2')
        full.save(failOnError: true)
        new RequestedJoinBagTeam(name: 'Trophies').addToTrophies(name: 'T3').save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'the bag is loaded after the query, so the first page holds the two rows of the trophies of the first team'
        RequestedJoinBagTeam.list(max: 2, sort: 'trophies.name', fetch: [members: 'join'])*.name == ['Full'] // Hibernate 7: ['Full', 'Full']
        RequestedJoinBagTeam.createCriteria().list(max: 2, sort: 'trophies.name', fetch: [members: 'join']) { }*.name == ['Full', 'Full']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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
        final copy = resultOf { serializedCopy(page) }

        then: 'as the page of list without a join type or such a fetch'
        page instanceof HibernatePagedResultList
        page*.name == names
        [page.max, page.offset, page.totalCount] == [-1, 0, total] // Hibernate 7: [max, offset, total]

        and: 'the page of Hibernate 5 does not serialize' // Hibernate 7: a HibernatePagedResultList with the names, max, offset and total of the page
        copy == 'NotSerializableException: org.grails.datastore.mapping.query.Query$ProjectionList'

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

    /**
     * What a call returns, or, when it throws, the simple name of the exception and the first sentence of its message,
     * without the package of the test entities
     */
    private static Object resultOf(Closure<?> call) {
        try {
            call.call()
        }
        catch (Exception e) {
            final String message = e.message?.readLines()?.find() ?: ''
            "${e.getClass().simpleName}: ${message.split(';')[0].replaceAll(/grails\.gorm\.tests\.(entities\.)?/, '')}".toString()
        }
    }

    /**
     * The instances of a list, or the first value of each row of a cursor, which it closes
     */
    private static List rowsOf(Object result) {
        if (!(result instanceof ScrollableResults)) {
            return (List) result
        }
        final ScrollableResults cursor = (ScrollableResults) result
        final List rows = []
        try {
            while (cursor.next()) {
                rows << cursor.get(0)
            }
        }
        finally {
            cursor.close()
        }
        rows
    }

    void 'a requested bulk join does not shadow the queried entity alias for #operation'() {
        given:
        final category = new AssociationJoinTypeTag(name: 'Category').save(failOnError: true)
        new Join0_0(name: 'With category', category: category).save(failOnError: true)
        new Join0_0(name: 'Without category').save(failOnError: true, flush: true)
        manager.session.clear()
        final query = new DetachedCriteria(Join0_0).join('category', JoinType.INNER)

        when:
        final changed = mutate.call(query)
        manager.session.clear()

        then:
        changed == 1
        Join0_0.list(sort: 'name')*.name == expected

        where:
        operation | mutate                                             | expected
        'update'  | { criteria -> criteria.updateAll(name: 'Updated') } | ['Updated', 'Without category']
        'delete'  | { criteria -> criteria.deleteAll() }                | ['Without category']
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

    @IgnoreIf({ instance.leftJoinSort })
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
        final changed = resultOf { operation == 'update' ? query.updateAll(name: 'Bulk updated') : query.deleteAll() }
        manager.session.clear()

        then: 'the bulk operation of Hibernate 5 cannot convert the subquery, so it changes no team' // Hibernate 7: 1, and the teams ['Bulk unlinked', 'Bulk updated'] after an update or ['Bulk unlinked'] after a delete
        changed == 'ConverterNotFoundException: No converter found capable of converting from type [org.hibernate.criterion.DetachedCriteria] to type [java.lang.Long]'
        Team.findAllByNameLike('Bulk%')*.name.sort() == ['Bulk linked', 'Bulk unlinked']

        where:
        operation << ['update', 'delete']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'a join requested inside an association block uses the complete path'() {
        expect:
        Player.createCriteria().list {
            team { join('club', JoinType.INNER) }
        }*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player']
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'a join type requested inside an association block of #api is left alone, as on 8.0.x and with Hibernate 5'() {
        given: 'a player without a team'
        new Player(name: 'No team').save(validate: false, flush: true)
        manager.session.clear()

        expect: 'the block joins the team, and the player of the team without a club stays, as without the join type'
        query.call() == expected

        where:
        api                                          | query                                                                                                                                        || expected
        'a detached criteria'                        | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER) } }.list()*.name.sort() }                                         || PLAYERS_WITH_A_TEAM
        'a detached criteria with criteria in it'    | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER); like('name', '%') } }.list()*.name.sort() }                      || PLAYERS_WITH_A_TEAM
        'a detached criteria inside or'              | { new DetachedCriteria(Player).build { or { team { join('club', JoinType.INNER) }; like('name', '%') } }.list()*.name.sort() }               || PLAYERS_WITH_A_TEAM
        'a detached criteria inside or next to eq'   | { new DetachedCriteria(Player).build { or { team { join('club', JoinType.INNER) }; eq('name', 'Unattached Player') } }.list()*.name.sort() } || PLAYERS_WITH_A_TEAM        // Hibernate 7: ['Unattached Player']
        'a where query'                              | { Player.where { name == 'Unattached Player' || team { join('club', JoinType.INNER) } }.list()*.name.sort() }                                || PLAYERS_WITH_A_TEAM        // Hibernate 7: ['Unattached Player']
        'the count of a detached criteria'           | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER) } }.count() }                                                     || PLAYERS_WITH_A_TEAM.size()
        'the total of a page of a detached criteria' | { new DetachedCriteria(Player).build { team { join('club', JoinType.INNER) } }.list(max: 10).totalCount }                                    || PLAYERS_WITH_A_TEAM.size()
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

    @IgnoreIf({ instance.leftJoinSort })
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
        final next = resultOf { criteria.list { club { order('name') } } }

        then:
        page*.name.sort() == ALL_TEAMS
        page.totalCount == ALL_TEAMS.size()
        next == 'IllegalArgumentException: call to [list] not supported here' // Hibernate 7: TEAMS_WITH_A_CLUB

        where:
        request << ['before', 'after', 'fetch']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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
        request  | outcome                   || expected
        'before' | 'takes the left join'     || ['Chelsea Player', 'Unattached Player']
        'after'  | 'takes the left join'     || ['Chelsea Player', 'Unattached Player']
        'fetch'  | 'retains its restriction' || ['Chelsea Player', 'Unattached Player'] // Hibernate 7: ['Chelsea Player']
    }

    @IgnoreIf({ instance.leftJoinSort })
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
        results*.name.sort() == ['Arsenal First Team', 'Playerless First Team', 'Unattached First Team'] // Hibernate 7: ['Arsenal First Team', 'Playerless First Team']
        results.totalCount == 3 // Hibernate 7: 2

        where:
        declaration << ['block', 'alias']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'a left join followed only by an untyped join remains nonrestricting'() {
        expect:
        Team.createCriteria().list {
            join('club', JoinType.LEFT)
            join('club')
        }*.name.sort() == ALL_TEAMS
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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
        results.findAll { it != null }.every { Hibernate.isInitialized(it.players) } == !(fetch == JoinType.LEFT && paged) // Hibernate 7: true in every row
        results.find { it?.name == 'Arsenal First Team' }.players*.name.sort() == ['Arsenal Player', 'Second Arsenal Player']

        where:
        [fetch, paged] << [[JoinType.LEFT, 'join'], [false, true]].combinations()
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

        then: 'Hibernate 5 sorts by the collection through an inner join, so the instances without one are left out, in the list and its total, which the requested left join keeps' // Hibernate 7: the rows and the total of the requested left join
        results.findAll { it != null }*.name.sort() == names
        results.collect { it?.name } == rows
        results.totalCount == rows.size()
        leftJoined.collect { it?.name } == leftRows
        leftJoined.totalCount == leftRows.size()

        where:
        api                                  | query                                                                                                                                                                         | leftJoin                                                                                                                                                     || names                                                         | rows                                                          | leftRows
        'a right join and the fetch mode'    | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).list(max: 10, sort: ['players.name': 'asc', id: 'asc'], fetch: [players: 'join']) }                                 | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).list(max: 10, sort: ['players.name': 'asc', id: 'asc'], fetch: [players: JoinType.LEFT]) }         || ['Arsenal First Team', 'Chelsea First Team', 'MU First Team'] | ['Arsenal First Team', 'Chelsea First Team', 'MU First Team'] | [null, null, 'Playerless First Team', 'Arsenal First Team', 'Chelsea First Team', 'MU First Team'] // Hibernate 7: TEAMS_WITH_A_CLUB, the rows of the left join
        'a right join and an untyped join'   | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).join('players').list(max: 10, sort: ['players.name': 'asc', id: 'asc']) }                                           | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).join('players', JoinType.LEFT).list(max: 10, sort: ['players.name': 'asc', id: 'asc']) }           || ['Arsenal First Team', 'Chelsea First Team', 'MU First Team'] | ['Arsenal First Team', 'Chelsea First Team', 'MU First Team'] | [null, null, 'Playerless First Team', 'Arsenal First Team', 'Chelsea First Team', 'MU First Team'] // Hibernate 7: TEAMS_WITH_A_CLUB, the rows of the left join
        'a bag fetched next to a collection' | { RequestedJoinBagTeam.where { name ==~ '%' }.list(max: 10, sort: ['members.name': 'asc', name: 'asc'], fetch: [members: 'join', trophies: 'join']) }                         | { RequestedJoinBagTeam.where { name ==~ '%' }.list(max: 10, sort: ['members.name': 'asc', name: 'asc'], fetch: [members: JoinType.LEFT, trophies: 'join']) } || ['Full']                                                      | ['Full']                                                      | ['Empty', 'Trophies', 'Full']                                                                      // Hibernate 7: ['Empty', 'Full', 'Trophies'], the rows of the left join
        'fetchMode of a criteria query'      | { RequestedJoinBagTeam.createCriteria().list(max: 10) { fetchMode('members', FetchMode.JOIN); fetchMode('trophies', FetchMode.JOIN); order('members.name'); order('name') } } | { RequestedJoinBagTeam.createCriteria().list(max: 10) { join('members', JoinType.LEFT); join('trophies'); order('members.name'); order('name') } }           || ['Full']                                                      | ['Full']                                                      | ['Empty', 'Trophies', 'Full']                                                                      // Hibernate 7: ['Empty', 'Full', 'Trophies'], the rows of the left join
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'the total of #api counts each instance once when the list fetches a collection behind an association'() {
        given: 'a team with three players, so that the join of the players of a player has nine rows for them'
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = query.call()

        then: 'each player once, and a total that counts the players'
        results*.name.unique().sort() == names
        results.size() == size
        results.totalCount == total

        where:
        api                   | query                                                                                                              || names                                                                                                                                       | size | total
        'a detached criteria' | { new DetachedCriteria(Player).join('team.players', JoinType.LEFT).list(max: 10, sort: 'team.players.name') }      || ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Squad Player A', 'Squad Player B', 'Squad Player without contract']                      | 6    | 13    // Hibernate 7: the seven players once, and a total of 7
        'a where query'       | { Player.where { name ==~ '%' }.list(max: 10, sort: 'team.players.name', fetch: ['team.players': JoinType.LEFT]) } || ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Squad Player A', 'Squad Player B', 'Squad Player without contract']                      | 6    | 13    // Hibernate 7: the seven players once, and a total of 7
        'a criteria query'    | { Player.createCriteria().list(max: 10, sort: 'team.players.name', fetch: ['team.players': JoinType.LEFT]) { } }   || ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Squad Player A', 'Squad Player B', 'Squad Player without contract']                      | 10   | 13    // Hibernate 7: the seven players once, and a total of 7; the tenth row is one of the three players of the squad, which differs between runs
        'list'                | { Player.list(max: 10, sort: 'team.players.name', fetch: ['team.players': JoinType.LEFT]) }                        || ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Squad Player A', 'Squad Player B', 'Squad Player without contract', 'Unattached Player'] | 7    | 7
    }

    @IgnoreIf({ instance.leftJoinSort })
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
        results*.name.sort() == names
        results.totalCount == total
        results.find { it.name == 'S1' }.reserves*.name.sort() == ['R1', 'R2']

        where:
        api                     | query                                                                                                                   || names                          | total
        'a criteria query'      | { AssociationJoinTypeSquad.createCriteria().list(max: 10, sort: 'players.name', fetch: [reserves: 'join']) { } }        || ['S1', 'S1', 'S1', 'S1', 'S2'] | 3     // Hibernate 7: ['S1', 'S2'], total 2
        'a requested left join' | { AssociationJoinTypeSquad.createCriteria().list(max: 10, sort: 'players.name', fetch: [reserves: JoinType.LEFT]) { } } || ['S1', 'S1', 'S2']             | 3     // Hibernate 7: ['S1', 'S2'], total 2
        'a where query'         | { AssociationJoinTypeSquad.where { name ==~ 'S%' }.join('reserves').list(max: 10, sort: 'players.name') }               || ['S1', 'S2']                   | 3     // Hibernate 7: total 2
        'list'                  | { AssociationJoinTypeSquad.list(max: 10, sort: 'players.name', fetch: [reserves: 'join']) }                             || ['S1', 'S2']                   | 2
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void '#api fetches a complete bag without multiplying its elements by another collection'() {
        given:
        final team = new RequestedJoinBagTeam(name: 'Full team')
        team.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        team.addToTrophies(name: 'Trophy A').addToTrophies(name: 'Trophy B')
        team.save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = query.call()

        then: 'list sorted by the trophies has a row for each of them, as a criteria query and as with Hibernate 5'
        results*.name == rows
        Hibernate.isInitialized(results.first().members) == membersLoaded
        results.first().members*.name.sort() == ['Member A', 'Member B']
        results.first().trophies*.name.sort() == ['Trophy A', 'Trophy B']

        where:
        api        | query                                                                                                                    || rows          | membersLoaded
        'criteria' | { RequestedJoinBagTeam.where { members { name == 'Member A' } }.join('members', JoinType.LEFT).join('trophies').list() } || ['Full team'] | false         // Hibernate 7: the members are loaded
        'list'     | { RequestedJoinBagTeam.list(sort: 'trophies.name', fetch: [members: 'join']) }                                           || ['Full team'] | true          // Hibernate 7: ['Full team', 'Full team']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'a criteria query loads a bag that it fetches next to an alias of another collection after the query, without repeated elements: #description'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when: 'the names of the teams, whether their members are loaded, and the members of Full, or the failure of the query'
        final observed = resultOf {
            final List<RequestedJoinTwoBagTeam> teams = query.call()
            [teams*.name.sort(), teams.every { Hibernate.isInitialized(it.members) }, teams.find { it.name == 'Full' }.members*.name.sort()]
        }

        then: 'the members are loaded before anything reads them, and the join of the coaches does not repeat them'
        observed == expected

        where:
        description                    | query                                                                                                                               || expected
        'a left join alias'            | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1) } }                      || TWO_BAGS                                                                                   // Hibernate 7: [['Full', 'Small'], true, ['Member A', 'Member B']]
        'a requested left join'        | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: JoinType.LEFT]) { createAlias('coaches', 'c', 1) } }               || TWO_BAGS                                                                                   // Hibernate 7: [['Full', 'Small'], true, ['Member A', 'Member B']]
        'a page'                       | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) { createAlias('coaches', 'c', 1) } }             || TWO_BAGS                                                                                   // Hibernate 7: [['Full', 'Small'], true, ['Member A', 'Member B']]
        'criteria on the team'         | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1); eq('name', 'Full') } }  || TWO_BAGS                                                                                   // Hibernate 7: [['Full'], true, ['Member A', 'Member B']]
        'criteria on the alias'        | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1); like('c.name', '%') } } || TWO_BAGS                                                                                   // Hibernate 7: [['Full'], true, ['Member A', 'Member B']]
        'an alias without a join type' | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c') } }                         || [['Full', 'Full', 'Full', 'Full'], true, ['Member A', 'Member A', 'Member B', 'Member B']] // Hibernate 7: [['Full'], true, ['Member A', 'Member B']]
        'join'                         | { RequestedJoinTwoBagTeam.withCriteria { join('members'); createAlias('coaches', 'c', 1) } }                                        || TWO_BAGS                                                                                   // Hibernate 7: [['Full', 'Small'], true, ['Member A', 'Member B']]
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'a criteria list loads a bag that the fetch argument fetches next to an association block of another collection after the query: #description'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when: 'the names of the teams, whether the members of the first are loaded, its members, whether a page counts the rows of the join of the block, its coaches, and whether the join of the requested bag repeats none of them, or the failure of the query'
        final observed = resultOf {
            final List<RequestedJoinTwoBagTeam> teams = query.call()
            [teams*.name, Hibernate.isInitialized(teams.first().members), teams.first().members*.name.sort(), !(teams instanceof PagedResultList) || teams.totalCount == total,
             teams.first().coaches*.name.unique().sort(), teams.first().coaches.size() <= coachesWithoutTheRequestedBag()]
        }

        then: 'the block fetches the coaches, so the members are loaded after the query, and its join does not repeat them; the total counts the rows of the join of the block, as on 8.0.x, also when an alias joins the coaches as well'
        observed == expected

        where:
        description                 | query                                                                                                                                         || total | expected
        'a fetch mode'              | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { coaches { like('name', '%') } } }                                 || 2     | [['Full', 'Full', 'Full', 'Full'], true, ['Member A', 'Member A', 'Member B', 'Member B'], true, ['Coach A', 'Coach B'], true] // Hibernate 7: [['Full'], true, ['Member A', 'Member B'], true, ['Coach A', 'Coach B'], true]
        'a requested left join'     | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: JoinType.LEFT]) { coaches { like('name', '%') } } }                          || 2     | [['Full', 'Full', 'Full', 'Full'], true, ['Member A', 'Member A', 'Member B', 'Member B'], true, ['Coach A', 'Coach B'], true] // Hibernate 7: [['Full'], true, ['Member A', 'Member B'], true, ['Coach A', 'Coach B'], true]
        'a page'                    | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) { coaches { like('name', '%') } } }                        || 2     | [['Full', 'Full', 'Full', 'Full'], true, ['Member A', 'Member A', 'Member B', 'Member B'], true, ['Coach A', 'Coach B'], true] // Hibernate 7: [['Full'], true, ['Member A', 'Member B'], true, ['Coach A', 'Coach B'], true]
        'a block with a join type'  | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { coaches(1) { like('name', '%') } } }                              || 2     | TWO_BAGS                                                                                                                       // Hibernate 7: [['Full'], true, ['Member A', 'Member B'], true, ['Coach A', 'Coach B'], true]
        'join'                      | { RequestedJoinTwoBagTeam.withCriteria { join('members'); coaches { like('name', '%') } } }                                                   || 2     | [['Full', 'Full', 'Full', 'Full'], true, ['Member A', 'Member A', 'Member B', 'Member B'], true, ['Coach A', 'Coach B'], true] // Hibernate 7: [['Full'], true, ['Member A', 'Member B'], true, ['Coach A', 'Coach B'], true]
        'an alias after the block'  | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { coaches { like('name', '%') }; createAlias('coaches', 'c', 1) } } || 2     | 'QueryException: duplicate association path: coaches'                                                                          // Hibernate 7: [['Full'], true, ['Member A', 'Member B'], true, ['Coach A', 'Coach B'], true]
        'an alias before the block' | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c', 1); coaches { like('name', '%') } } } || 2     | TWO_BAGS                                                                                                                       // Hibernate 7: [['Full'], true, ['Member A', 'Member B'], true, ['Coach A', 'Coach B'], true]
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'a criteria list loads a bag that the fetch argument fetches next to an association block of another collection with a criterion that leaves out an element'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when:
        final List<RequestedJoinTwoBagTeam> teams = RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) {
            coaches { eq('name', 'Coach A') }
        }

        then:
        teams*.name == ['Full', 'Full'] // Hibernate 7: ['Full']
        Hibernate.isInitialized(teams.first().members)
        teams.first().members*.name.sort() == ['Member A', 'Member B']
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'a criteria list loads a bag that it fetches next to a collection that only its criteria join after the query: #description'() {
        given: 'a team with coaches and no members'
        saveTwoBagTeamsWithCoaches()
        new RequestedJoinTwoBagTeam(name: 'No members').addToCoaches(name: 'Coach C').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the names of the teams, whether their members are loaded, the members of Full, and whether a page counts the rows of the join of the coaches, or the failure of the query'
        final observed = resultOf {
            final List<RequestedJoinTwoBagTeam> teams = query.call()
            [teams*.name.sort(), teams.every { Hibernate.isInitialized(it.members) }, teams.find { it.name == 'Full' }.members*.name.sort(), !(teams instanceof PagedResultList) || teams.totalCount == 3]
        }

        then: 'the join of the coaches fetches nothing, and does not repeat the members; the total counts the rows of the join of the coaches, as on 8.0.x'
        observed == expected

        where:
        description                  | query                                                                                                                                             || expected
        'a block inside or'          | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { or { coaches { like('name', '%') }; eq('name', 'none') } } }          || ROWS_OF_THE_COACHES                                                                    // Hibernate 7: [['Full', 'No members'], true, ['Member A', 'Member B'], true]
        'a requested left join'      | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: JoinType.LEFT]) { or { coaches { like('name', '%') }; eq('name', 'none') } } }   || ROWS_OF_THE_COACHES                                                                    // Hibernate 7: [['Full', 'No members'], true, ['Member A', 'Member B'], true]
        'a page'                     | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) { or { coaches { like('name', '%') }; eq('name', 'none') } } } || ROWS_OF_THE_COACHES                                                                    // Hibernate 7: [['Full', 'No members'], true, ['Member A', 'Member B'], true]
        'a block inside and'         | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { and { coaches { like('name', '%') }; like('name', '%') } } }          || ROWS_OF_THE_COACHES                                                                    // Hibernate 7: [['Full', 'No members'], true, ['Member A', 'Member B'], true]
        'a block inside not'         | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { not { coaches { eq('name', 'none') } } } }                            || ROWS_OF_THE_COACHES                                                                    // Hibernate 7: [['Full', 'No members'], true, ['Member A', 'Member B'], true]
        'a property of a collection' | { RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join']) { like('coaches.name', '%') } }                                         || 'QueryException: could not resolve property: coaches.name of: RequestedJoinTwoBagTeam' // Hibernate 7: [['Full', 'No members'], true, ['Member A', 'Member B'], true]
        'join'                       | { RequestedJoinTwoBagTeam.withCriteria { join('members'); or { coaches { like('name', '%') }; eq('name', 'none') } } }                            || ROWS_OF_THE_COACHES                                                                    // Hibernate 7: [['Full', 'No members'], true, ['Member A', 'Member B'], true]
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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
        final count = resultOf {
            RequestedJoinTwoBagTeam.createCriteria().count {
                join('members')
                coaches { like('name', '%') }
                order('members.name')
            }
        }

        then: 'the sort of Hibernate 5 joins the members with an inner join, and the count keeps the order, which H2 refuses' // Hibernate 7: ['Full', 'No members'], a count of 5 and a total of 5
        teams*.name.unique().sort() == ['Full']
        count == 'SQLGrammarException: could not extract ResultSet'
        teams.totalCount == 4
    }

    @IgnoreIf({ instance.leftJoinSort })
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


        then: 'Hibernate 5 sorts by the members through an inner join, so there is no row for the team without members' // Hibernate 7: a total of 5, and ['Full', 'Full', 'Full', 'Full', 'No members']
        pages*.totalCount.unique() == [4]
        pages.take(5).collectMany { it*.name }.sort() == ['Full', 'Full', 'Full', 'Full']
        pages.last().empty
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'two bags that #api fetches next to an association block still fail, as on 8.0.x'() {
        given:
        saveTwoBagTeamsWithCoaches()

        when:
        final List<RequestedJoinTwoBagTeam> teams = rowsOf(query.call())

        then: 'Hibernate 5 fetches the bag that join requests, and leaves the bag of the block to be loaded when it is read' // Hibernate 7: MultipleBagFetchException, as on 8.0.x
        teams*.name == names
        teams.every { Hibernate.isInitialized(it.members) }
        teams.every { !Hibernate.isInitialized(it.coaches) }

        where:
        api                   | query                                                                                                                                 || names
        'a where query'       | { RequestedJoinTwoBagTeam.where { coaches { name ==~ 'Coach%' } }.join('coaches').join('members').list() }                            || ['Full']
        'a detached criteria' | { new DetachedCriteria(RequestedJoinTwoBagTeam).build { coaches { like('name', 'Coach%') } }.join('coaches').join('members').list() } || ['Full']
        'a criteria scroll'   | { RequestedJoinTwoBagTeam.createCriteria().scroll { join('members'); coaches { like('name', '%') } } }                                || ['Full', 'Full', 'Full', 'Full']
    }

    @IgnoreIf({ instance.leftJoinSort })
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
                teams << (RequestedJoinTwoBagTeam) results.get(0)
            }
        }
        finally {
            results.close()
        }

        then: 'Hibernate 5 refuses to fetch the members next to the coaches that the alias joins' // Hibernate 7: the teams [Full, Small], whose members are loaded, and [Member A, Member A, Member B, Member B] for Full
        final MultipleBagFetchException e = thrown()
        e.message == 'cannot simultaneously fetch multiple bags: [grails.gorm.tests.RequestedJoinTwoBagTeam.members, grails.gorm.tests.RequestedJoinTwoBagTeam.coaches]'
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'the total of a criteria page that fetches a bag next to an alias of another collection and a right join alias counts the rows of the joins of the aliases, as without the fetch argument'() {
        given: 'two teams with a club, and a club without such a team'
        saveTwoBagTeamsWithCoaches()
        RequestedJoinTwoBagTeam.findByName('Full').club = Club.findByName('Arsenal')
        RequestedJoinTwoBagTeam.findByName('Small').club = Club.findByName('Chelsea')
        manager.session.flush()
        manager.session.clear()

        when:
        final results = resultOf {
            RequestedJoinTwoBagTeam.createCriteria().list(fetch: [members: 'join'], max: 10) {
                createAlias('coaches', 'c', 1)
                createAlias('club', 'k', 2)
            }
        }
        final withoutFetch = RequestedJoinTwoBagTeam.createCriteria().list(max: 10) {
            createAlias('coaches', 'c', 1)
            createAlias('club', 'k', 2)
        }


        then: 'a row for each coach of the team with coaches, one for the team without coaches, and one for the club without a team'
        results == TWO_BAGS // Hibernate 7: a page whose total is 4, as the total of the page without the fetch argument
        withoutFetch.totalCount == 4
    }

    private void saveTwoBagTeamsWithCoaches() {
        final full = new RequestedJoinTwoBagTeam(name: 'Full')
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true)
        new RequestedJoinTwoBagTeam(name: 'Small').addToMembers(name: 'Member C').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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
        final Exception e = thrown()
        [e.getClass(), e.cause?.getClass()] == exceptions

        where:
        api             | query                                                                                                 || exceptions
        'list'          | { RequestedJoinNestedBagOwner.list(fetch: ['children.leaves': JoinType.INNER]) }                      || [IllegalArgumentException, MultipleBagFetchException]
        'a where query' | { RequestedJoinNestedBagOwner.where { name ==~ '%' }.join('children.leaves', JoinType.INNER).list() } || [MultipleBagFetchException, null]                     // Hibernate 7: [IllegalArgumentException, MultipleBagFetchException]
        'a left join'   | { RequestedJoinNestedBagOwner.where { name ==~ '%' }.join('children.leaves', JoinType.LEFT).list() }  || [MultipleBagFetchException, null]                     // Hibernate 7: [IllegalArgumentException, MultipleBagFetchException]
    }

    @IgnoreIf({ instance.leftJoinSort })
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

        then: 'Hibernate 5 resolves the aliases of the block against the queried class, which has neither bag' // Hibernate 7: the members [Member A, Member B], whose bag is not loaded
        final QueryException e = thrown()
        e.message == 'could not resolve property: members of: grails.gorm.tests.RequestedJoinTwoBagMember'

        when: 'a club has no team, and an alias in a block right joins the clubs'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()
        final rows = resultOf { Player.createCriteria().list { team { createAlias('club', 'c', 2) } } }

        then: 'Hibernate 5 resolves the alias of the block against the queried class, which has no club, in the list, count and the total of a page' // Hibernate 7: a null row for that club, which count and the total of a page count
        rows == 'QueryException: could not resolve property: club of: Player'
        resultOf { Player.createCriteria().count { team { createAlias('club', 'c', 2) } } } == rows
        resultOf { Player.createCriteria().list(max: 10) { team { createAlias('club', 'c', 2) } }.totalCount } == rows
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'count and the total of a page count the null rows of the right join that only an order makes when #description'() {
        given: 'a club without a team'
        new Club(name: 'Teamless Club').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the order joins the club with the right join that was requested for it'
        final List rows = Team.createCriteria().list((Closure) criteria.clone())

        then: 'the order of Hibernate 5 joins the club with an inner join, and count keeps the order, which H2 refuses' // Hibernate 7: a null row for that club, which count and the total of a page count
        rows.count { it == null } == 0
        resultOf { Team.createCriteria().count((Closure) criteria.clone()) } == 'SQLGrammarException: could not extract ResultSet'
        Team.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == rows.size()

        where:
        description                        | criteria
        'select replaces the join type'    | { join('club', JoinType.RIGHT); select('club'); order('club.name') }
        'fetchMode replaces the join type' | { join('club', JoinType.RIGHT); fetchMode('club', FetchMode.SELECT); order('club.name') }
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'a right join that #description keeps each null row next to a fetched collection, in the list, count and the total of a page'() {
        given: 'two clubs without a team, and a team with two players'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when: 'the query fetches the players of the teams'
        final List rows = Team.createCriteria().list((Closure) criteria.clone())

        then: 'the list has a row for each player of a team with a club, and a null row for each of those clubs unless an order is all that joins them, the players are loaded, and every count counts the teams'
        rows.findAll { it != null }*.name.sort() == ['Arsenal First Team', 'Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Playerless First Team']
        rows.count { it == null } == nulls
        rows.find { it?.name == 'Arsenal First Team' }.players*.name.sort() == ['Arsenal Player', 'Second Arsenal Player']
        resultOf { Team.createCriteria().count((Closure) criteria.clone()) } == count
        Team.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == total

        where:
        description                                      | criteria                                                                                                     || nulls | count                                              | total
        'select replaced makes for criteria on the club' | { join('club', JoinType.RIGHT); select('club'); club { like('name', '%') }; join('players', JoinType.LEFT) } || 2     | 6                                                  | 6     // Hibernate 7: TEAMS_WITH_A_CLUB, two null rows, and a count and a total of the six rows
        'join replaced makes for criteria on the club'   | { join('club', JoinType.RIGHT); join('club'); club { like('name', '%') }; join('players', JoinType.LEFT) }   || 2     | 6                                                  | 6     // Hibernate 7: TEAMS_WITH_A_CLUB, two null rows, and a count and a total of the six rows
        'select replaced makes for an order by the club' | { join('club', JoinType.RIGHT); select('club'); order('club.name'); join('players', JoinType.LEFT) }         || 0     | 'SQLGrammarException: could not extract ResultSet' | 4     // Hibernate 7: TEAMS_WITH_A_CLUB, two null rows, and a count and a total of the six rows
        'an alias makes after select replaced its fetch' | { createAlias('club', 'c', 2); select('club'); join('players', JoinType.LEFT) }                              || 2     | 6                                                  | 6     // Hibernate 7: TEAMS_WITH_A_CLUB, two null rows, and a count and a total of the six rows
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'a right join that #replacement replaced and nothing else makes leaves the fetched players to the query, sorted by them, and its total counts the teams'() {
        given: 'a team with two players'
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()
        sqlCapture.statements.clear()

        when: 'a page sorted by the players'
        final page = query.call()
        final List<String> playerLoads = sqlCapture.statements.findAll { it.contains('from player') }

        then: 'the query of Hibernate 5 lists a team for each player that it sorts by, does not fetch the players, and does not load them either'
        page*.name.sort() == names
        page.totalCount == total
        !page.every { Hibernate.isInitialized(it.players) }
        playerLoads.isEmpty()

        where:
        replacement                     | query                                                                                                                                                            || names                                                                                                                                 | total
        'join of a criteria query'      | { Team.createCriteria().list(max: 10, sort: 'players.name') { join('club', JoinType.RIGHT); join('club'); join('players', JoinType.LEFT) } }                     || ['Arsenal First Team', 'Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Playerless First Team', 'Unattached First Team'] | 6     // Hibernate 7: ALL_TEAMS, a total of 5, and the players loaded
        'select of a detached criteria' | { new DetachedCriteria(Team).join('club', JoinType.RIGHT).select('club').join('players', JoinType.LEFT).list(max: 10, sort: 'players.name') }                    || ALL_TEAMS                                                                                                                             | 6     // Hibernate 7: a total of 5, and the players loaded
        'an order through the fetch'    | { Team.createCriteria().list(max: 10, sort: 'players.name') { join('club', JoinType.RIGHT); join('club'); join('players', JoinType.LEFT); order('club.name') } } || ['Arsenal First Team', 'Arsenal First Team', 'Chelsea First Team', 'MU First Team', 'Playerless First Team']                          | 5     // Hibernate 7: ALL_TEAMS, a total of 5, and the players loaded
    }

    @IgnoreIf({ instance.leftJoinSort })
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

        then: 'the query of Hibernate 5 lists a player for each player of the team that it sorts by, and counts those rows, without fetching the players of the teams' // Hibernate 7: each of the five players once, a total of 5, and the players of the teams loaded
        page*.name.sort() == ['Arsenal Player', 'Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player', 'Second Arsenal Player', 'Unattached Player']
        page.totalCount == 7
        !page.every { Hibernate.isInitialized(it.team.players) }
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'a right join that select replaced keeps each null row next to a fetched collection when #through joins through it'() {
        given: 'two clubs without a team, and a team with two players'
        new Club(name: 'Teamless A').save(failOnError: true)
        new Club(name: 'Teamless B').save(failOnError: true)
        savePlayer('Second Arsenal Player', Team.findByName('Arsenal First Team'))
        manager.session.clear()

        when: 'the query of the players right joins the clubs of their teams and fetches the players of the teams'
        final observed = resultOf {
            final List rows = Player.createCriteria().list((Closure) criteria.clone())
            [rows.findAll { it != null }*.name.sort(), rows.count { it == null }, rows.findAll { it != null }.every { Hibernate.isInitialized(it.team.players) }]
        }

        then: 'the names of the players, the number of null rows, and whether the players of the teams are loaded, or the failure of the query, and the count and the total of a page'
        observed == listed
        resultOf { Player.createCriteria().count((Closure) criteria.clone()) } == count
        resultOf { Player.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount } == total

        where:
        through                                    | criteria                                                                                                                                            || listed                                                                                                                           | count                                                                   | total
        'a criterion on the path of the club'      | { join('team.club', JoinType.RIGHT); select('team.club'); like('team.club.name', '%'); join('team.players', JoinType.LEFT) }                        || 'QueryException: could not resolve property: team.club.name of: Player'                                                          | 'QueryException: could not resolve property: team.club.name of: Player' | 'QueryException: could not resolve property: team.club.name of: Player' // Hibernate 7: [['Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player'], 2, true], and a count and a total of the six rows
        'a criterion through an alias of the team' | { join('team.club', JoinType.RIGHT); select('team.club'); createAlias('team', 't'); like('t.club.name', '%'); join('team.players', JoinType.LEFT) } || 'QueryException: could not resolve property: t of: Player'                                                                       | 'QueryException: could not resolve property: t of: Player'              | 'QueryException: could not resolve property: t of: Player'              // Hibernate 7: [['Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player'], 2, true], and a count and a total of the six rows
        'an order through an alias of the team'    | { join('team.club', JoinType.RIGHT); select('team.club'); createAlias('team', 't'); order('t.club.name'); join('team.players', JoinType.LEFT) }     || [['Arsenal Player', 'Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player', 'Second Arsenal Player'], 0, true] | 'SQLGrammarException: could not extract ResultSet'                      | 4                                                                       // Hibernate 7: [['Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player'], 2, true], and a count and a total of the six rows
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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
                final RequestedJoinBagTeam team = (RequestedJoinBagTeam) results.get(0)
                loaded << Hibernate.isInitialized(team.members)
                teams << team
            }
        }
        finally {
            results.close()
        }
        manager.session.clear()

        then: 'the cursor of Hibernate 5 returns the team for each trophy without its members, which cannot be read once the session is cleared' // Hibernate 7: the members are loaded as the cursor returns the team, and hold ['M1', 'M2']
        teams*.name.unique() == ['Full']
        loaded == [false, false]
        resultOf { teams.every { it.members*.name.sort() == ['M1', 'M2'] } } == 'LazyInitializationException: failed to lazily initialize a collection of role: RequestedJoinBagTeam.members, could not initialize proxy - no Session'

        where:
        through                       | criteria
        'the collection'              | { join('members', JoinType.LEFT); order('trophies.name') }
        'an alias of the collection'  | { createAlias('trophies', 't'); join('members', JoinType.LEFT); order('t.name') }
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'association blocks with the join type #joinType inside an association block of a criteria query join their collections without fetching them, as on 8.0.x'() {
        given: 'a team with two members and two coaches, which are both bags'
        final full = new RequestedJoinTwoBagTeam(name: 'Full')
        full.addToMembers(name: 'Member A').addToMembers(name: 'Member B')
        full.addToCoaches(name: 'Coach A').addToCoaches(name: 'Coach B')
        full.save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the team block has a block with the join type for each bag'
        final bothBlocks = resultOf {
            final List<RequestedJoinTwoBagMember> results = RequestedJoinTwoBagMember.createCriteria().list {
                team {
                    members(joinType) { eq('name', 'Member A') }
                    coaches(joinType) { eq('name', 'Coach A') }
                }
            }
            [results*.name.sort(), Hibernate.isInitialized(results.first().team.members)]
        }

        then: 'the members, and whether their bag is loaded, or the failure of the query'
        bothBlocks == withBothBlocks

        when: 'a page has the block of one bag'
        manager.session.clear()
        final oneBlock = resultOf {
            final page = RequestedJoinTwoBagMember.createCriteria().list(max: 10) {
                team {
                    members(joinType) { eq('name', 'Member A') }
                }
            }
            [page*.name.sort(), page.totalCount, Hibernate.isInitialized(page.first().team.members), page.first().team.members*.name.sort()]
        }

        then: 'the members, the total, whether their bag is loaded, and the members that it holds when it is read, or the failure of the query'
        oneBlock == withOneBlock

        when: 'the team block also requests a fetch of the members'
        manager.session.clear()
        final fetched = resultOf {
            final List<RequestedJoinTwoBagMember> results = RequestedJoinTwoBagMember.createCriteria().list {
                team {
                    join('members')
                    members(joinType) { eq('name', 'Member A') }
                }
            }
            [results*.name.sort(), Hibernate.isInitialized(results.first().team.members)]
        }

        then: 'the members, and whether their bag is loaded, or the failure of the query'
        fetched == withAFetch

        where:
        joinType || withBothBlocks                    | withOneBlock                                                   | withAFetch
        0        || [['Member A', 'Member B'], false] | [['Member A', 'Member B'], 2, false, ['Member A', 'Member B']] | [['Member A', 'Member B'], false] // Hibernate 7: [['Member A', 'Member B'], true] with a fetch
        1        || TWO_BAGS                          | [['Member A', 'Member B'], 2, true, ['Member A', 'Member A']]  | [['Member A', 'Member B'], true]  // Hibernate 7: [['Member A', 'Member B'], false] with both blocks, and [['Member A', 'Member B'], 2, false, ['Member A', 'Member B']] with one
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'the block of a self-referencing collection inside an association block of a criteria query joins it without fetching it, as on 8.0.x: #description'() {
        given: 'a node with three children, two of which match the block, and the owner of that node'
        final root = new RequestedJoinTreeNode(name: 'Root').save(failOnError: true)
        ['c1', 'c2', 'x3'].each { new RequestedJoinTreeNode(name: it, parent: root).save(failOnError: true) }
        new RequestedJoinTreeOwner(name: 'Owner', node: root).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List owners = RequestedJoinTreeOwner.createCriteria().list((Closure) criteria.clone())

        then: 'Hibernate 5 lists the owner for each child that the block matches'
        owners*.name == ['Owner', 'Owner'] // Hibernate 7: ['Owner']
        Hibernate.isInitialized(owners.first().node.children) == childrenLoaded
        owners.first().node.children*.name.sort() == children

        where:
        description                | criteria                                        || childrenLoaded | children
        'a block without a type'   | { node { children { like('name', 'c%') } } }    || true           | ['c1', 'c2']       // Hibernate 7: the children are not loaded, and hold ['c1', 'c2', 'x3'] when they are read
        'a block with a join type' | { node { children(0) { like('name', 'c%') } } } || false          | ['c1', 'c2', 'x3']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

        then: 'Hibernate 5 lists a player for each player of the team, without a null row, and counts the players of a team with a club' // Hibernate 7: each player once, two null rows, and a count and a total of the six rows
        rows.findAll { it != null }*.name.sort() == ['Arsenal Player', 'Arsenal Player', 'Chelsea Player', 'MU Player', 'Second Arsenal Player', 'Second Arsenal Player']
        rows.count { it == null } == 0
        rows.findAll { it != null }.every { Hibernate.isInitialized(it.team.players) }
        Player.createCriteria().count((Closure) criteria.clone()) == 4
        Player.createCriteria().list(max: 10, (Closure) criteria.clone()).totalCount == 4
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'deleteAll of an entity with a composite identifier fails with a message for a requested join through a join table'() {
        given:
        new RequestedJoinCompositeItem(code: 'A', region: 'EU').addToTags(name: 'red').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the instances are deleted by their identifiers, which a composite identifier is not'
        RequestedJoinCompositeItem.where { code == 'A' }.join('tags', JoinType.INNER).deleteAll()

        then: 'Hibernate 5 fails on the identifier of the entity, which it does not have' // Hibernate 7: UnsupportedOperationException, whose message names the composite identifier
        final NullPointerException e = thrown()
        e.message == 'Cannot invoke "org.grails.datastore.mapping.model.PersistentProperty.getName()" because the return value of "org.grails.datastore.mapping.model.PersistentEntity.getIdentity()" is null'
    }

    @IgnoreIf({ instance.leftJoinSort })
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
        resultOf { RequestedJoinCompositeItem.list(sort: 'region').collect { it.region + ':' + it.label } } == 'NullPointerException: Cannot invoke "org.grails.datastore.mapping.model.PersistentProperty.getName()" because the return value of "org.grails.datastore.mapping.model.PersistentEntity.getIdentity()" is null' // Hibernate 7: ['EU:changed', 'US:null']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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
        final changed = resultOf { write == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll() }
        manager.session.clear()

        then: 'Hibernate 5 fails on the identifier of the entity, which it does not have, so no item is changed' // Hibernate 7: 2, and the items of the column itemsWithHibernate7
        changed == 'NullPointerException: Cannot invoke "org.grails.datastore.mapping.model.PersistentProperty.getName()" because the return value of "org.grails.datastore.mapping.model.PersistentEntity.getIdentity()" is null'
        RequestedJoinCompositeItem.list().collect { it.code + it.region + ':' + it.label }.sort() == ['AEU:red', 'AUS:green', 'BEU:red']

        where:
        write       | description                                    | subquery                                                                                                                            || itemsWithHibernate7
        'updateAll' | 'a property'                                   | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('name', JoinType.INNER); eq('name', 'red') }.property('name') }      || ['AEU:changed', 'AUS:green', 'BEU:changed']
        'deleteAll' | 'a property'                                   | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('name', JoinType.INNER); eq('name', 'red') }.property('name') }      || ['AUS:green']
        'updateAll' | 'a property of a collection with a join table' | { new DetachedCriteria(RequestedJoinCompositeItem).build { join('tags.name', JoinType.INNER); eq('code', 'B') }.property('label') } || ['AEU:changed', 'AUS:green', 'BEU:changed']
        'deleteAll' | 'a property of a collection with a join table' | { new DetachedCriteria(RequestedJoinCompositeItem).build { join('tags.name', JoinType.INNER); eq('code', 'B') }.property('label') } || ['AUS:green']
        'updateAll' | 'a path that names no property'                | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('bogus', JoinType.INNER); eq('name', 'red') }.property('name') }     || ['AEU:changed', 'AUS:green', 'BEU:changed']
        'deleteAll' | 'a path that names no property'                | { new DetachedCriteria(RequestedJoinCompositeTag).build { join('bogus', JoinType.INNER); eq('name', 'red') }.property('name') }     || ['AUS:green']
    }

    void '#api keeps an empty collection requested with LEFT when sorting by it'() {
        when:
        final result = query.call('Playerless First Team', [fetch: [players: JoinType.LEFT], sort: sort])
        final results = result instanceof List ? result : result == null ? [] : [result]

        then:
        results*.name == ['Playerless First Team']
        results.first().players.empty

        where:
        [api, sort] << [['findAllWhere', 'findWhere', 'findAll by example', 'find by example'], ['players.name', ['players.name': 'asc', name: 'asc']]].combinations()
        query = exampleQuery(api)
    }

    void '#api keeps every collection element when its requested left sort has pagination #paged'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final arguments = [fetch: [players: JoinType.LEFT], sort: 'players.name']
        if (paged) {
            arguments.max = 2
            arguments.offset = 1
        }

        when:
        final result = query.call('Squad Team', arguments)
        final results = result instanceof List ? result : [result]

        then:
        results.every { it?.name == 'Squad Team' }
        results.size() == 1
        results.first().players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']

        where:
        [api, paged] << [['findAllWhere', 'findWhere', 'findAll by example', 'find by example'], [false, true]].combinations()
        query = exampleQuery(api)
    }

    private static Closure exampleQuery(String api) {
        switch (api) {
            case 'findAllWhere':
                return { String name, Map arguments -> Team.findAllWhere([name: name], arguments) }
            case 'findWhere':
                return { String name, Map arguments -> Team.findWhere([name: name], arguments) }
            case 'findAll by example':
                return { String name, Map arguments -> Team.findAll(new Team(name: name), arguments) }
            default:
                return { String name, Map arguments -> Team.find(new Team(name: name), arguments) }
        }
    }

    void '#api returns distinct roots for typed #joinType fetch of #path with sort #sort and pagination #paged'() {
        given:
        final first = new Team(name: 'Typed fetch team').save(failOnError: true)
        final second = new Team(name: 'Typed fetch team').save(failOnError: true)
        final empty = new Team(name: 'Typed fetch team').save(failOnError: true)
        savePlayer('Typed A', first)
        savePlayer('Typed B', first)
        new Player(name: 'Typed C', team: first).save(validate: false, flush: true)
        savePlayer('Typed D', second)
        final expectedIds = joinType == JoinType.LEFT ? [first.id, second.id, empty.id] : [first.id, second.id]
        final expectedPlayers = [(first.id): ['Typed A', 'Typed B', 'Typed C'], (second.id): ['Typed D'], (empty.id): []]
        manager.session.clear()

        when:
        final results = exampleQuery(api).call('Typed fetch team', [fetch: [(path): joinType]] + sort + (paged ? [max: 100] : [:]))

        then:
        results*.id.sort() == expectedIds.sort()
        results.every { it.players*.name.sort() == expectedPlayers[it.id] }

        where:
        [api, path, joinType, sort, paged] << [
                ['findAll by example', 'findAllWhere'],
                ['players', 'players.contract'],
                [JoinType.LEFT, JoinType.INNER],
                [[:], [sort: 'id'], [sort: 'name'], [sort: 'players.name'], [sort: ['players.name': 'asc', id: 'asc']]],
                [false, true],
        ].combinations()
    }

    void '#api retains plain #fetch collection multiplicity with typed to-one #typedToOne and pagination #paged'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final fetches = [players: fetch] + (typedToOne ? [club: JoinType.LEFT] : [:])
        manager.session.clear()

        when:
        final results = exampleQuery(api).call('Squad Team', [sort: 'id', fetch: fetches] + (paged ? [max: 100] : [:]))

        then:
        results*.name == Collections.nCopies(api == 'findAll by example' ? 3 : 1, 'Squad Team')
        results.every { it.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract'] }

        where:
        [api, fetch, typedToOne, paged] << [['findAll by example', 'findAllWhere'], ['join', 'eager'], [false, true], [false, true]].combinations()
    }

    void '#api keeps both players when a requested LEFT collection sort has a one-row page'() {
        given:
        final team = new Team(name: 'One-row page team').save(failOnError: true)
        savePlayer('Page A', team)
        savePlayer('Page B', team)
        manager.session.clear()

        when:
        final arguments = [max: 1, sort: 'players.name', fetch: [players: JoinType.LEFT]]
        final result = exampleQuery(api).call('One-row page team', arguments)
        final results = result instanceof List ? result : [result]

        then:
        results*.name == ['One-row page team']
        results.first().players*.name.sort() == ['Page A', 'Page B']

        where:
        api << ['findAllWhere', 'findWhere', 'findAll by example', 'find by example']
    }

    void 'example API #api loads complete #path collections with typed #joinType and page #paging without an association sort'() {
        given:
        final first = new Team(name: 'Paged team').save(failOnError: true)
        final second = new Team(name: 'Paged team').save(failOnError: true)
        [first, second].eachWithIndex { Team team, int index ->
            ['A', 'B', 'C'].each { String suffix -> savePlayer("Player ${index} ${suffix}", team) }
        }
        final expectedPlayers = [(first.id): ['Player 0 A', 'Player 0 B', 'Player 0 C'],
                               (second.id): ['Player 1 A', 'Player 1 B', 'Player 1 C']]
        final expectedIds = paging.offset ? [second.id] : paging.max || api in ['findWhere', 'find by example'] ? [first.id] : [first.id, second.id]
        manager.session.clear()

        when:
        final result = query.call('Paged team', [sort: 'id', fetch: [(path): joinType]] + paging)
        final results = result instanceof List ? result : [result]

        then:
        results*.id.unique() == expectedIds
        results.every { it.players*.name.sort() == expectedPlayers[it.id] }

        where:
        [api, path, joinType, paging] << [
                ['findAllWhere', 'findWhere', 'findAll by example', 'find by example'],
                ['players', 'players.contract'],
                [JoinType.LEFT, JoinType.INNER],
                [[:], [max: 1], [max: 1, offset: 1], [offset: 1]],
        ].combinations()
        query = exampleQuery(api)
    }

    void 'example API #api keeps #teamName through a nested LEFT sort with map #sortMap and pagination #paged'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final uncontracted = new Team(name: 'Uncontracted Team').save(failOnError: true)
        new Player(name: 'Uncontracted Player', team: uncontracted).save(validate: false, flush: true)
        manager.session.clear()
        final arguments = [fetch: ['players.contract': JoinType.LEFT],
                               sort: sortMap ? ['players.contract.salary': 'asc', name: 'asc'] : 'players.contract.salary']
        if (paged) {
            arguments.max = 2
            arguments.offset = teamName == 'Squad Team' ? 1 : 0
        }

        when:
        final result = query.call(teamName, arguments)
        final results = result instanceof List ? result : result == null ? [] : [result]

        then: 'neither a missing collection nor a missing nested association removes the matching team'
        results*.name == Collections.nCopies(expectedRows, teamName)

        and: 'a limited sort does not initialize a partial collection'
        results.every { Hibernate.isInitialized(it.players) == (!paged && api in ['findAllWhere', 'findAll by example']) }
        results.every { it.players*.name.sort() == players }
        results.every { it.players.findAll { it.contract == null }*.name.sort() == missingContracts }

        where:
        [api, sortMap, paged, teamName, players, missingContracts] << [
                ['findAllWhere', 'findWhere', 'findAll by example', 'find by example'],
                [false, true],
                [false, true],
                [
                        ['Playerless First Team', [], []],
                        ['Uncontracted Team', ['Uncontracted Player'], ['Uncontracted Player']],
                        ['Squad Team', ['Squad Player A', 'Squad Player B', 'Squad Player without contract'], ['Squad Player without contract']],
                ],
        ].combinations().collect { List row -> row[0..2] + row[3] }
        query = exampleQuery(api)
        expectedRows = 1
    }

    void 'example API #api keeps an explicit intermediate INNER before a nested LEFT with map #sortMap and reversed requests #reverse'() {
        given:
        final team = new Team(name: 'Uncontracted Team').save(failOnError: true)
        new Player(name: 'Uncontracted Player', team: team).save(validate: false, flush: true)
        manager.session.clear()
        final fetch = reverse ? ['players.contract': JoinType.LEFT, players: JoinType.INNER] : [players: JoinType.INNER, 'players.contract': JoinType.LEFT]
        final arguments = [fetch: fetch, sort: sortMap ? ['players.contract.salary': 'asc', name: 'asc'] : 'players.contract.salary']

        when:
        final empty = query.call('Playerless First Team', arguments)
        final uncontracted = query.call('Uncontracted Team', arguments)
        final results = uncontracted instanceof List ? uncontracted : [uncontracted]

        then:
        !empty
        results*.name == ['Uncontracted Team']
        results.first().players*.name == ['Uncontracted Player']
        results.first().players.every { it.contract == null }

        where:
        [api, sortMap, reverse] << [['findAllWhere', 'findWhere', 'findAll by example', 'find by example'], [false, true], [false, true]].combinations()
        query = exampleQuery(api)
    }

    void 'example API #api does not infer a LEFT sort join from the unresolved path #path'() {
        when:
        final withoutFetch = query.call('Playerless First Team', [sort: 'players.contract.salary'])
        final withFetch = query.call('Playerless First Team', [fetch: [(path): JoinType.LEFT], sort: 'players.contract.salary'])

        then: 'an unresolved fetch keeps the default sort behavior of the compatibility setting'
        (withFetch instanceof List ? withFetch*.name : withFetch?.name) == (withoutFetch instanceof List ? withoutFetch*.name : withoutFetch?.name)

        where:
        [api, path] << [['findAllWhere', 'findWhere', 'findAll by example', 'find by example'], ['playersExtra.contract', 'players.missing']].combinations()
        query = exampleQuery(api)
    }

    void 'a criteria #ordering by #sortProperty keeps the left join of #path from #request with pagination #paged'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final arguments = paged ? [max: 10] : [:]
        if (request == 'fetch') {
            arguments.fetch = [(path): JoinType.LEFT]
        }
        if (ordering == 'sort') {
            arguments.sort = sortProperty
        }
        else if (ordering == 'sort map') {
            arguments.sort = [(sortProperty): 'asc', name: 'asc']
        }

        when:
        final results = Team.createCriteria().list(arguments) {
            if (request == 'before') {
                join(path, JoinType.LEFT)
            }
            if (ordering == 'order') {
                order(sortProperty)
            }
            else if (ordering == 'Query.Order') {
                order(Query.Order.asc(sortProperty))
            }
            if (request == 'after') {
                join(path, JoinType.LEFT)
            }
        }

        then: 'the empty collection stays and the collection sort retains its row multiplicity'
        results*.name.countBy { it } == ALL_TEAMS.collectEntries { [(it): 1] } + ['Squad Team': 3]

        and: 'pagination cannot initialize a collection from limited joined rows'
        results.every { Hibernate.isInitialized(it.players) == !paged }
        results.find { it.name == 'Playerless First Team' }.players.empty
        results.find { it.name == 'Squad Team' }.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']

        where:
        [paths, request, ordering, paged] << [[['players', 'players.name'], ['players.contract', 'players.contract.salary'], ['players.contract', 'players.name']],
                                            ['fetch', 'before', 'after'], ['order', 'Query.Order', 'sort', 'sort map'], [false, true]].combinations()
        path = paths[0]
        sortProperty = paths[1]
    }

    void 'a requested left join of #path sorted by #sortProperty keeps the complete collection on a small page at offset #offset'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.createCriteria().list(max: 2, offset: offset, sort: sortProperty, fetch: [(path): JoinType.LEFT]) {
            eq('name', 'Squad Team')
        }

        then:
        results*.name == ['Squad Team', 'Squad Team']
        !Hibernate.isInitialized(results.first().players)
        results.first().players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']

        where:
        [paths, offset] << [[['players', 'players.name'], ['players.contract', 'players.contract.salary'], ['players.contract', 'players.name']], [0, 1]].combinations()
        path = paths[0]
        sortProperty = paths[1]
    }

    void 'a bare #source #mode fetch keeps a nested LEFT #ordering by #sortProperty with pagination #paged'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final arguments = paged ? [max: 10] : [:]
        if (source == 'argument') {
            arguments.fetch = [players: mode, 'players.contract': JoinType.LEFT]
        }
        if (ordering == 'sort') {
            arguments.sort = sortProperty
        }
        else if (ordering == 'sort map') {
            arguments.sort = [(sortProperty): 'asc', name: 'asc']
        }

        when:
        final results = Team.createCriteria().list(arguments) {
            if (source != 'argument') {
                join('players.contract', JoinType.LEFT)
                if (source == 'select') {
                    select('players')
                }
                else if (source == 'join') {
                    join('players')
                }
                else {
                    fetchMode('players', mode == 'select' ? FetchMode.SELECT : FetchMode.JOIN)
                }
            }
            if (ordering == 'order') {
                order(sortProperty)
            }
            else if (ordering == 'Query.Order') {
                order(Query.Order.asc(sortProperty))
            }
        }

        then:
        results*.name.countBy { it } == ALL_TEAMS.collectEntries { [(it): 1] } + ['Squad Team': 3]
        !paged || results.every { !Hibernate.isInitialized(it.players) }
        results.find { it.name == 'Squad Team' }.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']

        where:
        [loading, ordering, sortProperty, paged] << [[['argument', 'select'], ['argument', 'join'], ['argument', 'lazy'], ['argument', 'eager'],
                                                    ['select', 'select'], ['join', 'join'], ['fetchMode', 'select'], ['fetchMode', 'join']],
                                                   ['sort', 'sort map', 'order', 'Query.Order'], ['players.name', 'players.contract.salary'], [false, true]].combinations()
        source = loading[0]
        mode = loading[1]
    }

    void 'a nested LEFT #request preserves its common association with a sibling #ordering and pagination #paged'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final arguments = paged ? [max: 10] : [:]
        if (request == 'fetch') {
            arguments.fetch = ['players.contract': JoinType.LEFT]
        }
        if (ordering == 'sort') {
            arguments.sort = 'players.team.name'
        }
        else if (ordering == 'sort map') {
            arguments.sort = ['players.team.name': 'asc', name: 'asc']
        }

        when:
        final results = Team.createCriteria().list(arguments) {
            if (request == 'join') {
                join('players.contract', JoinType.LEFT)
            }
            if (ordering == 'order') {
                order('players.team.name')
            }
            else if (ordering == 'Query.Order') {
                order(Query.Order.asc('players.team.name'))
            }
        }

        then: 'only the shared association is implied LEFT; the sibling follows the setting'
        results*.name.countBy { it } == (leftJoinSort ? ALL_TEAMS : TEAMS_WITH_PLAYERS).collectEntries { [(it): 1] } + ['Squad Team': 3]
        !paged || results.every { !Hibernate.isInitialized(it.players) }
        results.find { it.name == 'Squad Team' }.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']

        where:
        [request, ordering, paged] << [['fetch', 'join'], ['sort', 'sort map', 'order', 'Query.Order'], [false, true]].combinations()
    }

    void 'a nested LEFT criteria #sortForm by #sortProperty respects the intermediate #request request'() {
        given:
        saveTeamWithAPlayerWithoutContract()
        final arguments = [sort: sortForm == 'map' ? [(sortProperty): 'asc', name: 'asc'] : sortProperty]
        if (request == 'fetch') {
            arguments.fetch = [players: 'lazy']
        }

        when:
        final results = Team.createCriteria().list(arguments) {
            join('players', JoinType.INNER)
            if (request == 'join') {
                join('players')
            }
            else if (request == 'select') {
                select('players')
            }
            else if (request == 'fetchMode') {
                fetchMode('players', org.hibernate.FetchMode.SELECT)
            }
            join('players.contract', JoinType.LEFT)
        }

        then:
        results*.name.unique().sort() == ((leftJoinSort && request != 'inner' ? ALL_TEAMS : TEAMS_WITH_PLAYERS) + 'Squad Team').sort()

        where:
        [request, sortProperty, sortForm] << [['inner', 'join', 'select', 'fetchMode', 'fetch'], ['players.contract.salary', 'players.name', 'players.team.name'], ['string', 'map']].combinations()
    }

    void 'a nested LEFT criteria #sortForm by #sortProperty retains an intermediate association predicate'() {
        when:
        final sort = sortForm == 'map' ? [(sortProperty): 'asc', name: 'asc'] : sortProperty
        final results = Team.createCriteria().list(sort: sort, fetch: ['players.contract': JoinType.LEFT]) {
            or {
                eq('name', 'Playerless First Team')
                players { eq('name', 'Arsenal Player') }
            }
        }

        then:
        results*.name == ['Arsenal First Team']

        where:
        [sortProperty, sortForm] << [['players.contract.salary', 'players.name', 'players.team.name'], ['string', 'map']].combinations()
    }

    void 'a nested LEFT #request keeps the intermediate alias join type for #sortForm by #sortProperty with left alias #leftAlias'() {
        given:
        final arguments = [sort: sortForm == 'map' ? [(sortProperty): 'asc', name: 'asc'] : sortProperty]
        if (request == 'fetch') {
            arguments.fetch = ['players.contract': JoinType.LEFT]
        }

        when:
        final results = Team.createCriteria().list(arguments) {
            createAlias('players', 'p', leftAlias ? CriteriaSpecification.LEFT_JOIN : CriteriaSpecification.INNER_JOIN)
            if (request == 'join') {
                join('players.contract', JoinType.LEFT)
            }
        }

        then:
        results*.name.sort() == (leftAlias && (!sortProperty.endsWith('team.name') || leftJoinSort) ? ALL_TEAMS : TEAMS_WITH_PLAYERS)

        where:
        [request, sortProperty, sortForm, leftAlias] << [['fetch', 'join'], ['players.name', 'p.name', 'players.team.name', 'p.team.name'], ['string', 'map'], [false, true]].combinations()
    }

    void 'a nested LEFT to-one criteria #ordering keeps a missing nested association'() {
        when:
        final arguments = ordering == 'sort' ? [sort: 'team.club.name'] : ordering == 'map' ? [sort: ['team.club.name': 'asc', name: 'asc']] : [:]
        final results = Player.createCriteria().list(arguments) {
            join('team.club', JoinType.LEFT)
            if (ordering == 'order') {
                order('team.club.name')
            }
            else if (ordering == 'Query.Order') {
                order(Query.Order.asc('team.club.name'))
            }
        }

        then:
        results*.name.sort() == ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']

        where:
        ordering << ['sort', 'map', 'order', 'Query.Order']
    }

    void 'a replacement fetch mode restores the collection-sort compatibility behavior'() {
        when:
        final arguments = request == 'fetch' ? [sort: 'players.name', fetch: [players: 'join']] : [sort: 'players.name']
        final results = Team.createCriteria().list(arguments) {
            join('players', JoinType.LEFT)
            if (request == 'join') {
                join('players')
            }
            else if (request == 'select') {
                select('players')
            }
        }

        then:
        results*.name.sort() == (leftJoinSort ? ALL_TEAMS : TEAMS_WITH_PLAYERS)

        where:
        request << ['fetch', 'join', 'select']
    }

    void 'criteria arguments apply #paging before the requested #joinType fetch of #path'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.withSession { session ->
            final criteria = session.createCriteria(Team)
            criteria.add(Restrictions.like('name', '%Team'))
            GrailsHibernateUtil.populateArgumentsForCriteria(manager.hibernateDatastore, Team, criteria,
                    paging + [sort: 'name', order: 'desc', fetch: [(path): joinType]], manager.hibernateDatastore.mappingContext.conversionService)
            criteria.list()
        }

        then:
        results*.name == expected
        results.every { !Hibernate.isInitialized(it.players) }
        results.findAll { it.name == 'Squad Team' }.every { it.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract'] }

        where:
        [path, joinType, paging] << [['players', 'players.contract'], [JoinType.LEFT, JoinType.INNER], [[max: 2], [max: 1, offset: 1], [offset: 2]]].combinations()
        expected = paging.offset == 2 ? (joinType == JoinType.LEFT ? ['Playerless First Team', 'MU First Team', 'Chelsea First Team', 'Arsenal First Team'] :
                ['MU First Team', 'Chelsea First Team', 'Arsenal First Team']) : paging.offset == 1 ? ['Squad Team'] : ['Unattached First Team', 'Squad Team']
    }

    void 'a paged criteria requested join keeps every element of a collection on its path'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final results = Team.createCriteria().list(max: 2, offset: offset, fetch: ['players.contract': joinType]) {
            order('name', 'desc')
        }
        final squad = results.find { it.name == 'Squad Team' }

        then:
        squad != null
        squad.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']

        where:
        [joinType, offset] << [[JoinType.LEFT, JoinType.INNER], [0, 1]].combinations()
    }

    void 'a paged detached criteria keeps the alias of the queried class when the total is read'() {
        when:
        final results = new DetachedCriteria(Team, 't').eq('t.name', 'Arsenal First Team').list(max: 2)

        then:
        results*.name == ['Arsenal First Team']
        results.totalCount == 1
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

    void 'a bulk #operation applies the join requested by a subquery inside a junction'() {
        given:
        new Team(name: 'Bulk linked', club: Club.findByName('Arsenal')).save(failOnError: true)
        new Team(name: 'Bulk unlinked').save(failOnError: true, flush: true)
        manager.session.clear()
        final subquery = Team.where { name ==~ 'Bulk%' }.join('club', JoinType.INNER).id()
        final query = {
            new DetachedCriteria(Team).build {
                or {
                    inList('id', subquery)
                    eq('name', 'No matching team')
                }
            }
        }

        expect:
        query.call().list()*.name == ['Bulk linked']

        when:
        final changed = operation == 'update' ? query.call().updateAll(name: 'Bulk updated') : query.call().deleteAll()
        manager.session.clear()

        then:
        changed == 1
        Team.findByName('Bulk unlinked') != null
        Team.findByName('Bulk linked') == null
        (Team.findByName('Bulk updated') != null) == (operation == 'update')

        where:
        operation << ['update', 'delete']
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

    @IgnoreIf({ instance.leftJoinSort })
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

    void 'a right join keeps one null row for each club that no team refers to'() {
        given:
        new Club(name: 'Another teamless club').save()
        new Club(name: 'Teamless').save(flush: true)
        manager.session.clear()

        when:
        final query = new DetachedCriteria(Team).join('club', JoinType.RIGHT)
        final results = query.list()

        then: 'the team without a club is left out, and the club without a team adds a row without a team'
        results.findAll { it != null }*.name.sort() == TEAMS_WITH_A_CLUB
        results.count { it == null } == 2
        query.count() == 6

        and:
        query.list(max: 10).count { it == null } == 2
        query.list(max: 10).totalCount == 6
    }

    void 'a right join that criteria on the association make keeps one null row for each club that no team refers to when a fetch mode replaced it'() {
        given:
        new Club(name: 'Another teamless club').save()
        new Club(name: 'Teamless').save(flush: true)
        manager.session.clear()

        when:
        final query = Team.where { club.name ==~ '%' }.join('club', JoinType.RIGHT).join('club')
        final results = query.list()

        then: 'the right join is kept for the criteria, so each club without a team adds a row without a team'
        results.findAll { it != null }*.name.sort() == TEAMS_WITH_A_CLUB
        results.count { it == null } == 2
        query.count() == 6

        and:
        query.list(max: 10).count { it == null } == 2
        query.list(max: 10).totalCount == 6
    }

    void 'an alias named like an association does not take the place of the join that the query requests for the association'() {
        given: 'an alias of the players named club, and an alias of the club named players'
        final aliasNamedClub = new DetachedCriteria(Team).build { createAlias('players', 'club') }.join('club', JoinType.INNER)
        final aliasNamedPlayers = new DetachedCriteria(Team).build { createAlias('club', 'players') }.join('players', JoinType.INNER)
        final teamsWithAClubAndPlayers = TEAMS_WITH_A_CLUB.intersect(TEAMS_WITH_PLAYERS).sort()

        expect: 'both joins are inner joins, so the team without a club and the team without players are left out'
        aliasNamedClub.list()*.name.sort() == teamsWithAClubAndPlayers
        aliasNamedClub.count() == 3
        aliasNamedPlayers.list()*.name.sort() == teamsWithAClubAndPlayers
        aliasNamedPlayers.count() == 3
        Team.where { name ==~ '%First%' }.list(fetch: [club: JoinType.INNER]) { createAlias('players', 'club') }*.name.sort() == teamsWithAClubAndPlayers
    }

    void 'a paged #api with a requested #joinType join through a collection keeps its elements'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final arguments = [max: 2, offset: offset, sort: 'name', order: 'desc']
        final results = api == 'nested' ? Player.where { name ==~ '%' }.list(arguments + [fetch: ['team.players': joinType]]) :
                api == 'detached' ? new DetachedCriteria(Team).join('players.contract', joinType).list(arguments) :
                        Team.where { name ==~ '%' }.list(arguments + [fetch: ['players.contract': joinType]])
        final squad = api == 'nested' ? results.find { it.team.name == 'Squad Team' }.team : results.find { it.name == 'Squad Team' }

        then:
        squad != null
        squad.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']

        where:
        [joinType, offset, api] << [[JoinType.INNER, JoinType.LEFT], [0, 1], ['where', 'detached', 'nested']].combinations()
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

    void 'a copied query keeps its replacement fetch mode when the original requests another join type'() {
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

        expect: 'a fetched collection repeats the post for each element in some of the queries'
        query.call()*.title.unique() == ['Tagged post']

        where:
        description           | query
        'a where query'       | { AssociationJoinTypePost.where { title ==~ '%post' }.join('tags', JoinType.INNER).list() }
        'the fetch argument'  | { AssociationJoinTypePost.where { title ==~ '%post' }.list(fetch: [tags: JoinType.INNER]) }
        'a criteria query'    | { AssociationJoinTypePost.createCriteria().list { like('title', '%post'); join('tags', JoinType.INNER) } }
        'a dynamic finder'    | { AssociationJoinTypePost.findAllByTitleLike('%post', [fetch: [tags: JoinType.INNER]]) }
        'findAll by example'  | { AssociationJoinTypePost.findAll(new AssociationJoinTypePost(), [fetch: [tags: JoinType.INNER]]) }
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'deleteAll applies a requested join of basic values before deleting their collection rows'() {
        given:
        new AssociationJoinTypePost(title: 'First tagged post', tags: ['x', 'y']).save(failOnError: true)
        new AssociationJoinTypePost(title: 'First untagged post').save(failOnError: true)
        new AssociationJoinTypePost(title: 'Other post', tags: ['z']).save(failOnError: true, flush: true)
        manager.session.clear()
        final query = AssociationJoinTypePost.where { title ==~ 'First%' }.join('tags', joinType)

        when:
        final listed = query.list()*.title
        final deleted = resultOf { query.deleteAll() }
        manager.session.clear()

        then: 'Hibernate 5 deletes the post before the rows of its tags, which their foreign key refuses, so no post is deleted' // Hibernate 7: 1, and the posts ['First untagged post', 'Other post']
        listed == ['First tagged post']
        deleted == 'DataIntegrityViolationException: could not execute statement'
        AssociationJoinTypePost.list(sort: 'title')*.title == ['First tagged post', 'First untagged post', 'Other post']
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

        and: 'a where query returns each player once, and a criteria query once for each player of the fetched team'
        players.size() == rows

        and: 'the team of each player is fetched, with all of its players'
        players.every { Hibernate.isInitialized(it.team) && Hibernate.isInitialized(it.team.players) }
        players.find { it.name == 'Squad Player A' }.team.players.size() == 3

        where:
        api                | query                                                                                                              || rows
        'a where query'    | { Player.where { name ==~ '%Player%' }.join('team.players.contract', JoinType.INNER).list() }                      || 7
        'a criteria query' | { Player.createCriteria().list { like('name', '%Player%'); join('team.players.contract', JoinType.INNER) } }       || 13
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

    @IgnoreIf({ instance.leftJoinSort })
    void 'a criteria query fetches the #association that join requests also for the path of an alias, as on 8.0.x: #description'() {
        when:
        final List<Team> results = query.call()

        then: 'the association of each team is loaded with the query, before anything reads it, unless Hibernate 5 joins it only for an inner join alias'
        results.collect { Hibernate.isInitialized(it."${association}") }.unique() == [loaded]
        results*.name.sort() == expected

        where:
        description                                       | association | query                                                                                              || loaded | expected
        'an alias with a left join, then join'            | 'players'   | { Team.createCriteria().list { createAlias('players', 'p', 1); join('players', JoinType.LEFT) } }  || true   | ALL_TEAMS
        'join, then an alias with a left join'            | 'players'   | { Team.createCriteria().list { join('players', JoinType.LEFT); createAlias('players', 'p', 1) } }  || true   | ALL_TEAMS
        'join, then an alias with an inner join'          | 'players'   | { Team.createCriteria().list { join('players', JoinType.LEFT); createAlias('players', 'p', 0) } }  || true   | ALL_TEAMS          // Hibernate 7: TEAMS_WITH_PLAYERS
        'an alias with a left join, then a fetch mode'    | 'players'   | { Team.createCriteria().list { createAlias('players', 'p', 1); join('players') } }                 || true   | ALL_TEAMS
        'an alias with an inner join, then an inner join' | 'players'   | { Team.createCriteria().list { createAlias('players', 'p', 0); join('players', JoinType.INNER) } } || false  | TEAMS_WITH_PLAYERS // Hibernate 7: the players are loaded
        'an alias of the club with a left join'           | 'club'      | { Team.createCriteria().list { createAlias('club', 'c', 1); join('club', JoinType.LEFT) } }        || true   | ALL_TEAMS
        'an alias of the club with an inner join'         | 'club'      | { Team.createCriteria().list { createAlias('club', 'c', 0); join('club', JoinType.INNER) } }       || true   | TEAMS_WITH_A_CLUB
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    void 'count and the total of a paged criteria query count the instances that a join type replaced by a fetch mode keeps'() {
        when:
        final page = Team.createCriteria().list(max: 2, sort: 'name') {
            join('club', JoinType.LEFT)
            join('club')
            or {
                club { eq('name', 'Arsenal') }
                eq('name', 'Unattached First Team')
            }
        }
        final count = Team.createCriteria().count {
            join('club', JoinType.LEFT)
            join('club')
            or {
                club { eq('name', 'Arsenal') }
                eq('name', 'Unattached First Team')
            }
        }

        then:
        page*.name == ['Arsenal First Team', 'Playerless First Team']
        page.totalCount == 3
        count == 3
    }

    void 'a join type that a fetch mode replaced in a criteria query does not join the association by itself'() {
        expect: 'without criteria on the club, the fetch mode alone decides, and an inner join leaves out no team'
        Team.createCriteria().list { like('name', '%First%'); join('club', JoinType.INNER); join('club') }*.name.sort() == ALL_TEAMS
        Team.createCriteria().count { like('name', '%First%'); join('club', JoinType.INNER); select('club') } == ALL_TEAMS.size()
    }

    void 'a join type that a fetch mode replaced in a criteria query does not change the join that a join type requested below the association makes'() {
        given:
        final root = new AssociationJoinTypeCategory(name: 'Root category').save(failOnError: true)
        final child = new AssociationJoinTypeCategory(name: 'Child category', parent: root).save(failOnError: true)
        new AssociationJoinTypeCategory(name: 'Grandchild category', parent: child).save(failOnError: true, flush: true)
        final allCategories = ['Child category', 'Grandchild category', 'Root category']

        expect: 'the left join of parent.parent joins the parent with a left join, which keeps the category without a parent'
        AssociationJoinTypeCategory.createCriteria().list {
            join('parent', JoinType.INNER)
            join('parent')
            join('parent.parent', JoinType.LEFT)
        }*.name.sort() == allCategories
        AssociationJoinTypeCategory.where { name ==~ '%category' }
                .join('parent', JoinType.INNER)
                .join('parent')
                .join('parent.parent', JoinType.LEFT)
                .list()*.name.sort() == allCategories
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
        query."$method"(fetch: [club: JoinType.LEFT]) != null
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
        results.every { !Hibernate.isInitialized(it.players) }
        results.every { it.players.size() == 1 }
        query.join('players', joinType).count() == 4

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    @Requires({ instance.leftJoinSort })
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

    void 'a left join that #description requests for a collection that the query has criteria on does not fetch the collection'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        when:
        final List<Team> results = query.call()

        then:
        results*.name == ['Squad Team']

        and: 'the criteria do not leave players out of the collection'
        !Hibernate.isInitialized(results.first().players)
        results.first().players.size() == 3

        where:
        description          | query
        'the fetch argument' | { Team.where { players { name == 'Squad Player A' } }.list(fetch: [players: JoinType.LEFT]) }
        'join'               | { Team.where { players { name == 'Squad Player A' } }.join('players', JoinType.LEFT).list() }
        'join, with a sort'  | { Team.where { players { name == 'Squad Player A' } }.join('players', JoinType.LEFT).sort('players.name').list() }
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
        results.findAll { it != null }.sort() == ['Arsenal', 'Chelsea', 'Manchester United']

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

    void 'a criteria sort keeps an explicitly requested left join from #request'() {
        when:
        final results = query.call()

        then:
        results*.name.sort() == expected
        results.totalCount == expected.size()

        where:
        request      | query                                                                                                                          | expected
        'fetch'      | { Team.createCriteria().list(max: 10, sort: 'club.name', fetch: [club: JoinType.LEFT]) {} }                                       | ALL_TEAMS
        'join'       | { Team.createCriteria().list(max: 10, sort: 'club.name') { join('club', JoinType.LEFT) } }                                         | ALL_TEAMS
        'fetch and order' | { Team.createCriteria().list(max: 10, fetch: [club: JoinType.LEFT]) { order('club.name') } }                              | ALL_TEAMS
        'join after order' | { Team.createCriteria().list(max: 10) { order('club.name'); join('club', JoinType.LEFT) } }                            | ALL_TEAMS
        'nested fetch' | { Player.createCriteria().list(max: 10, sort: 'team.club.name', fetch: ['team.club': JoinType.LEFT]) {} }                     | ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']
        'nested join'  | { Player.createCriteria().list(max: 10, sort: 'team.club.name') { join('team.club', JoinType.LEFT) } }                       | ['Arsenal Player', 'Chelsea Player', 'MU Player', 'Unattached Player']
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

    @Requires({ instance.leftJoinSort })
    void 'a criteria query ordered by a collection fetches the collection with the join type that #description'() {
        when:
        final List<Team> results = query.call()

        then:
        results*.name == expected

        and: 'the collection is fetched'
        results.every { Hibernate.isInitialized(it.players) }

        where:
        description                               | query                                                                                                                || expected
        'join requests before the order'          | { Team.createCriteria().list { like('name', '%First%'); join('players', JoinType.INNER); order('players.name') } }  || TEAMS_WITH_PLAYERS
        'join requests after the order'           | { Team.createCriteria().list { like('name', '%First%'); order('players.name'); join('players', JoinType.INNER) } }  || TEAMS_WITH_PLAYERS
        'join requests with a right join'         | { Team.createCriteria().list { like('name', '%First%'); join('players', JoinType.RIGHT); order('players.name') } }  || TEAMS_WITH_PLAYERS
        'join requests with a left join'          | { Team.createCriteria().list { like('name', '%First%'); join('players', JoinType.LEFT); order('players.name') } }   || ['Playerless First Team'] + TEAMS_WITH_PLAYERS
        'the fetch argument requests'             | { Team.createCriteria().list(fetch: [players: JoinType.INNER]) { like('name', '%First%'); order('players.name') } } || TEAMS_WITH_PLAYERS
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

        and: 'the limited rows do not initialize a partial collection'
        results.every { !Hibernate.isInitialized(it.players) }
        results.every { it.players.size() == 1 }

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
        results*.name.unique().sort() == (TEAMS_WITH_PLAYERS + 'Squad Team').sort()
        count == 5
        paged.totalCount == 5

        and: 'returned once for each of its players, as a criteria query returns an instance for a fetched collection'
        results.size() == 7

        and: 'the paged query loads the collection separately and returns each root once'
        paged.size() == 5

        and: 'the inner join does not leave the player without a contract out of the fetched collection'
        Hibernate.isInitialized(squad.players)
        squad.players*.name.sort() == ['Squad Player A', 'Squad Player B', 'Squad Player without contract']
    }

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    void 'a requested inner join reuses the alias of a criteria query'() {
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

    void 'criteria on an association use its requested inner join'() {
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

    void '#api applies the inner join that the fetch argument requests to a sort by the association'() {
        when:
        final List<Team> results = query.call()

        then:
        results*.name.sort() == TEAMS_WITH_A_CLUB
        results*.club*.name == ['Arsenal', 'Arsenal', 'Chelsea', 'Manchester United']

        where:
        api                  | query
        'findAll by example' | { Team.findAll(new Team(), [sort: 'club.name', fetch: [club: JoinType.INNER]]) }
        'list'               | { Team.list(sort: 'club.name', fetch: [club: JoinType.INNER]) }
        'a paged list'       | { Team.list(sort: 'club.name', max: 10, fetch: [club: JoinType.INNER]) }
    }

    void 'static list keeps the requested LEFT join when sorting by #sort'() {
        when:
        final results = Team.list(sort: sort, fetch: [(association): JoinType.LEFT])

        then:
        results*.name.sort() == ALL_TEAMS
        results.every { it."$association" == null || Hibernate.isInitialized(it."$association") }
        association != 'players' || results.every { it.players.size() == (it.name == 'Playerless First Team' ? 0 : 1) }

        where:
        association | sort
        'club'      | 'club.name'
        'players'   | 'players.name'
    }

    void '#api sorted by an association does not find an instance without it when the fetch argument requests an inner join'() {
        expect:
        query.call() == expected

        where:
        api               | query                                                                                                            || expected
        'findAllWhere'    | { Team.findAllWhere([name: 'Unattached First Team'], [sort: 'club.name', fetch: [club: JoinType.INNER]]) }      || []
        'findWhere'       | { Team.findWhere([name: 'Unattached First Team'], [sort: 'club.name', fetch: [club: JoinType.INNER]]) }         || null
        'find by example' | { Team.find(new Team(name: 'Unattached First Team'), [sort: 'club.name', fetch: [club: JoinType.INNER]]) }     || null
    }

    void '#api applies an inner join that the fetch argument requests for #path without a sort'() {
        given:
        saveTeamWithAPlayerWithoutContract()

        expect:
        query.call()*.name.unique().sort() == expected

        where:
        api                  | path               | query                                                                                         || expected
        'findAll by example' | 'club'             | { Team.findAll(new Team(), [fetch: [club: JoinType.INNER]]) }                                || TEAMS_WITH_A_CLUB + 'Squad Team'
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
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

    @IgnoreIf({ instance.leftJoinSort })
    void '#api with #path is not a fetch mode, and the query selects it as on 8.0.x'() {
        given: 'a book with an author, and one whose component has none'
        final king = new AssociationJoinTypeEmbeddedAuthor(name: 'King').save(failOnError: true)
        new AssociationJoinTypeEmbeddedBook(title: 'It', details: new AssociationJoinTypeEmbeddedBookDetails(isbn: '1', author: king)).save(failOnError: true)
        new AssociationJoinTypeEmbeddedBook(title: 'Anonymous', details: new AssociationJoinTypeEmbeddedBookDetails(isbn: '3')).save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'Hibernate 5 does not select the path, so the queries return the books and the players themselves'
        resultOf(query) == expected

        where:
        api                                              | path             | query                                                                                                     || expected
        'select of a criteria query'                     | 'details'        | { AssociationJoinTypeEmbeddedBook.createCriteria().list { select('details') }*.isbn.sort() }              || 'MissingPropertyException: No such property: isbn for class: AssociationJoinTypeEmbeddedBook' // Hibernate 7: ['1', '3']
        'select of a where query'                        | 'details'        | { AssociationJoinTypeEmbeddedBook.where { title ==~ '%' }.select('details').list()*.isbn.sort() }         || 'MissingPropertyException: No such property: isbn for class: AssociationJoinTypeEmbeddedBook' // Hibernate 7: ['1', '3']
        'select in the fetch argument of a where query'  | 'details'        | { AssociationJoinTypeEmbeddedBook.where { title ==~ '%' }.list(fetch: [details: 'select'])*.isbn.sort() } || 'MissingPropertyException: No such property: isbn for class: AssociationJoinTypeEmbeddedBook' // Hibernate 7: ['1', '3']
        'lazy in the fetch argument of a dynamic finder' | 'details'        | { AssociationJoinTypeEmbeddedBook.findAllByTitleLike('%', [fetch: [details: 'lazy']])*.isbn.sort() }      || 'MissingPropertyException: No such property: isbn for class: AssociationJoinTypeEmbeddedBook' // Hibernate 7: ['1', '3']
        'select of a criteria query'                     | 'details.author' | { AssociationJoinTypeEmbeddedBook.createCriteria().list { select('details.author') }*.name }              || 'MissingPropertyException: No such property: name for class: AssociationJoinTypeEmbeddedBook' // Hibernate 7: ['King']
        'select of a where query'                        | 'details.author' | { AssociationJoinTypeEmbeddedBook.where { title ==~ '%' }.select('details.author').list()*.name }         || 'MissingPropertyException: No such property: name for class: AssociationJoinTypeEmbeddedBook' // Hibernate 7: ['King']
        'select of a criteria query'                     | 'team.'          | { Player.createCriteria().list { select('team.') }*.name.sort() }                                         || PLAYERS_WITH_A_TEAM                                                                           // Hibernate 7: TEAMS_WITH_PLAYERS
        'select of a where query'                        | 'team.'          | { Player.where { name ==~ '%Player' }.select('team.').list()*.name.sort() }                               || PLAYERS_WITH_A_TEAM                                                                           // Hibernate 7: TEAMS_WITH_PLAYERS
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'select inside an association block is not a fetch mode, and the query selects as on 8.0.x: #description'() {
        expect: 'Hibernate 5 projects nothing, so the queries return the instances of the queried class'
        resultOf(query) == expected

        where:
        description                                    | query                                                                                             || expected
        'a property of the queried class'              | { Team.createCriteria().list { players { select('club') } }*.name.sort() }                        || TEAMS_WITH_PLAYERS     // Hibernate 7: ['Arsenal', 'Chelsea', 'Manchester United']
        'a property of the queried class with a match' | { Team.createCriteria().list { players { eq('name', 'Arsenal Player'); select('club') } }*.name } || ['Arsenal First Team'] // Hibernate 7: ['Arsenal']
        'a property of the class of a nested block'    | { Player.createCriteria().list { team { players { select('team') } } }*.name.sort() }             || PLAYERS_WITH_A_TEAM    // Hibernate 7: TEAMS_WITH_PLAYERS
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'list rejects the fetch mode #mode for #path, as without an association before it on the path'() {
        when:
        final names = Player.list(fetch: [(path): mode])*.name.sort()

        then: 'Hibernate 5 lists the players, as without the fetch argument' // Hibernate 7: IllegalArgumentException
        names == PLAYERS_WITH_A_TEAM

        where:
        path          | mode
        'team.bogus'  | 'join'
        'team.name'   | 'join'
        'bogus'       | 'join'
        'team.'       | 'join'
        'team.club.'  | 'join'
        'team.club.'  | 'eager'
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'list rejects an invalid fetch mode in #fetch, also next to a fetch or a join type that it runs as a criteria query'() {
        when:
        final names = entity.list(sort: 'name', fetch: fetch)*.name

        then: 'Hibernate 5 lists the instances, as for the invalid fetch mode alone' // Hibernate 7: IllegalArgumentException, as for the invalid fetch mode alone
        names == expected

        where:
        entity               | fetch                                       || expected
        Player               | ['team.club': 'join', 'team.': 'join']      || PLAYERS_WITH_A_TEAM
        Player               | ['team.': 'join', 'team.club': 'join']      || PLAYERS_WITH_A_TEAM
        Player               | ['team.club': 'join', bogus: 'join']        || PLAYERS_WITH_A_TEAM
        RequestedJoinBagTeam | [members: 'join', bogus: 'join']            || []
        RequestedJoinBagTeam | [bogus: 'join', members: 'join']            || []
        Team                 | [club: JoinType.LEFT, bogus: 'join']        || ALL_TEAMS
        Team                 | [bogus: 'eager', club: JoinType.INNER]      || TEAMS_WITH_A_CLUB
        Player               | [team: JoinType.LEFT, 'team.club.': 'join'] || PLAYERS_WITH_A_TEAM
    }

    void 'a join type requested for a property that is not an association is ignored'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(fetch: [name: JoinType.INNER])

        then:
        results*.name.sort() == ALL_TEAMS
    }

    @IgnoreIf({ instance.leftJoinSort })
    void 'a join type requested for a path that ends with a dot is ignored by #api, as on 8.0.x'() {
        expect: 'Hibernate 5 joins the association before the dot with the join type, so the teams without a club or without players are left out'
        query.call() == expected

        where:
        api                    | query                                                                                                     || expected
        'a where query'        | { Team.where { name ==~ '%First%' }.join('players.', JoinType.INNER).list()*.name.sort() }                || TEAMS_WITH_PLAYERS        // Hibernate 7: ALL_TEAMS
        'the count of a query' | { Team.where { name ==~ '%First%' }.join('players.', JoinType.INNER).count() }                            || TEAMS_WITH_PLAYERS.size() // Hibernate 7: ALL_TEAMS.size()
        'updateAll'            | { Team.where { name ==~ '%First%' }.join('club.', JoinType.INNER).updateAll(name: 'Updated First Team') } || TEAMS_WITH_A_CLUB.size()  // Hibernate 7: ALL_TEAMS.size()
    }

    @IgnoreIf({ instance.leftJoinSort })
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
        'criteria that name the alias'               | { new DetachedCriteria(Team, 't').eq('t.name', 'MU First Team').list(max: 2) }                                     || 1
        'criteria that name it and an inner join'    | { new DetachedCriteria(Team, 't').eq('t.name', 'MU First Team').join('players', JoinType.INNER).list(max: 2) }     || 1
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
    void 'a left join of a collection that criteria use, #description'() {
        given:
        saveSquads()

        when:
        final List<AssociationJoinTypeSquad> results = query.call()

        then:
        results*.name.unique().sort() == squads
        results.every { !Hibernate.isInitialized(it."$filtered") }
        fetched.every { String squadName, Map<String, List<String>> collections ->
            final squad = results.find { it.name == squadName }
            collections.every { String collection, List<String> elements ->
                Hibernate.isInitialized(squad."$collection") && squad."$collection"*.name.sort() == elements
            }
        }

        where:
        description                                                  | query                                                                                                                                             | filtered   | squads            | fetched
        'nothing else fetched'                                       | { AssociationJoinTypeSquad.where { players { kind == 'Regular' } }.join('players', JoinType.LEFT).list() }                                        | 'players'  | ['Full']          | [:]
        'fetching a collection of the same class'                    | { AssociationJoinTypeSquad.where { players { kind == 'Regular' } }.join('players', JoinType.LEFT).join('reserves').list() }                       | 'players'  | ['Full']          | [Full: [reserves: ['Reserve']]]
        'fetching a collection of the same class with the argument'  | { AssociationJoinTypeSquad.where { players { kind == 'Regular' } }.list(fetch: [players: JoinType.LEFT, reserves: 'join']) }                      | 'players'  | ['Full']          | [Full: [reserves: ['Reserve']]]
        'fetching a collection of another class'                     | { AssociationJoinTypeSquad.where { players { kind == 'Regular' } }.join('players', JoinType.LEFT).join('trophies').list() }                       | 'players'  | ['Full']          | [Full: [trophies: ['Cup']]]
        'fetching a collection that comes first in the entity'       | { AssociationJoinTypeSquad.where { reserves { kind == 'Reserve' } }.join('reserves', JoinType.LEFT).join('players').list() }                      | 'reserves' | ['Bench', 'Full'] | [Full: [players: ['Regular']], Bench: [players: []]]
        'with criteria that accept a missing element'                | { AssociationJoinTypeSquad.where { players { kind == null } }.join('players', JoinType.LEFT).list() }                                             | 'players'  | ['Bench']         | [:]
        'with criteria that accept a missing element, fetching more' | { AssociationJoinTypeSquad.where { players { kind == null } }.join('players', JoinType.LEFT).join('reserves').list() }                            | 'players'  | ['Bench']         | [Bench: [reserves: ['Bench reserve']]]
        'sorted by a third collection, fetching another'             | { AssociationJoinTypeSquad.where { players { kind == 'Regular' } }.join('players', JoinType.LEFT).join('trophies').list(sort: 'reserves.name') }  | 'players'  | ['Full']          | [Full: [trophies: ['Cup']]]
    }

    void 'a left join of a collection that criteria use loads a collection fetched through another collection after the query'() {
        given:
        saveSquads()

        when:
        final results = AssociationJoinTypeSquad.where { players { kind == 'Regular' } }.list(fetch: [players: JoinType.LEFT, 'reserves.medals': JoinType.LEFT])

        then:
        results*.name == ['Full']
        !Hibernate.isInitialized(results.first().players)
        Hibernate.isInitialized(results.first().reserves)
        Hibernate.isInitialized(results.first().reserves.first().medals)
        results.first().reserves.first().medals*.name == ['Gold']
    }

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
class AssociationJoinTypeCategory {
    String name
    AssociationJoinTypeCategory parent

    static constraints = {
        parent nullable: true
    }
}

// Its decapitalized name collides with the first generated alias of a requested bulk join.
@Entity
class Join0_0 {
    String name
    AssociationJoinTypeTag category

    static constraints = {
        category nullable: true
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

@Entity
class AssociationJoinTypeEmbeddedBook {
    String title
    AssociationJoinTypeEmbeddedBookDetails details
    static embedded = ['details']
}

class AssociationJoinTypeEmbeddedBookDetails {
    String isbn
    AssociationJoinTypeEmbeddedAuthor author
    static constraints = {
        author nullable: true
    }
}

@Entity
class AssociationJoinTypeEmbeddedAuthor {
    String name
}

class AssociationJoinTypeSqlCapture implements StatementInspector {
    final List<String> statements = Collections.synchronizedList([])

    @Override
    String inspect(String sql) {
        statements.add(sql)
        sql
    }
}
