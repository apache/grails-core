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
 * {@code findWhere} and {@code findAllWhere} hand an entity graph hint to Hibernate also when a join type in their
 * {@code fetch} argument runs them as a criteria query: the association that only the graph names is loaded, next to
 * what the {@code fetch} argument fetches.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is {@code GrailsDataTckSpec} with the Hibernate 5 TCK manager, which is given the default
 *     mapping {@code id generator: 'identity'} that the Hibernate 7 TCK manager configures; the
 *     {@code ByteBuddyGroovyProxyFactory} proxy factory of the Hibernate 7 TCK manager does not exist for Hibernate 5.</li>
 * </ul>
 */
class RequestedJoinEntityGraphSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinGraphSquad, RequestedJoinGraphMember, RequestedJoinGraphLeague, RequestedJoinGraphSponsor)
    }

    void setup() {
        final RequestedJoinGraphSponsor sponsor = new RequestedJoinGraphSponsor(name: 'sponsor').save(failOnError: true)
        final RequestedJoinGraphLeague league = new RequestedJoinGraphLeague(name: 'league').save(failOnError: true)
        new RequestedJoinGraphSquad(name: 's1', league: league, sponsor: sponsor).addToMembers(name: 'm1').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private Map withGraph(String hint, Map arguments) {
        final RootGraph<RequestedJoinGraphSquad> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphSquad)
        graph.addAttributeNodes('sponsor')
        arguments + [(hint): graph]
    }

    private static RequestedJoinGraphSquad first(Object result) {
        result instanceof List ? result.first() : (RequestedJoinGraphSquad) result
    }

    void '#method with #fetch and the hint #hint loads the association of the graph'() {
        when:
        final RequestedJoinGraphSquad squad = first(RequestedJoinGraphSquad."$method"([name: 's1'], withGraph(hint, [fetch: fetch])))

        then: 'the graph does not load the sponsor, and the fetch argument loads what it names, except the members for findWhere'
        !Hibernate.isInitialized(squad.sponsor) // Hibernate 7: the sponsor is loaded
        Hibernate.isInitialized(squad.league) == fetch.containsKey('league')
        Hibernate.isInitialized(squad.members) == (method == 'findAllWhere' && fetch.containsKey('members')) // Hibernate 7: fetch.containsKey('members')

        where:
        [method, fetch, hint] << [
                ['findWhere', 'findAllWhere'],
                [[league: JoinType.LEFT], [league: JoinType.INNER], [members: JoinType.LEFT]],
                ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph']
        ].combinations()
    }

    void '#method with the hint #hint and no join type loads the association of the graph'() {
        when:
        final RequestedJoinGraphSquad squad = first(RequestedJoinGraphSquad."$method"([name: 's1'], withGraph(hint, [:])))

        then:
        !Hibernate.isInitialized(squad.sponsor) // Hibernate 7: the sponsor is loaded
        !Hibernate.isInitialized(squad.league)

        where:
        [method, hint] << [['findWhere', 'findAllWhere'], ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph']].combinations()
    }

    void '#method with #fetch and no hint leaves the association that it does not fetch to be read'() {
        when:
        final RequestedJoinGraphSquad squad = first(RequestedJoinGraphSquad."$method"([name: 's1'], [fetch: fetch]))

        then:
        !Hibernate.isInitialized(squad.sponsor)
        Hibernate.isInitialized(squad.league)

        where:
        [method, fetch] << [['findWhere', 'findAllWhere'], [[league: JoinType.LEFT], [league: JoinType.INNER]]].combinations()
    }

    /**
     * The entity graph hint of borinquenkid's review 6200827267, with a graph that names the members. Hibernate 5
     * applies neither the load graph nor the fetch graph in {@code findWhere} and {@code findAllWhere}, with or without
     * a join type, so the members are not loaded, where Hibernate 7 loads them; a static {@code list} with the
     * {@code fetch} argument does not apply the graph with either Hibernate, and fetches the league.
     */
    void '#method with #fetch and the hint #hint of a graph that names the members reads #expected'() {
        given:
        final RootGraph<RequestedJoinGraphSquad> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphSquad)
        graph.addAttributeNodes('members')
        final Map arguments = [fetch: fetch, (hint): graph]

        when:
        final RequestedJoinGraphSquad squad = method == 'list' ? RequestedJoinGraphSquad.list(arguments).first() :
                first(RequestedJoinGraphSquad."$method"([name: 's1'], arguments))
        final Map observed = [members: Hibernate.isInitialized(squad.members), league: Hibernate.isInitialized(squad.league)]

        then:
        observed == expected

        where:
        method         | fetch                     | hint                               || expected
        'findWhere'    | [:]                       | 'jakarta.persistence.loadgraph'    || ['members':false, 'league':false] // Hibernate 7: ['members':true, 'league':false]
        'findWhere'    | [:]                       | 'jakarta.persistence.fetchgraph'   || ['members':false, 'league':false] // Hibernate 7: ['members':true, 'league':false]
        'findWhere'    | [league: JoinType.LEFT]   | 'jakarta.persistence.loadgraph'    || ['members':false, 'league':true] // Hibernate 7: ['members':true, 'league':true]
        'findWhere'    | [league: JoinType.LEFT]   | 'jakarta.persistence.fetchgraph'   || ['members':false, 'league':true] // Hibernate 7: ['members':true, 'league':true]
        'findAllWhere' | [:]                       | 'jakarta.persistence.loadgraph'    || ['members':false, 'league':false] // Hibernate 7: ['members':true, 'league':false]
        'findAllWhere' | [:]                       | 'jakarta.persistence.fetchgraph'   || ['members':false, 'league':false] // Hibernate 7: ['members':true, 'league':false]
        'findAllWhere' | [league: JoinType.LEFT]   | 'jakarta.persistence.loadgraph'    || ['members':false, 'league':true] // Hibernate 7: ['members':true, 'league':true]
        'findAllWhere' | [league: JoinType.LEFT]   | 'jakarta.persistence.fetchgraph'   || ['members':false, 'league':true] // Hibernate 7: ['members':true, 'league':true]
        'list'         | [league: 'join']          | 'jakarta.persistence.loadgraph'    || ['members':false, 'league':true]
        'list'         | [league: 'join']          | 'jakarta.persistence.fetchgraph'   || ['members':false, 'league':true]
        'list'         | [league: JoinType.LEFT]   | 'jakarta.persistence.loadgraph'    || ['members':false, 'league':true]
        'list'         | [league: JoinType.LEFT]   | 'jakarta.persistence.fetchgraph'   || ['members':false, 'league':true]
    }
}

@Entity
class RequestedJoinGraphLeague {
    String name
}

@Entity
class RequestedJoinGraphSponsor {
    String name
}

@Entity
class RequestedJoinGraphSquad {
    String name
    RequestedJoinGraphLeague league
    RequestedJoinGraphSponsor sponsor
    Collection<RequestedJoinGraphMember> members
    static hasMany = [members: RequestedJoinGraphMember]
    static constraints = {
        league nullable: true
        sponsor nullable: true
    }
}

@Entity
class RequestedJoinGraphMember {
    String name
    static belongsTo = [squad: RequestedJoinGraphSquad]
}
