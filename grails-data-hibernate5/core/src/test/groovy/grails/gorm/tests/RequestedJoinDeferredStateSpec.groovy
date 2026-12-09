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

import java.util.UUID

import jakarta.persistence.criteria.JoinType

import org.hibernate.CacheMode
import org.hibernate.FlushMode
import org.hibernate.Hibernate
import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A read-only query that loads a collection after it has listed its instances, because it sorts by an association of
 * the elements, loads the elements read-only, also when the collection belongs to an instance that the query reaches
 * through an association it fetched or that the session held already, and leaves an immutable entity that Hibernate
 * loads in the same batch read-only. Every row runs in a writable session that flushes at commit and ignores the
 * second-level cache, and makes its observations before it reads anything else.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the region factory of the second-level cache is the EhCache one, since the JCache one is not on the test
 *     classpath of the Hibernate 5 module</li>
 *     <li>the identity generator that the Hibernate 7 TCK manager configures for every entity is configured</li>
 * </ul>
 */
class RequestedJoinDeferredStateSpec extends HibernateGormDatastoreSpec {

    private static final String ORIGINAL_CLUB_NAME = 'Original club'
    private static final String ORIGINAL_LEAGUE_NAME = 'Original league'
    private static final String PENDING_LEAGUE_NAME = 'Pending league edit'

    void setupSpec() {
        String suffix = UUID.randomUUID().toString().replace('-', '')
        manager.grailsConfig = [
                dataSource: [
                        url: "jdbc:h2:mem:requestedJoinDeferredState${suffix};LOCK_TIMEOUT=10000".toString(),
                        dbCreate: 'create-drop',
                        dialect: H2Dialect.name
                ],
                hibernate: [
                        flush: [mode: 'COMMIT'],
                        hbm2ddl: [auto: 'create-drop'],
                        cache: [
                                queries: false,
                                use_second_level_cache: true,
                                use_query_cache: false,
                                region: [factory_class: 'org.hibernate.cache.ehcache.EhCacheRegionFactory'],
                                region_prefix: "requestedJoinDeferredState${suffix}".toString()
                        ]
                ]
        ]
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(
                RequestedJoinDeferredStateParent, RequestedJoinDeferredStateChild, RequestedJoinDeferredStateBadge,
                RequestedJoinDeferredStateTeam, RequestedJoinDeferredStateLeague, RequestedJoinDeferredStateClub,
                RequestedJoinDeferredStateClubBadge)
    }

    /**
     * The control of the next row: the children of both parents are loaded in one batch, and the children, whose
     * cache usage {@code read-only} makes them immutable, are read-only in a writable session.
     */
    void 'control: the children of another parent are loaded in the same batch, and an immutable child is read-only'() {
        given:
        Map ids = createBatchFixture()

        when:
        Map observation = inWritableSession { Session session ->
            session.clear()
            RequestedJoinDeferredStateParent other = RequestedJoinDeferredStateParent.get(ids.otherParent)
            RequestedJoinDeferredStateParent selected = RequestedJoinDeferredStateParent.get(ids.selectedParent)
            Map lazyBefore = [other: !Hibernate.isInitialized(other.children), selected: !Hibernate.isInitialized(selected.children)]
            Hibernate.initialize(selected.children)
            // observed before the collection of the other parent is read, so that it shows the batch load
            boolean otherLoaded = Hibernate.isInitialized(other.children)
            [lazyBefore: lazyBefore,
             otherLoaded: otherLoaded,
             selectedNames: selected.children.collect { it.name },
             selectedReadOnly: selected.children.collect { session.isReadOnly(it) },
             otherReadOnly: otherLoaded ? other.children.collect { session.isReadOnly(it) } : [],
             defaultReadOnly: session.defaultReadOnly]
        }

        then:
        observation == [lazyBefore: [other: true, selected: true],
                        otherLoaded: true,
                        selectedNames: ['Selected child'],
                        selectedReadOnly: [true],
                        otherReadOnly: [true],
                        defaultReadOnly: false]
    }

    /**
     * The read-only query sorts by the badge of the children, while the session holds the other parent with its
     * collection not loaded. The query returns its parent, read-only, with its child loaded and read-only, without an
     * exception, and the session keeps its settings.
     */
    void 'a read-only query sorted through the badge of the children leaves an immutable child of another parent read-only'() {
        given:
        Map ids = createBatchFixture()
        Long selectedId = (Long) ids.selectedParent

        when:
        Map observation = inWritableSession { Session session ->
            session.clear()
            RequestedJoinDeferredStateParent other = RequestedJoinDeferredStateParent.get(ids.otherParent)
            boolean otherLazyBefore = !Hibernate.isInitialized(other.children)
            List<RequestedJoinDeferredStateParent> rows = RequestedJoinDeferredStateParent.createCriteria().list {
                eq('id', selectedId)
                readOnly(true)
                join('children', JoinType.LEFT)
                order('children.badge.name', 'asc')
            }
            RequestedJoinDeferredStateParent selected = rows.first()
            Collection<RequestedJoinDeferredStateChild> children = selected.children
            boolean childrenLoaded = Hibernate.isInitialized(children)
            [otherLazyBefore: otherLazyBefore,
             rows: rows.size(),
             parentId: selected.id,
             parentReadOnly: session.isReadOnly(selected),
             childrenLoaded: childrenLoaded,
             childReadOnly: childrenLoaded ? children.collect { session.isReadOnly(it) } : [],
             defaultReadOnly: session.defaultReadOnly,
             flushMode: session.hibernateFlushMode,
             cacheMode: session.cacheMode]
        }

        then:
        observation == [otherLazyBefore: true,
                        rows: 1,
                        parentId: selectedId,
                        parentReadOnly: true,
                        childrenLoaded: true,
                        childReadOnly: [true],
                        defaultReadOnly: false,
                        flushMode: FlushMode.COMMIT,
                        cacheMode: CacheMode.IGNORE]
    }

    /**
     * A read-only static list fetches the league of the team and the clubs of the league, and sorts by the team's name
     * or by the name of the badge of the clubs. The clubs are read-only, also when the league was loaded by the query
     * itself or held by the session before it, with a change that is not flushed yet: the change of a club's name is
     * not written, the team is read-only, and a league that the session held keeps its state and its pending change.
     */
    @Unroll
    void 'a read-only list that fetches the clubs of the league with #league and sort #sort loads the clubs read-only'() {
        given:
        Map ids = createNestedFixture()

        when:
        Map observation = inWritableSession { Session session ->
            session.clear()
            RequestedJoinDeferredStateLeague heldLeague = null
            Map held = [:]
            if (sessionHoldsLeague) {
                heldLeague = RequestedJoinDeferredStateLeague.get(ids.league)
                held = [readOnly: session.isReadOnly(heldLeague), clubsLoaded: Hibernate.isInitialized(heldLeague.clubs)]
                heldLeague.name = PENDING_LEAGUE_NAME
            }
            List<RequestedJoinDeferredStateTeam> rows = RequestedJoinDeferredStateTeam.list(
                    fetch: [league: 'join', 'league.clubs': 'join'], sort: sort, readOnly: true)
            RequestedJoinDeferredStateTeam team = rows.first()
            boolean leagueLoaded = Hibernate.isInitialized(team.league)
            RequestedJoinDeferredStateLeague fetchedLeague = (RequestedJoinDeferredStateLeague) Hibernate.unproxy(team.league)
            Collection<RequestedJoinDeferredStateClub> clubs = fetchedLeague.clubs
            boolean clubsLoaded = Hibernate.isInitialized(clubs)
            List<Boolean> clubInitialized = clubsLoaded ? clubs.collect { Hibernate.isInitialized(it) } : []
            RequestedJoinDeferredStateClub club = clubsLoaded ? clubs.iterator().next() : null
            Map result = [
                    held: held,
                    rows: rows.size(),
                    teamReadOnly: session.isReadOnly(team),
                    leagueLoaded: leagueLoaded,
                    leagueReadOnly: session.isReadOnly(fetchedLeague),
                    sameLeague: heldLeague == null || fetchedLeague.is(heldLeague),
                    leagueName: fetchedLeague.name,
                    clubsLoaded: clubsLoaded,
                    clubInitialized: clubInitialized,
                    clubReadOnly: club != null && session.isReadOnly(club),
                    defaultReadOnly: session.defaultReadOnly,
                    flushMode: session.hibernateFlushMode,
                    cacheMode: session.cacheMode
            ]
            club.name = 'Changed club'
            session.flush()
            session.clear()
            // the clubs and the leagues have no entity cache, so a get after the clear reads the database
            result.persistedClubName = RequestedJoinDeferredStateClub.get(ids.club).name
            result.persistedLeagueName = RequestedJoinDeferredStateLeague.get(ids.league).name
            result
        }

        then:
        observation == [
                held: sessionHoldsLeague ? [readOnly: false, clubsLoaded: false] : [:],
                rows: 1,
                teamReadOnly: true,
                leagueLoaded: true,
                leagueReadOnly: !sessionHoldsLeague,
                sameLeague: true,
                leagueName: sessionHoldsLeague ? PENDING_LEAGUE_NAME : ORIGINAL_LEAGUE_NAME,
                clubsLoaded: true,
                clubInitialized: [true],
                clubReadOnly: true,
                defaultReadOnly: false,
                flushMode: FlushMode.COMMIT,
                cacheMode: CacheMode.IGNORE,
                persistedClubName: ORIGINAL_CLUB_NAME,
                persistedLeagueName: sessionHoldsLeague ? PENDING_LEAGUE_NAME : ORIGINAL_LEAGUE_NAME
        ]

        where:
        league                         | sort
        'a league the session holds'   | 'name'
        'the league the query fetches' | 'name'
        'a league the session holds'   | 'league.clubs.badge.name'
        'the league the query fetches' | 'league.clubs.badge.name'

        sessionHoldsLeague = league == 'a league the session holds'
    }

    private static Map createBatchFixture() {
        RequestedJoinDeferredStateBadge badge = new RequestedJoinDeferredStateBadge(name: 'Badge').save(failOnError: true)
        RequestedJoinDeferredStateChild selectedChild = new RequestedJoinDeferredStateChild(name: 'Selected child', badge: badge)
                .save(failOnError: true)
        RequestedJoinDeferredStateChild otherChild = new RequestedJoinDeferredStateChild(name: 'Other child', badge: badge)
                .save(failOnError: true)
        RequestedJoinDeferredStateParent selected = new RequestedJoinDeferredStateParent(name: 'Selected parent', children: [selectedChild])
                .save(failOnError: true)
        RequestedJoinDeferredStateParent other = new RequestedJoinDeferredStateParent(name: 'Other parent', children: [otherChild])
                .save(failOnError: true, flush: true)
        [selectedParent: selected.id, otherParent: other.id]
    }

    private static Map createNestedFixture() {
        RequestedJoinDeferredStateClubBadge badge = new RequestedJoinDeferredStateClubBadge(name: 'Badge').save(failOnError: true)
        RequestedJoinDeferredStateClub club = new RequestedJoinDeferredStateClub(name: ORIGINAL_CLUB_NAME, badge: badge)
                .save(failOnError: true)
        RequestedJoinDeferredStateLeague league = new RequestedJoinDeferredStateLeague(name: ORIGINAL_LEAGUE_NAME, clubs: [club])
                .save(failOnError: true)
        RequestedJoinDeferredStateTeam team = new RequestedJoinDeferredStateTeam(name: 'Team', league: league)
                .save(failOnError: true, flush: true)
        [team: team.id, league: league.id, club: club.id]
    }

    /**
     * Runs the work in a writable session that flushes at commit, so that no flush before the query loads the pending
     * collection of the other parent, and that ignores the second-level cache, so that the immutable children are
     * read from the database.
     */
    private static Map inWritableSession(Closure<Map> work) {
        (Map) RequestedJoinDeferredStateParent.withSession { Session session ->
            boolean previousReadOnly = session.defaultReadOnly
            FlushMode previousFlushMode = session.hibernateFlushMode
            CacheMode previousCacheMode = session.cacheMode
            try {
                session.defaultReadOnly = false
                session.hibernateFlushMode = FlushMode.COMMIT
                session.cacheMode = CacheMode.IGNORE
                work.call(session)
            }
            finally {
                session.defaultReadOnly = previousReadOnly
                session.hibernateFlushMode = previousFlushMode
                session.cacheMode = previousCacheMode
            }
        }
    }
}

@Entity
class RequestedJoinDeferredStateParent {
    String name
    Collection<RequestedJoinDeferredStateChild> children

    static hasMany = [children: RequestedJoinDeferredStateChild]

    static mapping = {
        children lazy: true, batchSize: 10, joinTable: [name: 'requested_join_deferred_state_children']
    }
}

@Entity
class RequestedJoinDeferredStateChild {
    String name
    RequestedJoinDeferredStateBadge badge

    static mapping = {
        // GORM maps an entity with this cache usage as immutable
        cache usage: 'read-only'
        badge lazy: true
    }
}

@Entity
class RequestedJoinDeferredStateBadge {
    String name
}

@Entity
class RequestedJoinDeferredStateTeam {
    String name
    RequestedJoinDeferredStateLeague league

    static mapping = {
        league lazy: true
    }
}

@Entity
class RequestedJoinDeferredStateLeague {
    String name
    Collection<RequestedJoinDeferredStateClub> clubs

    static hasMany = [clubs: RequestedJoinDeferredStateClub]

    static mapping = {
        clubs lazy: true, joinTable: [name: 'requested_join_deferred_state_league_clubs']
    }
}

@Entity
class RequestedJoinDeferredStateClub {
    String name
    RequestedJoinDeferredStateClubBadge badge

    static mapping = {
        badge lazy: true
    }
}

@Entity
class RequestedJoinDeferredStateClubBadge {
    String name
}
