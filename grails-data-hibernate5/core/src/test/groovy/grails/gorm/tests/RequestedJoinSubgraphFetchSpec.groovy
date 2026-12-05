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
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.Hibernate
import org.hibernate.graph.RootGraph

import jakarta.persistence.criteria.JoinType

/**
 * What {@code findWhere} and {@code findAllWhere} return, with what they fetched, when an entity graph hint names the
 * league of a squad with a subgraph of a collection of the league, next to a fetch mode or a join type in the
 * {@code fetch} argument. The clubs of a league, and the members and the coaches of a squad, are bags; the divisions
 * of a league are a set.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the specification runs on the Hibernate 5 TCK manager, given the identity generator that the Hibernate 7
 *     TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinSubgraphFetchSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private final Map<String, Closure> calls = [:]

    private static final Map<String, String> EXPECTED = [
            'loadgraph league>clubs findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findWhere fetch=[members:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findAllWhere max fetch=[members:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>divisions(set) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:x1]
            'loadgraph league (no subgraph) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]
            'loadgraph league>clubs + members findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'loadgraph league>clubs findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findWhere fetch=[members:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findAllWhere max fetch=[members:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>divisions(set) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:x1]
            'loadgraph league (no subgraph) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]
            'loadgraph league>clubs + members findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'loadgraph league>clubs findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findAllWhere max fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'loadgraph league>divisions(set) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:x1]
            'loadgraph league (no subgraph) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]
            'loadgraph league>clubs + members findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'loadgraph league>clubs findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findWhere fetch=[coaches:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findAllWhere max fetch=[coaches:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'loadgraph league>divisions(set) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:x1]
            'loadgraph league (no subgraph) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]
            'loadgraph league>clubs + members findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'loadgraph league>clubs findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findWhere fetch=[members:join]': 's1[m:m1|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findAllWhere max fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>divisions(set) findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:x1]
            'loadgraph league (no subgraph) findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:lazy]
            'loadgraph league>clubs + members findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'loadgraph league>clubs findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findAllWhere max fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>divisions(set) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:x1]
            'loadgraph league (no subgraph) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'loadgraph league>clubs + members findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'loadgraph league>clubs findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>clubs findAllWhere max fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'loadgraph league>divisions(set) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:x1]
            'loadgraph league (no subgraph) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:lazy]
            'loadgraph league>clubs + members findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'loadgraph league>clubs findAllWhere fetch=[league.clubs:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'loadgraph league>clubs findAllWhere no name fetch=[members:LEFT] sort name': 's2[m:m3|c:lazy|l:lazy]', // Hibernate 7: s2[m:m3|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findWhere fetch=[members:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere max fetch=[members:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>divisions(set) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:x1]
            'fetchgraph league (no subgraph) findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]
            'fetchgraph league>clubs + members findAllWhere fetch=[members:LEFT]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'fetchgraph league>clubs findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findWhere fetch=[members:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere max fetch=[members:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>divisions(set) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:x1]
            'fetchgraph league (no subgraph) findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:m1,m2|c:lazy|l:k:lazy/d:lazy]
            'fetchgraph league>clubs + members findAllWhere fetch=[members:INNER]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'fetchgraph league>clubs findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere max fetch=[coaches:LEFT]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'fetchgraph league>divisions(set) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:x1]
            'fetchgraph league (no subgraph) findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]
            'fetchgraph league>clubs + members findAllWhere fetch=[coaches:LEFT]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'fetchgraph league>clubs findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findWhere fetch=[coaches:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere max fetch=[coaches:INNER]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:k1,k2/d:lazy]
            'fetchgraph league>divisions(set) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:x1]
            'fetchgraph league (no subgraph) findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: s1[m:lazy|c:c1,c2|l:k:lazy/d:lazy]
            'fetchgraph league>clubs + members findAllWhere fetch=[coaches:INNER]': 's1[m:lazy|c:c1,c2|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'fetchgraph league>clubs findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findWhere fetch=[members:join]': 's1[m:m1|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere max fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>divisions(set) findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:x1]
            'fetchgraph league (no subgraph) findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:lazy]
            'fetchgraph league>clubs + members findAllWhere fetch=[members:join]': 's1[m:m1,m2|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'fetchgraph league>clubs findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere max fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>divisions(set) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:x1]
            'fetchgraph league (no subgraph) findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]',
            'fetchgraph league>clubs + members findAllWhere fetch=[league:LEFT]': 's1[m:lazy|c:lazy|l:k:lazy/d:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'fetchgraph league>clubs findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>clubs findAllWhere max fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]
            'fetchgraph league>divisions(set) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:x1]
            'fetchgraph league (no subgraph) findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: s1[m:lazy|c:lazy|l:k:lazy/d:lazy]
            'fetchgraph league>clubs + members findAllWhere fetch=[:]': 's1[m:lazy|c:lazy|l:lazy]', // Hibernate 7: ERR:IllegalArgumentException/MultipleBagFetchException
            'fetchgraph league>clubs findAllWhere fetch=[league.clubs:LEFT]': 's1[m:lazy|c:lazy|l:k:k1,k2/d:lazy]',
            'fetchgraph league>clubs findAllWhere no name fetch=[members:LEFT] sort name': 's2[m:m3|c:lazy|l:lazy]', // Hibernate 7: s2[m:m3|c:lazy|l:k:k1,k2/d:lazy]
    ]

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinSubgraphFetchSquad, RequestedJoinSubgraphFetchMember, RequestedJoinSubgraphFetchCoach, RequestedJoinSubgraphFetchLeague, RequestedJoinSubgraphFetchClub, RequestedJoinSubgraphFetchDivision)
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

        expect:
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
     * <p>Each club occurs once in every row: {@code findAllWhere} and {@code findWhere} apply no entity graph hint, so
     * the league and its clubs are left to be read. The members are loaded when {@code findAllWhere} fetches them with
     * a left join, or with an inner join or the fetch mode {@code join} without the sort, and when {@code findWhere}
     * fetches them with the fetch mode {@code join} without the sort, where its query, limited to one row, holds the
     * first member only.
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
        method         | hint         | fetch                     | graphed     | sort           || loaded      | members        | clubs
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findAllWhere' | 'loadgraph'  | [:]                       | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [:]                       | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findAllWhere' | 'fetchgraph' | [:]                       | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'fetchgraph' | [:]                       | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findWhere'    | 'loadgraph'  | [:]                       | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'loadgraph'  | [:]                       | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members']
        'findWhere'    | 'fetchgraph' | [:]                       | 'clubs'     | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findWhere'    | 'fetchgraph' | [:]                       | 'divisions' | 'members.name' || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1]
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'clubs'     | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs']
        'findAllWhere' | 'loadgraph'  | [members: 'join']         | 'divisions' | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions']
        'findAllWhere' | 'loadgraph'  | [:]                       | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs']
        'findAllWhere' | 'loadgraph'  | [:]                       | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions']
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findAllWhere' | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'clubs'     | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs']
        'findAllWhere' | 'fetchgraph' | [members: 'join']         | 'divisions' | null           || ['members'] | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions']
        'findAllWhere' | 'fetchgraph' | [:]                       | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs']
        'findAllWhere' | 'fetchgraph' | [:]                       | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions']
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'loadgraph'  | [members: JoinType.LEFT]  | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'loadgraph'  | [members: JoinType.INNER] | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'clubs'     | null           || ['members'] | [m1: 1]        | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs'], members [m1: 1, m2: 1]
        'findWhere'    | 'loadgraph'  | [members: 'join']         | 'divisions' | null           || ['members'] | [m1: 1]        | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions'], members [m1: 1, m2: 1]
        'findWhere'    | 'loadgraph'  | [:]                       | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs']
        'findWhere'    | 'loadgraph'  | [:]                       | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions']
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'fetchgraph' | [members: JoinType.LEFT]  | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'clubs']
        'findWhere'    | 'fetchgraph' | [members: JoinType.INNER] | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['members', 'league', 'divisions']
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'clubs'     | null           || ['members'] | [m1: 1]        | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs'], members [m1: 1, m2: 1]
        'findWhere'    | 'fetchgraph' | [members: 'join']         | 'divisions' | null           || ['members'] | [m1: 1]        | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions'], members [m1: 1, m2: 1]
        'findWhere'    | 'fetchgraph' | [:]                       | 'clubs'     | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'clubs']
        'findWhere'    | 'fetchgraph' | [:]                       | 'divisions' | null           || []          | [m1: 1, m2: 1] | [k1: 1, k2: 1] // Hibernate 7: loaded ['league', 'divisions']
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
}

@Entity
class RequestedJoinSubgraphFetchLeague {
    String name
    Collection<RequestedJoinSubgraphFetchClub> clubs
    static hasMany = [clubs: RequestedJoinSubgraphFetchClub, divisions: RequestedJoinSubgraphFetchDivision]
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
