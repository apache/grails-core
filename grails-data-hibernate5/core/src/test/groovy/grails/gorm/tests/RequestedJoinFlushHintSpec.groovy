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

import org.hibernate.FlushMode
import org.hibernate.Session

import grails.gorm.annotation.Entity
import spock.lang.Unroll

/**
 * {@code findWhere} and {@code findAllWhere} with and without a join type in the {@code fetch} argument, in a session
 * that does not flush by itself, without and with the Hibernate flush mode hint {@code AUTO}.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the base specification is the one of the Hibernate 5 module, with the same configuration but the proxy factory
 *     of Hibernate 7, given the identity generator that the Hibernate 7 TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinFlushHintSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinFlushHintTeam, RequestedJoinFlushHintClub)
    }

    @Unroll
    void '#method honors the AUTO flush hint under MANUAL with requestedLeft=#requestedLeft and hasClub=#hasClub'() {
        given: 'a persisted team, optionally linked through a nullable to-one association'
        Session nativeSession = manager.hibernateSession
        FlushMode previousFlushMode = nativeSession.hibernateFlushMode
        RequestedJoinFlushHintClub club = hasClub ? new RequestedJoinFlushHintClub(name: 'Club').save(failOnError: true) : null
        RequestedJoinFlushHintTeam team = new RequestedJoinFlushHintTeam(name: 'Original team', club: club)
                .save(failOnError: true, flush: true)
        Long teamId = team.id
        nativeSession.clear()

        and: 'a dirty rename in a MANUAL session, with no sort so the no-enum control uses HQL'
        nativeSession.hibernateFlushMode = FlushMode.MANUAL
        team = RequestedJoinFlushHintTeam.get(teamId)
        team.name = 'Renamed team'
        Map arguments = requestedLeft ? [fetch: [club: JoinType.LEFT]] : [:]

        when: 'the finder runs without an explicit flush hint'
        Object withoutHint = RequestedJoinFlushHintTeam."$method"([name: 'Renamed team'], arguments)

        then: 'MANUAL leaves the rename unwritten'
        rows(withoutHint).empty
        nativeSession.hibernateFlushMode == FlushMode.MANUAL

        when: 'the same finder explicitly requests AUTO through the native Hibernate hint'
        Object withHint = RequestedJoinFlushHintTeam."$method"(
                [name: 'Renamed team'], arguments + ['org.hibernate.flushMode': 'AUTO'])

        then: 'the query does not flush the rename and finds no team' // Hibernate 7: it flushes the rename and finds the team
        rows(withHint)*.id == []
        nativeSession.hibernateFlushMode == FlushMode.MANUAL

        when: 'the session is cleared to discard its in-memory state'
        nativeSession.clear()
        RequestedJoinFlushHintTeam reloaded = RequestedJoinFlushHintTeam.findWhere([name: 'Renamed team'])

        then: 'the renamed value is not in the database' // Hibernate 7: the team, with its club when it has one
        reloaded == null

        cleanup:
        if (nativeSession != null) {
            try {
                nativeSession.clear()
            } finally {
                if (previousFlushMode != null) {
                    nativeSession.hibernateFlushMode = previousFlushMode
                }
            }
        }

        where:
        [method, requestedLeft, hasClub] << [
                ['findWhere', 'findAllWhere'],
                [false, true],
                [false, true]
        ].combinations()
    }

    private static List rows(Object result) {
        result instanceof List ? (List) result : result == null ? [] : [result]
    }
}

@Entity
class RequestedJoinFlushHintTeam {
    String name
    RequestedJoinFlushHintClub club

    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinFlushHintClub {
    String name
}
