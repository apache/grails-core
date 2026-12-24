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
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import spock.lang.Requires
import spock.lang.Shared

import jakarta.persistence.criteria.JoinType
import org.hibernate.FetchMode
import org.hibernate.FlushMode
import org.hibernate.Hibernate
import org.hibernate.jpa.AvailableHints
import org.hibernate.resource.jdbc.spi.StatementInspector

/**
 * A sort by a property of an association must not leave out the instances whose association is null.
 */
class AssociationSortSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    @Shared
    final AssociationSortSqlCapture sqlCapture = new AssociationSortSqlCapture()

    /**
     * Whether the specification runs with the {@code grails.gorm.leftJoinAssociationSort} setting, with which
     * a sort by a property of an association joins the association with a left join
     */
    protected boolean isLeftJoinSort() {
        false
    }

    void setupSpec() {
        manager.grailsConfig.grails.gorm.leftJoinAssociationSort = leftJoinSort
        manager.grailsConfig.hibernate.session_factory.statement_inspector = sqlCapture
        manager.registerDomainClasses(Club, Team, Player, Contract, AssociationSortBook, AssociationSortAuthor,
                AssociationSortOwner, AssociationSortScore, AssociationSortPet, AssociationSortEmployee, AssociationSortLeague,
                AssociationSortBoard, AssociationSortCard, AssociationSortBoardLabel, AssociationSortCardLabel)
    }

    void setup() {
        ['Manchester United': 'Bruno', 'Arsenal': 'Bukayo', 'Chelsea': 'Cole'].each { clubName, playerName ->
            final club = new Club(name: clubName).save()
            final team = new Team(club: club, name: "${clubName} First Team").save()
            new Player(name: playerName, team: team, contract: new Contract(salary: 1)).save()
        }
        final team = new Team(name: 'Unattached First Team').save(failOnError: true)
        new Player(name: 'Unattached Player', team: team, contract: new Contract(salary: 1)).save(failOnError: true)
        final king = new AssociationSortAuthor(name: 'King').save(failOnError: true)
        final adams = new AssociationSortAuthor(name: 'Adams').save(failOnError: true)
        new AssociationSortBook(title: 'It', details: new AssociationSortBookDetails(isbn: '1', author: king)).save(failOnError: true)
        new AssociationSortBook(title: 'Guide', details: new AssociationSortBookDetails(isbn: '2', author: adams)).save(failOnError: true)
        new AssociationSortBook(title: 'Anonymous', details: new AssociationSortBookDetails(isbn: '3')).save(failOnError: true)
        [Ann: [1, 9], Bob: [9, 1]].each { ownerName, scores ->
            final owner = new AssociationSortOwner(name: ownerName)
            owner.addToScores(round: 'first', score: scores[0])
            owner.addToScores(round: 'second', score: scores[1])
            owner.save(failOnError: true)
            new AssociationSortPet(name: "${ownerName}'s pet", owner: owner).save(failOnError: true)
        }
        manager.session.flush()
        manager.session.clear()
    }

    @Requires({ instance.leftJoinSort })
    void 'list sorted by #sort keeps a team without a club'() {
        when:
        final results = Team.list(sort: sort)

        then:
        'Unattached First Team' in results*.name

        and: 'the other teams are sorted by their club'
        results*.name - 'Unattached First Team' == expected

        where:
        sort        || expected
        'club.name' || ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
        'club.id'   || ['Manchester United First Team', 'Arsenal First Team', 'Chelsea First Team']
    }

    @Requires({ instance.leftJoinSort })
    void 'list sorted by a nested association property keeps a player whose team has no club'() {
        when:
        final results = Player.list(sort: 'team.club.name', order: 'desc')

        then:
        'Unattached Player' in results*.name
        results*.name - 'Unattached Player' == ['Bruno', 'Cole', 'Bukayo']
    }

    void 'list sorted by a map sorts by every entry of the map'() {
        given:
        new Team(club: Club.findByName('Arsenal'), name: 'Arsenal Second Team').save(failOnError: true, flush: true)

        when:
        final results = Team.list(sort: ['club.name': 'asc', name: 'desc'])

        then:
        results*.name - 'Unattached First Team' == ['Arsenal Second Team', 'Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
    }

    void 'a paged list sorted by an association property returns the teams that it counts'() {
        when:
        final results = Team.list(sort: 'club.name', max: 10)

        then:
        results.size() == (leftJoinSort ? 4 : 3)
        results.totalCount == (leftJoinSort ? 4 : 3)
    }

    void 'a criteria page counts the rows selected by its association sort in either setting mode'() {
        when:
        final page = Team.createCriteria().list(max: 2, sort: 'club.name') { like('name', '%First%') }

        then:
        page.size() == 2
        page.totalCount == (leftJoinSort ? 4 : 3)
    }

    void '#api retains the association sort joins when counting'() {
        expect:
        query.call() == (leftJoinSort ? 4 : 3)

        where:
        api              | query
        'where'          | { Team.where { name ==~ '%First%' }.sort('club.name').count() }
        'count arguments' | { Team.where { name ==~ '%First%' }.count(sort: 'club.name') }
        'nested path'    | { Player.where { name ==~ '%' }.sort('team.club.name').count() }
    }

    @Requires({ instance.leftJoinSort })
    void 'a criteria query with pagination arguments sorted by an association property keeps a team without a club'() {
        when:
        final results = Team.createCriteria().list(sort: 'club.name', max: 10) {
            like('name', '%First%')
        }

        then:
        'Unattached First Team' in results*.name
        results*.name - 'Unattached First Team' == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
        results.totalCount == 4
    }

    @Requires({ instance.leftJoinSort })
    void 'a criteria query with pagination arguments sorted by a nested association property keeps a player whose team has no club'() {
        when:
        final results = Player.createCriteria().list(sort: 'team.club.name', max: 10) {
            like('name', '%')
        }

        then:
        'Unattached Player' in results*.name
        results*.name - 'Unattached Player' == ['Bukayo', 'Cole', 'Bruno']
        results.totalCount == 4
    }

    @Requires({ instance.leftJoinSort })
    void 'a criteria query with pagination arguments sorted by a nested association property reuses a join of the criteria'() {
        when:
        final results = Player.createCriteria().list(sort: 'team.club.name', order: 'desc', max: 10) {
            team {
                like('name', '%First%')
            }
        }

        then:
        'Unattached Player' in results*.name
        results*.name - 'Unattached Player' == ['Bruno', 'Cole', 'Bukayo']
        results.totalCount == 4
    }

    @Requires({ instance.leftJoinSort })
    void 'an order by an association property in a criteria query keeps a team without a club'() {
        when:
        final results = Team.createCriteria().list {
            like('name', '%First%')
            order('club.name')
        }

        then:
        'Unattached First Team' in results*.name
        results*.name - 'Unattached First Team' == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
    }

    void 'an order inside an association block of a criteria query sorts by the property of the association'() {
        when:
        final results = Team.withCriteria {
            club {
                order('name', direction)
            }
        }

        then: 'the block joins the association with an inner join'
        results*.name == expected

        where:
        direction || expected
        'asc'     || ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
        'desc'    || ['Manchester United First Team', 'Chelsea First Team', 'Arsenal First Team']
    }

    void 'an order inside an association block of #junction sorts by the property of the association'() {
        when:
        final results = Team.withCriteria {
            "$junction" {
                club {
                    like('name', pattern)
                    order('name', 'desc')
                }
            }
        }

        then:
        results*.name == ['Manchester United First Team', 'Chelsea First Team', 'Arsenal First Team']

        where:
        junction | pattern
        'and'    | '%'
        'or'     | '%'
        'not'    | 'no club has this name'
    }

    void 'an order inside a nested association block of a junction sorts by the property of the association'() {
        when:
        final results = Player.withCriteria {
            or {
                team {
                    club {
                        like('name', '%')
                        order('name', 'desc')
                    }
                }
            }
        }

        then:
        results*.name == ['Bruno', 'Cole', 'Bukayo']
    }

    void 'an order inside a junction of an association block sorts by the property of the association'() {
        when:
        final results = Player.withCriteria {
            team {
                or {
                    club {
                        like('name', '%')
                        order('name', 'desc')
                    }
                }
            }
        }

        then:
        results*.name == ['Bruno', 'Cole', 'Bukayo']
    }

    void 'an order inside an association block of #junction comes before an order that is declared after the block'() {
        when:
        final results = Team.withCriteria {
            "$junction" {
                club {
                    like('name', pattern)
                    order('name', 'desc')
                }
                order('name')
            }
        }

        then: 'the orders keep the place they were declared in, as they do outside a junction'
        results*.name == ['Manchester United First Team', 'Chelsea First Team', 'Arsenal First Team']

        where:
        junction | pattern
        'and'    | '%'
        'or'     | '%'
        'not'    | 'no club has this name'
    }

    void 'an order inside an association block of a junction comes after an order that is declared before the block'() {
        when:
        final results = Team.withCriteria {
            and {
                order('name')
                club {
                    like('name', '%')
                    order('name', 'desc')
                }
            }
        }

        then:
        results*.name == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
    }

    void 'the orders of nested association blocks of a junction keep the place they were declared in'() {
        when:
        final results = Player.withCriteria {
            or {
                team {
                    club {
                        like('name', '%')
                        order('name', 'desc')
                    }
                    order('name')
                }
                order('name')
            }
        }

        then:
        results*.name == ['Bruno', 'Cole', 'Bukayo']
    }

    void 'a junction restricts by an association and by a property next to it'() {
        expect: 'the builder evaluates the closure of a junction as it evaluates any other closure'
        Team.withCriteria {
            or {
                club {
                    eq('name', 'Arsenal')
                }
                eq('name', 'Chelsea First Team')
            }
            order('name')
        }*.name == ['Arsenal First Team', 'Chelsea First Team']
    }

    void 'an association block inside a junction is joined with the #joinType join #request'() {
        given: 'an employee without a manager and one managed by her'
        final ann = new AssociationSortEmployee(name: 'Ann').save(failOnError: true)
        new AssociationSortEmployee(name: 'Bob', manager: ann).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = query.call()

        then: 'the join type that the query requests for the association before the junction applies to the block, also over a join type of the block'
        results*.name.sort() == expected
        results.totalCount == expected.size()

        where:
        request                                                                          | joinType | query || expected
        'that join requests before the junction'                                         | 'left'   | { -> Team.createCriteria().list(max: 10) { join('club', JoinType.LEFT); or { club { eq('name', 'Arsenal') }; isNull('club') } } } || ['Arsenal First Team', 'Unattached First Team']
        'that createAlias requests before the junction'                                  | 'left'   | { -> Team.createCriteria().list(max: 10) { createAlias('club', 'c', 1); or { club { eq('name', 'Arsenal') }; isNull('club') } } } || ['Arsenal First Team', 'Unattached First Team']
        'that join requests before a nested junction'                                    | 'left'   | { -> Team.createCriteria().list(max: 10) { join('club', JoinType.LEFT); and { or { club { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Arsenal First Team', 'Unattached First Team']
        'that join requests before the junction, over the inner join of the block'       | 'left'   | { -> Team.createCriteria().list(max: 10) { join('club', JoinType.LEFT); or { club(0) { eq('name', 'Arsenal') }; isNull('club') } } } || ['Arsenal First Team', 'Unattached First Team']
        'that createAlias requests before the junction, over the inner join of the block' | 'left'   | { -> Team.createCriteria().list(max: 10) { createAlias('club', 'c', 1); or { club(0) { eq('name', 'Arsenal') }; isNull('club') } } } || ['Arsenal First Team', 'Unattached First Team']
        'that join requests before the junction, over the left join of the block'        | 'inner'  | { -> Team.createCriteria().list(max: 10) { join('club', JoinType.INNER); or { club(1) { eq('name', 'Arsenal') }; isNull('club') } } } || ['Arsenal First Team']
        'of the block itself without a request'                                          | 'left'   | { -> Team.createCriteria().list(max: 10) { or { club(1) { eq('name', 'Arsenal') }; isNull('club') } } } || ['Arsenal First Team', 'Unattached First Team']
        'that join requests for its path before a junction around the enclosing block'    | 'left'   | { -> Player.createCriteria().list(max: 10) { join('team.club', JoinType.LEFT); or { team { club(0) { eq('name', 'Arsenal') } }; eq('name', 'Unattached Player') } } } || ['Bukayo', 'Unattached Player']
        'that createAlias requests for its path before a junction around the enclosing block' | 'left' | { -> Player.createCriteria().list(max: 10) { createAlias('team.club', 'tc', 1); or { team { club(0) { eq('name', 'Arsenal') } }; eq('name', 'Unattached Player') } } } || ['Bukayo', 'Unattached Player']
        'that join requests for its path after a junction around the enclosing block'     | 'left'   | { -> Player.createCriteria().list(max: 10) { or { team { club(0) { eq('name', 'Arsenal') } }; eq('name', 'Unattached Player') }; join('team.club', JoinType.LEFT) } } || ['Bukayo', 'Unattached Player']
        'that join requests for its path, over the inner join of a block in the enclosing block' | 'left' | { -> Player.createCriteria().list(max: 10) { join('team.club', JoinType.LEFT); team { or { club(0) { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Bukayo', 'Unattached Player']
        'that join requests for its path after the enclosing block'                      | 'left'   | { -> Player.createCriteria().list(max: 10) { team { or { club(0) { eq('name', 'Arsenal') }; isNull('club') } }; join('team.club', JoinType.LEFT) } } || ['Bukayo', 'Unattached Player']
        'that join requests for its path, over the left join of a block in the enclosing block' | 'inner' | { -> Player.createCriteria().list(max: 10) { join('team.club', JoinType.INNER); team { or { club(1) { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Bukayo']
        'that join requests for its path, for a block in the enclosing block without a join type' | 'left' | { -> Player.createCriteria().list(max: 10) { join('team.club', JoinType.LEFT); team { or { club { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Bukayo', 'Unattached Player']
        'that the enclosing block requests after the junction'                            | 'left'   | { -> Player.createCriteria().list(max: 10) { team { or { club(0) { eq('name', 'Arsenal') }; isNull('club') }; join('club', JoinType.LEFT) } } } || ['Bukayo', 'Unattached Player']
        'of a block in the enclosing block without a request'                             | 'left'   | { -> Player.createCriteria().list(max: 10) { team { or { club(1) { eq('name', 'Arsenal') }; isNull('club') } } } } || ['Bukayo', 'Unattached Player']
        'that join requests for a self-referencing block'                                | 'inner'  | { -> AssociationSortEmployee.createCriteria().list(max: 10) { join('manager', JoinType.INNER); or { manager { eq('name', 'Ann') }; eq('name', 'Ann') } } } || ['Bob']
        'that createAlias requests for a self-referencing block'                         | 'inner'  | { -> AssociationSortEmployee.createCriteria().list(max: 10) { createAlias('manager', 'm', 0); or { manager { eq('name', 'Ann') }; eq('name', 'Ann') } } } || ['Bob']
        'of a self-referencing block without a request'                                  | 'left'   | { -> AssociationSortEmployee.createCriteria().list(max: 10) { or { manager { eq('name', 'Ann') }; eq('name', 'Ann') } } } || ['Ann', 'Bob']
    }

    void 'select inside #junction is the fetch mode of the association and the query returns #expectedClass.simpleName instances'() {
        when:
        final results = query.call()

        then: 'as on 8.0.0, where the criteria evaluated the closure of the junction themselves'
        results.every { expectedClass.isInstance(it) }
        results*.name == expected

        where:
        junction                     | expectedClass | query || expected
        'or'                         | Team          | { -> Team.withCriteria { or { select('club'); eq('name', 'Arsenal First Team'); eq('name', 'Chelsea First Team') } }.sort { it.name } } || ['Arsenal First Team', 'Chelsea First Team']
        'or of a sorted query'       | Team          | { -> Team.withCriteria { or { select('club'); eq('name', 'Arsenal First Team'); eq('name', 'Chelsea First Team') }; order('name') } } || ['Arsenal First Team', 'Chelsea First Team']
        'an association block in or' | Player        | { -> Player.withCriteria { or { team { select('club'); eq('name', 'Arsenal First Team') } } } } || ['Bukayo']
    }

    void 'projections inside #junction are those of the criteria and the query returns #expectedClass.simpleName instances'() {
        when:
        final results = query.call()

        then: 'as on 8.0.0, where the criteria evaluated the closure of the junction themselves'
        results.every { expectedClass.isInstance(it) }
        results*.name.sort() == expected

        where:
        junction                     | expectedClass | query || expected
        'or'                         | Team          | { -> Team.withCriteria { or { projections { property('name') }; eq('name', 'Arsenal First Team'); eq('name', 'Chelsea First Team') } } } || ['Arsenal First Team', 'Chelsea First Team']
        'or of a paged query'        | Team          | { -> Team.createCriteria().list(max: 10) { or { projections { property('name') }; eq('name', 'Arsenal First Team') } } } || ['Arsenal First Team']
        'and'                        | Team          | { -> Team.withCriteria { and { projections { property('name') }; eq('name', 'Arsenal First Team') } } } || ['Arsenal First Team']
        'not'                        | Team          | { -> Team.withCriteria { not { projections { property('name') }; eq('name', 'Arsenal First Team') } } } || ['Chelsea First Team', 'Manchester United First Team', 'Unattached First Team']
        'an association block in or' | Player        | { -> Player.withCriteria { or { team { projections { property('name') }; eq('name', 'Arsenal First Team') } } } } || ['Bukayo']
    }

    void 'an association block inside #junction joins its association without fetching it: #criteria'() {
        given: 'a board and its cards, which both have labels in a bag'
        saveBoardsWithLabels()

        when:
        final boards = query.call()

        then: 'as on 8.0.0, the query fetches neither bag, so it can restrict by both'
        boards*.name.sort() == expected
        boards.every { !Hibernate.isInitialized(it.cards) && !Hibernate.isInitialized(it.labels) }

        where:
        junction | criteria                                                                         | query || expected
        'or'     | "or { cards { eq('name', 'card1') }; labels { eq('name', 'board-tag') } }"       | { -> AssociationSortBoard.withCriteria { or { cards { eq('name', 'card1') }; labels { eq('name', 'board-tag') } } } } || ['b1']
        'or'     | "list(max: 10) { or { cards { ... }; labels { ... } } }"                         | { -> AssociationSortBoard.createCriteria().list(max: 10) { or { cards { eq('name', 'card1') }; labels { eq('name', 'board-tag') } } } } || ['b1']
        'or'     | "or { cards(1) { eq('name', 'card1') }; labels(1) { eq('name', 'board-tag') } }" | { -> AssociationSortBoard.withCriteria { or { cards(1) { eq('name', 'card1') }; labels(1) { eq('name', 'board-tag') } } } } || ['b1']
        'and'    | "and { cards { eq('name', 'card1') }; labels { eq('name', 'board-tag') } }"      | { -> AssociationSortBoard.withCriteria { and { cards { eq('name', 'card1') }; labels { eq('name', 'board-tag') } } } } || ['b1']
        'or'     | "or { cards { like('name', 'card%') }; eq('name', 'b2') }"                       | { -> AssociationSortBoard.withCriteria { or { cards { like('name', 'card%') }; eq('name', 'b2') } } } || ['b1', 'b2']
    }

    void 'join inside #junction gives its join type to the criteria and fetches nothing: #criteria'() {
        given: 'a board and its cards, which both have labels in a bag'
        saveBoardsWithLabels()

        when:
        final boards = query.call()

        then: 'as on 8.0.0, where the criteria evaluated the closure of the junction themselves, the join fetches no bag, so the query can join both bags of a board'
        boards*.name.sort() == expected
        boards.every { Hibernate.isInitialized(it.cards) == ('cards' in fetched) && !Hibernate.isInitialized(it.labels) }

        where:
        junction | criteria                                                                                                   | fetched   | query || expected
        'or'     | "or { join('cards', JoinType.LEFT); join('labels', JoinType.LEFT); eq('name', 'b1') }"                     | []        | { -> AssociationSortBoard.withCriteria { or { join('cards', JoinType.LEFT); join('labels', JoinType.LEFT); eq('name', 'b1') } } } || ['b1']
        'or'     | "list(max: 10) { or { join('cards', JoinType.LEFT); join('labels', JoinType.LEFT); eq('name', 'b1') } }"   | []        | { -> AssociationSortBoard.createCriteria().list(max: 10) { or { join('cards', JoinType.LEFT); join('labels', JoinType.LEFT); eq('name', 'b1') } } } || ['b1']
        'or'     | "or { join('cards'); join('labels'); eq('name', 'b1') }"                                                   | []        | { -> AssociationSortBoard.withCriteria { or { join('cards'); join('labels'); eq('name', 'b1') } } } || ['b1']
        'and'    | "and { join('cards', JoinType.LEFT); join('labels', JoinType.LEFT); eq('name', 'b1') }"                    | []        | { -> AssociationSortBoard.withCriteria { and { join('cards', JoinType.LEFT); join('labels', JoinType.LEFT); eq('name', 'b1') } } } || ['b1']
        'not'    | "not { join('cards', JoinType.LEFT); eq('name', 'b1') }"                                                   | []        | { -> AssociationSortBoard.withCriteria { not { join('cards', JoinType.LEFT); eq('name', 'b1') } } } || ['b2']
        'or'     | "cards { or { join('labels', JoinType.LEFT); eq('name', 'card1') } }, whose block fetches the cards"       | ['cards'] | { -> AssociationSortBoard.withCriteria { cards { or { join('labels', JoinType.LEFT); eq('name', 'card1') } } } } || ['b1']
    }

    void 'join without a join type inside or neither joins nor fetches the association: #criteria'() {
        when:
        final teams = query.call()

        then: 'as on 8.0.0, the query keeps the team without a club and loads no club'
        teams*.name.sort() == ['Arsenal First Team', 'Unattached First Team']
        teams.every { it.name == 'Unattached First Team' || !Hibernate.isInitialized(it.club) }
        !(teams instanceof PagedResultList) || teams.totalCount == 2

        where:
        criteria                                                                                    | query
        "or { join('club'); eq('name', 'Unattached First Team'); eq('name', 'Arsenal First Team') }" | { -> Team.withCriteria { or { join('club'); eq('name', 'Unattached First Team'); eq('name', 'Arsenal First Team') } } }
        "list(max: 10) { or { join('club'); ... } }"                                                | { -> Team.createCriteria().list(max: 10) { or { join('club'); eq('name', 'Unattached First Team'); eq('name', 'Arsenal First Team') } } }
    }

    void 'a block inside a junction inside the block of a collection does not fetch an association of the queried class with its name: #criteria'() {
        given: 'a board and its cards, which both have labels in a bag'
        saveBoardsWithLabels()

        when:
        final boards = query.call()

        then: 'the query fetches the cards of its block and not the labels of the board, as on 8.0.0'
        boards*.name.sort() == expected
        boards.every { !Hibernate.isInitialized(it.labels) }

        where:
        criteria                                          | query || expected
        'cards { or { labels { ... } } }'                 | { -> AssociationSortBoard.withCriteria { cards { or { labels { eq('name', 'urgent') } } } } } || ['b1']
        "cards { or { labels { ... }; eq('name', ..) } }" | { -> AssociationSortBoard.withCriteria { cards { or { labels { eq('name', 'urgent') }; eq('name', 'card2') } } } } || ['b1', 'b2']
    }

    @Requires({ instance.leftJoinSort })
    void 'a #api sorted by #sort keeps a player without a contract'() {
        given: 'the contract of a player has the key, so the player has no column to sort by'
        new Player(name: 'Free Agent', team: Team.findByName('Arsenal First Team')).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = api == 'list' ? Player.list(sort: sort) : Player.withCriteria { order(sort) }

        then: 'the contract is joined with a left join, also for its identifier'
        'Free Agent' in results*.name
        results.size() == 5

        where:
        [api, sort] << [['list', 'criteria query'], ['contract.id', 'contract.salary']].combinations()
    }

    void 'an order by the identifier of an association in a criteria query keeps the instances without it'() {
        given:
        new Player(name: 'No team').save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'the identifier is the foreign key, which is read without a join'
        Team.withCriteria {
            order('club.id', 'desc')
        }*.name.sort() == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team', 'Unattached First Team']
        Team.withCriteria {
            isNotNull('club')
            order('club.id', 'desc')
        }*.name == ['Chelsea First Team', 'Arsenal First Team', 'Manchester United First Team']

        and: 'the setting decides the join of the intermediate association'
        final players = Player.withCriteria {
            order('team.club.id')
        }*.name
        players.contains('No team') == leftJoinSort
        (players - 'No team').sort() == ['Bruno', 'Bukayo', 'Cole', 'Unattached Player']
    }

    void 'a block-local sort by club.#property honors a root #joinType request #request the block'() {
        when:
        final results = Player.createCriteria().list(max: 10) {
            if (request == 'before') {
                join('team.club', joinType)
            }
            team { order("club.$property") }
            if (request == 'after') {
                join('team.club', joinType)
            }
        }
        final names = results*.name

        then:
        names.contains('Unattached Player') == (joinType == JoinType.LEFT)
        names - 'Unattached Player' == (property == 'name' ? ['Bukayo', 'Cole', 'Bruno'] : ['Bruno', 'Bukayo', 'Cole'])
        results.totalCount == (joinType == JoinType.LEFT ? 4 : 3)

        where:
        [property, joinType, request] << [['name', 'id'], [JoinType.LEFT, JoinType.INNER], ['before', 'after']].combinations()
    }

    void 'findAllWhere and findWhere sort by a property of an association'() {
        expect: 'the sort argument is applied, as with Hibernate 5'
        Contract.findAllWhere([salary: 1G], [sort: 'player.name', order: 'desc'])*.player*.name ==
                ['Unattached Player', 'Cole', 'Bukayo', 'Bruno']
        Contract.findWhere([salary: 1G], [sort: 'player.name', order: 'desc']).player.name == 'Unattached Player'
        Contract.findWhere([salary: 1G], [sort: 'player.name']).player.name == 'Bruno'
    }

    void 'findAllWhere and findWhere sorted by an association property find a team without a club only with the setting'() {
        expect: 'the join of the sort is the join of the setting, as with Hibernate 5'
        Team.findAllWhere([name: 'Unattached First Team'], [sort: 'club.name'])*.name ==
                (leftJoinSort ? ['Unattached First Team'] : [])
        Team.findWhere([name: 'Unattached First Team'], [sort: 'club.name'])?.name ==
                (leftJoinSort ? 'Unattached First Team' : null)
    }

    void 'findAllWhere with a sort and max returns a plain list'() {
        when:
        final results = Team.findAllWhere([name: 'Arsenal First Team'], [sort: 'club.name', max: 2])

        then: 'as it does without a sort, and as with Hibernate 5'
        results*.name == ['Arsenal First Team']
        !(results instanceof PagedResultList)
    }

    void 'findAllWhere with #sort and max 0 lists nothing, as without a sort'() {
        expect: 'as on 8.0.0, where Hibernate returned no rows for the HQL query with max 0'
        Team.findAllWhere([name: 'Arsenal First Team'], args) == []

        where:
        sort               | args
        'no sort'          | [max: 0]
        'a sort by name'   | [max: 0, sort: 'name']
        'a sort by a club' | [max: '0', sort: 'club.name']
    }

    void '#method with #sort rejects #argument, as without a sort'() {
        when: 'the filter matches every contract'
        query.call()

        then: 'as on 8.0.0, where Hibernate rejected the value for the HQL query of a call with or without a sort, so the call does not list every contract'
        IllegalArgumentException e = thrown()
        e.message == message

        where:
        method         | sort                 | argument     | message                           | query
        'findAllWhere' | 'no sort'            | 'max: -1'    | 'Max results cannot be negative'  | { -> Contract.findAllWhere([salary: 1G], [max: -1]) }
        'findAllWhere' | 'a sort by salary'   | 'max: -1'    | 'Max results cannot be negative'  | { -> Contract.findAllWhere([salary: 1G], [max: -1, sort: 'salary']) }
        'findAllWhere' | 'a sort by a player' | "max: '-1'"  | 'Max results cannot be negative'  | { -> Contract.findAllWhere([salary: 1G], [max: '-1', sort: 'player.name']) }
        'findAllWhere' | 'no sort'            | 'offset: -1' | 'First result cannot be negative' | { -> Contract.findAllWhere([salary: 1G], [offset: -1]) }
        'findAllWhere' | 'a sort by salary'   | 'offset: -1' | 'First result cannot be negative' | { -> Contract.findAllWhere([salary: 1G], [offset: -1, sort: 'salary']) }
        'findAllWhere' | 'a sort by a player' | 'offset: -1' | 'First result cannot be negative' | { -> Contract.findAllWhere([salary: 1G], [max: 2, offset: -1, sort: 'player.name']) }
        'findWhere'    | 'no sort'            | 'offset: -1' | 'First result cannot be negative' | { -> Contract.findWhere([salary: 1G], [offset: -1]) }
        'findWhere'    | 'a sort by a player' | 'offset: -1' | 'First result cannot be negative' | { -> Contract.findWhere([salary: 1G], [offset: -1, sort: 'player.name']) }
    }

    void '#method sorted by #sort with readOnly returns a team whose change is not written'() {
        when:
        final Team team = query.call()
        team.name = 'Renamed Team'
        manager.session.flush()
        manager.session.clear()

        then: 'as without a sort'
        Team.findByName('Renamed Team') == null
        Team.findByName('Arsenal First Team') != null

        where:
        method         | sort        | query
        'findWhere'    | 'name'      | { Team.findWhere([name: 'Arsenal First Team'], [readOnly: true, sort: 'name']) }
        'findWhere'    | 'club.name' | { Team.findWhere([name: 'Arsenal First Team'], [readOnly: true, sort: 'club.name']) }
        'findAllWhere' | 'name'      | { Team.findAllWhere([name: 'Arsenal First Team'], [readOnly: true, sort: 'name']).first() }
        'findWhere'    | 'none'      | { Team.findWhere([name: 'Arsenal First Team'], [readOnly: true]) }
    }

    void '#method with #sort applies flushMode ALWAYS as without a sort'() {
        given: 'a session that flushes only when it is asked to'
        manager.hibernateSession.hibernateFlushMode = FlushMode.MANUAL

        when: 'a team with a club is renamed in the session, and the query runs without a flush mode'
        Team.findByName('Chelsea First Team').name = 'Arsenal First Team'
        final withoutFlushMode = query.call([:])
        manager.session.clear()

        and: 'another team with a club is renamed in the session, and the query runs with flushMode ALWAYS'
        Team.findByName('Manchester United First Team').name = 'Arsenal First Team'
        final withFlushMode = query.call([flushMode: 'ALWAYS'])

        then: 'only the query with flushMode ALWAYS flushes the rename before it runs'
        withoutFlushMode == 1
        withFlushMode == 2

        where:
        method         | sort               | query
        'findAllWhere' | 'no sort'          | { Map args -> Team.findAllWhere([name: 'Arsenal First Team'], args).size() }
        'findAllWhere' | 'a sort by name'   | { Map args -> Team.findAllWhere([name: 'Arsenal First Team'], args + [sort: 'name']).size() }
        'findAllWhere' | 'a sort by a club' | { Map args -> Team.findAllWhere([name: 'Arsenal First Team'], args + [sort: 'club.name', order: 'desc']).size() }
    }

    void '#method with #sort applies the flush mode hint ALWAYS as without a sort'() {
        given: 'a session that flushes only when it is asked to'
        manager.hibernateSession.hibernateFlushMode = FlushMode.MANUAL

        when: 'a team with a club is renamed in the session, and the query runs without a flush mode'
        Team.findByName('Chelsea First Team').name = 'Arsenal First Team'
        final withoutFlushMode = query.call([:])
        manager.session.clear()

        and: 'another team with a club is renamed in the session, and the query runs with the flush mode hint ALWAYS'
        Team.findByName('Manchester United First Team').name = 'Arsenal First Team'
        final withFlushMode = query.call([(AvailableHints.HINT_FLUSH_MODE): 'ALWAYS'])

        then: 'only the query with the hint flushes the rename before it runs'
        withoutFlushMode == 1
        withFlushMode == 2

        where:
        method         | sort               | query
        'findAllWhere' | 'no sort'          | { Map args -> Team.findAllWhere([name: 'Arsenal First Team'], args).size() }
        'findAllWhere' | 'a sort by name'   | { Map args -> Team.findAllWhere([name: 'Arsenal First Team'], args + [sort: 'name']).size() }
        'findAllWhere' | 'a sort by a club' | { Map args -> Team.findAllWhere([name: 'Arsenal First Team'], args + [sort: 'club.name', order: 'desc']).size() }
    }

    void '#method with #sort reads #argument as without a sort, and rejects a value that is not a number'() {
        when:
        query.call()

        then:
        thrown(NumberFormatException)

        where:
        method         | argument    | sort        | query
        'findWhere'    | 'timeout'   | 'no sort'   | { Team.findWhere([name: 'Arsenal First Team'], [timeout: 'soon']) }
        'findWhere'    | 'timeout'   | 'a sort'    | { Team.findWhere([name: 'Arsenal First Team'], [timeout: 'soon', sort: 'name']) }
        'findAllWhere' | 'fetchSize' | 'no sort'   | { Team.findAllWhere([name: 'Arsenal First Team'], [fetchSize: 'many']) }
        'findAllWhere' | 'fetchSize' | 'a sort'    | { Team.findAllWhere([name: 'Arsenal First Team'], [fetchSize: 'many', sort: 'name']) }
    }

    void '#method with #sort reads the hint #hint as without a sort, and rejects a value that is not a number'() {
        when:
        method == 'findWhere' ?
                Team.findWhere([name: 'Arsenal First Team'], [(hint): 'soon'] + (sorted ? [sort: 'name'] : [:])) :
                Team.findAllWhere([name: 'Arsenal First Team'], [(hint): 'soon'] + (sorted ? [sort: 'name'] : [:]))

        then:
        thrown(IllegalArgumentException)

        where:
        [method, hint, sorted] << [['findWhere', 'findAllWhere'],
                                   [AvailableHints.HINT_TIMEOUT, AvailableHints.HINT_SPEC_QUERY_TIMEOUT, AvailableHints.HINT_FETCH_SIZE],
                                   [false, true]].combinations()
        sort = sorted ? 'a sort' : 'no sort'
    }

    void '#method sorted by name with #fetch in the fetch argument returns the team, as without a sort'() {
        when:
        final List results = method == 'findWhere' ?
                [Team.findWhere([name: 'Arsenal First Team'], [sort: 'name', fetch: fetch])] :
                Team.findAllWhere([name: 'Arsenal First Team'], [sort: 'name', fetch: fetch])

        then: 'the fetch mode select leaves a path to be loaded when it is read, as with Hibernate 5, and selects nothing'
        results.every { it instanceof Team }
        results*.name == ['Arsenal First Team']

        where:
        [method, fetch] << [['findWhere', 'findAllWhere'], [[name: 'select'], [name: 'lazy'], [bogus: 'select'], [club: 'select']]].combinations()
    }

    void 'the count of a where query with a projection is the number of rows that the query lists'() {
        expect: 'the join of the sort decides the rows of the count as it decides the rows of the list'
        Team.where { name ==~ '%First%' }.projections { property('name') }.sort('club.name').list().size() == (leftJoinSort ? 4 : 3)
        Team.where { name ==~ '%First%' }.projections { property('name') }.sort('club.name').count() == (leftJoinSort ? 4 : 3)

        and: 'so does a requested inner join'
        Team.where { name ==~ '%First%' }.join('club', JoinType.INNER).projections { property('name') }.list().size() == 3
        Team.where { name ==~ '%First%' }.join('club', JoinType.INNER).projections { property('name') }.count() == 3
    }

    void 'a list sorted by a collection that fetches a single instance counts the rows that it pages through'() {
        given: 'a team with two players, which a sort by the players lists twice'
        final arsenal = Team.findByName('Arsenal First Team')
        new Player(name: 'Aaron', team: arsenal, contract: new Contract(salary: 1)).save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the pages that a pager asks for, which stops at the total'
        final first = Team.list(max: 2, sort: 'players.name', fetch: [club: 'join'])
        final names = []
        for (int offset = 0; offset < first.totalCount; offset += 2) {
            names.addAll(Team.list(max: 2, offset: offset, sort: 'players.name', fetch: [club: 'join'])*.name)
        }

        then: 'the fetch of the club does not change the rows, so the total counts a row for each player'
        first.totalCount == 5
        names.size() == 5
        names.count('Arsenal First Team') == 2
        'Unattached First Team' in names
    }

    void 'the total of a paged list #sorted announces its query and its result as the list does'() {
        given: 'a listener of the queries, as the one that enables the filter of a multi-tenant entity is, which replaces the result of a count'
        List<Class> queried = []
        List<Number> counted = []
        boolean listening = true
        ApplicationListener listener = { ApplicationEvent event ->
            if (listening && event instanceof PreQueryEvent) {
                queried << event.query.entity.javaClass
            } else if (listening && event instanceof PostQueryEvent && event.results.size() == 1 && event.results[0] instanceof Number) {
                counted << event.results[0]
                event.results = [event.results[0] + 10]
            }
        } as ApplicationListener
        ((ConfigurableApplicationEventPublisher) manager.hibernateDatastore.applicationEventPublisher).addApplicationListener(listener)

        when:
        PagedResultList page = (PagedResultList) Team.list(arguments)

        then:
        queried == [Team]

        when: 'the total is read, which runs a query of its own'
        int total = page.totalCount

        then: 'the count announces its result, and the total is the result that the listener replaced it with, as for the count of a criteria page'
        queried == [Team, Team]
        counted == [4]
        total == 14

        cleanup:
        listening = false

        where:
        sorted           | arguments
        'without a sort' | [max: 2]
        'sorted by name' | [max: 2, sort: 'name']
    }

    void 'the total of a paged list counts the rows that it lists when the map of its #argument argument changes after the call'() {
        given:
        final Map map = new LinkedHashMap(before)

        when: 'the map is changed after the list has been read'
        final page = Team.list(argument == 'sort' ? [max: 10, sort: map] : [max: 10, sort: 'club.name', fetch: map])
        map.clear()
        map.putAll(after)

        then: 'the total counts with the arguments that the list was read with'
        page.size() == (argument == 'fetch' && !leftJoinSort ? 3 : 4)
        page.totalCount == page.size()

        where:
        argument | before        | after
        'sort'   | [name: 'asc'] | ['club.name': 'asc']
        'fetch'  | [:]           | [club: 'join']
    }

    void 'the total of #api sorted by a collection counts the rows that it pages through'() {
        given: 'two owners with two scores each, and one without a score, which the inner join of the collection leaves out'
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final result = query.call()

        then: 'as with Hibernate 5, also with the setting, max and offset page through the rows of the join, so the total counts them'
        result == 4

        where:
        api               | query
        'where count'     | { AssociationSortOwner.where { name ==~ '%' }.sort('scores.score').count() }
        'criteria page'   | { AssociationSortOwner.createCriteria().list(max: 10, sort: 'scores.score') {}.totalCount }
        'detached page'   | { new DetachedCriteria(AssociationSortOwner).list(max: 10, sort: 'scores.score').totalCount }
        'static page'     | { AssociationSortOwner.list(max: 10, sort: 'scores.score').totalCount }
    }

    void 'a collection fetch and sort count roots once using #form'() {
        given:
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = query.call()

        then:
        results*.name.sort() == ['Ann', 'Bob', 'Empty']
        results.totalCount == 3

        where:
        form             | query
        'fetch argument' | { AssociationSortOwner.createCriteria().list(max: 10, sort: 'scores.score', fetch: [scores: JoinType.LEFT]) {} }
        'join call'      | { AssociationSortOwner.createCriteria().list(max: 10, sort: 'scores.score') { join('scores', JoinType.LEFT) } }
        'order call'     | { AssociationSortOwner.createCriteria().list(max: 10, fetch: [scores: JoinType.LEFT]) { order('scores.score') } }
    }

    void '#api sorted by a collection returns an owner once for each score'() {
        given:
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'as with Hibernate 5, also with the setting: the inner join of the collection leaves out the owner without a score'
        query.call()*.name.sort() == ['Ann', 'Ann', 'Bob', 'Bob']

        where:
        api                | query
        'list'             | { AssociationSortOwner.list(sort: 'scores.score') }
        'a paged list'     | { AssociationSortOwner.list(sort: 'scores.score', max: 10) }
        'a criteria query' | { AssociationSortOwner.withCriteria { order('scores.score') } }
        'a paged criteria' | { AssociationSortOwner.createCriteria().list(sort: 'scores.score', max: 10) {} }
    }

    void '#api sorted by a collection returns an owner once and leaves out an owner without a score'() {
        given:
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        expect: 'an instance once from the rows of the inner join, also with the setting, as with Hibernate 5'
        query.call()*.name.sort() == ['Ann', 'Bob']

        where:
        api                   | query
        'a where query'       | { AssociationSortOwner.where { name ==~ '%' }.list(sort: 'scores.score') }
        'a dynamic finder'    | { AssociationSortOwner.findAllByNameLike('%', [sort: 'scores.score']) }
        'a detached criteria' | { new DetachedCriteria(AssociationSortOwner).list(sort: 'scores.score') }
    }

    void 'a page of a where query sorted by a collection has an owner once from the rows of the page'() {
        expect: 'the first two of the four rows are the scores of 1, one of each owner, and the total counts the rows'
        final page = AssociationSortOwner.where { name ==~ '%' }.list(sort: 'scores.score', max: 3)
        page*.name.sort() == ['Ann', 'Bob']
        page.totalCount == 4
    }

    void 'count() of a distinct where query that fetches and sorts by #sort counts the instances that its list returns'() {
        given: 'an owner without a score'
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final listed = query.call().list()
        final paged = query.call().list(max: 10)
        final counted = query.call().count()

        then: 'the list sorts through the left join of the fetch'
        listed.size() == expected
        paged.totalCount == expected
        counted == expected

        where:
        sort           | expected | query
        'club.name'    | 4        | { Team.where { name ==~ '%First%' }.join('club').projections { distinct() }.sort('club.name') }
        'scores.score' | 3        | { AssociationSortOwner.where { name ==~ '%' }.join('scores').projections { distinct() }.sort('scores.score') }
    }

    void 'the count of a paged static list does not join a fetch that no sort reads'() {
        given:
        sqlCapture.statements.clear()

        when:
        final page = Team.list(max: 2, sort: 'name', fetch: [players: 'join'])

        then:
        page.totalCount == 4

        and: 'the count of the total joins nothing'
        final counts = sqlCapture.statements.findAll { it.toLowerCase().startsWith('select count') }
        !counts.empty
        counts.every { !(it =~ /(?i)\bjoin\b/) }
    }

    void 'a page of a where query that fetches the collection it is sorted by counts the owners that it returns'() {
        given:
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final page = AssociationSortOwner.where { name ==~ '%' }.list(max: 10, sort: 'scores.score', fetch: [scores: 'join'])

        then: 'a list that fetches a collection has each instance once, so the total counts instances'
        page*.name.sort() == ['Ann', 'Bob', 'Empty']
        page.totalCount == 3
    }

    void 'a page of #api that fetches the collection it is sorted by with an inner join counts the owners that it returns'() {
        given:
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final page = query.call()

        then: 'the sort reads the scores through the inner join of the fetch, which leaves out the owner without a score'
        page*.name.sort() == ['Ann', 'Bob']
        page.totalCount == 2

        where:
        api                | query
        'a where query'    | { AssociationSortOwner.where { name ==~ '%' }.list(max: 10, sort: 'scores.score', fetch: [scores: JoinType.INNER]) }
        'a detached query' | { new DetachedCriteria(AssociationSortOwner).join('scores', JoinType.INNER).list(max: 10, sort: 'scores.score') }
        'a criteria query' | { AssociationSortOwner.createCriteria().list(max: 10) { join('scores', JoinType.INNER); order('scores.score') } }
    }

    void 'every owner of a criteria query that fetches the collection it is sorted by with a fetch mode is on a page of #max that its total reaches'() {
        given:
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the pages that a pager asks for, which stops at the total'
        final query = { int offset ->
            AssociationSortOwner.createCriteria().list(max: max, offset: offset) {
                fetchMode('scores', FetchMode.JOIN)
                order('scores.score')
                order('name')
            }
        }
        final first = query.call(0)
        final rows = []
        for (int offset = 0; offset < first.totalCount; offset += max) {
            rows.addAll(query.call(offset)*.name)
        }

        then: 'the fetch mode fetches the scores with a left join, which the sort reads, so the list has each owner once, also the owner without a score, and the total counts the owners'
        first.every { Hibernate.isInitialized(it.scores) }
        first.totalCount == 3
        rows == ['Empty', 'Ann', 'Bob']

        where:
        max << [10, 2]
    }

    void 'every row of #api sorted by a collection is on a page that its total reaches'() {
        given:
        new AssociationSortOwner(name: 'Empty').save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the pages that a pager asks for, which stops at the total'
        final first = query.call(0)
        final names = [] as Set
        for (int offset = 0; offset < first.totalCount; offset += 2) {
            names.addAll(query.call(offset)*.name)
        }

        then: 'no owner is on a page beyond the total'
        names == ['Ann', 'Bob'] as Set

        where:
        api             | query
        'a where query' | { int offset -> AssociationSortOwner.where { name ==~ '%' }.list(max: 2, offset: offset, sort: 'scores.score') }
        'a criteria'    | { int offset -> AssociationSortOwner.createCriteria().list(max: 2, offset: offset, sort: 'scores.score') {} }
        'a detached'    | { int offset -> new DetachedCriteria(AssociationSortOwner).list(max: 2, offset: offset, sort: 'scores.score') }
        'a list'        | { int offset -> AssociationSortOwner.list(max: 2, offset: offset, sort: 'scores.score') }
    }

    void '#api sorted by a property of an association after a collection returns a team once for each player with a contract'() {
        given: 'a second player of a team, and a player without a contract'
        saveArsenalPlayers()

        when:
        final results = query.call()

        then: 'as for a collection, also with the setting, the contract is joined with an inner join after the players'
        results*.name.sort() == ['Arsenal First Team', 'Arsenal First Team', 'Chelsea First Team',
                                 'Manchester United First Team', 'Unattached First Team']
        results.last().name == 'Arsenal First Team'

        where:
        api                | query
        'list'             | { Team.list(sort: 'players.contract.salary') }
        'a paged list'     | { Team.list(sort: 'players.contract.salary', max: 10) }
        'a criteria query' | { Team.withCriteria { order('players.contract.salary') } }
        'a paged criteria' | { Team.createCriteria().list(sort: 'players.contract.salary', max: 10) {} }
    }

    void 'the total of #api sorted by a property of an association after a collection counts the rows that it pages through'() {
        given: 'a second player of a team, and a player without a contract'
        saveArsenalPlayers()

        expect: 'a row for each player with a contract, as the list has, also with the setting'
        query.call() == 5

        where:
        api             | query
        'where count'   | { Team.where { name ==~ '%' }.sort('players.contract.salary').count() }
        'criteria page' | { Team.createCriteria().list(max: 10, sort: 'players.contract.salary') {}.totalCount }
        'detached page' | { new DetachedCriteria(Team).list(max: 10, sort: 'players.contract.salary').totalCount }
        'static page'   | { Team.list(max: 10, sort: 'players.contract.salary').totalCount }
    }

    void '#api sorted by a property of a collection of a collection returns a league once for each score'() {
        given:
        saveLeagues()

        expect: 'the scores of the owners of each league, which the inner joins leave out for a league without an owner'
        query.call()*.name.sort() == ['Premier', 'Premier', 'Premier', 'Premier', 'Third', 'Third']

        where:
        api                | query
        'list'             | { AssociationSortLeague.list(sort: 'owners.scores.score') }
        'a criteria query' | { AssociationSortLeague.withCriteria { order('owners.scores.score') } }
    }

    void 'a page of #api sorted by a property of a collection of a collection counts the rows that it pages through'() {
        given:
        saveLeagues()

        when:
        final page = query.call()

        then:
        page.totalCount == 6

        where:
        api             | query
        'a list'        | { AssociationSortLeague.list(max: 10, sort: 'owners.scores.score') }
        'a criteria'    | { AssociationSortLeague.createCriteria().list(max: 10, sort: 'owners.scores.score') {} }
        'a where query' | { AssociationSortLeague.where { name ==~ '%' }.list(max: 10, sort: 'owners.scores.score') }
    }

    void 'the total of #api sorted by two properties of a collection of a collection counts the rows that it pages through'() {
        given:
        saveLeagues()

        expect: 'the second order reads the scores through the joins of the first, so the count has a row for each score'
        total.call() == 6

        where:
        api             | total
        'a list'        | { AssociationSortLeague.list(max: 10, sort: ['owners.scores.score': 'asc', 'owners.scores.round': 'asc']).totalCount }
        'a criteria'    | { AssociationSortLeague.createCriteria().list(max: 10) { order('owners.scores.score'); order('owners.scores.round') }.totalCount }
        'a where query' | { AssociationSortLeague.where { name ==~ '%' }.list(max: 10, sort: ['owners.scores.score': 'asc', 'owners.scores.round': 'asc']).totalCount }
        'a where count' | { AssociationSortLeague.where { name ==~ '%' }.sort('owners.scores.score').sort('owners.scores.round').count() }
    }

    void 'a page of #api that fetches a collection and is sorted by another one counts the instances that it returns'() {
        given:
        saveLeagues()

        when:
        final page = query.call()

        then: 'the fetch lists each league once, and the inner join of the owners leaves out the league without one'
        page*.name.sort() == ['Premier', 'Third']
        page.totalCount == 2

        where:
        api                 | query
        'a where query'     | { AssociationSortLeague.where { name ==~ '%' }.list(max: 10, sort: 'owners.name', fetch: [pets: 'join']) }
        'a detached query'  | { new DetachedCriteria(AssociationSortLeague).join('pets').list(max: 10, sort: 'owners.name') }
        'a criteria query'  | { AssociationSortLeague.createCriteria().list(max: 10) { join('pets', JoinType.LEFT); order('owners.name') } }
        'a list'            | { AssociationSortLeague.list(max: 10, sort: 'owners.name', fetch: [pets: 'join']) }
    }

    void 'a page that fetches a collection counts what an inner join that it requests for its sort path leaves out'() {
        given: 'a league whose mascot has no owner, and one without a mascot'
        saveLeagues()

        when:
        final page = AssociationSortLeague.createCriteria().list(max: 10) {
            join('pets', JoinType.LEFT)
            join('mascot.owner', JoinType.INNER)
            order('mascot.owner.name')
        }

        then:
        page*.name == ['Premier']
        page.totalCount == 1
    }

    void 'the total of #api that fetches the players and is sorted by their contracts counts the teams that it returns'() {
        given: 'a team whose player has no contract, and a team without players'
        saveArsenalPlayers()
        final noContract = new Team(name: 'No Contract Team').save(failOnError: true)
        new Player(name: 'Uncontracted', team: noContract).save(failOnError: true)
        new Team(name: 'No Players Team').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final List result = query.call()

        then: 'the sort reads the players through the left join of the fetch, and the contract with the join of the sort'
        result[0].sort() == ((leftJoinSort ? ['No Contract Team', 'No Players Team'] : []) + ['Arsenal First Team',
                'Chelsea First Team', 'Manchester United First Team', 'Unattached First Team']).sort()
        result[1] == result[0].size()

        where:
        api                 | query
        'a where query'     | { pageOf(Team.where { name ==~ '%' }.list(max: 10, sort: 'players.contract.salary', fetch: [players: 'join'])) }
        'a where count'     | { [Team.where { name ==~ '%' }.join('players').sort('players.contract.salary').list()*.name,
                                 Team.where { name ==~ '%' }.join('players').sort('players.contract.salary').count()] }
        'a detached query'  | { pageOf(new DetachedCriteria(Team).join('players').list(max: 10, sort: 'players.contract.salary')) }
        'a criteria query'  | { pageOf(Team.createCriteria().list(max: 10) { join('players', JoinType.LEFT); order('players.contract.salary') }) }
        'a list'            | { pageOf(Team.list(max: 10, sort: 'players.contract.salary', fetch: [players: 'join'])) }
    }

    void 'every team of #api sorted by the players and requesting a join of their contracts is on a page that its total reaches'() {
        given: 'a second player of a team, and a player without a contract'
        saveArsenalPlayers()

        when: 'the pages that a pager asks for, which stops at the total'
        final first = query.call(0)
        final names = [] as Set
        for (int offset = 0; offset < first.totalCount; offset += 2) {
            names.addAll(query.call(offset)*.name)
        }

        then: 'the list fetches no path through the players, so the total counts the rows of the players that it pages through'
        names == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team', 'Unattached First Team'] as Set

        where:
        api                | query
        'a criteria query' | { int offset -> Team.createCriteria().list(max: 2, offset: offset) { join('players.contract', JoinType.INNER); order('players.name') } }
        'a where query'    | { int offset -> Team.where { name ==~ '%' }.list(max: 2, offset: offset, sort: 'players.name', fetch: ['players.contract': 'join']) }
    }

    void 'every instance of a criteria query sorted by #sort through an alias of a collection is on a page that its total reaches'() {
        given: 'an owner without a score, a second player of a team, a player without a contract, and a team whose player has none'
        new AssociationSortOwner(name: 'Empty').save(failOnError: true)
        saveArsenalPlayers()
        final noContract = new Team(name: 'No Contract Team').save(failOnError: true)
        new Player(name: 'Uncontracted', team: noContract).save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'the pages that a pager asks for, which stops at the total'
        final first = query.call(10, 0)
        final names = [] as Set
        for (int offset = 0; offset < first.totalCount; offset += 2) {
            names.addAll(query.call(2, offset)*.name)
        }

        then: 'the alias joins the collection without fetching it, so the total counts a row for each element, as on 8.0.x'
        first.totalCount == total
        names == expected as Set

        where:
        sort           | total | expected           | query
        's.score'      | 4     | ['Ann', 'Bob']     | { int max, int offset -> AssociationSortOwner.createCriteria().list(max: max, offset: offset) { createAlias('scores', 's'); order('s.score'); order('name') } }
        'scores.score' | 4     | ['Ann', 'Bob']     | { int max, int offset -> AssociationSortOwner.createCriteria().list(max: max, offset: offset) { createAlias('scores', 's'); order('scores.score'); order('name') } }
        'p.name'       | 7     | TEAMS_WITH_PLAYERS | { int max, int offset -> Team.createCriteria().list(max: max, offset: offset) { createAlias('players', 'p'); order('p.name') } }
    }

    protected static final List<String> TEAMS_WITH_PLAYERS = ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team',
            'No Contract Team', 'Unattached First Team']

    protected static List pageOf(page) {
        [page*.name, page.totalCount]
    }

    protected void saveArsenalPlayers() {
        final arsenal = Team.findByName('Arsenal First Team')
        new Player(name: 'Aaron', team: arsenal, contract: new Contract(salary: 2)).save(failOnError: true)
        new Player(name: 'Free Agent', team: arsenal).save(failOnError: true, flush: true)
        manager.session.clear()
    }

    protected void saveLeagues() {
        final ann = AssociationSortOwner.findByName('Ann')
        final bob = AssociationSortOwner.findByName('Bob')
        final annPet = AssociationSortPet.findByName("Ann's pet")
        final stray = new AssociationSortPet(name: 'Stray').save(failOnError: true)
        new AssociationSortLeague(name: 'Premier', mascot: annPet).addToOwners(ann).addToOwners(bob).addToPets(annPet)
                .save(failOnError: true)
        new AssociationSortLeague(name: 'Second', mascot: stray).addToPets(stray).save(failOnError: true)
        new AssociationSortLeague(name: 'Third').addToOwners(ann).save(failOnError: true, flush: true)
        manager.session.clear()
    }

    void 'a detached page retains its sort restriction when counting at offset #offset'() {
        given:
        final query = new DetachedCriteria(Team).like('name', '%First%').sort('club.name')

        when:
        final page = query.list(max: 2, offset: offset)

        then:
        page.totalCount == (leftJoinSort ? 4 : 3)
        page.size() == Math.max(0, Math.min(2, page.totalCount - offset))

        where:
        offset << [0, 2, 10]
    }

    void 'reusing a builder preserves the association order and deferred total of its earlier page'() {
        given:
        final criteria = Team.createCriteria()
        final page = criteria.list(max: 2) {
            club { order('name', 'desc') }
        }

        when:
        final next = criteria.list { order('name') }

        then:
        page*.name == ['Manchester United First Team', 'Chelsea First Team']
        page.totalCount == 3
        next*.name == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team', 'Unattached First Team']
    }

    void 'a sort by #sort reuses an explicit #joinType fetch'() {
        given:
        sqlCapture.statements.clear()

        when:
        final results = Team.where { name ==~ '%First%' }.list(fetch: [club: joinType], sort: sort)

        then:
        results.size() == (joinType == JoinType.LEFT ? 4 : 3)
        sqlCapture.statements.find { it.startsWith('select') }.findAll(/(?i)\bjoin club\b/).size() == 1

        where:
        [sort, joinType] << [['club.name', 'club.id'], [JoinType.LEFT, JoinType.INNER]].combinations()
    }

    void 'an implicit manager path stays relative to its block with root restriction #restricted'() {
        given:
        final first = new AssociationSortEmployee(name: 'A supervisor').save(failOnError: true)
        final last = new AssociationSortEmployee(name: 'Z supervisor').save(failOnError: true)
        final managerA = new AssociationSortEmployee(name: 'A manager', manager: last).save(failOnError: true)
        final managerZ = new AssociationSortEmployee(name: 'Z manager', manager: first).save(failOnError: true)
        final managerEmpty = new AssociationSortEmployee(name: 'Empty manager').save(failOnError: true)
        new AssociationSortEmployee(name: 'Worker A', manager: managerA).save(failOnError: true)
        new AssociationSortEmployee(name: 'Worker Z', manager: managerZ).save(failOnError: true)
        new AssociationSortEmployee(name: 'Worker Empty', manager: managerEmpty).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = AssociationSortEmployee.withCriteria {
            like('name', 'Worker%')
            if (restricted) {
                eq('manager.active', true)
            }
            manager { order('manager.name') }
        }*.name

        then:
        results.contains('Worker Empty') == leftJoinSort
        results - 'Worker Empty' == ['Worker Z', 'Worker A']

        where:
        restricted << [false, true]
    }

    void 'an alias-prefixed foreign key sort keeps the missing association'() {
        when:
        final results = Player.withCriteria {
            createAlias('team', 't')
            order('t.club.id')
        }

        then:
        results*.name.sort() == ['Bruno', 'Bukayo', 'Cole', 'Unattached Player']
    }

    void 'a sort through a second alias of an association does not take the join type requested through the first alias'() {
        when: 'the first alias of the team asks for a left join of its club, which the second alias joins separately'
        final results = Player.withCriteria {
            createAlias('team', 't1')
            createAlias('team.club', 'c1', 1)
            createAlias('team', 't2')
            order('t2.club.name')
        }

        then: 'the club of the second alias is joined for the sort, with an inner join unless the setting asks for a left join'
        results*.name == (leftJoinSort ? ['Unattached Player'] : []) + ['Bukayo', 'Cole', 'Bruno']
    }

    @Requires({ instance.leftJoinSort })
    void 'a distinct list is ordered by a property of an association'() {
        when:
        final results = Team.createCriteria().listDistinct {
            order('club.name', 'desc')
        }

        then: 'the query is not rejected for an order that is not in its select list'
        results.size() == 4
        results*.name - 'Unattached First Team' == ['Manchester United First Team', 'Chelsea First Team', 'Arsenal First Team']
    }

    void 'a distinct list is ordered by an order in an association block'() {
        when:
        final byClub = Team.createCriteria().listDistinct {
            club {
                order('name', 'desc')
            }
        }
        final byPlayer = Team.createCriteria().listDistinct {
            players {
                order('name')
            }
        }

        then:
        byClub*.name == ['Manchester United First Team', 'Chelsea First Team', 'Arsenal First Team']

        and: 'a team is listed once, although the players are joined'
        byPlayer*.name == ['Manchester United First Team', 'Arsenal First Team', 'Chelsea First Team', 'Unattached First Team']
    }

    void 'the total of #api sorted by the players and then by their contracts counts the rows that it pages through'() {
        given: 'a player without a contract'
        final team = new Team(name: 'No Contract Team').save(failOnError: true)
        new Player(name: 'Zed', team: team).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final page = query.call()

        then: 'the list reads the contracts through the players with an inner join, so the player without one has no row'
        page*.name == ['Manchester United First Team', 'Arsenal First Team', 'Chelsea First Team', 'Unattached First Team']
        page.totalCount == 4

        where:
        api                | query
        'a criteria query' | { Team.createCriteria().list(max: 10) { order('players.name'); order('players.contract.salary') } }
        'a where query'    | { Team.where { name ==~ '%' }.list(max: 10, sort: ['players.name': 'asc', 'players.contract.salary': 'asc']) }
    }

    void 'the total of a paged where query that selects the names, fetches #fetch and sorts by #sort counts the rows that it lists'() {
        given: 'a second player for one of the teams'
        new Player(name: 'Aaron', team: Team.findByName('Chelsea First Team'), contract: new Contract(salary: 1)).save(failOnError: true, flush: true)
        manager.session.clear()

        when: 'a query that selects a property fetches nothing'
        final page = Team.where { name ==~ '%' }.projections { property('name') }.list(max: 10, sort: sort, fetch: [(fetch): 'join'])

        then:
        page.totalCount == page.size()

        where:
        fetch     | sort
        'club'    | 'club.name'
        'players' | 'players.name'
    }

    void 'a distinct query of #selected ordered by #ordered sorts by what it selects'() {
        expect:
        Team.withCriteria {
            projections {
                distinct(selected)
            }
            order(ordered)
        } == ['Arsenal', 'Chelsea', 'Manchester United']

        where:
        selected         | ordered
        'club.name'      | 'club.name'
        'club.name'      | 'root.club.name'
    }

    void 'an order inside the block of a collection lists each instance once, as the block fetches the collection'() {
        given: 'a second player for one of the teams'
        new Player(name: 'Aaron', team: Team.findByName('Chelsea First Team'), contract: new Contract(salary: 1)).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = Team.createCriteria().list {
            players {
                order('name')
            }
        }

        then: 'a team comes where its first player comes in the order'
        results*.name == ['Chelsea First Team', 'Manchester United First Team', 'Arsenal First Team', 'Unattached First Team']
    }

    void 'a distinct list ordered by a collection lists an instance once'() {
        given:
        new Player(name: 'Aaron', team: Team.findByName('Chelsea First Team')).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final results = Team.createCriteria().listDistinct {
            order('players.name')
        }

        then:
        results*.name == ['Chelsea First Team', 'Manchester United First Team', 'Arsenal First Team', 'Unattached First Team']
    }

    void 'an order by #property that does not resolve is rejected'() {
        when:
        Team.withCriteria {
            order(property)
        }

        then:
        final e = thrown(IllegalArgumentException)
        e.message == 'Invalid sort property'

        where:
        property << ['bogus', 'club.bogus', 'bogus.name']
    }

    void 'a paged list with a join type requested for an association counts the rows that it returns'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.list(sort: 'club.name', fetch: [club: JoinType.INNER], max: 10)

        then:
        results.size() == 3
        results.totalCount == 3
    }

    void 'a page of #api that fetches the association it is sorted by counts the teams that it returns'() {
        when:
        final page = query.call()

        then: 'the sort reads the club through the left join of the fetch, also without the setting, so it keeps the team without a club'
        page*.name.sort() == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team', 'Unattached First Team']
        page.totalCount == 4

        where:
        api                    | query
        'a where query'        | { Team.where { name ==~ '%First%' }.list(max: 10, sort: 'club.name', fetch: [club: 'join']) }
        'an eager where query' | { Team.where { name ==~ '%First%' }.list(max: 10, sort: 'club.name', fetch: [club: 'eager']) }
        'a detached criteria'  | { new DetachedCriteria(Team).like('name', '%First%').join('club').list(max: 10, sort: 'club.name') }
        'a criteria query'     | { Team.createCriteria().list(max: 10) { like('name', '%First%'); join('club', JoinType.LEFT); order('club.name') } }
        'a list'               | { Team.list(max: 10, sort: 'club.name', fetch: [club: 'join']) }
    }

    void 'a dynamic finder and the count of a where query that fetch the association they are sorted by keep a team without a club'() {
        expect: 'the left join of the fetch keeps the team without a club, also without the setting'
        Team.findAllByNameLike('%First%', [sort: 'club.name', fetch: [club: 'join']])*.name.contains('Unattached First Team')
        Team.where { name ==~ '%First%' }.join('club').sort('club.name').list().size() == 4
        Team.where { name ==~ '%First%' }.join('club').sort('club.name').count() == 4
    }

    void 'a page of a where query sorted by #sort with the root prefix keeps a team without a club, fetching the club: #fetch'() {
        when:
        final page = Team.where { name ==~ '%First%' }.list(fetch ? [max: 10, sort: sort, fetch: [club: 'join']] : [max: 10, sort: sort])

        then: 'the sort reads the foreign key, or the left join of the fetch, as the sort without the prefix does'
        page*.name.sort() == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team', 'Unattached First Team']
        page.totalCount == 4

        where:
        sort             | fetch
        'root.club.id'   | false
        'root.club.id'   | true
        'root.club.name' | true
    }

    void 'the count of a where query that fetches the club and is sorted by root.club.name keeps a team without a club'() {
        expect:
        Team.where { name ==~ '%First%' }.join('club').sort('root.club.name').count() == 4
    }

    void 'a #query with an inner join requested for an association leaves out a team without a club'() {
        expect:
        resultOf(query) == expected

        where:
        query                  || expected
        'count'                || 3
        'property projection'  || ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
        'criteria count'       || 3
    }

    protected static Object resultOf(String query) {
        switch (query) {
            case 'count':
                return Team.where {
                    name ==~ '%First%'
                }.join('club', JoinType.INNER).count()
            case 'property projection':
                return Team.where {
                    name ==~ '%First%'
                }.join('club', JoinType.INNER).property('name').list().sort()
            default:
                return Team.createCriteria().count {
                    like('name', '%First%')
                    join('club', JoinType.INNER)
                }
        }
    }

    @Requires({ instance.leftJoinSort })
    void 'a dynamic finder sorted by an association property keeps a team without a club'() {
        when:
        final results = Team.findAllByNameLike('%First%', [sort: 'club.name'])

        then:
        'Unattached First Team' in results*.name
        results*.name - 'Unattached First Team' == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
    }

    void 'a sort by an alias that the query does not define is rejected, whichever way the query is made'() {
        when:
        query.call()

        then:
        IllegalArgumentException e = thrown()
        e.message == 'Invalid sort property'

        where:
        description                                   | query
        'a where query with a criterion on the club'  | { Team.where { club.name ==~ '%e%' }.list(sort: 'c1.name') }
        'a where query that defines another alias'    | { Team.where { def c1 = club; c1.name ==~ '%e%' }.list(sort: 'c2.name') }
        'a list without any criterion'                | { Team.list(sort: 'c1.name') }
        'a dynamic finder'                            | { Team.findAllByNameLike('%', [sort: 'c1.name']) }
        'a list that does not ignore case'            | { Team.list(sort: 'c1.name', ignoreCase: false) }
        'an order added to a detached criteria'       | { new DetachedCriteria(Team).build { order('c1.name') }.list() }
    }

    void 'a sort by an alias that the query defines still sorts'() {
        when:
        final results = Team.where { def c1 = club; c1.name ==~ '%e%' }.list(sort: 'c1.name')

        then:
        results*.name == ['Arsenal First Team', 'Chelsea First Team', 'Manchester United First Team']
    }

    void 'blocks of one association without an alias share one join'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                scores {
                    eq('round', 'first')
                }
            }
            owner {
                scores {
                    eq('round', 'second')
                }
            }
        }

        then:
        results.isEmpty()
    }

    void 'an order in the second of two blocks of an association sorts #direction by the join that the blocks share'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                scores {
                    eq('round', 'first')
                }
            }
            owner {
                scores {
                    eq('round', 'first')
                }
                order('scores.score', direction)
            }
        }

        then: 'the one join of the scores is restricted by both blocks, and the order is by its score'
        results*.name == expected

        where:
        direction || expected
        'asc'     || ["Ann's pet", "Bob's pet"]
        'desc'    || ["Bob's pet", "Ann's pet"]
    }

    void 'an order in the first of two blocks of an association sorts by the join that the blocks share'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                scores {
                    eq('round', 'first')
                }
                order('scores.score', 'desc')
            }
            owner {
                scores {
                    eq('round', 'first')
                }
            }
        }

        then:
        results*.name == ["Bob's pet", "Ann's pet"]
    }

    void 'an order in a nested block of the second of two blocks of an association sorts by the join that the blocks share'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                scores {
                    eq('round', 'first')
                }
            }
            owner {
                scores {
                    eq('round', 'first')
                    order('score', 'desc')
                }
            }
        }

        then:
        results*.name == ["Bob's pet", "Ann's pet"]
    }

    void 'an alias in each of two blocks of one association has a join of its own'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                createAlias('scores', 'first')
                eq('first.round', 'first')
            }
            owner {
                createAlias('scores', 'second')
                eq('second.round', 'second')
            }
        }

        then: 'both owners have a score in each round, so each alias finds its own score'
        results*.name.sort() == ["Ann's pet", "Bob's pet"]
    }

    void 'two aliases in one block have a join each'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                createAlias('scores', 'first')
                createAlias('scores', 'second')
                eq('first.round', 'first')
                eq('second.round', 'second')
            }
        }

        then:
        results*.name.sort() == ["Ann's pet", "Bob's pet"]
    }

    void 'an alias and a block of one association restrict one join when the alias is the first'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                createAlias('scores', 'first')
                eq('first.round', 'first')
                scores {
                    eq('round', 'second')
                }
            }
        }

        then:
        results.isEmpty()
    }

    void 'an order in a block that joins nothing itself sorts by the join that the query has for the association'() {
        when:
        final results = AssociationSortPet.withCriteria {
            owner {
                scores {
                    eq('round', 'second')
                }
            }
            owner {
                order('scores.score')
            }
        }

        then:
        results*.name == ["Bob's pet", "Ann's pet"]
    }

    void 'an order by the identifier of an association in an association block keeps the instances without it'() {
        when:
        final results = Player.withCriteria {
            team {
                order('club.id', 'desc')
            }
        }

        then: 'the foreign key is read from the table of the block, so the club is not joined'
        'Unattached Player' in results*.name
        results*.name - 'Unattached Player' == ['Cole', 'Bukayo', 'Bruno']
    }

    void 'an order in an association block sorts a distinct query that selects the property of the order'() {
        when:
        final results = Team.withCriteria {
            projections {
                distinct('club.name')
            }
            club {
                order('name', 'desc')
            }
        }

        then:
        results == ['Manchester United', 'Chelsea', 'Arsenal']
    }

    void 'an order by #property in an association block, which names neither a property nor an alias, is rejected'() {
        when:
        Player.withCriteria {
            team {
                order(property)
            }
        }

        then: 'it is a mistake, as it is outside a block, and ignoring it would hide it'
        final e = thrown(IllegalArgumentException)
        e.message == 'Invalid sort property'

        where:
        property << ['unknown.name', 'unknown', 'club.unknown']
    }

    void 'a criteria query that selects a distinct association property is ordered by that property'() {
        when:
        final results = Team.withCriteria {
            projections {
                distinct('club.name')
            }
            order('club.name', direction)
        }

        then: 'the order sorts by the selected expression and not through a join of its own'
        results == expected

        where:
        direction || expected
        'asc'     || ['Arsenal', 'Chelsea', 'Manchester United']
        'desc'    || ['Manchester United', 'Chelsea', 'Arsenal']
    }

    void 'a criteria query that selects a distinct nested association property is ordered by that property'() {
        when:
        final results = Player.withCriteria {
            projections {
                distinct('team.club.name')
            }
            order('team.club.name')
        }

        then:
        results == ['Arsenal', 'Chelsea', 'Manchester United']
    }

    void 'a criteria query that groups by an association property is ordered by that property'() {
        when:
        final results = Team.withCriteria {
            projections {
                groupProperty('club.name')
                count()
            }
            order('club.name', 'desc')
        }

        then:
        results.collect { it[0] } == ['Manchester United', 'Chelsea', 'Arsenal']
    }

    void 'a criteria query with pagination arguments that selects a distinct association property is sorted by that property'() {
        when:
        final results = Team.createCriteria().list(max: 10, sort: 'club.name') {
            projections {
                distinct('club.name')
            }
        }

        then:
        results.toList() == ['Arsenal', 'Chelsea', 'Manchester United']
    }

    void 'a where query that selects a distinct association property is sorted by that property'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.distinct('club.name').sort('club.name').list()

        then:
        results == ['Arsenal', 'Chelsea', 'Manchester United']
    }

    void 'a criteria query that selects distinct associations is ordered by a property of the association'() {
        when:
        final results = Team.withCriteria {
            projections {
                distinct('club')
            }
            order('club.name', direction)
        }

        then: 'the order sorts by the association that the projection selects and not through a join of its own'
        results*.name == expected

        where:
        direction || expected
        'asc'     || ['Arsenal', 'Chelsea', 'Manchester United']
        'desc'    || ['Manchester United', 'Chelsea', 'Arsenal']
    }

    void 'a criteria query that selects distinct nested associations is ordered by a property of the association'() {
        when:
        final results = Player.withCriteria {
            projections {
                distinct('team.club')
            }
            order('team.club.name')
        }

        then:
        results*.name == ['Arsenal', 'Chelsea', 'Manchester United']
    }

    void 'a where query that selects distinct associations is sorted by a property of the association'() {
        when:
        final results = Team.where {
            name ==~ '%First%'
        }.distinct('club').sort('club.name').list()

        then:
        results*.name == ['Arsenal', 'Chelsea', 'Manchester United']
    }

    void 'a criteria query that selects #selection is ordered by a property of the association'() {
        when:
        final results = Team.withCriteria {
            projections {
                "$projection"('club')
                if (grouped) {
                    count()
                }
            }
            order('club.name', 'desc')
        }

        then:
        results.collect { grouped ? it[0].name : it.name } == ['Manchester United', 'Chelsea', 'Arsenal']

        where:
        selection                 | projection      | grouped
        'an association'          | 'property'      | false
        'a grouped association'   | 'groupProperty' | true
    }

    void 'an order in an association block sorts a query that selects distinct instances of the association'() {
        when:
        final results = Team.withCriteria {
            projections {
                distinct('club')
            }
            club {
                order('name', 'desc')
            }
        }

        then:
        results*.name == ['Manchester United', 'Chelsea', 'Arsenal']
    }

    void 'a sort by a property of an embedded component sorts by that property'() {
        expect:
        AssociationSortBook.list(sort: 'details.isbn', order: 'desc')*.title == ['Anonymous', 'Guide', 'It']
    }

    /**
     * Saves board b1 with the label board-tag and the card card1, labelled urgent, and board b2 with the card card2,
     * labelled low. The cards and the labels of a board, and the labels of a card, are bags.
     */
    private void saveBoardsWithLabels() {
        final board = new AssociationSortBoard(name: 'b1')
        board.addToLabels(new AssociationSortBoardLabel(name: 'board-tag'))
        final urgent = new AssociationSortCard(name: 'card1')
        urgent.addToLabels(new AssociationSortCardLabel(name: 'urgent'))
        board.addToCards(urgent)
        board.save(failOnError: true)
        final other = new AssociationSortBoard(name: 'b2')
        final low = new AssociationSortCard(name: 'card2')
        low.addToLabels(new AssociationSortCardLabel(name: 'low'))
        other.addToCards(low)
        other.save(failOnError: true, flush: true)
        manager.session.clear()
    }
}

@Entity
class AssociationSortBook {
    String title
    AssociationSortBookDetails details
    static embedded = ['details']
}

class AssociationSortBookDetails {
    String isbn
    AssociationSortAuthor author
    static constraints = {
        author nullable: true
    }
}

@Entity
class AssociationSortAuthor {
    String name
}

@Entity
class AssociationSortOwner {
    String name
    static hasMany = [scores: AssociationSortScore]
}

@Entity
class AssociationSortScore {
    String round
    Integer score
    static belongsTo = [owner: AssociationSortOwner]
}

@Entity
class AssociationSortPet {
    String name
    AssociationSortOwner owner
}

@Entity
class AssociationSortLeague {
    String name
    AssociationSortPet mascot
    static hasMany = [owners: AssociationSortOwner, pets: AssociationSortPet]
}

@Entity
class AssociationSortEmployee {
    String name
    boolean active = true
    AssociationSortEmployee manager
    static constraints = {
        manager nullable: true
    }
}

@Entity
class AssociationSortBoard {
    String name
    Collection<AssociationSortCard> cards
    Collection<AssociationSortBoardLabel> labels
    static hasMany = [cards: AssociationSortCard, labels: AssociationSortBoardLabel]
}

@Entity
class AssociationSortCard {
    String name
    Collection<AssociationSortCardLabel> labels
    static belongsTo = [board: AssociationSortBoard]
    static hasMany = [labels: AssociationSortCardLabel]
}

@Entity
class AssociationSortBoardLabel {
    String name
}

@Entity
class AssociationSortCardLabel {
    String name
}

class AssociationSortSqlCapture implements StatementInspector {
    final List<String> statements = Collections.synchronizedList([])

    @Override
    String inspect(String sql) {
        statements.add(sql)
        sql
    }
}
