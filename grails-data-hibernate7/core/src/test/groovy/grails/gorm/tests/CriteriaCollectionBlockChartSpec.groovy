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
import org.hibernate.loader.MultipleBagFetchException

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
        'page of a criterion on a bag that fetches the bag, sorted by it'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'coaches.name', max: 10) { like('coaches.name', '%') } }               || 's1 members lazy coaches [c1, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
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

    /**
     * The queries that fetch a bag next to a sort by another bag, an alias or a criterion of the bag itself, and a right
     * join of the league next to the fetch, which the chart above does not hold. A static {@code list} that fetches a
     * bag and sorts by another bag lists each squad once, as with Hibernate 5 on 7.0.x (f3e134d2445); its page still
     * goes through the rows of the sort and its total counts them. 8.0.x (847e06d5f92) listed s1 once with each member
     * twice and a total of 3 for the fetch mode, and s1 twice with the members not loaded for the join type.
     */
    void 'a query returns #expected for the #description'() {
        when:
        final String outcome = describe(query.call())

        then:
        outcome == expected

        where:
        description | query || expected
        'page of a static list that fetches a bag, sorted by another bag'                                      | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name', max: 10) } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page 0 of one row of a static list that fetches a bag, sorted by another bag'                         | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name', max: 1, offset: 0) } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 1 of one row of a static list that fetches a bag, sorted by another bag'                         | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name', max: 1, offset: 1) } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 2 of one row of a static list that fetches a bag, sorted by another bag'                         | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name', max: 1, offset: 2) } || 's3 members [] coaches lazy; total 4'
        'page 3 of one row of a static list that fetches a bag, sorted by another bag'                         | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name', max: 1, offset: 3) } || 's4 members [m4] coaches lazy; total 4'
        'page 4 of one row of a static list that fetches a bag, sorted by another bag'                         | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name', max: 1, offset: 4) } || '; total 4'
        'page 5 of one row of a static list that fetches a bag, sorted by another bag'                         | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name', max: 1, offset: 5) } || '; total 4'
        'page of a static list that joins a bag with a left join, sorted by another bag'                       | { RequestedJoinChartSquad.list(fetch: [members: JoinType.LEFT], sort: 'coaches.name', max: 10) } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a static list sorted by a bag, no fetch'                                                      | { RequestedJoinChartSquad.list(sort: 'coaches.name', max: 10) } || 's1 members lazy coaches lazy, s1 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy; total 4'
        'page after a left join of a bag, sorted by another bag'                                               | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('members', JoinType.LEFT); order('coaches.name') } } || 's1 members [m1, m2] coaches lazy, s1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page 0 of one row after a left join of a bag, sorted by another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 0) { join('members', JoinType.LEFT); order('coaches.name') } } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 1 of one row after a left join of a bag, sorted by another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 1) { join('members', JoinType.LEFT); order('coaches.name') } } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 2 of one row after a left join of a bag, sorted by another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 2) { join('members', JoinType.LEFT); order('coaches.name') } } || 's3 members [] coaches lazy; total 4'
        'page 3 of one row after a left join of a bag, sorted by another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 3) { join('members', JoinType.LEFT); order('coaches.name') } } || 's4 members [m4] coaches lazy; total 4'
        'page 4 of one row after a left join of a bag, sorted by another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 4) { join('members', JoinType.LEFT); order('coaches.name') } } || '; total 4'
        'page 5 of one row after a left join of a bag, sorted by another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(max: 1, offset: 5) { join('members', JoinType.LEFT); order('coaches.name') } } || '; total 4'
        'page after join of a bag, sorted by another bag'                                                      | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('members'); order('coaches.name') } } || 's1 members [m1, m2] coaches lazy, s1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page sorted by a bag, no fetch'                                                                       | { RequestedJoinChartSquad.createCriteria().list(max: 10) { order('coaches.name') } } || 's1 members lazy coaches lazy, s1 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy; total 4'
        'page of a where query after a left join of a bag, sorted by another bag'                              | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list(sort: 'coaches.name', max: 10) } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page 0 of one row of a where query after a left join of a bag, sorted by another bag'                 | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list(sort: 'coaches.name', max: 1, offset: 0) } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 1 of one row of a where query after a left join of a bag, sorted by another bag'                 | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list(sort: 'coaches.name', max: 1, offset: 1) } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 2 of one row of a where query after a left join of a bag, sorted by another bag'                 | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list(sort: 'coaches.name', max: 1, offset: 2) } || 's3 members [] coaches lazy; total 4'
        'page 3 of one row of a where query after a left join of a bag, sorted by another bag'                 | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list(sort: 'coaches.name', max: 1, offset: 3) } || 's4 members [m4] coaches lazy; total 4'
        'page 4 of one row of a where query after a left join of a bag, sorted by another bag'                 | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list(sort: 'coaches.name', max: 1, offset: 4) } || '; total 4'
        'page 5 of one row of a where query after a left join of a bag, sorted by another bag'                 | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list(sort: 'coaches.name', max: 1, offset: 5) } || '; total 4'
        'page of a where query sorted by a bag, no fetch'                                                      | { RequestedJoinChartSquad.where { name ==~ 's%' }.list(sort: 'coaches.name', max: 10) } || 's1 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy; total 4'
        'page of an alias of a bag after join of it, sorted by the alias'                                      | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('members', 'm'); join('members'); order('m.name') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'count of an alias of a bag after join of it, sorted by the alias'                                     | { RequestedJoinChartSquad.createCriteria().count { createAlias('members', 'm'); join('members'); order('m.name') } } || '4'
        'page of an alias of a bag that the fetch argument fetches, sorted by the alias'                       | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: 'join'], sort: 'm.name') { createAlias('members', 'm') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of an alias of a bag sorted by the alias, no fetch'                                              | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('members', 'm'); order('m.name') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 4'
        'count of an alias of a bag sorted by the alias'                                                       | { RequestedJoinChartSquad.createCriteria().count { createAlias('members', 'm'); order('m.name') } } || '4'
        'page of a left join alias of a bag after join of it, sorted by the alias'                             | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('members', 'm', 1); join('members'); order('m.name') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'page of a detached criteria with an alias of a bag after join of it, sorted by the alias'             | { new DetachedCriteria(RequestedJoinChartSquad).build { createAlias('members', 'm') }.join('members').list(max: 10, sort: 'm.name') } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a right join alias'                                                                           | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2) } } || 'null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a right join alias after join of a bag'                                                       | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); join('members') } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a right join alias next to a fetched bag'                                                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 2) } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a criterion on a bag after join of it'                                                        | { RequestedJoinChartSquad.createCriteria().list { join('members'); like('members.name', '%') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a criterion on a bag after a left join of it'                                                 | { RequestedJoinChartSquad.createCriteria().list { join('members', JoinType.LEFT); like('members.name', '%') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a criterion on a bag that the fetch argument fetches'                                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { like('members.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a criterion on a bag that the fetch argument joins with a left join'                          | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { like('members.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a block of a bag after join of it'                                                            | { RequestedJoinChartSquad.createCriteria().list { join('members'); members { like('name', '%') } } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a criterion on a bag, no fetch'                                                               | { RequestedJoinChartSquad.createCriteria().list { like('members.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a criterion on a bag after join of it'                                                        | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('members'); like('members.name', '%') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a where query with a criterion on a bag after join of it'                                     | { RequestedJoinChartSquad.where { members.name ==~ '%' }.join('members').list() } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a where query with a criterion on a bag that the fetch argument fetches'                      | { RequestedJoinChartSquad.where { members.name ==~ '%' }.list(fetch: [members: 'join']) } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a detached criteria with a criterion on a bag after join of it'                               | { new DetachedCriteria(RequestedJoinChartSquad).build { like('members.name', '%') }.join('members').list() } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'page of a block of a bag with a criterion on another bag, ordered by that bag'                        | { RequestedJoinChartSquad.createCriteria().list(max: 10) { coaches { like('name', '%') }; like('members.name', '%'); order('members.name') } } || 's1 members lazy coaches [c1, c1, c1, c1, c2, c2, c2, c2], s4 members lazy coaches [c4]; total 5'
        'count of a block of a bag with a criterion on another bag, sorted by that bag'                        | { RequestedJoinChartSquad.createCriteria().count { coaches { like('name', '%') }; like('members.name', '%'); order('members.name') } } || '5'
        'page of a block of a bag with a criterion on another bag'                                             | { RequestedJoinChartSquad.createCriteria().list(max: 10) { coaches { like('name', '%') }; like('members.name', '%') } } || 's1 members lazy coaches [c1, c2], s4 members lazy coaches [c4]; total 5'
        'count of a block of a bag with a criterion on another bag'                                            | { RequestedJoinChartSquad.createCriteria().count { coaches { like('name', '%') }; like('members.name', '%') } } || '5'
        'page 0 of one row of a block of a bag with a criterion on another bag, sorted by that bag'            | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 0) { coaches { like('name', '%') }; like('members.name', '%') } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 1 of one row of a block of a bag with a criterion on another bag, sorted by that bag'            | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 1) { coaches { like('name', '%') }; like('members.name', '%') } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 2 of one row of a block of a bag with a criterion on another bag, sorted by that bag'            | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 2) { coaches { like('name', '%') }; like('members.name', '%') } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 3 of one row of a block of a bag with a criterion on another bag, sorted by that bag'            | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 3) { coaches { like('name', '%') }; like('members.name', '%') } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 4 of one row of a block of a bag with a criterion on another bag, sorted by that bag'            | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 4) { coaches { like('name', '%') }; like('members.name', '%') } } || 's4 members lazy coaches [c4]; total 5'
        'page 5 of one row of a block of a bag with a criterion on another bag, sorted by that bag'            | { RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 1, offset: 5) { coaches { like('name', '%') }; like('members.name', '%') } } || '; total 5'
        'page of a where query with a block of a bag and a criterion on another bag, sorted by that bag'       | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } && members.name ==~ '%' }.list(sort: 'members.name', max: 10) } || 's1 members lazy coaches lazy, s4 members lazy coaches lazy; total 5'
        'count of a where query with a block of a bag and a criterion on another bag, sorted by that bag'      | { RequestedJoinChartSquad.where { coaches { name ==~ '%' } && members.name ==~ '%' }.sort('members.name').count() } || '5'
        'page that fetches a bag with the fetch argument, sorted by another bag'                               | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: 'join'], sort: 'coaches.name') { } } || 's1 members [m1, m2] coaches lazy, s1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page that joins a bag with a left join in the fetch argument, sorted by another bag'                  | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: JoinType.LEFT], sort: 'coaches.name') { } } || 's1 members [m1, m2] coaches lazy, s1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a where query that fetches a bag with the fetch argument, sorted by another bag'              | { RequestedJoinChartSquad.where { name ==~ 's%' }.list(max: 10, fetch: [members: 'join'], sort: 'coaches.name') } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a where query that joins a bag with a left join in the fetch argument, sorted by another bag' | { RequestedJoinChartSquad.where { name ==~ 's%' }.list(max: 10, fetch: [members: JoinType.LEFT], sort: 'coaches.name') } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a where query after join of a bag, sorted by another bag'                                     | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members').list(max: 10, sort: 'coaches.name') } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of a detached criteria after a left join of a bag, sorted by another bag'                        | { new DetachedCriteria(RequestedJoinChartSquad).join('members', JoinType.LEFT).list(max: 10, sort: 'coaches.name') } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of an alias of a bag that the fetch argument fetches, ordered by the alias'                      | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: 'join']) { createAlias('members', 'm'); order('m.name') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page of an alias of a bag that the fetch argument fetches, sorted by the bag'                         | { RequestedJoinChartSquad.createCriteria().list(max: 10, fetch: [members: 'join'], sort: 'members.name') { createAlias('members', 'm') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a right join alias and a left join alias of the same association'                             | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'b', 1) } } || 'null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a right join alias and a left join alias of the same association after join of a bag'         | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'b', 1); join('members') } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a right join alias and a left join alias of the same association next to a fetched bag'       | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 2); createAlias('league', 'b', 1) } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of an alias declared with a right join and again with a left join'                               | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'a', 1) } } || 'null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of an alias declared with a right join and again with a left join after join of a bag'           | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'a', 1); join('members') } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of an alias declared with a right join and again with a left join next to a fetched bag'         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 2); createAlias('league', 'a', 1) } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a left join alias'                                                                            | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 1) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a left join alias after join of a bag'                                                        | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 1); join('members') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a left join alias next to a fetched bag'                                                      | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 1) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a right join and a left join alias of the same association'                                   | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); createAlias('league', 'b', 1) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a right join and a left join alias of the same association after join of a bag'               | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); createAlias('league', 'b', 1); join('members') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a right join and a left join alias of the same association next to a fetched bag'             | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.RIGHT); createAlias('league', 'b', 1) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a right join alias and a left join of the same association'                                   | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a right join alias and a left join of the same association after join of a bag'               | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); join('league', JoinType.LEFT); join('members') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a right join alias and a left join of the same association next to a fetched bag'             | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 2); join('league', JoinType.LEFT) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a right join that a left join replaces'                                                       | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a right join that a left join replaces after join of a bag'                                   | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); join('league', JoinType.LEFT); join('members') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a right join that a left join replaces next to a fetched bag'                                 | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.RIGHT); join('league', JoinType.LEFT) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a right join'                                                                                 | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT) } } || 'null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a right join after join of a bag'                                                             | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); join('members') } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a right join next to a fetched bag'                                                           | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.RIGHT) } } || 'null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a block of a bag that the fetch argument fetches'                                             | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { members { like('name', '%') } } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a where query with a criterion on a bag after a left join of it'                              | { RequestedJoinChartSquad.where { members.name ==~ '%' }.join('members', JoinType.LEFT).list() } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a where query with a block of a bag after join of it'                                         | { RequestedJoinChartSquad.where { members { name ==~ '%' } }.join('members').list() } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a where query with a criterion on a bag that the fetch argument fetches eagerly'              | { RequestedJoinChartSquad.where { members.name ==~ '%' }.list(fetch: [members: 'eager']) } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'static list that joins a bag with a left join'                                                          | { RequestedJoinChartSquad.list(fetch: [members: JoinType.LEFT]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'page of a static list that joins a bag with a left join'                                                | { RequestedJoinChartSquad.list(fetch: [members: JoinType.LEFT], max: 10) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list that joins a bag with a left join with the fetch argument'                                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page that joins a bag with a left join with the fetch argument'                                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 10) { } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a where query that joins a bag with a left join with the fetch argument'                        | { RequestedJoinChartSquad.where { name ==~ 's%' }.list(fetch: [members: JoinType.LEFT]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'findAllWhere with an empty map that joins a bag with a left join'                                       | { RequestedJoinChartSquad.findAllWhere([:], [fetch: [members: JoinType.LEFT]]) } || 'null'
        'dynamic finder that joins a bag with a left join'                                                       | { RequestedJoinChartSquad.findAllByNameLike('s%', [fetch: [members: JoinType.LEFT]]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of an alias of a bag that the fetch argument joins with a left join, ordered by the alias'   | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { createAlias('members', 'm'); order('m.name') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'page of an alias of a bag that the fetch argument joins with a left join, ordered by the alias'  | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 10) { createAlias('members', 'm'); order('m.name') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'list of a criterion on an alias of a bag that the fetch argument joins with a left join'         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { createAlias('members', 'm'); like('m.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of an alias of a bag that the fetch argument joins with a left join'                        | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { createAlias('members', 'm') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'list of a block of a bag that the fetch argument joins with a left join'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { members { like('name', '%') } } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a where query with a criterion on a bag that the fetch argument joins with a left join'  | { RequestedJoinChartSquad.where { members.name ==~ '%' }.list(fetch: [members: JoinType.LEFT]) } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a where query with a block of a bag that the fetch argument joins with a left join'      | { RequestedJoinChartSquad.where { members { name ==~ '%' } }.list(fetch: [members: JoinType.LEFT]) } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'static list that fetches a bag'                                                                         | { RequestedJoinChartSquad.list(fetch: [members: 'join']) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'page of a static list that fetches a bag'                                                               | { RequestedJoinChartSquad.list(fetch: [members: 'join'], max: 10) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list that fetches a bag with the fetch argument'                                                        | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'page that fetches a bag with the fetch argument'                                                        | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 10) { } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a where query that fetches a bag with the fetch argument'                                       | { RequestedJoinChartSquad.where { name ==~ 's%' }.list(fetch: [members: 'join']) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'findAllWhere with an empty map that fetches a bag'                                                      | { RequestedJoinChartSquad.findAllWhere([:], [fetch: [members: 'join']]) } || 'null'
        'dynamic finder that fetches a bag'                                                                      | { RequestedJoinChartSquad.findAllByNameLike('s%', [fetch: [members: 'join']]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of an alias of a bag that the fetch argument fetches, ordered by the alias'                  | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('members', 'm'); order('m.name') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a criterion on an alias of a bag that the fetch argument fetches'                        | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('members', 'm'); like('m.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of an alias of a bag that the fetch argument fetches'                                       | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('members', 'm') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a where query with a block of a bag that the fetch argument fetches'                     | { RequestedJoinChartSquad.where { members { name ==~ '%' } }.list(fetch: [members: 'join']) } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list after a left join of a bag'                                                                        | { RequestedJoinChartSquad.createCriteria().list { join('members', JoinType.LEFT) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list after join of a bag'                                                                               | { RequestedJoinChartSquad.createCriteria().list { join('members') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a where query after a left join of a bag'                                                       | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members', JoinType.LEFT).list() } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a where query after join of a bag'                                                              | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members').list() } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a detached criteria after a left join of a bag'                                                 | { new DetachedCriteria(RequestedJoinChartSquad).join('members', JoinType.LEFT).list() } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of an alias of a bag after join of it, ordered by the alias'                                       | { RequestedJoinChartSquad.createCriteria().list { join('members'); createAlias('members', 'm'); order('m.name') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a criterion on an alias of a bag after join of it'                                              | { RequestedJoinChartSquad.createCriteria().list { join('members'); createAlias('members', 'm'); like('m.name', '%') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of an alias of a bag after a left join of it, ordered by the alias'                                | { RequestedJoinChartSquad.createCriteria().list { join('members', JoinType.LEFT); createAlias('members', 'm'); order('m.name') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'list of a criterion on an alias of a bag after a left join of it'                                       | { RequestedJoinChartSquad.createCriteria().list { join('members', JoinType.LEFT); createAlias('members', 'm'); like('m.name', '%') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a block of a bag after a left join of it'                                                       | { RequestedJoinChartSquad.createCriteria().list { join('members', JoinType.LEFT); members { like('name', '%') } } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a where query with a block of a bag after a left join of it'                                    | { RequestedJoinChartSquad.where { members { name ==~ '%' } }.join('members', JoinType.LEFT).list() } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of an alias of a bag ordered by the alias, no fetch'                                               | { RequestedJoinChartSquad.createCriteria().list { createAlias('members', 'm'); order('m.name') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list of a block of a bag, no fetch'                                                                     | { RequestedJoinChartSquad.createCriteria().list { members { like('name', '%') } } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'page that fetches a bag next to a block of it inside or and a block of another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 10) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page with a fetch mode of a bag next to a block of it inside or and a block of another bag'                          | { RequestedJoinChartSquad.createCriteria().list(max: 10) { fetchMode('coaches', FetchMode.JOIN); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page after join of a bag next to a block of it inside or and a block of another bag'                                 | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('coaches'); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page that fetches a bag next to a block of it inside or and a block of another bag, sorted by the name'              | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'name', max: 10) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page with a fetch mode of a bag next to a block of it inside or and a block of another bag, sorted by the name'      | { RequestedJoinChartSquad.createCriteria().list(max: 10, sort: 'name') { fetchMode('coaches', FetchMode.JOIN); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page after join of a bag next to a block of it inside or and a block of another bag, sorted by the name'             | { RequestedJoinChartSquad.createCriteria().list(max: 10, sort: 'name') { join('coaches'); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page that fetches a bag next to a block of it inside or and a block of another bag, sorted by the other bag'         | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 10) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page with a fetch mode of a bag next to a block of it inside or and a block of another bag, sorted by the other bag' | { RequestedJoinChartSquad.createCriteria().list(max: 10, sort: 'members.name') { fetchMode('coaches', FetchMode.JOIN); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page after join of a bag next to a block of it inside or and a block of another bag, sorted by the other bag'        | { RequestedJoinChartSquad.createCriteria().list(max: 10, sort: 'members.name') { join('coaches'); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page that fetches a bag next to a block of it inside or and a block of another bag, sorted by the bag'               | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'coaches.name', max: 10) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page with a fetch mode of a bag next to a block of it inside or and a block of another bag, sorted by the bag'       | { RequestedJoinChartSquad.createCriteria().list(max: 10, sort: 'coaches.name') { fetchMode('coaches', FetchMode.JOIN); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page after join of a bag next to a block of it inside or and a block of another bag, sorted by the bag'              | { RequestedJoinChartSquad.createCriteria().list(max: 10, sort: 'coaches.name') { join('coaches'); or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'list that fetches a bag next to a block of it inside or and a block of another bag'                                  | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join']) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page that fetches a bag next to a block of it inside and and a block of another bag'                                 | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 10) { and { coaches { like('name', '%') } }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page that fetches a bag next to a block of it inside not and a block of another bag'                                 | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 10) { not { coaches { eq('name', 'zz') } }; members { like('name', '%') } } } || 's1 members [m1, m1, m1, m1, m2, m2, m2, m2] coaches [c1, c2], s4 members [m4] coaches [c4]; total 5'
        'page 0 of one row that fetches a bag next to a block of it inside or and a block of another bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 1, offset: 0) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m2] coaches [c1, c2]; total 5'
        'page 1 of one row that fetches a bag next to a block of it inside or and a block of another bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 1, offset: 1) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m2] coaches [c1, c2]; total 5'
        'page 2 of one row that fetches a bag next to a block of it inside or and a block of another bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 1, offset: 2) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m2] coaches [c1, c2]; total 5'
        'page 3 of one row that fetches a bag next to a block of it inside or and a block of another bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 1, offset: 3) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's1 members [m1, m2] coaches [c1, c2]; total 5'
        'page 4 of one row that fetches a bag next to a block of it inside or and a block of another bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 1, offset: 4) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || 's4 members [m4] coaches [c4]; total 5'
        'page 5 of one row that fetches a bag next to a block of it inside or and a block of another bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 1, offset: 5) { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || '; total 5'
        'page that fetches a bag next to a block of it inside or, sorted by another bag'                                      | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 10) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c2], s4 members lazy coaches [c4]; total 5'
        'page 0 of one row that fetches a bag next to a block of it inside or, sorted by another bag'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 1, offset: 0) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 1 of one row that fetches a bag next to a block of it inside or, sorted by another bag'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 1, offset: 1) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 2 of one row that fetches a bag next to a block of it inside or, sorted by another bag'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 1, offset: 2) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 3 of one row that fetches a bag next to a block of it inside or, sorted by another bag'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 1, offset: 3) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c2]; total 5'
        'page 4 of one row that fetches a bag next to a block of it inside or, sorted by another bag'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 1, offset: 4) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's4 members lazy coaches [c4]; total 5'
        'page 5 of one row that fetches a bag next to a block of it inside or, sorted by another bag'                         | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], sort: 'members.name', max: 1, offset: 5) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || '; total 5'
        'count of a block of a bag inside or and a block of another bag'                                                      | { RequestedJoinChartSquad.createCriteria().count { or { coaches { like('name', '%') }; eq('name', 'zz') }; members { like('name', '%') } } } || '5'
        'list with a fetch mode of a bag and a criterion on the bag'                     | { RequestedJoinChartSquad.createCriteria().list { fetchMode('members', FetchMode.JOIN); like('members.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'page with a fetch mode of a bag and a criterion on the bag'                     | { RequestedJoinChartSquad.createCriteria().list(max: 10) { fetchMode('members', FetchMode.JOIN); like('members.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list with a fetch mode of a bag and an alias of the bag'                        | { RequestedJoinChartSquad.createCriteria().list { fetchMode('members', FetchMode.JOIN); createAlias('members', 'm'); like('m.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'list after join of a bag and a criterion on the bag'                            | { RequestedJoinChartSquad.createCriteria().list { join('members'); like('members.name', '%') } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list of a criterion on an alias of another bag that the fetch argument fetches' | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join']) { createAlias('coaches', 'c'); like('c.name', '%') } } || 's1 members lazy coaches [c1, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
        'list of a criterion on another bag that the fetch argument fetches'             | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join']) { like('coaches.name', '%') } } || 's1 members lazy coaches [c1, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
        'list of a block inside or of a bag that the fetch argument fetches'             | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join']) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
        'page of a block inside or of a bag that the fetch argument fetches'             | { RequestedJoinChartSquad.createCriteria().list(fetch: [coaches: 'join'], max: 10) { or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]; total 4'
        'list after join of a bag and a block of it inside or'                           | { RequestedJoinChartSquad.createCriteria().list { join('coaches'); or { coaches { like('name', '%') }; eq('name', 'zz') } } } || 's1 members lazy coaches [c1, c1, c2, c2], s3 members lazy coaches [c3], s4 members lazy coaches [c4]'
        'list of a criterion on a bag that the fetch argument joins with an inner join'  | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.INNER]) { like('members.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'count with a fetch mode of a bag and a criterion on the bag'                    | { RequestedJoinChartSquad.createCriteria().count { fetchMode('members', FetchMode.JOIN); like('members.name', '%') } } || '4'
        'static list sorted by the name with the fetch mode join of a bag and the same as a GString of another'    | { final String mode = 'join'; RequestedJoinChartSquad.list(sort: 'name', fetch: [members: 'join', coaches: "${mode}"]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'static list with the fetch mode join of a bag and the same as a GString of another'                       | { final String mode = 'join'; RequestedJoinChartSquad.list(fetch: [members: 'join', coaches: "${mode}"]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'static list sorted by another bag with the fetch mode join of a bag and the same as a GString of another' | { final String mode = 'join'; RequestedJoinChartSquad.list(sort: 'coaches.name', fetch: [members: 'join', coaches: "${mode}"]) } || 's1 members [m1, m2] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'static list sorted by the name with the fetch mode join of a bag as a GString'                            | { final String mode = 'join'; RequestedJoinChartSquad.list(sort: 'name', fetch: [members: "${mode}"]) } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'static list with the fetch mode join of a bag as a GString'                                               | { final String mode = 'join'; RequestedJoinChartSquad.list(fetch: [members: "${mode}"]) } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'static list sorted by another bag with the fetch mode join of a bag as a GString'                         | { final String mode = 'join'; RequestedJoinChartSquad.list(sort: 'coaches.name', fetch: [members: "${mode}"]) } || 's1 members lazy coaches lazy, s1 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'static list sorted by the name with the fetch mode join of a bag and eager as a GString of another'       | { final String mode = 'eager'; RequestedJoinChartSquad.list(sort: 'name', fetch: [members: 'join', coaches: "${mode}"]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'criteria list with the fetch mode join of a bag as a GString in the fetch argument'                       | { final String mode = 'join'; RequestedJoinChartSquad.createCriteria().list(fetch: [members: "${mode}"]) { } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'dynamic finder with the fetch mode join of a bag as a GString'                                            | { final String mode = 'join'; RequestedJoinChartSquad.findAllByNameLike('s%', [fetch: [members: "${mode}"]]) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'static list sorted by the name with the fetch modes \'join\' and \'JOIN\' of two bags'  | { RequestedJoinChartSquad.list(sort: 'name', fetch: [members: 'join', coaches: 'JOIN']) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'static list with the fetch modes \'join\' and \'JOIN\' of two bags'                     | { RequestedJoinChartSquad.list(fetch: [members: 'join', coaches: 'JOIN']) } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
        'static list sorted by the name with the fetch mode \'JOIN\' of a bag'                   | { RequestedJoinChartSquad.list(sort: 'name', fetch: [members: 'JOIN']) } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'static list with the fetch mode \'JOIN\' of a bag'                                      | { RequestedJoinChartSquad.list(fetch: [members: 'JOIN']) } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'static list sorted by the name with the fetch modes \'Join\' and \'eager\' of two bags' | { RequestedJoinChartSquad.list(sort: 'name', fetch: [members: 'Join', coaches: 'eager']) } || 's1 members lazy coaches [c1, c2], s2 members lazy coaches [], s3 members lazy coaches [c3], s4 members lazy coaches [c4]'
        'static list with the fetch modes \'Join\' and \'eager\' of two bags'                    | { RequestedJoinChartSquad.list(fetch: [members: 'Join', coaches: 'eager']) } || 's1 members lazy coaches [c1, c2], s2 members lazy coaches [], s3 members lazy coaches [c3], s4 members lazy coaches [c4]'
        'static list sorted by the name with the fetch mode \'EAGER\' of a bag'                  | { RequestedJoinChartSquad.list(sort: 'name', fetch: [members: 'EAGER']) } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'static list with the fetch mode \'EAGER\' of a bag'                                     | { RequestedJoinChartSquad.list(fetch: [members: 'EAGER']) } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page 0 of one row that joins a bag with a left join next to an alias of another bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 1, offset: 0) { createAlias('coaches', 'c') } } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 1 of one row that joins a bag with a left join next to an alias of another bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 1, offset: 1) { createAlias('coaches', 'c') } } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 2 of one row that joins a bag with a left join next to an alias of another bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 1, offset: 2) { createAlias('coaches', 'c') } } || 's3 members [] coaches lazy; total 4'
        'page 3 of one row that joins a bag with a left join next to an alias of another bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 1, offset: 3) { createAlias('coaches', 'c') } } || 's4 members [m4] coaches lazy; total 4'
        'page 4 of one row that joins a bag with a left join next to an alias of another bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 1, offset: 4) { createAlias('coaches', 'c') } } || '; total 4'
        'page 5 of one row that joins a bag with a left join next to an alias of another bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT], max: 1, offset: 5) { createAlias('coaches', 'c') } } || '; total 4'
        'page 0 of one row that fetches a bag next to an alias of it'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 1, offset: 0) { createAlias('members', 'm') } } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 1 of one row that fetches a bag next to an alias of it'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 1, offset: 1) { createAlias('members', 'm') } } || 's1 members [m1, m2] coaches lazy; total 4'
        'page 2 of one row that fetches a bag next to an alias of it'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 1, offset: 2) { createAlias('members', 'm') } } || 's2 members [m3] coaches lazy; total 4'
        'page 3 of one row that fetches a bag next to an alias of it'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 1, offset: 3) { createAlias('members', 'm') } } || 's4 members [m4] coaches lazy; total 4'
        'page 4 of one row that fetches a bag next to an alias of it'                            | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 1, offset: 4) { createAlias('members', 'm') } } || '; total 4'
        'count of an alias of a bag'                                                             | { RequestedJoinChartSquad.createCriteria().count { createAlias('members', 'm') } } || '4'
        'list that fetches a bag next to an alias of it with an inner join'                      | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('members', 'm', 0) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list that joins a bag with a left join next to an alias of it with an inner join'       | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { createAlias('members', 'm', 0) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 4'
        'list after join of a bag next to an alias of it with an inner join'                     | { RequestedJoinChartSquad.createCriteria().list { join('members'); createAlias('members', 'm', 0) } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'list that fetches a bag next to an alias of it with a left join'                        | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('members', 'm', 1) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'list that joins a bag with a left join next to an alias of it with a left join'         | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: JoinType.LEFT]) { createAlias('members', 'm', 1) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy; total 5'
        'list after join of a bag next to an alias of it with a left join'                       | { RequestedJoinChartSquad.createCriteria().list { join('members'); createAlias('members', 'm', 1) } } || 's1 members [m1, m1, m2, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy'
    }

    /**
     * A join type that is requested for the league before or after an alias of it with another join type, with two
     * leagues without a squad: which squads the query returns, and whether it returns the rows of the leagues without
     * one.
     */
    void 'with two leagues without a squad, a query returns #expected for the #description'() {
        given: 'a second league without a squad'
        new RequestedJoinChartLeague(name: 'L4').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final String outcome = describe(query.call())

        then:
        outcome == expected

        where:
        description | query || expected
        'list of a left join before a right join alias with a criterion'                          | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.LEFT); createAlias('league', 'r', 2); like('r.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a left join before a right join alias with a criterion'                          | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('league', JoinType.LEFT); createAlias('league', 'r', 2); like('r.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 3'
        'count of a left join before a right join alias with a criterion'                         | { RequestedJoinChartSquad.createCriteria().count { join('league', JoinType.LEFT); createAlias('league', 'r', 2); like('r.name', '%') } } || '3'
        'list of a left join before a right join alias with a criterion, next to a fetched bag'   | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.LEFT); createAlias('league', 'r', 2); like('r.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 3'
        'list of a left join after a right join alias with a criterion'                           | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a left join after a right join alias with a criterion'                           | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 3'
        'count of a left join after a right join alias with a criterion'                          | { RequestedJoinChartSquad.createCriteria().count { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.LEFT) } } || '3'
        'list of a left join after a right join alias with a criterion, next to a fetched bag'    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.LEFT) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 3'
        'list of a left join before a right join alias'                                           | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.LEFT); createAlias('league', 'r', 2) } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a left join before a right join alias'                                           | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('league', JoinType.LEFT); createAlias('league', 'r', 2) } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 5'
        'count of a left join before a right join alias'                                          | { RequestedJoinChartSquad.createCriteria().count { join('league', JoinType.LEFT); createAlias('league', 'r', 2) } } || '5'
        'list of a left join before a right join alias, next to a fetched bag'                    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.LEFT); createAlias('league', 'r', 2) } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'list of a left join after a right join alias'                                            | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'r', 2); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a left join after a right join alias'                                            | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('league', 'r', 2); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy; total 4'
        'count of a left join after a right join alias'                                           | { RequestedJoinChartSquad.createCriteria().count { createAlias('league', 'r', 2); join('league', JoinType.LEFT) } } || '4'
        'list of a left join after a right join alias, next to a fetched bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'r', 2); join('league', JoinType.LEFT) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a right join alias with a criterion'                                             | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'r', 2); like('r.name', '%') } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a right join alias with a criterion'                                             | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('league', 'r', 2); like('r.name', '%') } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 5'
        'count of a right join alias with a criterion'                                            | { RequestedJoinChartSquad.createCriteria().count { createAlias('league', 'r', 2); like('r.name', '%') } } || '5'
        'list of a right join alias with a criterion, next to a fetched bag'                      | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'r', 2); like('r.name', '%') } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'list of an inner join before a right join alias with a criterion'                        | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.INNER); createAlias('league', 'r', 2); like('r.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of an inner join before a right join alias with a criterion'                        | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('league', JoinType.INNER); createAlias('league', 'r', 2); like('r.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 3'
        'count of an inner join before a right join alias with a criterion'                       | { RequestedJoinChartSquad.createCriteria().count { join('league', JoinType.INNER); createAlias('league', 'r', 2); like('r.name', '%') } } || '3'
        'list of an inner join before a right join alias with a criterion, next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.INNER); createAlias('league', 'r', 2); like('r.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 3'
        'list of an inner join after a right join alias with a criterion'                         | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.INNER) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of an inner join after a right join alias with a criterion'                         | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.INNER) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 3'
        'count of an inner join after a right join alias with a criterion'                        | { RequestedJoinChartSquad.createCriteria().count { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.INNER) } } || '3'
        'list of an inner join after a right join alias with a criterion, next to a fetched bag'  | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'r', 2); like('r.name', '%'); join('league', JoinType.INNER) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 3'
        'list of a right join before a left join alias with a criterion'                          | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); createAlias('league', 'l', 1); like('l.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a right join before a left join alias with a criterion'                          | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('league', JoinType.RIGHT); createAlias('league', 'l', 1); like('l.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 3'
        'count of a right join before a left join alias with a criterion'                         | { RequestedJoinChartSquad.createCriteria().count { join('league', JoinType.RIGHT); createAlias('league', 'l', 1); like('l.name', '%') } } || '3'
        'list of a right join before a left join alias with a criterion, next to a fetched bag'   | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.RIGHT); createAlias('league', 'l', 1); like('l.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 3'
        'list of a right join after a left join alias'                                            | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'l', 1); join('league', JoinType.RIGHT) } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a right join after a left join alias'                                            | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('league', 'l', 1); join('league', JoinType.RIGHT) } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 5'
        'count of a right join after a left join alias'                                           | { RequestedJoinChartSquad.createCriteria().count { createAlias('league', 'l', 1); join('league', JoinType.RIGHT) } } || '5'
        'list of a right join after a left join alias, next to a fetched bag'                     | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'l', 1); join('league', JoinType.RIGHT) } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'list of a right join before a left join alias'                                           | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); createAlias('league', 'l', 1) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a right join before a left join alias'                                           | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('league', JoinType.RIGHT); createAlias('league', 'l', 1) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s3 members lazy coaches lazy, s4 members lazy coaches lazy; total 4'
        'count of a right join before a left join alias'                                          | { RequestedJoinChartSquad.createCriteria().count { join('league', JoinType.RIGHT); createAlias('league', 'l', 1) } } || '4'
        'list of a right join before a left join alias, next to a fetched bag'                    | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.RIGHT); createAlias('league', 'l', 1) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s3 members [] coaches lazy, s4 members [m4] coaches lazy; total 4'
        'list of a left join before an inner join alias with a criterion'                         | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.LEFT); createAlias('league', 'i', 0); like('i.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a left join before an inner join alias with a criterion'                         | { RequestedJoinChartSquad.createCriteria().list(max: 10) { join('league', JoinType.LEFT); createAlias('league', 'i', 0); like('i.name', '%') } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 3'
        'count of a left join before an inner join alias with a criterion'                        | { RequestedJoinChartSquad.createCriteria().count { join('league', JoinType.LEFT); createAlias('league', 'i', 0); like('i.name', '%') } } || '3'
        'list of a left join before an inner join alias with a criterion, next to a fetched bag'  | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { join('league', JoinType.LEFT); createAlias('league', 'i', 0); like('i.name', '%') } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 3'
        'list of a left join after an inner join alias with a criterion'                          | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'i', 0); like('i.name', '%'); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'page of a left join after an inner join alias with a criterion'                          | { RequestedJoinChartSquad.createCriteria().list(max: 10) { createAlias('league', 'i', 0); like('i.name', '%'); join('league', JoinType.LEFT) } } || 's1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy; total 3'
        'count of a left join after an inner join alias with a criterion'                         | { RequestedJoinChartSquad.createCriteria().count { createAlias('league', 'i', 0); like('i.name', '%'); join('league', JoinType.LEFT) } } || '3'
        'list of a left join after an inner join alias with a criterion, next to a fetched bag'   | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'i', 0); like('i.name', '%'); join('league', JoinType.LEFT) } } || 's1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 3'
    }

    void 'the two unmatched rows of a right join stay two rows for the #description'() {
        given: 'a second league without a squad'
        new RequestedJoinChartLeague(name: 'L4').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final String outcome = describe(query.call())

        then:
        outcome == expected

        where:
        description | query || expected
        'right join alias'                                                             | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2) } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'right join alias after join of a bag'                                         | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); join('members') } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'right join alias next to a fetched bag'                                       | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 2) } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'right join after join of a bag'                                               | { RequestedJoinChartSquad.createCriteria().list { join('league', JoinType.RIGHT); join('members') } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'right join alias and a left join alias of the same association'               | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'b', 1) } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'right join alias and a left join alias after join of a bag'                   | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'b', 1); join('members') } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'right join alias and a left join alias next to a fetched bag'                 | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 2); createAlias('league', 'b', 1) } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'page of a right join alias and a left join alias next to a fetched bag'       | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join'], max: 10) { createAlias('league', 'a', 2); createAlias('league', 'b', 1) } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 5'
        'count of a right join alias and a left join alias after join of a bag'        | { RequestedJoinChartSquad.createCriteria().count { createAlias('league', 'a', 2); createAlias('league', 'b', 1); join('members') } } || '5'
        'alias declared with a right join and again with a left join'                  | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'a', 1) } } || 'null, null, s1 members lazy coaches lazy, s2 members lazy coaches lazy, s4 members lazy coaches lazy'
        'alias declared with a right join and again with a left join after join of a bag' | { RequestedJoinChartSquad.createCriteria().list { createAlias('league', 'a', 2); createAlias('league', 'a', 1); join('members') } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy'
        'alias declared with a right join and again with a left join next to a fetched bag' | { RequestedJoinChartSquad.createCriteria().list(fetch: [members: 'join']) { createAlias('league', 'a', 2); createAlias('league', 'a', 1) } } || 'null, null, s1 members [m1, m2] coaches lazy, s2 members [m3] coaches lazy, s4 members [m4] coaches lazy; total 5'
    }

    void 'a criteria query with a block of each of two bags that sorts by one of them fetches two bags'() {
        when:
        RequestedJoinChartSquad.createCriteria().list(sort: 'members.name', max: 10) { coaches { like('name', '%') }; members { like('name', '%') } }

        then:
        final Exception e = thrown()
        rootCause(e) instanceof MultipleBagFetchException
    }

    void 'a read-only #description loads read-only squads with read-only members'() {
        when:
        final List<RequestedJoinChartSquad> squads = query.call().findAll { it != null }
        final List<RequestedJoinChartMember> members = squads*.members.flatten().unique()

        then: 'the members that the query fetches are read-only as the squads are'
        !members.empty
        squads.every { manager.hibernateSession.isReadOnly(it) }
        members.every { manager.hibernateSession.isReadOnly(it) }

        when: 'the squads and the members are renamed and the session is flushed'
        squads.each { it.name = 'Renamed' }
        members.each { it.name = 'Renamed' }
        manager.hibernateSession.flush()
        manager.hibernateSession.clear()

        then: 'the change is not written'
        RequestedJoinChartSquad.countByName('Renamed') == 0
        RequestedJoinChartMember.countByName('Renamed') == 0

        where:
        description | query
        'static list that fetches a bag'                                          | { RequestedJoinChartSquad.list(readOnly: true, fetch: [members: 'join']) }
        'static list that joins a bag with a left join'                           | { RequestedJoinChartSquad.list(readOnly: true, fetch: [members: JoinType.LEFT]) }
        'static list that fetches a bag, sorted by another bag'                   | { RequestedJoinChartSquad.list(readOnly: true, fetch: [members: 'join'], sort: 'coaches.name') }
        'static list that joins a bag with a left join, sorted by another bag'    | { RequestedJoinChartSquad.list(readOnly: true, fetch: [members: JoinType.LEFT], sort: 'coaches.name') }
        'criteria query after join of a bag'                                      | { RequestedJoinChartSquad.createCriteria().list { readOnly(true); join('members') } }
        'criteria query after join of a bag, ordered by another bag'              | { RequestedJoinChartSquad.createCriteria().list { readOnly(true); join('members'); order('coaches.name') } }
        'criteria query after join of a bag, with a block of another bag'         | { RequestedJoinChartSquad.createCriteria().list { readOnly(true); join('members'); coaches { like('name', '%') } } }
        'criteria query after join of a bag and a right join'                     | { RequestedJoinChartSquad.createCriteria().list { readOnly(true); join('members'); join('league', JoinType.RIGHT) } }
    }

    void 'a #description that asks for writable instances in a read-only session loads writable squads with writable members'() {
        given: 'a session that loads read-only instances by default, as in a read-only transaction'
        manager.hibernateSession.defaultReadOnly = true

        when:
        final List<RequestedJoinChartSquad> squads = query.call().findAll { it != null }
        final List<RequestedJoinChartMember> members = squads*.members.flatten().unique()

        then: 'the members that the query fetches are writable as the squads are'
        !members.empty
        squads.every { !manager.hibernateSession.isReadOnly(it) }
        members.every { !manager.hibernateSession.isReadOnly(it) }

        when: 'the squads and the members are renamed and the session is flushed'
        squads.each { it.name = 'Renamed' }
        members.each { it.name = 'Renamed' }
        manager.hibernateSession.flush()
        manager.hibernateSession.clear()

        then: 'the change is written'
        RequestedJoinChartSquad.countByName('Renamed') == squads.unique(false).size()
        RequestedJoinChartMember.countByName('Renamed') == members.size()

        cleanup:
        manager.hibernateSession.defaultReadOnly = false

        where:
        description | query
        'static list that fetches a bag'                                          | { RequestedJoinChartSquad.list(readOnly: false, fetch: [members: 'join']) }
        'static list that fetches a bag, sorted by another bag'                   | { RequestedJoinChartSquad.list(readOnly: false, fetch: [members: 'join'], sort: 'coaches.name') }
        'static list that joins a bag with a left join, sorted by another bag'    | { RequestedJoinChartSquad.list(readOnly: false, fetch: [members: JoinType.LEFT], sort: 'coaches.name') }
        'criteria query after join of a bag'                                      | { RequestedJoinChartSquad.createCriteria().list { readOnly(false); join('members') } }
        'criteria query after join of a bag, ordered by another bag'              | { RequestedJoinChartSquad.createCriteria().list { readOnly(false); join('members'); order('coaches.name') } }
        'criteria query after join of a bag, with a block of another bag'         | { RequestedJoinChartSquad.createCriteria().list { readOnly(false); join('members'); coaches { like('name', '%') } } }
        'criteria query after join of a bag and a right join'                     | { RequestedJoinChartSquad.createCriteria().list { readOnly(false); join('members'); join('league', JoinType.RIGHT) } }
    }

    void 'a #description that does not say in a read-only session loads read-only squads with read-only members'() {
        given: 'a session that loads read-only instances by default'
        manager.hibernateSession.defaultReadOnly = true

        when:
        final List<RequestedJoinChartSquad> squads = query.call().findAll { it != null }
        final List<RequestedJoinChartMember> members = squads*.members.flatten().unique()

        then:
        !members.empty
        squads.every { manager.hibernateSession.isReadOnly(it) }
        members.every { manager.hibernateSession.isReadOnly(it) }

        cleanup:
        manager.hibernateSession.defaultReadOnly = false

        where:
        description | query
        'static list that fetches a bag, sorted by another bag'                   | { RequestedJoinChartSquad.list(fetch: [members: 'join'], sort: 'coaches.name') }
        'criteria query after join of a bag, ordered by another bag'              | { RequestedJoinChartSquad.createCriteria().list { join('members'); order('coaches.name') } }
        'criteria query after join of a bag and a right join'                     | { RequestedJoinChartSquad.createCriteria().list { join('members'); join('league', JoinType.RIGHT) } }
    }

    void 'a read-only #description leaves the members that it does not fetch writable'() {
        when:
        final List<RequestedJoinChartSquad> squads = query.call()

        then: 'as on 8.0.x: the members are loaded by the session after the query'
        squads.every { manager.hibernateSession.isReadOnly(it) }
        squads*.members.flatten().every { !manager.hibernateSession.isReadOnly(it) }

        where:
        description | query
        'static list'                         | { RequestedJoinChartSquad.list(readOnly: true) }
        'static list sorted by a bag'         | { RequestedJoinChartSquad.list(readOnly: true, sort: 'coaches.name') }
        'criteria query'                      | { RequestedJoinChartSquad.createCriteria().list { readOnly(true) } }
    }

    void 'the readOnly argument of a #description is applied to the squads'() {
        when:
        final List<RequestedJoinChartSquad> squads = query.call()

        then: 'the query arguments reach the query, as the reference documents; 8.0.x ignored them for these queries'
        !squads.empty
        squads.every { manager.hibernateSession.isReadOnly(it) }

        where:
        description | query
        'criteria list that fetches a bag'                               | { RequestedJoinChartSquad.createCriteria().list(readOnly: true, fetch: [members: 'join']) { } }
        'criteria list that fetches a bag, sorted by another bag'        | { RequestedJoinChartSquad.createCriteria().list(readOnly: true, fetch: [members: 'join'], sort: 'coaches.name') { } }
        'where query'                                                    | { RequestedJoinChartSquad.where { name ==~ 's%' }.list(readOnly: true) }
        'where query after join of a bag'                                | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members').list(readOnly: true) }
        'where query after join of a bag, sorted by another bag'         | { RequestedJoinChartSquad.where { name ==~ 's%' }.join('members').list(readOnly: true, sort: 'coaches.name') }
    }

    private static Throwable rootCause(Throwable e) {
        Throwable root = e
        while (root.cause != null && !root.cause.is(root)) {
            root = root.cause
        }
        root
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
