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
 * {@code findWhere} and {@code findAllWhere} hand an entity graph hint to Hibernate also when a join type in their
 * {@code fetch} argument runs them as a criteria query: the association that only the graph names is loaded, next to
 * what the {@code fetch} argument fetches.
 */
class RequestedJoinEntityGraphSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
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

        then: 'the graph loads the sponsor, and the fetch argument what it names'
        Hibernate.isInitialized(squad.sponsor)
        Hibernate.isInitialized(squad.league) == fetch.containsKey('league')
        Hibernate.isInitialized(squad.members) == fetch.containsKey('members')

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
        Hibernate.isInitialized(squad.sponsor)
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
     * The entity graph hint of borinquenkid's review 6200827267, with a graph that names the members:
     * {@code findWhere} and {@code findAllWhere} apply a load graph and a fetch graph with and without a join type,
     * so the members are loaded, and a static {@code list} with the {@code fetch} argument does not apply the graph,
     * with and without a join type, as on 8.0.x for the call without a join type, which runs its HQL query
     * (#17274). The reviewer measured these at cd22c7447a9.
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
        'findWhere'    | [:]                       | 'jakarta.persistence.loadgraph'    || ['members':true, 'league':false]
        'findWhere'    | [:]                       | 'jakarta.persistence.fetchgraph'   || ['members':true, 'league':false]
        'findWhere'    | [league: JoinType.LEFT]   | 'jakarta.persistence.loadgraph'    || ['members':true, 'league':true]
        'findWhere'    | [league: JoinType.LEFT]   | 'jakarta.persistence.fetchgraph'   || ['members':true, 'league':true]
        'findAllWhere' | [:]                       | 'jakarta.persistence.loadgraph'    || ['members':true, 'league':false]
        'findAllWhere' | [:]                       | 'jakarta.persistence.fetchgraph'   || ['members':true, 'league':false]
        'findAllWhere' | [league: JoinType.LEFT]   | 'jakarta.persistence.loadgraph'    || ['members':true, 'league':true]
        'findAllWhere' | [league: JoinType.LEFT]   | 'jakarta.persistence.fetchgraph'   || ['members':true, 'league':true]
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
