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
import jakarta.persistence.metamodel.Attribute

/**
 * What {@code findWhere} and {@code findAllWhere} return, with what they fetched, when an entity graph hint names the
 * league of a squad with a subgraph of a collection of the league, next to a fetch mode or a join type in the
 * {@code fetch} argument. The clubs of a league, and the members and the coaches of a squad, are bags; the divisions
 * of a league are a set. A pro league is a subclass of the league that declares the sponsors, a bag, which a subgraph
 * of the league that targets the pro league names. Each row was measured on 8.0.x as well, where a join type in the
 * {@code fetch} argument fetched nothing.
 */
class RequestedJoinSubgraphFetchSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    private final Map<String, Closure> calls = [:]

    private static final Map<String, String> EXPECTED = [
            'loadgraph league>clubs findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere max fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>divisions(set) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:x1]',
            'loadgraph league (no subgraph) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[members:LEFT]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'loadgraph league>clubs findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere max fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>divisions(set) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:x1]',
            'loadgraph league (no subgraph) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[members:INNER]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'loadgraph league>clubs findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere max fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'loadgraph league>divisions(set) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:x1]',
            'loadgraph league (no subgraph) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[coaches:LEFT]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'loadgraph league>clubs findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere max fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'loadgraph league>divisions(set) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:x1]',
            'loadgraph league (no subgraph) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[coaches:INNER]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'loadgraph league>clubs findAllWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere max fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>divisions(set) findAllWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:lazy/d:x1]',
            'loadgraph league (no subgraph) findAllWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[members:join]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'loadgraph league>clubs findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere max fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>divisions(set) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:x1]',
            'loadgraph league (no subgraph) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[league:LEFT]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'loadgraph league>clubs findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere max fetch=[:]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>divisions(set) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:lazy/d:x1]',
            'loadgraph league (no subgraph) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[:]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'loadgraph league>clubs findAllWhere fetch=[league.clubs:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere no name fetch=[members:LEFT] sort name': 's2[m:m3|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere max fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>divisions(set) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:x1]',
            'fetchgraph league (no subgraph) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[members:LEFT]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'fetchgraph league>clubs findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere max fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>divisions(set) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:x1]',
            'fetchgraph league (no subgraph) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[members:INNER]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'fetchgraph league>clubs findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere max fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'fetchgraph league>divisions(set) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:x1]',
            'fetchgraph league (no subgraph) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[coaches:LEFT]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'fetchgraph league>clubs findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere max fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]',
            'fetchgraph league>divisions(set) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:x1]',
            'fetchgraph league (no subgraph) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[coaches:INNER]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'fetchgraph league>clubs findAllWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere max fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>divisions(set) findAllWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:lazy/d:x1]',
            'fetchgraph league (no subgraph) findAllWhere fetch=[members:join]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[members:join]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'fetchgraph league>clubs findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere max fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>divisions(set) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:x1]',
            'fetchgraph league (no subgraph) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[league:LEFT]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'fetchgraph league>clubs findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere max fetch=[:]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>divisions(set) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:lazy/d:x1]',
            'fetchgraph league (no subgraph) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[:]': 'ERR:IllegalArgumentException/MultipleBagFetchException',
            'fetchgraph league>clubs findAllWhere fetch=[league.clubs:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere no name fetch=[members:LEFT] sort name': 's2[m:m3|c:lazy|l:k:k1,k2/d:lazy]',
    ]

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinSubgraphFetchSquad, RequestedJoinSubgraphFetchMember, RequestedJoinSubgraphFetchCoach, RequestedJoinSubgraphFetchLeague, RequestedJoinSubgraphFetchClub, RequestedJoinSubgraphFetchDivision, RequestedJoinSubgraphFetchProLeague, RequestedJoinSubgraphFetchSponsor)
    }

    void setup() {
        RequestedJoinSubgraphFetchLeague l1 = new RequestedJoinSubgraphFetchLeague(name: 'l1').addToClubs(name: 'k1').addToClubs(name: 'k2').addToDivisions(name: 'x1').save(failOnError: true)
        new RequestedJoinSubgraphFetchSquad(name: 's1', league: l1).addToMembers(name: 'm1').addToMembers(name: 'm2').addToCoaches(name: 'c1').addToCoaches(name: 'c2').save(failOnError: true)
        new RequestedJoinSubgraphFetchSquad(name: 's2', league: l1).addToMembers(name: 'm3').save(failOnError: true)
        new RequestedJoinSubgraphFetchSquad(name: 's3').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private static String coll(Object c) {
        Hibernate.isInitialized(c) ? c.collect { it?.name }.sort().join(',') : 'lazy'
    }

    private static String show(Object result) {
        (result instanceof Collection ? result : [result]).collect {
            it == null ? 'null' : "${it.name}[m:${coll(it.members)}|c:${coll(it.coaches)}|l:${it.league == null ? 'none' : !Hibernate.isInitialized(it.league) ? 'lazy' : "k:${coll(it.league.clubs)}/d:${coll(it.league.divisions)}"}]"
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

    private static List<String> keysOf(String... prefixes) {
        EXPECTED.keySet().findAll { String key -> prefixes.any { String prefix -> key.startsWith(prefix) } }.toList()
    }

    void 'every measured call is a row'() {
        when:
        calls1()

        then:
        calls.keySet() == EXPECTED.keySet()
        calls.size() == 88
    }

    private Map graphOf(String hint, String top, List<String> sub, List<String> more = []) {
        RootGraph graph = manager.hibernateSession.createEntityGraph(RequestedJoinSubgraphFetchSquad)
        if (sub) {
            graph.addSubgraph(top).addAttributeNodes(*sub)
        }
        else {
            graph.addAttributeNodes(top)
        }
        more.each { graph.addAttributeNodes(it) }
        [(hint): graph]
    }

    private void calls1() {
        ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph'].each { String hint ->
            String h = hint.substring(hint.lastIndexOf('.') + 1)
            [[members: JoinType.LEFT], [members: JoinType.INNER], [coaches: JoinType.LEFT], [coaches: JoinType.INNER], [members: 'join'], [league: JoinType.LEFT], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                record("$h league>clubs findAllWhere fetch=${f}") { show(RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's1'], fa + graphOf(hint, 'league', ['clubs']))) }
                record("$h league>clubs findWhere fetch=${f}") { show(RequestedJoinSubgraphFetchSquad.findWhere([name: 's1'], fa + graphOf(hint, 'league', ['clubs']))) }
                record("$h league>clubs findAllWhere max fetch=${f}") { show(RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's1'], [max: 5] + fa + graphOf(hint, 'league', ['clubs']))) }
                record("$h league>divisions(set) findAllWhere fetch=${f}") { show(RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's1'], fa + graphOf(hint, 'league', ['divisions']))) }
                record("$h league (no subgraph) findAllWhere fetch=${f}") { show(RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's1'], fa + graphOf(hint, 'league', []))) }
                record("$h league>clubs + members findAllWhere fetch=${f}") { show(RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's1'], fa + graphOf(hint, 'league', ['clubs'], ['members']))) }
            }
            record("$h league>clubs findAllWhere fetch=[league.clubs:LEFT]") { show(RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's1'], [fetch: ['league.clubs': JoinType.LEFT]] + graphOf(hint, 'league', ['clubs']))) }
            record("$h league>clubs findAllWhere no name fetch=[members:LEFT] sort name") { show(RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's2'], [fetch: [members: JoinType.LEFT], sort: 'name'] + graphOf(hint, 'league', ['clubs']))) }
        }
    }

    void 'a bag that the fetch argument fetches with a join type is loaded after the query next to a bag that a subgraph names: #key'() {
        given:
        calls1()

        expect: 'only a graph that itself names two bags fails, as on 8.0.x'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('')
    }

    /**
     * {@code findAllWhere} and {@code findWhere} of squad s1, whose two members each add a row to the join that a sort
     * by their names makes, with an entity graph hint that names the clubs of the league, a bag, or its divisions, a
     * set, in a subgraph, next to a join type or the fetch mode {@code join} of the members or no {@code fetch}
     * argument, with and without that sort. Each row records which of the members, the league, its clubs and its
     * divisions were loaded when the call returned, and how often each member and each club occurs once they are read.
     *
     * <p>Each member and each club occurs once in every row, as with GORM for Hibernate 5 (the specification of the
     * same name of its module), which applies no entity graph hint to these calls and leaves the league to be read,
     * and as on 8.0.x (847e06d5f92), which applies no graph to a sorted call. With a join type and the sort, the query
     * loads the members after it and keeps the join of the members that the sort makes, which would repeat each club
     * of the league once for each member if the graph fetched them with the query: such a call hands no entity graph
     * to Hibernate, so the members are loaded and the league is left to be read when the call returns, as on 8.0.x;
     * Hibernate 5 leaves the league to be read as well. Without a join type, a sorted call applies no graph, as on 8.0.x. 8.0.x loaded the same
     * contents in every row, and the same associations in every sorted row; with a join type and without the sort it
     * left the members to be read.
     */
    void '#method with fetch #fetch, sort #sort and a #hint of the #graphed of the league loads #loaded and holds the clubs #clubs'() {
        given:
        RootGraph graph = manager.hibernateSession.createEntityGraph(RequestedJoinSubgraphFetchSquad)
        graph.addSubgraph('league').addAttributeNodes(graphed)
        Map arguments = (fetch ? [fetch: fetch] : [:]) + (sort ? [sort: sort, order: 'asc'] : [:]) + [("jakarta.persistence.$hint".toString()): graph]

        when:
        Object result = method == 'findWhere' ?
                RequestedJoinSubgraphFetchSquad.findWhere([name: 's1'], arguments) :
                RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's1'], arguments)

        then:
        observed(result) == [[name: 's1', loaded: loaded, members: members, clubs: clubs, divisions: [x1: 1]]]

        where:
        method         | hint         | fetch                     | graphed     | sort           || loaded                             | members        | clubs
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [:]                       | 'clubs'     | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [:]                       | 'divisions' | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [:]                       | 'clubs'     | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [:]                       | 'divisions' | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [:]                       | 'clubs'     | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [:]                       | 'divisions' | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'clubs'     | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'divisions' | 'members.name' || ['members']                        | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [:]                       | 'clubs'     | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [:]                       | 'divisions' | 'members.name' || []                                 | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [:]                       | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [:]                       | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [:]                       | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [:]                       | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [:]                       | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [:]                       | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | null           || ['members', 'league', 'clubs']     | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | null           || ['members', 'league', 'divisions'] | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [:]                       | 'clubs'     | null           || ['league', 'clubs']                | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [:]                       | 'divisions' | null           || ['league', 'divisions']            | [m1: 1, m2: 1] | [k1: 1, k2: 1]
    }

    /**
     * {@code findAllWhere} and {@code findWhere} of squad s4, whose two members each add a row to the join that a sort
     * by their names makes, and whose league is a pro league, with an entity graph hint whose subgraph of the league
     * targets the pro league and names its sponsors, a bag that the pro league declares and the league does not, next
     * to a join type of the members, with and without that sort. The subgraph is built in the forms of the graph API
     * that Hibernate 5 offers as well. Each row records which of the members, the league and its sponsors were loaded
     * when the call returned, and how often each member and each sponsor occurs once they are read.
     *
     * <p>Each member and each sponsor occurs once in every row, as with GORM for Hibernate 5 (the specification of the
     * same name of its module), which applies no entity graph hint to these calls and leaves the league to be read, and
     * as on 8.0.x (847e06d5f92). With the sort, the query loads the members after it and keeps the join of the members
     * that the sort makes, which would repeat each sponsor once for each member if the graph fetched the sponsors with
     * the query, whichever class declares them: such a call hands no entity graph to Hibernate, so the members are
     * loaded and the league is left to be read when the call returns, as on 8.0.x, which applied no graph to a sorted
     * call. Without the sort, the graph is applied and the members are loaded after the query, as with the subgraph of
     * the clubs in the feature above; 8.0.x, where a join type in the {@code fetch} argument fetched nothing, left the
     * members to be read there.
     */
    void '#method with fetch #fetch, sort #sort and a #hint whose subgraph #form names the sponsors of the pro league loads #loaded and holds the sponsors #sponsors'() {
        given:
        saveSquadOfProLeague()

        when:
        Object result = findWithSponsorsSubgraph(form, method, hint, fetch, sort)

        then:
        observedWithSponsors(result) == [[name: 's4', loaded: loaded, members: [m4: 1, m5: 1], sponsors: sponsors]]

        where:
        form                                       | method         | hint         | fetch                     | sort           || loaded                            | sponsors
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league', ProLeague)"         | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph(league attribute, ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
    }

    /**
     * The calls of the feature above, with the subgraph of the league that targets the pro league built in the forms
     * that Jakarta Persistence 3.2 added to the graph API: {@code addTreatedSubgraph} with the attribute of the league,
     * and {@code addTreatedSubgraph} on a subgraph of the league. Each row has the value of the same call above, for the
     * same reasons, and 8.0.x (847e06d5f92) returned what it returned there; Hibernate 5 does not implement these forms
     * (the specification of the same name of its module).
     */
    void '#method with fetch #fetch, sort #sort and a #hint whose subgraph #form, a form that Jakarta Persistence 3.2 added, names the sponsors of the pro league'() {
        given:
        saveSquadOfProLeague()

        when:
        Object result = findWithSponsorsSubgraph(form, method, hint, fetch, sort)

        then:
        observedWithSponsors(result) == [[name: 's4', loaded: loaded, members: [m4: 1, m5: 1], sponsors: sponsors]]

        where:
        form                                                  | method         | hint         | fetch                     | sort           || loaded                            | sponsors
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addTreatedSubgraph(league attribute, ProLeague)"     | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'members.name' || ['members']                       | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
        "addSubgraph('league').addTreatedSubgraph(ProLeague)" | 'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | null           || ['members', 'league', 'sponsors'] | [q1: 1, q2: 1]
    }

    private void saveSquadOfProLeague() {
        RequestedJoinSubgraphFetchProLeague p1 = new RequestedJoinSubgraphFetchProLeague(name: 'p1').addToSponsors(name: 'q1').addToSponsors(name: 'q2').save(failOnError: true)
        new RequestedJoinSubgraphFetchSquad(name: 's4', league: p1).addToMembers(name: 'm4').addToMembers(name: 'm5').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private Object findWithSponsorsSubgraph(String form, String method, String hint, Map fetch, String sort) {
        RootGraph graph = manager.hibernateSession.createEntityGraph(RequestedJoinSubgraphFetchSquad)
        Attribute league = manager.hibernateSession.sessionFactory.metamodel.entity(RequestedJoinSubgraphFetchSquad).getAttribute('league')
        switch (form) {
            case "addSubgraph('league', ProLeague)":
                graph.addSubgraph('league', RequestedJoinSubgraphFetchProLeague).addAttributeNodes('sponsors')
                break
            case 'addSubgraph(league attribute, ProLeague)':
                graph.addSubgraph(league, RequestedJoinSubgraphFetchProLeague).addAttributeNodes('sponsors')
                break
            case 'addTreatedSubgraph(league attribute, ProLeague)':
                graph.addTreatedSubgraph(league, RequestedJoinSubgraphFetchProLeague).addAttributeNodes('sponsors')
                break
            case "addSubgraph('league').addTreatedSubgraph(ProLeague)":
                graph.addSubgraph('league').addTreatedSubgraph(RequestedJoinSubgraphFetchProLeague).addAttributeNodes('sponsors')
                break
            default:
                throw new IllegalArgumentException(form)
        }
        Map arguments = [fetch: fetch] + (sort ? [sort: sort, order: 'asc'] : [:]) + [("jakarta.persistence.$hint".toString()): graph]
        method == 'findWhere' ?
                RequestedJoinSubgraphFetchSquad.findWhere([name: 's4'], arguments) :
                RequestedJoinSubgraphFetchSquad.findAllWhere([name: 's4'], arguments)
    }

    private static List<Map> observed(Object result) {
        List<RequestedJoinSubgraphFetchSquad> squads = result instanceof Collection ? result as List : [result]
        List<List<String>> loaded = squads.collect { RequestedJoinSubgraphFetchSquad squad ->
            boolean league = squad.league != null && Hibernate.isInitialized(squad.league)
            [members: Hibernate.isInitialized(squad.members), league: league,
             clubs: league && Hibernate.isInitialized(squad.league.clubs),
             divisions: league && Hibernate.isInitialized(squad.league.divisions)].findAll { String name, boolean initialized -> initialized }.keySet().toList()
        }
        [squads, loaded].transpose().collect { RequestedJoinSubgraphFetchSquad squad, List<String> initialized ->
            [name: squad.name, loaded: initialized,
             members: squad.members.countBy { RequestedJoinSubgraphFetchMember member -> member.name },
             clubs: squad.league.clubs.countBy { RequestedJoinSubgraphFetchClub club -> club.name },
             divisions: squad.league.divisions.countBy { RequestedJoinSubgraphFetchDivision division -> division.name }]
        }
    }

    private static List<Map> observedWithSponsors(Object result) {
        List<RequestedJoinSubgraphFetchSquad> squads = result instanceof Collection ? result as List : [result]
        List<List<String>> loaded = squads.collect { RequestedJoinSubgraphFetchSquad squad ->
            boolean league = Hibernate.isInitialized(squad.league)
            [members: Hibernate.isInitialized(squad.members), league: league,
             sponsors: league && Hibernate.isInitialized(((RequestedJoinSubgraphFetchProLeague) Hibernate.unproxy(squad.league)).sponsors)].findAll { String name, boolean initialized -> initialized }.keySet().toList()
        }
        [squads, loaded].transpose().collect { RequestedJoinSubgraphFetchSquad squad, List<String> initialized ->
            RequestedJoinSubgraphFetchProLeague league = (RequestedJoinSubgraphFetchProLeague) Hibernate.unproxy(squad.league)
            [name: squad.name, loaded: initialized,
             members: squad.members.countBy { RequestedJoinSubgraphFetchMember member -> member.name },
             sponsors: league.sponsors.countBy { RequestedJoinSubgraphFetchSponsor sponsor -> sponsor.name }]
        }
    }
}

@Entity
class RequestedJoinSubgraphFetchLeague {
    String name
    Collection<RequestedJoinSubgraphFetchClub> clubs
    static hasMany = [clubs: RequestedJoinSubgraphFetchClub, divisions: RequestedJoinSubgraphFetchDivision]
}

@Entity
class RequestedJoinSubgraphFetchProLeague extends RequestedJoinSubgraphFetchLeague {
    Collection<RequestedJoinSubgraphFetchSponsor> sponsors
    static hasMany = [sponsors: RequestedJoinSubgraphFetchSponsor]
}

@Entity
class RequestedJoinSubgraphFetchClub {
    String name
    static belongsTo = [league: RequestedJoinSubgraphFetchLeague]
}

@Entity
class RequestedJoinSubgraphFetchDivision {
    String name
    static belongsTo = [league: RequestedJoinSubgraphFetchLeague]
}

@Entity
class RequestedJoinSubgraphFetchSponsor {
    String name
    static belongsTo = [league: RequestedJoinSubgraphFetchProLeague]
}

@Entity
class RequestedJoinSubgraphFetchSquad {
    String name
    RequestedJoinSubgraphFetchLeague league
    Collection<RequestedJoinSubgraphFetchMember> members
    Collection<RequestedJoinSubgraphFetchCoach> coaches
    static hasMany = [members: RequestedJoinSubgraphFetchMember, coaches: RequestedJoinSubgraphFetchCoach]
    static constraints = {
        league nullable: true
    }
}

@Entity
class RequestedJoinSubgraphFetchMember {
    String name
    static belongsTo = [squad: RequestedJoinSubgraphFetchSquad]
}

@Entity
class RequestedJoinSubgraphFetchCoach {
    String name
    static belongsTo = [squad: RequestedJoinSubgraphFetchSquad]
}
