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

import spock.lang.Issue
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

/**
 * A property named through the root alias of a detached criteria, such as {@code t.name}, is the property of the
 * queried class: each call returns what the same call returns without the alias.
 */
@Issue('https://github.com/apache/grails-core/issues/17167')
class DetachedCriteriaRootAliasSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RaClub, RaTeam, RaPlayer)
    }

    void "a path of the subquery's own association keeps meaning it when the enclosing alias has the same name"() {
        given:
        createTeams()

        when:
        List<String> names = RaTeam.where {
            def team = RaTeam
            id in RaPlayer.where { name == 'one' }.property('team.id')
        }.list()*.name

        then:
        names == ['Alpha']
    }

    void "a where query derived from one that declares an alias can still use it"() {
        given:
        createTeams()
        def base = RaTeam.where {
            def t = RaTeam
            name != 'x'
        }

        when:
        List<String> names = base.where { name == t.nickname }.list()*.name

        then:
        names == ['Alpha']
    }

    private void createTeams() {
        RaClub north = new RaClub(name: 'North').save(failOnError: true)
        RaClub south = new RaClub(name: 'South').save(failOnError: true)
        RaTeam first = new RaTeam(name: 'Alpha', nickname: 'Alpha', wins: 3, club: south)
        first.addToPlayers(new RaPlayer(name: 'one'))
        first.save(failOnError: true)
        new RaTeam(name: 'Bravo', nickname: 'Bees', wins: 1, club: north).save(failOnError: true)
        new RaTeam(name: 'Charlie', wins: 5).save(failOnError: true, flush: true)
    }

    private static final Map<String, Object> EXPECTED = [
            'eq'                                : ['Alpha'],
            'eq without a closure'              : ['Alpha'],
            'ne'                                : ['Bravo', 'Charlie'],
            'like'                              : 3,
            'ilike'                             : ['Alpha'],
            'inList'                            : ['Alpha', 'Bravo'],
            'between'                           : ['Alpha'],
            'gt and le'                         : ['Alpha', 'Charlie'],
            'isNull'                            : ['Charlie'],
            'isNotNull'                         : ['Alpha', 'Bravo'],
            'isNull of an association'          : ['Charlie'],
            'isNotNull of an association'       : ['Alpha', 'Bravo'],
            'eqProperty'                        : ['Alpha'],
            'neProperty with one alias'         : ['Bravo'],
            'isEmpty'                           : ['Bravo', 'Charlie'],
            'isNotEmpty'                        : ['Alpha'],
            'sizeEq'                            : ['Alpha'],
            'or'                                : ['Alpha', 'Charlie'],
            'not'                               : ['Bravo', 'Charlie'],
            'an association path'               : ['Alpha'],
            'beside an association block'       : ['Alpha'],
            'in a subquery'                     : ['Alpha'],
            'get'                               : 'Bravo',
            'find'                              : 'Bravo',
            'a paged total'                     : 1,
            'a property projection'             : ['Alpha', 'Bravo', 'Charlie'],
            'a distinct projection'             : ['Alpha', 'Bravo', 'Charlie'],
            'max, min and sum'                  : [[5, 1, 9L]],
            'avg and countDistinct'             : [[3.0d, 3L]],
            'groupProperty'                     : [['Alpha', 1L], ['Bravo', 1L], ['Charlie', 1L]],
            'a projection of a path'            : ['North', 'South'],
            'order'                             : ['Charlie', 'Bravo', 'Alpha'],
            'sort'                              : ['Charlie', 'Bravo', 'Alpha'],
            'list with sort'                    : ['Charlie', 'Bravo', 'Alpha'],
            'list with a sort map'              : ['Charlie', 'Bravo', 'Alpha'],
            'a sort by a path'                  : ['Bravo', 'Alpha'],
            'a paged sort by a path'            : [['Bravo', 'Alpha'], 2],
            'a sort by a path with a left join' : ['Alpha', 'Bravo', 'Charlie'],
            'count of a sort by a path'         : 2,
            'a sort and a restriction'          : ['Bravo', 'Alpha'],
    ] + [
            'a path beside a block of it' : ['Alpha'],
            'a path in an or'             : ['Alpha'],
            'a sort by a path with a join': ['Alpha', 'Bravo', 'Charlie'],
    ]

    private static final Map<String, Closure> CALLS = [
            'eq'                             : { c, p -> c.build { eq(p + 'name', 'Alpha') }.list()*.name },
            'eq without a closure'           : { c, p -> c.eq(p + 'name', 'Alpha').list()*.name },
            'ne'                             : { c, p -> c.build { ne(p + 'name', 'Alpha') }.list()*.name.sort() },
            'like'                           : { c, p -> c.like(p + 'name', '%a%').count() },
            'ilike'                          : { c, p -> c.build { ilike(p + 'name', 'ALPHA') }.list()*.name },
            'inList'                         : { c, p -> c.build { inList(p + 'name', ['Alpha', 'Bravo']) }.list()*.name.sort() },
            'between'                        : { c, p -> c.build { between(p + 'wins', 2, 4) }.list()*.name },
            'gt and le'                      : { c, p -> c.build { gt(p + 'wins', 1); le(p + 'wins', 5) }.list()*.name.sort() },
            'isNull'                         : { c, p -> c.build { isNull(p + 'nickname') }.list()*.name },
            'isNotNull'                      : { c, p -> c.build { isNotNull(p + 'nickname') }.list()*.name.sort() },
            'isNull of an association'       : { c, p -> c.build { isNull(p + 'club') }.list()*.name },
            'isNotNull of an association'    : { c, p -> c.build { isNotNull(p + 'club') }.list()*.name.sort() },
            'eqProperty'                     : { c, p -> c.build { eqProperty(p + 'name', p + 'nickname') }.list()*.name },
            'neProperty with one alias'      : { c, p -> c.build { neProperty(p + 'name', 'nickname') }.list()*.name },
            'isEmpty'                        : { c, p -> c.build { isEmpty(p + 'players') }.list()*.name.sort() },
            'isNotEmpty'                     : { c, p -> c.build { isNotEmpty(p + 'players') }.list()*.name },
            'sizeEq'                         : { c, p -> c.build { sizeEq(p + 'players', 1) }.list()*.name },
            'or'                             : { c, p -> c.build { or { eq(p + 'name', 'Alpha'); eq(p + 'wins', 5) } }.list()*.name.sort() },
            'not'                            : { c, p -> c.build { not { eq(p + 'name', 'Alpha') } }.list()*.name.sort() },
            'an association path'            : { c, p -> c.build { eq(p + 'club.name', 'South') }.list()*.name },
            'beside an association block'    : { c, p -> c.build { club { eq('name', 'South') }; eq(p + 'name', 'Alpha') }.list()*.name },
            'in a subquery'                  : { c, p -> c.build { inList('id', c.eq(p + 'name', 'Alpha').id()) }.list()*.name },
            'get'                            : { c, p -> c.eq(p + 'name', 'Bravo').get()?.name },
            'find'                           : { c, p -> c.build { eq(p + 'name', 'Bravo') }.find()?.name },
            'a paged total'                  : { c, p -> c.eq(p + 'name', 'Alpha').list(max: 2).totalCount },
            'a property projection'          : { c, p -> c.build { projections { property(p + 'name') } }.list().sort() },
            'a distinct projection'          : { c, p -> c.build { projections { distinct(p + 'name') } }.list().sort() },
            'max, min and sum'               : { c, p -> c.build { projections { max(p + 'wins'); min(p + 'wins'); sum(p + 'wins') } }.list()*.toList() },
            'avg and countDistinct'          : { c, p -> c.build { projections { avg(p + 'wins'); countDistinct(p + 'name') } }.list()*.toList() },
            'groupProperty'                  : { c, p -> c.build { projections { groupProperty(p + 'name'); count() } }.list()*.toList().sort { it[0] } },
            'a projection of a path'         : { c, p -> c.build { projections { property(p + 'club.name') } }.list().sort() },
            'order'                          : { c, p -> c.build { order(p + 'name', 'desc') }.list()*.name },
            'sort'                           : { c, p -> c.sort(p + 'name', 'desc').list()*.name },
            'list with sort'                 : { c, p -> c.list(sort: p + 'name', order: 'desc')*.name },
            'list with a sort map'           : { c, p -> c.list(sort: [(p + 'name'): 'desc'])*.name },
            'a sort by a path'               : { c, p -> c.list(sort: p + 'club.name')*.name },
            'a paged sort by a path'         : { c, p -> def page = c.list(max: 2, sort: p + 'club.name'); [page*.name, page.totalCount] },
            'a sort by a path with a left join': { c, p -> c.list(sort: p + 'club.name', fetch: [club: JoinType.LEFT])*.name.sort() },
            'count of a sort by a path'      : { c, p -> c.sort(p + 'club.name').count() },
            'a sort and a restriction'       : { c, p -> c.build { gt(p + 'wins', 0); order(p + 'wins') }.list(max: 2)*.name },
            'a path beside a block of it'    : { c, p -> c.build { club { eq('name', 'South') }; eq(p + 'club.name', 'South') }.list()*.name },
            'a path in an or'                : { c, p -> c.build { or { eq(p + 'club.name', 'South'); eq(p + 'name', 'Charlie') } }.list()*.name },
            'a sort by a path with a join'   : { c, p -> c.join('club', JoinType.LEFT).sort(p + 'club.name').list()*.name.sort() },
    ]

    @Unroll
    void 'the root alias in #call'() {
        given:
        createTeams()
        manager.session.clear()

        when:
        Object found = CALLS[call].call(new DetachedCriteria(RaTeam, 't'), 't.')

        then:
        found == EXPECTED[call]

        where:
        call << CALLS.keySet().toList()
    }

    @Unroll
    void 'without an alias #call'() {
        given:
        createTeams()
        manager.session.clear()

        expect:
        CALLS[call].call(new DetachedCriteria(RaTeam), '') == EXPECTED[call]

        where:
        call << CALLS.keySet().toList()
    }

    void 'a property that only the queried class has is reached through an alias that is also an association'() {
        given:
        createTeams()

        expect:
        new DetachedCriteria(RaTeam, 'club').eq('club.wins', 3).list()*.name == ['Alpha']
    }

    @Unroll
    void 'a path whose first part is also the root alias stays the path of the association, in #call'() {
        given:
        createTeams()
        manager.session.clear()

        expect:
        PATHS[call].call(new DetachedCriteria(RaTeam, 'club')) == PATHS[call].call(new DetachedCriteria(RaTeam))

        where:
        call << PATHS.keySet().toList()
    }

    private static final Map<String, Closure> PATHS = [
            'a restriction': { c -> c.build { eq('club.name', 'South') }.list()*.name },
            'a projection' : { c -> c.build { projections { property('club.name') } }.list().sort() },
            'a sort'       : { c -> c.list(sort: 'club.name')*.name },
            'a null test'  : { c -> c.build { isNull('club') }.list()*.name },
            'a join'       : { c -> c.list(sort: 'club.name', fetch: [club: JoinType.LEFT])*.name.sort() },
    ]
}

@Entity
class RaClub {
    String name
}

@Entity
class RaTeam {
    String name
    String nickname
    Integer wins
    RaClub club
    static hasMany = [players: RaPlayer]
    static constraints = {
        nickname nullable: true
        club nullable: true
    }
}

@Entity
class RaPlayer {
    String name
    static belongsTo = [team: RaTeam]
}
