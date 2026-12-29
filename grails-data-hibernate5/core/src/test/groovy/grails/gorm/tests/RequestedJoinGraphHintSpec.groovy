/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import jakarta.persistence.criteria.JoinType

import org.hibernate.Hibernate
import org.hibernate.cfg.NotYetImplementedException
import org.hibernate.graph.RootGraph

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

/**
 * {@code findWhere} and {@code findAllWhere} with an entity graph hint next to a join type in the {@code fetch}
 * argument: a graph given as text, a graph that names a set of an associated instance next to a bag that the
 * {@code fetch} argument fetches, and a graph with a subclass subgraph. Each feature first checks the graph without a
 * join type, then clears the session and repeats the call with one. The initialization is captured before the
 * collections are read, so an ignored fetch differs from multiplied elements and from a failing query.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is {@code GrailsDataTckSpec} with the Hibernate 5 TCK manager, which is given the default
 *     mapping {@code id generator: 'identity'} that the Hibernate 7 TCK manager configures; the
 *     {@code ByteBuddyGroovyProxyFactory} proxy factory of the Hibernate 7 TCK manager does not exist for Hibernate 5;</li>
 * <li>the feature of the subclass subgraph is not pending, as on Hibernate 7: Hibernate 5 does not implement
 *     {@code addSubclassSubgraph}, so the feature asserts the {@code NotYetImplementedException} that it throws, and its
 *     finders cannot be given the graph.</li>
 * </ul>
 */
class RequestedJoinGraphHintSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(
                RequestedJoinGraphHintSquad,
                RequestedJoinGraphHintSpecialSquad,
                RequestedJoinGraphHintMember,
                RequestedJoinGraphHintCoach,
                RequestedJoinGraphHintLeague,
                RequestedJoinGraphHintDivision)
    }

    void setup() {
        RequestedJoinGraphHintLeague league = new RequestedJoinGraphHintLeague(name: 'league')
                .addToDivisions(name: 'division-a')
                .addToDivisions(name: 'division-b')
                .save(failOnError: true)
        new RequestedJoinGraphHintSquad(name: 'ordinary', league: league)
                .addToMembers(name: 'member-a')
                .addToMembers(name: 'member-b')
                .addToCoaches(name: 'coach-a')
                .addToCoaches(name: 'coach-b')
                .save(failOnError: true)
        new RequestedJoinGraphHintSpecialSquad(name: 'special', league: league)
                .addToMembers(name: 'member-a')
                .addToMembers(name: 'member-b')
                .addToCoaches(name: 'coach-a')
                .addToCoaches(name: 'coach-b')
                .save(failOnError: true, flush: true)
        manager.session.clear()
    }

    void 'string graph and requested bag keep both collections complete via #method with #hint'() {
        given:
        String graph = RequestedJoinGraphHintSquad.name + '(members)'

        when: 'the graph string alone must be accepted and fetch its bag'
        RequestedJoinGraphHintSquad control = singleSquad(RequestedJoinGraphHintSquad."$method"(
                [name: 'ordinary'], [(hint): graph]))

        then:
        bagState(control) == [
                initialized: [members: false, coaches: false], // Hibernate 7: [members: true, coaches: false]
                members: ['member-a': 1, 'member-b': 1],
                coaches: ['coach-a': 1, 'coach-b': 1]
        ]

        when: 'the same graph is combined with a requested fetch of the other bag'
        manager.session.clear()
        RequestedJoinGraphHintSquad squad = singleSquad(RequestedJoinGraphHintSquad."$method"(
                [name: 'ordinary'], [fetch: [coaches: JoinType.LEFT], (hint): graph]))

        then:
        bagState(squad) == [
                initialized: [members: false, coaches: method == 'findAllWhere'], // Hibernate 7: [members: true, coaches: true]
                members: ['member-a': 1, 'member-b': 1],
                coaches: ['coach-a': 1, 'coach-b': 1]
        ]

        where:
        [method, hint] << [
                ['findWhere', 'findAllWhere'],
                ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph']
        ].combinations()
    }

    void 'graph set does not multiply requested bag via #method with #hint'() {
        given:
        RootGraph<RequestedJoinGraphHintSquad> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphHintSquad)
        graph.addSubgraph('league').addAttributeNodes('divisions')

        when: 'the graph alone fetches both set elements and leaves the bag lazy'
        RequestedJoinGraphHintSquad control = singleSquad(RequestedJoinGraphHintSquad."$method"(
                [name: 'ordinary'], [(hint): graph]))

        then:
        setAndBagState(control) == [
                initialized: [league: false, divisions: false, members: false], // Hibernate 7: [league: true, divisions: true, members: false]
                divisions: ['division-a': 1, 'division-b': 1],
                members: ['member-a': 1, 'member-b': 1]
        ]

        when: 'the same graph is combined with a requested bag fetch'
        manager.session.clear()
        RequestedJoinGraphHintSquad squad = singleSquad(RequestedJoinGraphHintSquad."$method"(
                [name: 'ordinary'], [fetch: [members: JoinType.LEFT], (hint): graph]))

        then:
        setAndBagState(squad) == [
                initialized: [league: false, divisions: false, members: method == 'findAllWhere'], // Hibernate 7: [league: true, divisions: true, members: true]
                divisions: ['division-a': 1, 'division-b': 1],
                members: ['member-a': 1, 'member-b': 1]
        ]

        where:
        [method, hint] << [
                ['findWhere', 'findAllWhere'],
                ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph']
        ].combinations()
    }

    @Issue('https://github.com/apache/grails-core/issues/17328')
    void 'root subclass graph and requested bag keep both collections complete via #method with #hint'() {
        given:
        RootGraph<RequestedJoinGraphHintSquad> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphHintSquad)

        when: 'the graph names the inherited bag through a subgraph of the subclass'
        graph.addSubclassSubgraph(RequestedJoinGraphHintSpecialSquad).addAttributeNodes('members')

        then: 'Hibernate 5 does not implement a subgraph of a subclass, so neither finder can be given the graph'
        // Hibernate 7: the subgraph is built, and both finders run with it, alone and next to the fetch of the coaches
        NotYetImplementedException failure = thrown()
        failure.message == 'Not yet implemented!'

        where:
        [method, hint] << [
                ['findWhere', 'findAllWhere'],
                ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph']
        ].combinations()
    }

    private static RequestedJoinGraphHintSquad singleSquad(Object result) {
        List rows = result instanceof List ? (List) result : [result]
        assert rows.size() == 1
        assert rows.first() != null
        (RequestedJoinGraphHintSquad) rows.first()
    }

    private static Map bagState(RequestedJoinGraphHintSquad squad) {
        Collection members = squad.members
        Collection coaches = squad.coaches
        Map initialized = [members: Hibernate.isInitialized(members), coaches: Hibernate.isInitialized(coaches)]
        // Read contents only after recording the state returned by the finder.
        return [initialized: initialized, members: members.countBy { it.name }, coaches: coaches.countBy { it.name }]
    }

    private static Map setAndBagState(RequestedJoinGraphHintSquad squad) {
        RequestedJoinGraphHintLeague league = squad.league
        boolean leagueInitialized = Hibernate.isInitialized(league)
        Collection divisions = league.divisions
        Collection members = squad.members
        Map initialized = [
                league: leagueInitialized,
                divisions: Hibernate.isInitialized(divisions),
                members: Hibernate.isInitialized(members)
        ]
        return [initialized: initialized, divisions: divisions.countBy { it.name }, members: members.countBy { it.name }]
    }
}

@Entity
class RequestedJoinGraphHintSquad {
    String name
    RequestedJoinGraphHintLeague league
    Collection<RequestedJoinGraphHintMember> members
    Collection<RequestedJoinGraphHintCoach> coaches
    static hasMany = [members: RequestedJoinGraphHintMember, coaches: RequestedJoinGraphHintCoach]
}

@Entity
class RequestedJoinGraphHintSpecialSquad extends RequestedJoinGraphHintSquad {
}

@Entity
class RequestedJoinGraphHintMember {
    String name
    static belongsTo = [squad: RequestedJoinGraphHintSquad]
}

@Entity
class RequestedJoinGraphHintCoach {
    String name
    static belongsTo = [squad: RequestedJoinGraphHintSquad]
}

@Entity
class RequestedJoinGraphHintLeague {
    String name
    Set<RequestedJoinGraphHintDivision> divisions
    static hasMany = [divisions: RequestedJoinGraphHintDivision]
}

@Entity
class RequestedJoinGraphHintDivision {
    String name
    static belongsTo = [league: RequestedJoinGraphHintLeague]
}
