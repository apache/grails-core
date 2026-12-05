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

import jakarta.persistence.criteria.JoinType

import org.hibernate.graph.RootGraph
import spock.lang.PendingFeature
import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * {@code findAllWhere} with a join type for the members, a bag, next to an entity graph hint that names the coaches,
 * another bag, without a sort, with a sort by the name of the team, and with a sort by the names of the members, which
 * joins the members in the query. Each row counts how often each member and each coach occurs.
 */
class RequestedJoinGraphSortSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinGraphSortTeam, RequestedJoinGraphSortMember, RequestedJoinGraphSortCoach)
    }

    void setup() {
        new RequestedJoinGraphSortTeam(name: 'A')
                .addToMembers(name: 'a1')
                .addToMembers(name: 'a2')
                .addToCoaches(name: 'c1')
                .addToCoaches(name: 'c2')
                .save(failOnError: true, flush: true)
        manager.hibernateSession.clear()
    }

    /**
     * Each member and each coach occurs once. GORM for Hibernate 5 on 7.0.x and 8.0.x give the same contents in each
     * row; the {@code findAllWhere} of Hibernate 5 applies no entity graph hint, so it leaves the coaches to be loaded
     * when they are read.
     */
    @Unroll
    void 'findAllWhere with the members fetched, the graph hint #hint and sort #sort holds each member and coach once'() {
        when:
        List<Map> contents = contentsOf(RequestedJoinGraphSortTeam.findAllWhere([name: 'A'], arguments(hint, sort)))

        then:
        contents == [[name: 'A', members: [a1: 1, a2: 1], coaches: [c1: 1, c2: 1]]]

        where:
        hint                             | sort
        null                             | null
        'jakarta.persistence.loadgraph'  | null
        'jakarta.persistence.fetchgraph' | null
        null                             | 'name'
        'jakarta.persistence.loadgraph'  | 'name'
        'jakarta.persistence.fetchgraph' | 'name'
        null                             | 'members.name'
    }

    /**
     * With the graph of the coaches and a sort by the names of the members, the query loads the members after it and
     * keeps the join of the members that the sort makes, which repeats the coaches that the graph fetches: each coach
     * occurs twice. GORM for Hibernate 5 on 7.0.x, which applies no entity graph hint to {@code findAllWhere}, and
     * 8.0.x, which applies none to a sorted call, hold each member and each coach once. Leaving the graph out of such
     * a query changes the pages of the rows of {@code RequestedJoinHintAndListenerSpec} that page through a sort by
     * the requested collection next to a graph of another bag, so this is left open.
     */
    @PendingFeature
    @Unroll
    void 'findAllWhere with the members fetched, the graph hint #hint and a sort by the names of the members holds each coach once'() {
        when:
        List<Map> contents = contentsOf(RequestedJoinGraphSortTeam.findAllWhere([name: 'A'], arguments(hint, 'members.name')))

        then:
        contents == [[name: 'A', members: [a1: 1, a2: 1], coaches: [c1: 1, c2: 1]]]

        where:
        hint << ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph']
    }

    private Map arguments(String hint, String sort) {
        Map arguments = [fetch: [members: JoinType.LEFT]]
        if (sort != null) {
            arguments.sort = sort
            arguments.order = 'asc'
        }
        if (hint != null) {
            RootGraph<RequestedJoinGraphSortTeam> graph = manager.hibernateSession.createEntityGraph(RequestedJoinGraphSortTeam)
            graph.addAttributeNodes('coaches')
            arguments[hint] = graph
        }
        arguments
    }

    private static List<Map> contentsOf(List<RequestedJoinGraphSortTeam> rows) {
        rows.collect { RequestedJoinGraphSortTeam team ->
            [name: team.name,
             members: team.members.countBy { RequestedJoinGraphSortMember member -> member.name },
             coaches: team.coaches.countBy { RequestedJoinGraphSortCoach coach -> coach.name }]
        }
    }
}

@Entity
class RequestedJoinGraphSortTeam {
    String name
    Collection<RequestedJoinGraphSortMember> members
    Collection<RequestedJoinGraphSortCoach> coaches

    static hasMany = [members: RequestedJoinGraphSortMember, coaches: RequestedJoinGraphSortCoach]
}

@Entity
class RequestedJoinGraphSortMember {
    String name
    static belongsTo = [team: RequestedJoinGraphSortTeam]
}

@Entity
class RequestedJoinGraphSortCoach {
    String name
    static belongsTo = [team: RequestedJoinGraphSortTeam]
}
