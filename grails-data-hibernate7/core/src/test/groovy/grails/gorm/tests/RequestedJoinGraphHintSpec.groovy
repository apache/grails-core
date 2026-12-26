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
import org.hibernate.graph.RootGraph

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue
import spock.lang.PendingFeature

/**
 * {@code findWhere} and {@code findAllWhere} with an entity graph hint next to a join type in the {@code fetch}
 * argument: a graph given as text, a graph that names a set of an associated instance next to a bag that the
 * {@code fetch} argument fetches, and a graph with a subclass subgraph. Each feature first checks the graph without a
 * join type, then clears the session and repeats the call with one. The initialization is captured before the
 * collections are read, so an ignored fetch differs from multiplied elements and from a failing query.
 */
class RequestedJoinGraphHintSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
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
                initialized: [members: true, coaches: false],
                members: ['member-a': 1, 'member-b': 1],
                coaches: ['coach-a': 1, 'coach-b': 1]
        ]

        when: 'the same graph is combined with a requested fetch of the other bag'
        manager.session.clear()
        RequestedJoinGraphHintSquad squad = singleSquad(RequestedJoinGraphHintSquad."$method"(
                [name: 'ordinary'], [fetch: [coaches: JoinType.LEFT], (hint): graph]))

        then:
        bagState(squad) == [
                initialized: [members: true, coaches: true],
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
                initialized: [league: true, divisions: true, members: false],
                divisions: ['division-a': 1, 'division-b': 1],
                members: ['member-a': 1, 'member-b': 1]
        ]

        when: 'the same graph is combined with a requested bag fetch'
        manager.session.clear()
        RequestedJoinGraphHintSquad squad = singleSquad(RequestedJoinGraphHintSquad."$method"(
                [name: 'ordinary'], [fetch: [members: JoinType.LEFT], (hint): graph]))

        then:
        setAndBagState(squad) == [
                initialized: [league: true, divisions: true, members: true],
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
    @PendingFeature(reason = 'the graph alone already drops an element or repeats the instance, as on 8.0.x')
    void 'root subclass graph and requested bag keep both collections complete via #method with #hint'() {
        given:
        RootGraph<RequestedJoinGraphHintSquad> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphHintSquad)
        graph.addSubclassSubgraph(RequestedJoinGraphHintSpecialSquad).addAttributeNodes('members')

        when: 'the superclass graph must fetch the inherited bag through its subclass subgraph'
        RequestedJoinGraphHintSquad control = singleSquad(RequestedJoinGraphHintSpecialSquad."$method"(
                [name: 'special'], [(hint): graph]))

        then:
        control instanceof RequestedJoinGraphHintSpecialSquad
        bagState(control) == [
                initialized: [members: true, coaches: false],
                members: ['member-a': 1, 'member-b': 1],
                coaches: ['coach-a': 1, 'coach-b': 1]
        ]

        when: 'the same subclass query also requests the other bag'
        manager.session.clear()
        RequestedJoinGraphHintSquad squad = singleSquad(RequestedJoinGraphHintSpecialSquad."$method"(
                [name: 'special'], [fetch: [coaches: JoinType.LEFT], (hint): graph]))

        then:
        squad instanceof RequestedJoinGraphHintSpecialSquad
        bagState(squad) == [
                initialized: [members: true, coaches: true],
                members: ['member-a': 1, 'member-b': 1],
                coaches: ['coach-a': 1, 'coach-b': 1]
        ]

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
