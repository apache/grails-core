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
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.FetchMode
import org.hibernate.Hibernate

import jakarta.persistence.criteria.JoinType

/**
 * The results of a criteria query, and of a where query and a detached criteria, with criteria on a collection, next
 * to a collection that it fetches or sorts by, as a chart: one row for each query, with what it returns. The chart
 * defines these results on purpose, so that a change to one of them is seen. Many of the rows are the results of
 * 8.0.x, which a count and the total of a page keep: they count the rows of the join of an association block or an
 * alias, and not the instances.
 *
 * <p>The teams have a set of players: t1 has the players p1 and p2, and t2 has none. The squads have a bag of coaches
 * and a bag of members: s1 has the coaches c1 and c2 and the members m1 and m2, s2 has the member m3 and no coach, s3
 * has the coach c3 and no member, and s4 has the coach c4 and the member m4. The squads s1 and s2 are in the league L1,
 * s4 is in the league L2, s3 is in no league, and the league L3 has no squad.
 *
 * <p>A result lists the instances that the query returns in the order of their names, each with the collections that
 * are loaded when the query returns: the players of a team, and the members and then the coaches of a squad, where
 * {@code lazy} is a collection that is not loaded. A page ends with its total.
 */
class CriteriaCollectionBlockChartSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinChartTeam, RequestedJoinChartPlayer, RequestedJoinChartSquad,
                                      RequestedJoinChartCoach, RequestedJoinChartMember, RequestedJoinChartLeague)
    }

    void setup() {
        new RequestedJoinChartTeam(name: 't1').addToPlayers(name: 'p1').addToPlayers(name: 'p2').save(failOnError: true)
        new RequestedJoinChartTeam(name: 't2').save(failOnError: true)
        final RequestedJoinChartLeague l1 = new RequestedJoinChartLeague(name: 'L1').save(failOnError: true)
        final RequestedJoinChartLeague l2 = new RequestedJoinChartLeague(name: 'L2').save(failOnError: true)
        new RequestedJoinChartLeague(name: 'L3').save(failOnError: true)
        new RequestedJoinChartSquad(name: 's1', league: l1).addToCoaches(name: 'c1').addToCoaches(name: 'c2')
                .addToMembers(name: 'm1').addToMembers(name: 'm2').save(failOnError: true)
        new RequestedJoinChartSquad(name: 's2', league: l1).addToMembers(name: 'm3').save(failOnError: true)
        new RequestedJoinChartSquad(name: 's3').addToCoaches(name: 'c3').save(failOnError: true)
        new RequestedJoinChartSquad(name: 's4', league: l2).addToCoaches(name: 'c4').addToMembers(name: 'm4').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    void 'a criteria query returns #expected for the #description'() {
        when:
        final String outcome = describe(query.call())

        then:
        outcome == expected

        where:
        description | query || expected
        'count of a block of a set'                                                           | { RequestedJoinChartTeam.createCriteria().count { players { like('name', '%') } } }                                                                    || '2'
        'count of a block of a set and another criterion'                                     | { RequestedJoinChartTeam.createCriteria().count { players { like('name', '%') }; eq('name', 't1') } }                                                  || '2'
        'count of a block of a set with a join type'                                          | { RequestedJoinChartTeam.createCriteria().count { players(1) { like('name', '%') } } }                                                                 || '2'
        'count of a block of a set after join of it'                                          | { RequestedJoinChartTeam.createCriteria().count { join('players'); players { like('name', '%') } } }                                                   || '2'
        'count of a block of a set before join of it'                                         | { RequestedJoinChartTeam.createCriteria().count { players { like('name', '%') }; join('players') } }                                                   || '2'
        'count of a block of a set after a left join of it'                                   | { RequestedJoinChartTeam.createCriteria().count { join('players', JoinType.LEFT); players { like('name', '%') } } }                                    || '2'
        'count of a block of a set with fetchMode'                                            | { RequestedJoinChartTeam.createCriteria().count { fetchMode('players', FetchMode.JOIN); players { like('name', '%') } } }                              || '2'
        'count of a block of a set with an order'                                             | { RequestedJoinChartTeam.createCriteria().count { players { like('name', '%') }; order('name') } }                                                     || '2'
        'row count of a block of a set'                                                       | { RequestedJoinChartTeam.createCriteria().get { projections { rowCount() }; players { like('name', '%') } } }                                          || '2'
        'count of a where query with a block of a set'                                        | { RequestedJoinChartTeam.where { players { name ==~ '%' } }.count() }                                                                                  || '2'
        'count with join of a set and no block'                                               | { RequestedJoinChartTeam.createCriteria().count { join('players') } }                                                                                  || '2'
        'count with an alias of a set'                                                        | { RequestedJoinChartTeam.createCriteria().count { createAlias('players', 'p'); like('p.name', '%') } }                                                 || '2'
        'page of a block of a set'                                                            | { RequestedJoinChartTeam.createCriteria().list(max: 10) { players { like('name', '%') } } }                                                            || 't1 players [p1, p2]; total 2'
        'page of a block of a set with a join type'                                           | { RequestedJoinChartTeam.createCriteria().list(max: 10) { players(1) { like('name', '%') } } }                                                         || 't1 players [p1, p2]; total 2'
        'page of a block of a set that the fetch argument fetches'                            | { RequestedJoinChartTeam.createCriteria().list(max: 10, fetch: [players: 'join']) { players { like('name', '%') } } }                                  || 't1 players [p1, p2]; total 2'
        'page of a block of a set that the fetch argument joins with a left join'             | { RequestedJoinChartTeam.createCriteria().list(max: 10, fetch: [players: JoinType.LEFT]) { players { like('name', '%') } } }                           || 't1 players [p1, p2]; total 2'
        'page that fetches a set and has no block'                                            | { RequestedJoinChartTeam.createCriteria().list(max: 10, fetch: [players: 'join']) { } }                                                                || 't1 players [p1, p2], t2 players []; total 2'
        'page that fetches a set next to an alias of it'                                      | { RequestedJoinChartTeam.createCriteria().list(max: 10, fetch: [players: 'join']) { createAlias('players', 'p'); like('p.name', '%') } }               || 't1 players [p1, p2]; total 2'
        'page of a block of a set inside or'                                                  | { RequestedJoinChartTeam.createCriteria().list(max: 10) { or { players { like('name', '%') }; eq('name', 'none') } } }                                 || 't1 players lazy; total 2'
        'count of a block of a bag'                                                           | { RequestedJoinChartSquad.createCriteria().count { coaches { like('name', '%') } } }                                                                   || '4'
        'count of a block of a bag after join of another bag'                                 | { RequestedJoinChartSquad.createCriteria().count { join('members'); coaches { like('name', '%') } } }                                                  || '4'
        'count of a block of a bag inside or'                                                 | { RequestedJoinChartSquad.createCriteria().count { or { coaches { like('name', '%') }; eq('name', 's2') } } }                                          || '4'
        'count of a block of a bag inside or after join of another bag'                       | { RequestedJoinChartSquad.createCriteria().count { join('members'); or { coaches { like('name', '%') }; eq('name', 's2') } } }                         || '4'
        'count of a block of a bag after join of another bag that it sorts by'                | { RequestedJoinChartSquad.createCriteria().count { join('members'); coaches { like('name', '%') }; order('members.name') } }                           || '6'
        'count of a block of a bag after an inner join of another bag that it sorts by'       | { RequestedJoinChartSquad.createCriteria().count { join('members', JoinType.INNER); coaches { like('name', '%') }; order('members.name') } }           || '5'
        'count of a block of a bag after an inner join of another bag'                        | { RequestedJoinChartSquad.createCriteria().count { join('members', JoinType.INNER); coaches { like('name', '%') } } }                                  || '3'
        'page of a block of a bag'                                                            | { RequestedJoinChartSquad.createCriteria().list(max: 10) { coaches { like('name', '%') } } }                                                           || 's1 members lazy coaches [c1, c1, c2, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
        'list of a block of a bag next to a fetched bag'                                      | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { coaches { like('name', '%') } } }                                          || 's1 members [m1, m2] coaches [c1, c1, c2, c2], s3 members [] coaches [c3], s4 members [m4] coaches [c4]; total 4'
        'page of a block of a bag next to a fetched bag'                                      | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: 'join']) { coaches { like('name', '%') } } }                                 || 's1 members [m1, m2] coaches [c1, c1, c2, c2], s3 members [] coaches [c3], s4 members [m4] coaches [c4]; total 4'
        'page of a block of a bag with a join type next to a fetched bag'                     | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: 'join']) { coaches(1) { like('name', '%') } } }                              || 's1 members [m1, m2] coaches [c1, c1, c2, c2], s3 members [] coaches [c3], s4 members [m4] coaches [c4]; total 4'
        'page of a block of a bag next to a fetched bag, sorted by name'                      | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: 'join'], sort: 'name') { coaches { like('name', '%') } } }                   || 's1 members [m1, m2] coaches [c1, c1, c2, c2], s3 members [] coaches [c3], s4 members [m4] coaches [c4]; total 4'
        'list of a block of a bag inside or next to a fetched bag'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { or { coaches { like('name', '%') }; eq('name', 's2') } } }                 || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a block of a bag inside or next to a bag with a left join'                   | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { or { coaches { like('name', '%') }; eq('name', 's2') } } }          || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a block of a bag inside or next to a fetched bag'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 10) { or { coaches { like('name', '%') }; eq('name', 's2') } } }        || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a block of a bag inside and next to a fetched bag'                           | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { and { coaches { like('name', '%') }; like('name', 's%') } } }              || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a block of a bag inside not next to a fetched bag'                           | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { not { coaches { eq('name', 'none') } } } }                                 || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a property of a bag next to a fetched bag'                                   | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { like('coaches.name', '%') } }                                              || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a property of a bag next to a fetched bag'                                   | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 10) { like('coaches.name', '%') } }                                     || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a block of a bag inside or, no fetch'                                        | { RequestedJoinChartSquad.createCriteria().list { or { coaches { like('name', '%') }; eq('name', 's2') } } }                                           || 's1 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a property of a bag, no fetch'                                               | { RequestedJoinChartSquad.createCriteria().list { like('coaches.name', '%') } }                                                                        || 's1 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'withCriteria of a block of a bag inside or after join of another bag'                | { RequestedJoinChartSquad.withCriteria { join('members'); or { coaches { like('name', '%') }; eq('name', 's2') } } }                                   || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'listDistinct of a block of a bag inside or after join of another bag'                | { RequestedJoinChartSquad.createCriteria().listDistinct { join('members'); or { coaches { like('name', '%') }; eq('name', 's2') } } }                  || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of an alias of a bag next to a fetched bag'                                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('coaches', 'c'); like('c.name', '%') } }                       || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of an alias of a bag next to a fetched bag'                                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 10) { createAlias('coaches', 'c'); like('c.name', '%') } }              || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a left join alias of a bag next to a fetched bag'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 10) { createAlias('coaches', 'c', 1) } }                                || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'page 0 of one row of an alias of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 0) { createAlias('coaches', 'c'); like('c.name', '%') } } || 's3 members [] coaches lazy; total 6'
        'page 1 of one row of an alias of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 1) { createAlias('coaches', 'c'); like('c.name', '%') } } || 's1 members [m1, m2] coaches lazy; total 6'
        'page 2 of one row of an alias of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 2) { createAlias('coaches', 'c'); like('c.name', '%') } } || 's1 members [m1, m2] coaches lazy; total 6'
        'page 3 of one row of an alias of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 3) { createAlias('coaches', 'c'); like('c.name', '%') } } || 's1 members [m1, m2] coaches lazy; total 6'
        'page 4 of one row of an alias of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 4) { createAlias('coaches', 'c'); like('c.name', '%') } } || 's1 members [m1, m2] coaches lazy; total 6'
        'page 5 of one row of an alias of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 5) { createAlias('coaches', 'c'); like('c.name', '%') } } || 's4 members [m4] coaches lazy; total 6'
        'count of an alias of a bag sorted by members.name'                                   | { RequestedJoinChartSquad.createCriteria().count { createAlias('coaches', 'c'); like('c.name', '%'); order('members.name') } }                         || '5'
        'page of a left join alias of a bag sorted by members.name, next to a fetched bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 10) { createAlias('coaches', 'c', 1) } }          || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 7'
        'page of an alias of a bag after join of another bag that it sorts by'                | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('members'); createAlias('coaches', 'c'); like('c.name', '%'); order('members.name') } } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 6'
        'count of an alias of a bag after join of another bag that it sorts by'               | { RequestedJoinChartSquad.createCriteria().count { join('members'); createAlias('coaches', 'c'); like('c.name', '%'); order('members.name') } }        || '6'
        'page of an alias of a bag with a criterion on a fetched bag'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 10) { createAlias('coaches', 'c'); like('c.name', '%'); like('members.name', '%') } } || 's1 members [m1, m2] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'count of an alias of a bag with a criterion on another bag'                          | { RequestedJoinChartSquad.createCriteria().count { createAlias('coaches', 'c'); like('c.name', '%'); like('members.name', '%') } }                     || '5'
        'page of a block of a bag with a criterion on another bag, sorted by that bag'        | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 10) { coaches { like('name', '%') }; like('members.name', '%') } }          || 's1 members lazy coaches [c1, c1, c1, c1, c2, c2, c2, c2], s4 members lazy coaches [c4]; total 5'
        'page of a criterion on a bag that fetches the bag, sorted by it'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'coaches.name', max: 10) { like('coaches.name', '%') } }               || 's1 members lazy coaches [c1, c1, c2, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
        'count of a block of a bag after a right join'                                        | { RequestedJoinChartSquad.createCriteria().count { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } }                                   || '3'
        'page of a block of a bag after a right join'                                         | { RequestedJoinChartSquad.createCriteria().list(max: 10) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } }                           || 's1 members lazy coaches [c1, c2], s4 members lazy coaches [c4]; total 3'
        'page 2 of one row of a block of a bag after a right join'                            | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 2) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } }                 || 's4 members lazy coaches [c4]; total 3'
        'page 3 of one row of a block of a bag after a right join'                            | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 3) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } }                 || '; total 3'
        'page of a block of a bag after join of another bag that it sorts by'                 | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('members'); coaches { like('name', '%') }; order('members.name') } }                   || 's1 members [m1, m2] coaches [c1, c1, c1, c1, c2, c2, c2, c2], s3 members [] coaches [c3], s4 members [m4] coaches [c4]; total 6'
        'page of a block of a bag after an inner join of another bag that it sorts by'        | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('members', JoinType.INNER); coaches { like('name', '%') }; order('members.name') } }   || 's1 members [m1, m2] coaches [c1, c1, c1, c1, c2, c2, c2, c2], s4 members [m4] coaches [c4]; total 5'
        'page of a block of a bag after an inner join of another bag'                         | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('members', JoinType.INNER); coaches { like('name', '%') } } }                          || 's1 members [m1, m2] coaches [c1, c1, c2, c2], s4 members [m4] coaches [c4]; total 3'
        'page 0 of one row of a block of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 0) { coaches { like('name', '%') } } } || 's3 members [] coaches [c3]; total 6'
        'page 1 of one row of a block of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 1) { coaches { like('name', '%') } } } || 's1 members [m1, m2] coaches [c1, c2]; total 6'
        'page 2 of one row of a block of a bag sorted by members.name, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'members.name', max: 1, offset: 2) { coaches { like('name', '%') } } } || 's1 members [m1, m2] coaches [c1, c2]; total 6'
        'page 0 of one row of a block of a bag sorted by members.name'                        | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 0) { coaches { like('name', '%') } } }                           || 's1 members lazy coaches [c1, c1, c1, c1, c2, c2, c2, c2]; total 2'
        'page 1 of one row of a block of a bag sorted by members.name'                        | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 1) { coaches { like('name', '%') } } }                           || 's4 members lazy coaches [c4]; total 2'
        'page 2 of one row of a block of a bag sorted by members.name'                        | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 2) { coaches { like('name', '%') } } }                           || '; total 2'
        'count of a block of a bag after a right join, sorted by another bag'                 | { RequestedJoinChartSquad.createCriteria().count { coaches { like('name', '%') }; join('league', JoinType.RIGHT); order('members.name') } }            || '5'
        'page 0 of one row of a block of a bag sorted by members.name, after a right join'    | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 0) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 1 of one row of a block of a bag sorted by members.name, after a right join'    | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 1) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 2 of one row of a block of a bag sorted by members.name, after a right join'    | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 2) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 3 of one row of a block of a bag sorted by members.name, after a right join'    | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 3) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 4 of one row of a block of a bag sorted by members.name, after a right join'    | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 4) { coaches { like('name', '%') }; join('league', JoinType.RIGHT) } } || 's4 members lazy coaches [c4]; total 5'
        'page 0 of one row of a block of a bag sorted by name, next to a fetched bag'         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'name', max: 1, offset: 0) { coaches { like('name', '%') } } }         || 's1 members [m1, m2] coaches [c1, c2]; total 4'
        'page 1 of one row of a block of a bag sorted by name, next to a fetched bag'         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'name', max: 1, offset: 1) { coaches { like('name', '%') } } }         || 's1 members [m1, m2] coaches [c1, c2]; total 4'
        'page 2 of one row of a block of a bag sorted by name, next to a fetched bag'         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], sort: 'name', max: 1, offset: 2) { coaches { like('name', '%') } } }         || 's3 members [] coaches [c3]; total 4'
        'page 0 of one row of a block of a bag sorted by name'                                | { RequestedJoinChartSquad.createCriteria().list(sort: 'name', max: 1, offset: 0) { coaches { like('name', '%') } } }                                   || 's1 members lazy coaches [c1, c2]; total 4'
        'page 1 of one row of a block of a bag sorted by name'                                | { RequestedJoinChartSquad.createCriteria().list(sort: 'name', max: 1, offset: 1) { coaches { like('name', '%') } } }                                   || 's1 members lazy coaches [c1, c2]; total 4'
        'page 2 of one row of a block of a bag sorted by name'                                | { RequestedJoinChartSquad.createCriteria().list(sort: 'name', max: 1, offset: 2) { coaches { like('name', '%') } } }                                   || 's3 members lazy coaches [c3]; total 4'
        'page 0 of one row of a where query with a block of a bag, next to a fetched bag'     | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.list(fetch: [members: 'join'], max: 1, offset: 0) }                                       || 's1 members [m1, m2] coaches lazy; total 4'
        'page 1 of one row of a where query with a block of a bag, next to a fetched bag'     | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.list(fetch: [members: 'join'], max: 1, offset: 1) }                                       || 's1 members [m1, m2] coaches lazy; total 4'
        'page 2 of one row of a where query with a block of a bag, next to a fetched bag'     | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.list(fetch: [members: 'join'], max: 1, offset: 2) }                                       || 's3 members [] coaches lazy; total 4'
        'page 3 of one row of a where query with a block of a bag, next to a fetched bag'     | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.list(fetch: [members: 'join'], max: 1, offset: 3) }                                       || 's4 members [m4] coaches lazy; total 4'
        'page of a where query with a block of a bag next to a fetched bag'                   | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.list(fetch: [members: 'join'], max: 10) }                                                 || 's1 members [m1, m1, m2, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a detached criteria with an alias of a bag after join of another bag'        | { new DetachedCriteria(RequestedJoinChartSquad).build { createAlias('coaches', 'c'); like('c.name', '%'); join('members') }.list(max: 10) }            || 's1 members [m1, m1, m2, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a detached criteria with an alias of a bag next to a fetched bag'            | { new DetachedCriteria(RequestedJoinChartSquad).build { createAlias('coaches', 'c'); like('c.name', '%') }.list(max: 10, fetch: [members: 'join']) }   || 's1 members [m1, m1, m2, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'count of a where query with a block of a bag after join of another bag'              | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.join('members').count() }                                                                 || '4'
        'count of a where query with a block of a bag'                                        | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.count() }                                                                                 || '4'
        'page of a where query that fetches a bag and has no block'                           | { RequestedJoinChartSquad.where { name ==~ 's%' }.list(fetch: [members: 'join'], max: 10) }                                                            || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a where query with a block of a bag and of a fetched bag'                    | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } && members { name ==~ '%' } }.list(fetch: [members: 'join'], max: 10) }                     || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'page of a where query with a block of a bag and a criterion on a fetched bag'        | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } && members.name ==~ '%' }.list(fetch: [members: 'join'], max: 10) }                         || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'count of a where query with a block of a bag and a criterion on another, after join of it' | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } && members.name ==~ '%' }.join('members').count() }                                         || '5'
        'page of a detached criteria with an alias of a bag and a criterion on a joined bag'  | { new DetachedCriteria(RequestedJoinChartSquad).build { createAlias('coaches', 'c'); like('c.name', '%'); like('members.name', '%'); join('members') }.list(max: 10) } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'page of a where query with a block of a bag that fetches the bag'                    | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.list(fetch: [coaches: 'join'], max: 10) }                                                 || 's1 members lazy coaches [c1, c1, c2, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
        'page of a where query with a block of a bag that fetches the bag, sorted by it'      | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } }.list(fetch: [coaches: 'join'], sort: 'coaches.name', max: 10) }                           || 's1 members lazy coaches [c1, c1, c2, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
    }

    private static String describe(Object result) {
        if (!(result instanceof List)) {
            return String.valueOf(result)
        }
        final String rows = result.collect { describeInstance(it) }.sort().join(', ')
        result instanceof PagedResultList ? "${rows}; total ${result.totalCount}" : rows
    }

    private static String describeInstance(Object instance) {
        if (instance instanceof RequestedJoinChartSquad) {
            return "${instance.name} members ${describeCollection(instance.members)} coaches ${describeCollection(instance.coaches)}"
        }
        if (instance instanceof RequestedJoinChartTeam) {
            return "${instance.name} players ${describeCollection(instance.players)}"
        }
        String.valueOf(instance)
    }

    private static String describeCollection(Collection<?> collection) {
        Hibernate.isInitialized(collection) ? collection*.name.sort().toString() : 'lazy'
    }
}

@Entity
class RequestedJoinChartTeam {
    String name
    static hasMany = [players: RequestedJoinChartPlayer]
}

@Entity
class RequestedJoinChartPlayer {
    String name
    static belongsTo = [team: RequestedJoinChartTeam]
}

@Entity
class RequestedJoinChartLeague {
    String name
}

@Entity
class RequestedJoinChartSquad {
    String name
    RequestedJoinChartLeague league
    Collection<RequestedJoinChartMember> members
    Collection<RequestedJoinChartCoach> coaches
    static hasMany = [members: RequestedJoinChartMember, coaches: RequestedJoinChartCoach]
    static constraints = {
        league nullable: true
    }
}

@Entity
class RequestedJoinChartMember {
    String name
    static belongsTo = [squad: RequestedJoinChartSquad]
}

@Entity
class RequestedJoinChartCoach {
    String name
    static belongsTo = [squad: RequestedJoinChartSquad]
}
