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

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.Hibernate
import org.hibernate.graph.RootGraph

import jakarta.persistence.criteria.JoinType

/**
 * What {@code findWhere} and {@code findAllWhere} return, with what they loaded, when they sort, next to a join type
 * in the {@code fetch} argument and an entity graph hint. Team A has the members a1 and a2, each with a badge, and the
 * coaches c1 and c2, two bags, the trophies t1 and t2, a set, and the league L, whose clubs k1 and k2 are a bag. Team
 * B has the coach c3. P is a pro team, a subclass of the team, with the member p1, the coach c4 and the scouts s1 and
 * s2, a bag that a subgraph of the root graph for the pro team names. All three teams are of the kind x.
 */
class RequestedJoinSortedGraphSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    private static final Map<String, String> EXPECTED = [
            '1 findAllWhere name=A fetch=[league:LEFT] sort trophies.name graph none': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findAllWhere name=A fetch=[league:LEFT] sort trophies.name loadgraph coaches': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findAllWhere name=A fetch=[league:LEFT] sort trophies.name loadgraph league>clubs': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findAllWhere name=A fetch=[league:LEFT] sort trophies.name fetchgraph coaches': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findAllWhere name=A fetch=[league:LEFT] sort trophies.name fetchgraph league>clubs': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findWhere name=A fetch=[league:LEFT] sort trophies.name graph none': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findWhere name=A fetch=[league:LEFT] sort trophies.name loadgraph coaches': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findWhere name=A fetch=[league:LEFT] sort trophies.name loadgraph league>clubs': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findWhere name=A fetch=[league:LEFT] sort trophies.name fetchgraph coaches': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '1 findWhere name=A fetch=[league:LEFT] sort trophies.name fetchgraph league>clubs': 'A[m:lazy|c:lazy|t:lazy|l:k:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort trophies.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort trophies.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort trophies.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort trophies.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort trophies.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort trophies.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort trophies.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort trophies.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort trophies.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort trophies.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort coaches.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort coaches.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort coaches.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort coaches.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:LEFT] sort coaches.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort coaches.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort coaches.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort coaches.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort coaches.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:LEFT] sort coaches.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort trophies.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort trophies.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort trophies.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort trophies.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort trophies.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort trophies.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort trophies.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort trophies.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort trophies.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort trophies.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort coaches.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort coaches.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort coaches.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort coaches.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findAllWhere name=A fetch=[members:INNER] sort coaches.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort coaches.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort coaches.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort coaches.name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort coaches.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '2 findWhere name=A fetch=[members:INNER] sort coaches.name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '3 findAllWhere name=A fetch=[members.badge:LEFT] sort members.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '3 findAllWhere name=A fetch=[members.badge:LEFT] sort members.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '3 findAllWhere name=A fetch=[members.badge:LEFT] sort members.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '3 findWhere name=A fetch=[members.badge:LEFT] sort members.name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '3 findWhere name=A fetch=[members.badge:LEFT] sort members.name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '3 findWhere name=A fetch=[members.badge:LEFT] sort members.name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findAllWhere name=A fetch=[members:LEFT] sort name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findAllWhere name=A fetch=[members:LEFT] sort name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findAllWhere name=A fetch=[members:LEFT] sort name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findAllWhere name=A fetch=[members:LEFT] sort name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findAllWhere name=A fetch=[members:LEFT] sort name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findWhere name=A fetch=[members:LEFT] sort name graph none': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findWhere name=A fetch=[members:LEFT] sort name loadgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findWhere name=A fetch=[members:LEFT] sort name loadgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findWhere name=A fetch=[members:LEFT] sort name fetchgraph coaches': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '4 findWhere name=A fetch=[members:LEFT] sort name fetchgraph league>clubs': 'A[m:a1,a2|c:lazy|t:lazy|l:lazy]',
            '5 findAllWhere name=P fetch=[members:LEFT] sort name graph none': 'P[m:p1|c:lazy|t:lazy|l:none|s:lazy]',
            '5 findAllWhere name=P fetch=[members:LEFT] sort name loadgraph ProTeam>scouts': 'P[m:p1|c:lazy|t:lazy|l:none|s:lazy]',
            '5 findAllWhere name=P fetch=[members:LEFT] sort name fetchgraph ProTeam>scouts': 'P[m:p1|c:lazy|t:lazy|l:none|s:lazy]',
            '5 findWhere name=P fetch=[members:LEFT] sort name graph none': 'P[m:p1|c:lazy|t:lazy|l:none|s:lazy]',
            '5 findWhere name=P fetch=[members:LEFT] sort name loadgraph ProTeam>scouts': 'P[m:p1|c:lazy|t:lazy|l:none|s:lazy]',
            '5 findWhere name=P fetch=[members:LEFT] sort name fetchgraph ProTeam>scouts': 'P[m:p1|c:lazy|t:lazy|l:none|s:lazy]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 0 none members': 'A[m:lazy|c:c1,c2|t:lazy|l:lazy]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 1 none members': 'B[m:lazy|c:c3|t:lazy|l:none]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 2 none members': 'P[m:lazy|c:c4|t:lazy|l:none|s:lazy]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 3 none members': '',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 0 loadgraph members': 'A[m:lazy|c:c1,c2|t:lazy|l:lazy]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 1 loadgraph members': 'B[m:lazy|c:c3|t:lazy|l:none]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 2 loadgraph members': 'P[m:lazy|c:c4|t:lazy|l:none|s:lazy]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 3 loadgraph members': '',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 0 fetchgraph members': 'A[m:lazy|c:c1,c2|t:lazy|l:lazy]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 1 fetchgraph members': 'B[m:lazy|c:c3|t:lazy|l:none]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 2 fetchgraph members': 'P[m:lazy|c:c4|t:lazy|l:none|s:lazy]',
            '6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset 3 fetchgraph members': '',
    ]

    private final Map<String, Closure> calls = [:]

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinSortedGraphTeam, RequestedJoinSortedGraphProTeam, RequestedJoinSortedGraphMember,
                RequestedJoinSortedGraphBadge, RequestedJoinSortedGraphCoach, RequestedJoinSortedGraphTrophy, RequestedJoinSortedGraphLeague,
                RequestedJoinSortedGraphClub, RequestedJoinSortedGraphScout)
    }

    void setup() {
        RequestedJoinSortedGraphLeague league = new RequestedJoinSortedGraphLeague(name: 'L').addToClubs(name: 'k1').addToClubs(name: 'k2')
                .save(failOnError: true)
        RequestedJoinSortedGraphBadge first = new RequestedJoinSortedGraphBadge(name: 'b1').save(failOnError: true)
        RequestedJoinSortedGraphBadge second = new RequestedJoinSortedGraphBadge(name: 'b2').save(failOnError: true)
        new RequestedJoinSortedGraphTeam(name: 'A', kind: 'x', league: league)
                .addToMembers(name: 'a1', badge: first).addToMembers(name: 'a2', badge: second)
                .addToCoaches(name: 'c1').addToCoaches(name: 'c2')
                .addToTrophies(name: 't1').addToTrophies(name: 't2')
                .save(failOnError: true)
        new RequestedJoinSortedGraphTeam(name: 'B', kind: 'x').addToCoaches(name: 'c3').save(failOnError: true)
        new RequestedJoinSortedGraphProTeam(name: 'P', kind: 'x').addToMembers(name: 'p1').addToCoaches(name: 'c4')
                .addToScouts(name: 's1').addToScouts(name: 's2')
                .save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private static String coll(Object collection) {
        Hibernate.isInitialized(collection) ? collection.collect { it?.name }.sort().join(',') : 'lazy'
    }

    /**
     * Which associations were loaded when the call returned, and the elements of each loaded collection, read before
     * anything is loaded; a repeated element is listed as often as the collection holds it.
     */
    private static String show(Object result) {
        (result instanceof Collection ? result : [result]).collect { RequestedJoinSortedGraphTeam team ->
            if (team == null) {
                return 'null'
            }
            String league = team.league == null ? 'none' : !Hibernate.isInitialized(team.league) ? 'lazy' :
                    "k:${coll(((RequestedJoinSortedGraphLeague) Hibernate.unproxy(team.league)).clubs)}"
            String scouts = team instanceof RequestedJoinSortedGraphProTeam ? "|s:${coll(((RequestedJoinSortedGraphProTeam) team).scouts)}" : ''
            "${team.name}[m:${coll(team.members)}|c:${coll(team.coaches)}|t:${coll(team.trophies)}|l:${league}${scouts}]"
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
            result = "ERR:${e.class.simpleName}/${root.class.simpleName}"
        }
        manager.session.clear()
        result
    }

    private void record(String key, Closure body) {
        calls[key] = body
    }

    private Map graphOf(String hint, String graphed) {
        if (hint == 'none') {
            return [:]
        }
        RootGraph graph = manager.hibernateSession.createEntityGraph(RequestedJoinSortedGraphTeam)
        switch (graphed) {
            case 'coaches':
                graph.addAttributeNodes('coaches')
                break
            case 'members':
                graph.addAttributeNodes('members')
                break
            case 'league>clubs':
                graph.addSubgraph('league').addAttributeNodes('clubs')
                break
            case 'ProTeam>scouts':
                graph.addTreatedSubgraph(RequestedJoinSortedGraphProTeam).addAttributeNodes('scouts')
                break
            default:
                throw new IllegalArgumentException(graphed)
        }
        [("jakarta.persistence.$hint".toString()): graph]
    }

    private Object find(String finder, Map query, Map arguments) {
        finder == 'findWhere' ?
                RequestedJoinSortedGraphTeam.findWhere(query, arguments) :
                RequestedJoinSortedGraphTeam.findAllWhere(query, arguments)
    }

    private void sortedCalls(String prefix, String name, Map fetch, String sort, List<String> graphs) {
        ['findAllWhere', 'findWhere'].each { String finder ->
            record("$prefix $finder name=$name fetch=$fetch sort $sort graph none") {
                show(find(finder, [name: name], [fetch: fetch, sort: sort, order: 'asc']))
            }
            ['loadgraph', 'fetchgraph'].each { String hint ->
                graphs.each { String graphed ->
                    record("$prefix $finder name=$name fetch=$fetch sort $sort $hint $graphed") {
                        show(find(finder, [name: name], [fetch: fetch, sort: sort, order: 'asc'] + graphOf(hint, graphed)))
                    }
                }
            }
        }
    }

    private void calls1() {
        sortedCalls('1', 'A', [league: JoinType.LEFT], 'trophies.name', ['coaches', 'league>clubs'])
        [[members: JoinType.LEFT], [members: JoinType.INNER]].each { Map fetch ->
            ['trophies.name', 'coaches.name'].each { String sort ->
                sortedCalls('2', 'A', fetch, sort, ['coaches', 'league>clubs'])
            }
        }
        sortedCalls('3', 'A', ['members.badge': JoinType.LEFT], 'members.name', ['coaches'])
        sortedCalls('4', 'A', [members: JoinType.LEFT], 'name', ['coaches', 'league>clubs'])
        sortedCalls('5', 'P', [members: JoinType.LEFT], 'name', ['ProTeam>scouts'])
        ['none', 'loadgraph', 'fetchgraph'].each { String hint ->
            (0..3).each { int offset ->
                record("6 findAllWhere kind=x fetch=[coaches:LEFT] sort coaches.name max 1 offset $offset $hint members") {
                    show(RequestedJoinSortedGraphTeam.findAllWhere([kind: 'x'],
                            [fetch: [coaches: JoinType.LEFT], sort: 'coaches.name', max: 1, offset: offset] + graphOf(hint, 'members')))
                }
            }
        }
    }

    private static List<String> keysOf(String... prefixes) {
        EXPECTED.keySet().findAll { String key -> prefixes.any { String prefix -> key.startsWith(prefix) } }.toList()
    }

    void 'every measured call is a row'() {
        when:
        calls1()

        then:
        calls.keySet() == EXPECTED.keySet()
        calls.size() == 84
    }

    /**
     * A sort through a collection, next to a join type in the {@code fetch} argument and an entity graph hint that
     * names the coaches or the clubs of the league, two bags: the call applies no entity graph, so the coaches and the
     * clubs are left to be read, as on 8.0.x (847e06d5f92), which applies no graph to a sorted call, and as with GORM
     * for Hibernate 5 (the specification of the same name of its module), which applies none to these calls. The join
     * of the sort would repeat each element of a bag of the graph once for each row of the sort: at 8019e003ff0 the
     * graph was applied, and the coaches or the clubs were held twice. The collection of the {@code fetch} argument
     * is loaded with each member once and the league is fetched, as with Hibernate 5 for {@code findAllWhere}; 8.0.x
     * held each member once for each row of the sort, and left the members of the path {@code members.badge} to be
     * read. The {@code findWhere} of Hibernate 5 leaves the members to be read, as it ignores the {@code fetch}
     * argument.
     */
    void 'a sort through a collection next to a join type applies no entity graph: #key'() {
        given:
        calls1()

        expect:
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('1 ', '2 ', '3 ')
    }

    /**
     * A sort by the name of the team, next to a join type of the members and an entity graph hint: the call applies no
     * entity graph either, as on 8.0.x (847e06d5f92) and with GORM for Hibernate 5. The coaches and the clubs of the
     * graph are left to be read, and pro team P, whose graph names its scouts in a subgraph for the pro team, is listed
     * once, with the scouts left to be read. At 8019e003ff0 the graph was applied, which loaded the coaches or the
     * clubs, and listed P twice to {@code findAllWhere} and held only the first scout for {@code findWhere}, as a
     * graph of the scouts does without a sort (#17328). Hibernate 5 cannot build the subgraph for the pro team.
     */
    void 'a sort by a property of the team applies no entity graph: #key'() {
        given:
        calls1()

        expect:
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('4 ', '5 ')
    }

    /**
     * A page of one team of a list that fetches the coaches and sorts by their names, with and without an entity graph
     * hint that names the members: the call applies no entity graph, so the graph changes nothing, and the pages are
     * A, B, P and none, with the coaches of each team, as on 8.0.x (847e06d5f92) with and without the graph. At
     * 8019e003ff0 the graph made the query load the coaches after it, so the pages went through the rows of the sort:
     * A, A, B and P. GORM for Hibernate 5 pages through the rows of the sort with and without the graph, and leaves the
     * coaches to be read; the pages of this list without a graph were those of 8.0.x before, and stay so.
     */
    void 'an entity graph leaves the pages of a sorted list as they are: #key'() {
        given:
        calls1()

        expect:
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('6 ')
    }
}

@Entity
class RequestedJoinSortedGraphTeam {
    String name
    String kind
    RequestedJoinSortedGraphLeague league
    Collection<RequestedJoinSortedGraphMember> members
    Collection<RequestedJoinSortedGraphCoach> coaches
    static hasMany = [members: RequestedJoinSortedGraphMember, coaches: RequestedJoinSortedGraphCoach, trophies: RequestedJoinSortedGraphTrophy]
    static constraints = {
        league nullable: true
    }
}

@Entity
class RequestedJoinSortedGraphProTeam extends RequestedJoinSortedGraphTeam {
    Collection<RequestedJoinSortedGraphScout> scouts
    static hasMany = [scouts: RequestedJoinSortedGraphScout]
}

@Entity
class RequestedJoinSortedGraphMember {
    String name
    RequestedJoinSortedGraphBadge badge
    static belongsTo = [team: RequestedJoinSortedGraphTeam]
    static constraints = {
        badge nullable: true
    }
}

@Entity
class RequestedJoinSortedGraphBadge {
    String name
}

@Entity
class RequestedJoinSortedGraphCoach {
    String name
    static belongsTo = [team: RequestedJoinSortedGraphTeam]
}

@Entity
class RequestedJoinSortedGraphTrophy {
    String name
    static belongsTo = [team: RequestedJoinSortedGraphTeam]
}

@Entity
class RequestedJoinSortedGraphLeague {
    String name
    Collection<RequestedJoinSortedGraphClub> clubs
    static hasMany = [clubs: RequestedJoinSortedGraphClub]
}

@Entity
class RequestedJoinSortedGraphClub {
    String name
    static belongsTo = [league: RequestedJoinSortedGraphLeague]
}

@Entity
class RequestedJoinSortedGraphScout {
    String name
    static belongsTo = [team: RequestedJoinSortedGraphProTeam]
}
