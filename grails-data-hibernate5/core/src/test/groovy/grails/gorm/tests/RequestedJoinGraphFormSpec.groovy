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
import spock.lang.Unroll

/**
 * The forms of an entity graph hint next to a requested fetch: a registered graph by its name, a graph that a later
 * graph hint replaces, a comment in the form of a graph, a subgraph of a subclass of an association, and a graph of
 * a collection that is mapped to a column. Controls are separate rows.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the base specification is the one of the Hibernate 5 module, with the same configuration but the proxy factory
 *     of Hibernate 7, given the identity generator that the Hibernate 7 TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinGraphFormSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(
                RequestedJoinGraphFormTeam, RequestedJoinGraphFormMember, RequestedJoinGraphFormCoach,
                RequestedJoinGraphFormLeague, RequestedJoinGraphFormSpecialLeague, RequestedJoinGraphFormVenue)
    }

    void setup() {
        new RequestedJoinGraphFormTeam(name: 'A', active: true, tags: ['red', 'blue'] as Set)
                .addToMembers(name: 'a1')
                .addToMembers(name: 'a2')
                .addToCoaches(name: 'c1')
                .addToCoaches(name: 'c2')
                .save(failOnError: true)
        new RequestedJoinGraphFormTeam(name: 'B', active: true, tags: ['green'] as Set)
                .addToMembers(name: 'b1')
                .addToCoaches(name: 'd1')
                .save(failOnError: true, flush: true)
        manager.hibernateSession.clear()
    }

    @Unroll
    void 'named graph: #api with #hint, #scenario.label'() {
        given:
        RootGraph<RequestedJoinGraphFormTeam> graph = graphFor('coaches')
        String graphName = 'RequestedJoinGraphForm.coaches'
        manager.hibernateSession.sessionFactory.addNamedEntityGraph(graphName, graph)
        Map arguments = [:]
        if (scenario.fetchMembers) {
            arguments.fetch = [members: JoinType.LEFT]
        }
        arguments[hint] = scenario.form == 'named' ? graphName : graph

        when:
        Map actual = capture({ RequestedJoinGraphFormTeam."$api"([name: 'A'], arguments) }, this.&bagSnapshot)

        then:
        actual == [rows: [[
                name: 'A',
                initialized: initialized,
                members: ['a1', 'a2'],
                coaches: ['c1', 'c2']
        ]]]

        where:
        api            | hint                             | scenario                                                                           || initialized
        'findWhere'    | 'jakarta.persistence.loadgraph'  | [label: 'named graph only', form: 'named', fetchMembers: false]                    || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findAllWhere' | 'jakarta.persistence.loadgraph'  | [label: 'named graph only', form: 'named', fetchMembers: false]                    || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findWhere'    | 'jakarta.persistence.fetchgraph' | [label: 'named graph only', form: 'named', fetchMembers: false]                    || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findAllWhere' | 'jakarta.persistence.fetchgraph' | [label: 'named graph only', form: 'named', fetchMembers: false]                    || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findWhere'    | 'jakarta.persistence.loadgraph'  | [label: 'object graph only', form: 'object', fetchMembers: false]                  || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findAllWhere' | 'jakarta.persistence.loadgraph'  | [label: 'object graph only', form: 'object', fetchMembers: false]                  || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findWhere'    | 'jakarta.persistence.fetchgraph' | [label: 'object graph only', form: 'object', fetchMembers: false]                  || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findAllWhere' | 'jakarta.persistence.fetchgraph' | [label: 'object graph only', form: 'object', fetchMembers: false]                  || [members: false, coaches: false] // Hibernate 7: [members: false, coaches: true]
        'findWhere'    | 'jakarta.persistence.loadgraph'  | [label: 'named graph plus requested bag', form: 'named', fetchMembers: true]       || [members: false, coaches: false] // Hibernate 7: [members: true, coaches: true]
        'findAllWhere' | 'jakarta.persistence.loadgraph'  | [label: 'named graph plus requested bag', form: 'named', fetchMembers: true]       || [members: true, coaches: false] // Hibernate 7: [members: true, coaches: true]
        'findWhere'    | 'jakarta.persistence.fetchgraph' | [label: 'named graph plus requested bag', form: 'named', fetchMembers: true]       || [members: false, coaches: false] // Hibernate 7: [members: true, coaches: true]
        'findAllWhere' | 'jakarta.persistence.fetchgraph' | [label: 'named graph plus requested bag', form: 'named', fetchMembers: true]       || [members: true, coaches: false] // Hibernate 7: [members: true, coaches: true]
        'findWhere'    | 'jakarta.persistence.loadgraph'  | [label: 'object graph plus requested bag', form: 'object', fetchMembers: true]     || [members: false, coaches: false] // Hibernate 7: [members: true, coaches: true]
        'findAllWhere' | 'jakarta.persistence.loadgraph'  | [label: 'object graph plus requested bag', form: 'object', fetchMembers: true]     || [members: true, coaches: false] // Hibernate 7: [members: true, coaches: true]
        'findWhere'    | 'jakarta.persistence.fetchgraph' | [label: 'object graph plus requested bag', form: 'object', fetchMembers: true]     || [members: false, coaches: false] // Hibernate 7: [members: true, coaches: true]
        'findAllWhere' | 'jakarta.persistence.fetchgraph' | [label: 'object graph plus requested bag', form: 'object', fetchMembers: true]     || [members: true, coaches: false] // Hibernate 7: [members: true, coaches: true]
    }

    @Unroll
    void 'graph precedence: #hints, #mode, page #page.arguments returns #page.names'() {
        given:
        RootGraph<RequestedJoinGraphFormTeam> superseded = graphFor('coaches')
        RootGraph<RequestedJoinGraphFormTeam> effective = graphFor('name')
        Map arguments = [fetch: [members: JoinType.LEFT], sort: 'members.name', order: 'asc'] + page.arguments
        // Both maps preserve insertion order, matching successive public Query.setHint calls.
        if (mode == 'superseded plus final graph') {
            arguments[hints.first()] = superseded
        }
        arguments[hints.last()] = effective

        when:
        Map actual = capture({ RequestedJoinGraphFormTeam.findAllWhere([active: true], arguments) }, this.&bagSnapshot)

        then: 'each row lists team A alone, with its members and coaches loaded after the call'
        actual == [rows: expectedPage(['A'], [members: false, coaches: false])] // Hibernate 7: [rows: expectedPage(page.names, [members: true, coaches: false])]

        where:
        [hints, mode, page] << [
                [
                        ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph'],
                        ['jakarta.persistence.fetchgraph', 'jakarta.persistence.loadgraph']
                ],
                ['final graph only', 'superseded plus final graph'],
                [
                        [arguments: [max: 2], names: ['A', 'B']],
                        [arguments: [max: 1, offset: 1], names: ['B']]
                ]
        ].combinations()
    }

    @Unroll
    void 'comment classification: #comment, page #page.arguments returns #page.names'() {
        given:
        Map arguments = [fetch: [members: JoinType.LEFT], sort: 'members.name', order: 'asc'] + page.arguments
        if (comment != null) {
            arguments['org.hibernate.comment'] = comment
        }

        when:
        Map actual = capture({ RequestedJoinGraphFormTeam.findAllWhere([active: true], arguments) }, this.&bagSnapshot)

        then: 'each row lists team A alone, with its members and coaches loaded after the call'
        actual == [rows: expectedPage(['A'], [members: false, coaches: false])] // Hibernate 7: [rows: expectedPage(page.names, [members: true, coaches: false])]

        where:
        [comment, page] << [
                [null, 'ordinary comment', 'trace(coaches)'],
                [
                        [arguments: [max: 2], names: ['A', 'B']],
                        [arguments: [max: 1, offset: 1], names: ['B']]
                ]
        ].combinations()
    }

    @Unroll
    void 'typed value subgraph: #api with #hint and requested bag #fetchMembers'() {
        given:
        RequestedJoinGraphFormSpecialLeague league = new RequestedJoinGraphFormSpecialLeague(name: 'special')
                .addToVenues(name: 'v1')
                .addToVenues(name: 'v2')
                .save(failOnError: true)
        RequestedJoinGraphFormTeam team = RequestedJoinGraphFormTeam.findByName('A')
        team.league = league
        team.save(failOnError: true, flush: true)
        manager.hibernateSession.clear()
        RootGraph<RequestedJoinGraphFormTeam> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphFormTeam)
        graph.addSubgraph('league', RequestedJoinGraphFormSpecialLeague).addAttributeNodes('venues')
        Map arguments = [(hint): graph]
        if (fetchMembers) {
            arguments.fetch = [members: JoinType.LEFT]
        }

        when:
        Map actual = capture({ RequestedJoinGraphFormTeam."$api"([name: 'A'], arguments) }, this.&typedSnapshot)

        then:
        actual == [rows: [[
                name: 'A',
                initialized: initialized,
                members: ['a1', 'a2'],
                leagueType: RequestedJoinGraphFormSpecialLeague.name,
                venues: ['v1', 'v2']
        ]]]

        where:
        api            | hint                             | fetchMembers || initialized
        'findWhere'    | 'jakarta.persistence.loadgraph'  | false        || [members: false, league: false, venues: false] // Hibernate 7: [members: false, league: true, venues: true]
        'findAllWhere' | 'jakarta.persistence.loadgraph'  | false        || [members: false, league: false, venues: false] // Hibernate 7: [members: false, league: true, venues: true]
        'findWhere'    | 'jakarta.persistence.fetchgraph' | false        || [members: false, league: false, venues: false] // Hibernate 7: [members: false, league: true, venues: true]
        'findAllWhere' | 'jakarta.persistence.fetchgraph' | false        || [members: false, league: false, venues: false] // Hibernate 7: [members: false, league: true, venues: true]
        'findWhere'    | 'jakarta.persistence.loadgraph'  | true         || [members: false, league: false, venues: false] // Hibernate 7: [members: true, league: true, venues: true]
        'findAllWhere' | 'jakarta.persistence.loadgraph'  | true         || [members: true, league: false, venues: false] // Hibernate 7: [members: true, league: true, venues: true]
        'findWhere'    | 'jakarta.persistence.fetchgraph' | true         || [members: false, league: false, venues: false] // Hibernate 7: [members: true, league: true, venues: true]
        'findAllWhere' | 'jakarta.persistence.fetchgraph' | true         || [members: true, league: false, venues: false] // Hibernate 7: [members: true, league: true, venues: true]
    }

    @Unroll
    void 'scalar collection graph: #hint, #scenario.label returns #scenario.names'() {
        given:
        boolean tagsAreCollectionAttribute = manager.hibernateSession.sessionFactory.metamodel
                .entity(RequestedJoinGraphFormTeam).getAttribute('tags').isCollection()
        Map arguments = new LinkedHashMap(scenario.arguments)
        if (scenario.attribute != null) {
            arguments[hint] = graphFor(scenario.attribute)
        }

        when:
        Map actual = capture({ RequestedJoinGraphFormTeam.findAllWhere([active: true], arguments) }, this.&scalarSnapshot)

        then:
        !tagsAreCollectionAttribute
        actual == [rows: scenario.rows.collect { String name ->
            [name: name, membersInitialized: scenario.membersInitialized,
             members: name == 'A' ? ['a1', 'a2'] : ['b1'],
             tags: name == 'A' ? ['blue', 'red'] : ['green']]
        }]

        where: 'names are the teams that Hibernate 7 returns, rows the ones that Hibernate 5 returns'
        [hint, scenario] << [
                ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph'],
                [
                        [label: 'tags graph only', attribute: 'tags', arguments: [:],
                         names: ['A', 'B'], rows: ['A', 'B'], membersInitialized: false],
                        [label: 'requested bag without graph', attribute: null,
                         arguments: [fetch: [members: JoinType.LEFT], sort: 'members.name', order: 'asc', max: 2],
                         names: ['A', 'B'], rows: ['A'], membersInitialized: false], // Hibernate 7: rows [A, B], membersInitialized true
                        [label: 'name graph plus requested bag', attribute: 'name',
                         arguments: [fetch: [members: JoinType.LEFT], sort: 'members.name', order: 'asc', max: 2],
                         names: ['A', 'B'], rows: ['A'], membersInitialized: false], // Hibernate 7: rows [A, B], membersInitialized true
                        [label: 'tags graph plus requested bag', attribute: 'tags',
                         arguments: [fetch: [members: JoinType.LEFT], sort: 'members.name', order: 'asc', max: 2],
                         names: ['A', 'B'], rows: ['A'], membersInitialized: false] // Hibernate 7: rows [A, B], membersInitialized true
                ]
        ].combinations()
    }

    private RootGraph<RequestedJoinGraphFormTeam> graphFor(String attribute) {
        RootGraph<RequestedJoinGraphFormTeam> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphFormTeam)
        graph.addAttributeNodes(attribute)
        graph
    }

    private static Map capture(Closure query, Closure snapshot) {
        try {
            Object result = query.call()
            List rows = result instanceof List ? (List) result : [result]
            [rows: snapshot.call(rows)]
        }
        catch (Exception failure) {
            List<Map> causes = []
            Throwable current = failure
            while (current != null) {
                causes.add([type: current.class.name, message: current.message])
                if (current.cause == current) {
                    break
                }
                current = current.cause
            }
            // Compare the whole observation with the desired successful result in a Spock power assertion.
            [failure: causes]
        }
    }

    private static List<Map> bagSnapshot(List<RequestedJoinGraphFormTeam> rows) {
        List<Map> states = rows.collect { RequestedJoinGraphFormTeam team ->
            [members: Hibernate.isInitialized(team.members), coaches: Hibernate.isInitialized(team.coaches)]
        }
        rows.withIndex().collect { RequestedJoinGraphFormTeam team, int index ->
            [name: team.name, initialized: states[index],
             members: team.members.collect { it.name }.sort(),
             coaches: team.coaches.collect { it.name }.sort()]
        }
    }

    private static List<Map> expectedPage(List<String> names, Map initialized) {
        names.collect { String name ->
            [name: name, initialized: initialized,
             members: name == 'A' ? ['a1', 'a2'] : ['b1'],
             coaches: name == 'A' ? ['c1', 'c2'] : ['d1']]
        }
    }

    private static List<Map> typedSnapshot(List<RequestedJoinGraphFormTeam> rows) {
        List<Map> states = rows.collect { RequestedJoinGraphFormTeam team ->
            boolean membersInitialized = Hibernate.isInitialized(team.members)
            boolean leagueInitialized = Hibernate.isInitialized(team.league)
            RequestedJoinGraphFormSpecialLeague league = (RequestedJoinGraphFormSpecialLeague) Hibernate.unproxy(team.league)
            [initialized: [members: membersInitialized, league: leagueInitialized,
                           venues: Hibernate.isInitialized(league.venues)], league: league]
        }
        rows.withIndex().collect { RequestedJoinGraphFormTeam team, int index ->
            RequestedJoinGraphFormSpecialLeague league = states[index].league
            [name: team.name, initialized: states[index].initialized,
             members: team.members.collect { it.name }.sort(), leagueType: league.class.name,
             venues: league.venues.collect { it.name }.sort()]
        }
    }

    private static List<Map> scalarSnapshot(List<RequestedJoinGraphFormTeam> rows) {
        List<Boolean> states = rows.collect { Hibernate.isInitialized(it.members) }
        rows.withIndex().collect { RequestedJoinGraphFormTeam team, int index ->
            [name: team.name, membersInitialized: states[index],
             members: team.members.collect { it.name }.sort(), tags: team.tags.toList().sort()]
        }.sort { it.name }
    }
}

@Entity
class RequestedJoinGraphFormTeam {
    String name
    Boolean active
    RequestedJoinGraphFormLeague league
    Collection<RequestedJoinGraphFormMember> members
    Collection<RequestedJoinGraphFormCoach> coaches
    Set<String> tags

    static hasMany = [members: RequestedJoinGraphFormMember, coaches: RequestedJoinGraphFormCoach, tags: String]

    static constraints = {
        league nullable: true
    }

    static mapping = {
        tags type: 'serializable'
    }
}

@Entity
class RequestedJoinGraphFormMember {
    String name
    static belongsTo = [team: RequestedJoinGraphFormTeam]
}

@Entity
class RequestedJoinGraphFormCoach {
    String name
    static belongsTo = [team: RequestedJoinGraphFormTeam]
}

@Entity
class RequestedJoinGraphFormLeague {
    String name
}

@Entity
class RequestedJoinGraphFormSpecialLeague extends RequestedJoinGraphFormLeague {
    Collection<RequestedJoinGraphFormVenue> venues
    static hasMany = [venues: RequestedJoinGraphFormVenue]
}

@Entity
class RequestedJoinGraphFormVenue {
    String name
    static belongsTo = [league: RequestedJoinGraphFormSpecialLeague]
}
