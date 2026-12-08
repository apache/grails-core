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

import org.hibernate.Hibernate
import org.hibernate.Session
import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A static {@code list} with {@code readOnly: false} in a session that loads its instances read-only by default, which
 * fetches a bag through a to-one association next to the tags, another collection, with and without the instance of
 * the to-one association held by the session before the call: a season that fetches its league and the clubs of the
 * league, and a fixture that fetches its club and the players of the club. Each row records whether the instance of
 * the list, the instance of the to-one association and the elements of the bag are read-only, whether the bag was
 * loaded when the call returned, and the name of the first element after it was edited, the session was flushed and
 * the element was read again. The elements are writable and the edit is persisted in every row, also behind a held
 * instance, which stays read-only. GORM for Hibernate 5 on 7.0.x (f3e134d2445) and 8.0.x (a592b38921c) give the same
 * read-only state and persisted edit in every row; both fetch the bag together with the tags, so they hold each
 * element once for each tag, where this list loads the bag after the query and holds each element once.
 */
class RequestedJoinReadOnlyHeldSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinReadOnlyHeldSeason, RequestedJoinReadOnlyHeldFixture,
                RequestedJoinReadOnlyHeldLeague, RequestedJoinReadOnlyHeldClub, RequestedJoinReadOnlyHeldPlayer)
    }

    void setup() {
        RequestedJoinReadOnlyHeldClub club = new RequestedJoinReadOnlyHeldClub(name: 'club')
                .addToPlayers(name: 'p1').addToPlayers(name: 'p2')
        RequestedJoinReadOnlyHeldLeague league = new RequestedJoinReadOnlyHeldLeague(name: 'league').addToClubs(club)
        league.save(failOnError: true)
        new RequestedJoinReadOnlyHeldSeason(name: 'season', league: league).addToTags('x').addToTags('y').save(failOnError: true)
        new RequestedJoinReadOnlyHeldFixture(name: 'fixture', club: club).addToTags('x').addToTags('y').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    @Unroll
    void '#form with held=#held reads #expected'() {
        when:
        Map observed = observe(form, held)

        then:
        observed == expected

        where:
        form                                                                     | held  || expected
        "Season.list(fetch: [league, 'league.clubs', tags], readOnly: false)"    | true  || [heldReadOnly: true, loaded: true, rootReadOnly: false, ownerReadOnly: true, elementsReadOnly: [false], firstNameAfterFlush: 'edited']
        "Season.list(fetch: [league, 'league.clubs', tags], readOnly: false)"    | false || [loaded: true, rootReadOnly: false, ownerReadOnly: false, elementsReadOnly: [false], firstNameAfterFlush: 'edited']
        "Fixture.list(fetch: [club, 'club.players', tags], readOnly: false)"     | true  || [heldReadOnly: true, loaded: true, rootReadOnly: false, ownerReadOnly: true, elementsReadOnly: [false, false], firstNameAfterFlush: 'edited']
        "Fixture.list(fetch: [club, 'club.players', tags], readOnly: false)"     | false || [loaded: true, rootReadOnly: false, ownerReadOnly: false, elementsReadOnly: [false, false], firstNameAfterFlush: 'edited']
    }

    private static Map observe(String form, boolean held) {
        boolean season = form.startsWith('Season')
        Map observed = [:]
        RequestedJoinReadOnlyHeldSeason.withSession { Session session ->
            boolean defaultReadOnly = session.isDefaultReadOnly()
            session.setDefaultReadOnly(true)
            try {
                if (held) {
                    Object heldInstance = season ?
                            RequestedJoinReadOnlyHeldLeague.findByName('league') :
                            RequestedJoinReadOnlyHeldClub.findByName('club')
                    observed.heldReadOnly = session.isReadOnly(heldInstance)
                }
                Object root
                Object owner
                Collection elements
                if (season) {
                    root = RequestedJoinReadOnlyHeldSeason.list(fetch: [league: 'join', 'league.clubs': 'join', tags: 'join'], readOnly: false)[0]
                    owner = ((RequestedJoinReadOnlyHeldSeason) root).league
                    elements = ((RequestedJoinReadOnlyHeldLeague) owner).clubs
                }
                else {
                    root = RequestedJoinReadOnlyHeldFixture.list(fetch: [club: 'join', 'club.players': 'join', tags: 'join'], readOnly: false)[0]
                    owner = ((RequestedJoinReadOnlyHeldFixture) root).club
                    elements = ((RequestedJoinReadOnlyHeldClub) owner).players
                }
                observed.loaded = Hibernate.isInitialized(elements)
                observed.rootReadOnly = session.isReadOnly(root)
                observed.ownerReadOnly = session.isReadOnly(owner)
                List sorted = elements.sort(false) { it.name }
                observed.elementsReadOnly = sorted.collect { session.isReadOnly(it) }
                Object first = sorted[0]
                Long firstId = (Long) first.id
                first.name = 'edited'
                session.flush()
                session.clear()
                observed.firstNameAfterFlush = season ?
                        RequestedJoinReadOnlyHeldClub.get(firstId).name :
                        RequestedJoinReadOnlyHeldPlayer.get(firstId).name
            }
            finally {
                session.setDefaultReadOnly(defaultReadOnly)
                session.clear()
            }
        }
        observed
    }
}

@Entity
class RequestedJoinReadOnlyHeldSeason {
    String name
    RequestedJoinReadOnlyHeldLeague league
    static hasMany = [tags: String]
}

@Entity
class RequestedJoinReadOnlyHeldFixture {
    String name
    RequestedJoinReadOnlyHeldClub club
    static hasMany = [tags: String]
}

@Entity
class RequestedJoinReadOnlyHeldLeague {
    String name
    Collection<RequestedJoinReadOnlyHeldClub> clubs
    static hasMany = [clubs: RequestedJoinReadOnlyHeldClub]
}

@Entity
class RequestedJoinReadOnlyHeldClub {
    String name
    Collection<RequestedJoinReadOnlyHeldPlayer> players
    static hasMany = [players: RequestedJoinReadOnlyHeldPlayer]
    static belongsTo = [league: RequestedJoinReadOnlyHeldLeague]
}

@Entity
class RequestedJoinReadOnlyHeldPlayer {
    String name
    static belongsTo = [club: RequestedJoinReadOnlyHeldClub]
}
