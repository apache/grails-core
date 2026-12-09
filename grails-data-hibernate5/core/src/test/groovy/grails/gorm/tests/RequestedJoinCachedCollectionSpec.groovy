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

import java.util.UUID

import grails.gorm.annotation.Entity
import jakarta.persistence.criteria.JoinType
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.Hibernate
import org.hibernate.LazyInitializationException
import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * A collection-cache hit may assemble a unidirectional join-table bag from lazy
 * child references. A requested fetch must initialize those children even when
 * sorting through their badges makes the collection load after the root query.
 * All initialization observations precede access to child fields.
 *
 * <p>The same features with Hibernate 5, each of which observes the values of the Hibernate 7 specification. The
 * second-level cache uses the Ehcache region factory of Hibernate 5, which the module has for its tests, in place of
 * the JCache region factory of Hibernate 7.
 */
class RequestedJoinCachedCollectionSpec extends Specification {

    private static final String CHILDREN_ROLE = RequestedJoinCachedCollectionTeam.name + '.children'

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    private Long teamId

    void setupSpec() {
        final String suffix = UUID.randomUUID().toString().replace('-', '')
        final Map config = [
                'dataSource.url': "jdbc:h2:mem:freshCache${suffix};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate': 'create-drop',
                'dataSource.dialect': H2Dialect.name,
                'hibernate.flush.mode': 'COMMIT',
                'hibernate.hbm2ddl.auto': 'create-drop',
                'hibernate.cache.queries': false,
                'hibernate.cache': [
                        'use_second_level_cache': true,
                        'use_query_cache': false,
                        'region.factory_class': 'org.hibernate.cache.ehcache.EhCacheRegionFactory',
                        'region_prefix': "freshCache${suffix}".toString()
                ]
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config),
                RequestedJoinCachedCollectionTeam, RequestedJoinCachedCollectionChild, RequestedJoinCachedCollectionBadge)
        datastore.sessionFactory.statistics.statisticsEnabled = true
    }

    void setup() {
        teamId = (Long) inNewTransaction { Session session ->
            final RequestedJoinCachedCollectionBadge firstBadge = new RequestedJoinCachedCollectionBadge(name: 'Badge A').save(failOnError: true)
            final RequestedJoinCachedCollectionBadge secondBadge = new RequestedJoinCachedCollectionBadge(name: 'Badge B').save(failOnError: true)
            final RequestedJoinCachedCollectionChild firstChild = new RequestedJoinCachedCollectionChild(name: 'Child A', badge: firstBadge).save(failOnError: true)
            final RequestedJoinCachedCollectionChild secondChild = new RequestedJoinCachedCollectionChild(name: 'Child B', badge: secondBadge).save(failOnError: true)
            new RequestedJoinCachedCollectionTeam(name: 'Team', children: [firstChild, secondChild])
                    .save(failOnError: true, flush: true).id
        }
        datastore.sessionFactory.cache.evictCollectionData(CHILDREN_ROLE, teamId)
        datastore.sessionFactory.statistics.clear()
    }

    void 'control: a fresh-session collection cache hit contains lazy child proxies'() {
        given:
        warmCollectionCache()

        when:
        final Map observation = readCachedChildren()

        then: 'prove the cache and proxy premise without touching child fields'
        verifyAll {
            observation.initiallyLazy
            observation.collectionInitialized
            observation.cacheHits > 0
            observation.childInitialized == [false, false]
        }
    }

    void 'control: a cold-cache sorted fetch initializes children for detached access'() {
        given:
        assert !datastore.sessionFactory.cache.containsCollection(CHILDREN_ROLE, teamId)

        when:
        final Map observation = observeFetch(true)

        then:
        verifyAll {
            observation.cacheHits == 0
            observation.collectionInitialized
            observation.childInitialized == [true, true]
            observation.detachedFailure == null
            observation.detachedNames == ['Child A', 'Child B']
        }
    }

    void 'control: a warm-cache fetch without the child-association sort initializes children'() {
        given:
        warmCollectionCache()
        final Map cacheControl = readCachedChildren()
        assert cacheControl.cacheHits > 0
        assert cacheControl.childInitialized == [false, false]

        when:
        final Map observation = observeFetch(false)

        then: 'the SQL fetch loads child state instead of assembling the cached bag'
        verifyAll {
            observation.cacheHits == 0
            observation.collectionInitialized
            observation.childInitialized == [true, true]
            observation.detachedFailure == null
            observation.detachedNames == ['Child A', 'Child B']
        }
    }

    void 'a warm-cache fetch sorted by children badge initializes every child before returning'() {
        given: 'a verified cache hit in its own completed session and transaction'
        warmCollectionCache()
        final Map cacheControl = readCachedChildren()
        assert cacheControl.initiallyLazy
        assert cacheControl.cacheHits > 0
        assert cacheControl.childInitialized == [false, false]
        assert datastore.sessionFactory.cache.containsCollection(CHILDREN_ROLE, teamId)

        when: 'the query loads the collection after it has listed the team'
        final Map observation = observeFetch(true)

        then: 'both strategies must provide initialized children and usable detached values'
        verifyAll {
            observation.collectionInitialized
            observation.childInitialized == [true, true]
            observation.detachedFailure == null
            observation.detachedNames == ['Child A', 'Child B']
        }
    }

    private void warmCollectionCache() {
        inNewTransaction { Session session ->
            final RequestedJoinCachedCollectionTeam team = RequestedJoinCachedCollectionTeam.get(teamId)
            assert !Hibernate.isInitialized(team.children)
            Hibernate.initialize(team.children)
            assert team.children.size() == 2
        }
        // The transaction has committed before a new session attempts a cache hit.
        assert datastore.sessionFactory.cache.containsCollection(CHILDREN_ROLE, teamId)
    }

    private Map readCachedChildren() {
        datastore.sessionFactory.statistics.clear()
        (Map) inNewTransaction { Session session ->
            final RequestedJoinCachedCollectionTeam team = RequestedJoinCachedCollectionTeam.get(teamId)
            final Collection children = team.children
            final boolean initiallyLazy = !Hibernate.isInitialized(children)
            Hibernate.initialize(children)
            final Map observation = [
                    initiallyLazy: initiallyLazy,
                    collectionInitialized: Hibernate.isInitialized(children),
                    childInitialized: children.collect { Hibernate.isInitialized(it) },
                    cacheHits: collectionCacheHits()
            ]
            session.clear()
            observation
        }
    }

    private Map observeFetch(boolean sortByChildAssociation) {
        datastore.sessionFactory.statistics.clear()
        (Map) inNewTransaction { Session session ->
            final Long requestedId = teamId
            final List teams = RequestedJoinCachedCollectionTeam.createCriteria().list {
                eq('id', requestedId)
                join('children', JoinType.LEFT)
                order(sortByChildAssociation ? 'children.badge.name' : 'name', 'asc')
            }
            assert !teams.empty
            final Collection children = teams.first().children
            final boolean collectionInitialized = Hibernate.isInitialized(children)
            final Map observation = [
                    rowCount: teams.size(),
                    collectionInitialized: collectionInitialized,
                    childInitialized: collectionInitialized ? children.collect { Hibernate.isInitialized(it) } : [],
                    cacheHits: collectionCacheHits(),
                    detachedNames: null,
                    detachedFailure: null
            ]
            // Capture the flags above before reading any child field. Clear the
            // session so the access below cannot repair an uninitialized proxy.
            session.clear()
            try {
                observation.detachedNames = children.collect { it.name }.sort()
            }
            catch (LazyInitializationException e) {
                observation.detachedFailure = e.class.name + ': ' + e.message
            }
            observation
        }
    }

    private long collectionCacheHits() {
        datastore.sessionFactory.statistics.getCollectionStatistics(CHILDREN_ROLE).cacheHitCount
    }

    private static Object inNewTransaction(Closure work) {
        RequestedJoinCachedCollectionTeam.withNewSession {
            RequestedJoinCachedCollectionTeam.withNewTransaction {
                RequestedJoinCachedCollectionTeam.withSession { Session session -> work.call(session) }
            }
        }
    }
}

@Entity
class RequestedJoinCachedCollectionTeam {
    String name
    Collection<RequestedJoinCachedCollectionChild> children

    static hasMany = [children: RequestedJoinCachedCollectionChild]

    static mapping = {
        children cache: true, lazy: true, joinTable: [name: 'requested_join_cache_team_children']
    }
}

@Entity
class RequestedJoinCachedCollectionChild {
    String name
    RequestedJoinCachedCollectionBadge badge
}

@Entity
class RequestedJoinCachedCollectionBadge {
    String name
}
