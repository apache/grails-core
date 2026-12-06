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

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.UUID

import jakarta.persistence.criteria.JoinType

import org.hibernate.CacheMode
import org.hibernate.FlushMode
import org.hibernate.Hibernate
import org.hibernate.LazyInitializationException
import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A collection that a query loads after it has listed its instances, because it sorts by an association of the
 * elements, is loaded as the query reads: a read-only query loads it read-only, with an association of the elements
 * that is loaded with them, as when the query fetches the collection, without making the collection of another
 * instance that Hibernate loads in the same batch read-only, and the cache mode of the query applies to it. Every
 * observation is made before the collections are read.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows, each of which Hibernate 5 passes with the value of Hibernate 7. The only adaptation is the
 * cache region factory, {@code org.hibernate.cache.ehcache.EhCacheRegionFactory}, as the JCache region factory of
 * the Hibernate 7 specification is not on the test classpath of the Hibernate 5 module.
 */
class RequestedJoinDeferredLoadSpec extends Specification {

    private static final String UPDATED_BATCH_NAME = 'Changed unrelated child'
    private static final String CACHED_CHILDREN_ROLE = RequestedJoinDeferredLoadCacheParent.name + '.children'
    private static final String ORIGINAL_CACHED_NAME = 'Original child A'
    private static final String UPDATED_CACHED_NAME = 'Updated child A'
    private static final String SECOND_CACHED_NAME = 'Original child B'

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    private Map batchIds
    private Map cacheIds

    void setupSpec() {
        String suffix = UUID.randomUUID().toString().replace('-', '')
        Map config = [
                'dataSource.url': "jdbc:h2:mem:requestedJoinDeferredLoad${suffix};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate': 'create-drop',
                'dataSource.dialect': H2Dialect.name,
                'hibernate.flush.mode': 'COMMIT',
                'hibernate.hbm2ddl.auto': 'create-drop',
                'hibernate.cache.queries': false,
                'hibernate.cache': [
                        'use_second_level_cache': true,
                        'use_query_cache': false,
                        'region.factory_class': 'org.hibernate.cache.ehcache.EhCacheRegionFactory',
                        'region_prefix': "requestedJoinDeferredLoad${suffix}".toString()
                ]
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config),
                RequestedJoinDeferredLoadBatchParent, RequestedJoinDeferredLoadBatchChild, RequestedJoinDeferredLoadBatchBadge, RequestedJoinDeferredLoadBatchSponsor,
                RequestedJoinDeferredLoadCacheParent, RequestedJoinDeferredLoadCacheChild, RequestedJoinDeferredLoadCacheBadge)
        datastore.sessionFactory.statistics.statisticsEnabled = true
    }

    void setup() {
        batchIds = (Map) inNewTransaction { Session session ->
            RequestedJoinDeferredLoadBatchBadge badge = new RequestedJoinDeferredLoadBatchBadge(name: 'Badge').save(failOnError: true)
            RequestedJoinDeferredLoadBatchChild selectedChild = new RequestedJoinDeferredLoadBatchChild(name: 'Selected child', badge: badge,
                    sponsor: new RequestedJoinDeferredLoadBatchSponsor(name: 'Selected sponsor').save(failOnError: true))
                    .save(failOnError: true)
            RequestedJoinDeferredLoadBatchChild otherChild = new RequestedJoinDeferredLoadBatchChild(name: 'Unrelated child', badge: badge,
                    sponsor: new RequestedJoinDeferredLoadBatchSponsor(name: 'Unrelated sponsor').save(failOnError: true))
                    .save(failOnError: true)
            RequestedJoinDeferredLoadBatchParent selected = new RequestedJoinDeferredLoadBatchParent(name: 'Selected parent', children: [selectedChild])
                    .save(failOnError: true)
            RequestedJoinDeferredLoadBatchParent other = new RequestedJoinDeferredLoadBatchParent(name: 'Unrelated parent', children: [otherChild])
                    .save(failOnError: true, flush: true)
            [selectedParent: selected.id, otherParent: other.id, otherChild: otherChild.id]
        }
        cacheIds = (Map) inNewTransaction { Session session ->
            RequestedJoinDeferredLoadCacheBadge firstBadge = new RequestedJoinDeferredLoadCacheBadge(name: 'Badge A').save(failOnError: true)
            RequestedJoinDeferredLoadCacheBadge secondBadge = new RequestedJoinDeferredLoadCacheBadge(name: 'Badge B').save(failOnError: true)
            RequestedJoinDeferredLoadCacheChild firstChild = new RequestedJoinDeferredLoadCacheChild(name: ORIGINAL_CACHED_NAME, badge: firstBadge)
                    .save(failOnError: true)
            RequestedJoinDeferredLoadCacheChild secondChild = new RequestedJoinDeferredLoadCacheChild(name: SECOND_CACHED_NAME, badge: secondBadge)
                    .save(failOnError: true)
            RequestedJoinDeferredLoadCacheParent parent = new RequestedJoinDeferredLoadCacheParent(name: 'Parent', children: [firstChild, secondChild])
                    .save(failOnError: true, flush: true)
            [parent: parent.id, firstChild: firstChild.id, secondChild: secondChild.id]
        }
        evictCachedFixture()
        warmCachedFixture()
        // a JDBC update, which the caches do not see, so that a read from a cache returns the old name
        updateCachedNameInDatabase()
        assert readCachedNameFromDatabase() == UPDATED_CACHED_NAME
        assertCachedFixture()
        datastore.sessionFactory.statistics.clear()
    }

    void 'control: the collection of the children loads the pending collection of another parent in the same batch'() {
        when:
        Map observation = (Map) inNewTransaction { Session session ->
            assert !session.defaultReadOnly
            RequestedJoinDeferredLoadBatchParent other = RequestedJoinDeferredLoadBatchParent.get(batchIds.otherParent)
            RequestedJoinDeferredLoadBatchParent selected = RequestedJoinDeferredLoadBatchParent.get(batchIds.selectedParent)
            assert !Hibernate.isInitialized(other.children)
            assert !Hibernate.isInitialized(selected.children)

            Hibernate.initialize(selected.children)
            boolean otherLoaded = Hibernate.isInitialized(other.children)
            [otherLoaded: otherLoaded,
             otherChildReadOnly: otherLoaded ? other.children.collect { session.isReadOnly(it) } : []]
        }

        then:
        observation == [otherLoaded: true, otherChildReadOnly: [false]]
    }

    @Unroll
    void 'a #description loads the children of another parent in the same batch writable'() {
        when:
        Map observation = observeBatchLoad(queryReadOnly, sortThroughBadge)
        observation.persistedName = (String) inNewTransaction { Session session ->
            RequestedJoinDeferredLoadBatchChild.get(batchIds.otherChild).name
        }

        then: 'the query loads the children of the parent that it lists, as it asks for its instances'
        verifyAll {
            observation.selectedRows == 1
            observation.selectedCollectionInitialized
            observation.selectedChildInitialized == [true]
            observation.selectedReadOnly == queryReadOnly
            observation.selectedChildReadOnly == [queryReadOnly]
            observation.selectedSponsorReadOnly == [queryReadOnly]
            observation.otherInitiallyLazy
            !observation.defaultReadOnlyAfterQuery
        }

        and: 'the child of the other parent and its sponsor are writable, and the change of the child is written'
        verifyAll {
            !observation.otherChildReadOnly
            !observation.otherSponsorReadOnly
            observation.persistedName == UPDATED_BATCH_NAME
        }

        where:
        description                                  | queryReadOnly | sortThroughBadge
        'writable query that fetches the children'   | false         | false
        'read-only query that fetches the children'  | true          | false
        'writable query sorted through the badge'    | false         | true
        'read-only query sorted through the badge'   | true          | true
    }

    void 'control: the collection and the children are cached with the old name after the JDBC update'() {
        when:
        Map observation = (Map) inNewTransaction { Session session ->
            assert session.cacheMode == CacheMode.NORMAL
            RequestedJoinDeferredLoadCacheParent parent = RequestedJoinDeferredLoadCacheParent.get(cacheIds.parent)
            boolean initiallyLazy = !Hibernate.isInitialized(parent.children)
            Hibernate.initialize(parent.children)
            List names = parent.children.collect { it.name }.sort()
            [initiallyLazy: initiallyLazy, names: names,
             collectionHits: cachedCollectionHits(), childHits: cachedChildHits()]
        }

        then:
        verifyAll {
            observation.initiallyLazy
            observation.collectionHits > 0
            observation.childHits > 0
            observation.names == [ORIGINAL_CACHED_NAME, SECOND_CACHED_NAME].sort()
            readCachedNameFromDatabase() == UPDATED_CACHED_NAME
        }
    }

    @Unroll
    void 'a query with the cache mode IGNORE reads the children from the database: #description'() {
        given:
        if (!warmCache) {
            evictCachedFixture()
            assert !datastore.sessionFactory.cache.containsCollection(CACHED_CHILDREN_ROLE, cacheIds.parent)
            assert !datastore.sessionFactory.cache.containsEntity(RequestedJoinDeferredLoadCacheChild, cacheIds.firstChild)
            assert !datastore.sessionFactory.cache.containsEntity(RequestedJoinDeferredLoadCacheChild, cacheIds.secondChild)
        }

        when:
        Map observation = observeCachedLoad(sortThroughBadge, sessionMode)

        then: 'the children are loaded and the session keeps its cache mode'
        verifyAll {
            observation.rows == 1
            observation.collectionInitialized
            observation.childInitialized == [true, true]
            observation.detachedFailure == null
            observation.sessionModeAfterQuery == sessionMode
        }

        and: 'neither the collection nor the children come from the cache'
        verifyAll {
            observation.collectionHits == 0
            observation.childHits == 0
            observation.detachedNames == [UPDATED_CACHED_NAME, SECOND_CACHED_NAME].sort()
        }

        where:
        description                                          | sortThroughBadge | warmCache | sessionMode
        'a warm cache and a query that fetches the children' | false            | true      | CacheMode.NORMAL
        'a cold cache and a sort through the badge'          | true             | false     | CacheMode.NORMAL
        'a warm cache and a session that ignores it too'     | true             | true      | CacheMode.IGNORE
        'a warm cache and a sort through the badge'          | true             | true      | CacheMode.NORMAL
    }

    private Map observeBatchLoad(boolean queryReadOnly, boolean sortThroughBadge) {
        (Map) inNewTransaction { Session session ->
            boolean previousReadOnly = session.defaultReadOnly
            FlushMode previousFlushMode = session.hibernateFlushMode
            try {
                assert !previousReadOnly
                // COMMIT, so that no flush before the query clears the pending collection of the other parent
                session.hibernateFlushMode = FlushMode.COMMIT
                RequestedJoinDeferredLoadBatchParent other = RequestedJoinDeferredLoadBatchParent.get(batchIds.otherParent)
                boolean otherInitiallyLazy = !Hibernate.isInitialized(other.children)
                Long selectedId = (Long) batchIds.selectedParent
                String sortPath = sortThroughBadge ? 'children.badge.name' : 'name'
                boolean requestedReadOnly = queryReadOnly

                List parents = RequestedJoinDeferredLoadBatchParent.createCriteria().list {
                    eq('id', selectedId)
                    readOnly(requestedReadOnly)
                    join('children', JoinType.LEFT)
                    order(sortPath, 'asc')
                }
                assert parents.size() == 1
                RequestedJoinDeferredLoadBatchParent selected = (RequestedJoinDeferredLoadBatchParent) parents.first()
                Collection selectedChildren = selected.children
                boolean selectedLoaded = Hibernate.isInitialized(selectedChildren)
                Map observation = [
                        selectedRows: parents.size(),
                        selectedCollectionInitialized: selectedLoaded,
                        selectedChildInitialized: selectedLoaded ? selectedChildren.collect { Hibernate.isInitialized(it) } : [],
                        selectedReadOnly: session.isReadOnly(selected),
                        selectedChildReadOnly: selectedLoaded ? selectedChildren.collect { session.isReadOnly(it) } : [],
                        selectedSponsorReadOnly: selectedLoaded ? selectedChildren.collect { session.isReadOnly(it.sponsor) } : [],
                        otherInitiallyLazy: otherInitiallyLazy,
                        otherCollectionInitializedAfterQuery: Hibernate.isInitialized(other.children),
                        defaultReadOnlyAfterQuery: session.defaultReadOnly
                ]

                RequestedJoinDeferredLoadBatchChild child = (RequestedJoinDeferredLoadBatchChild) other.children.iterator().next()
                observation.otherChildReadOnly = session.isReadOnly(child)
                observation.otherSponsorReadOnly = session.isReadOnly(child.sponsor)
                child.name = UPDATED_BATCH_NAME
                session.flush()
                observation
            }
            finally {
                session.defaultReadOnly = previousReadOnly
                session.hibernateFlushMode = previousFlushMode
            }
        }
    }

    private Map observeCachedLoad(boolean sortThroughBadge, CacheMode sessionMode) {
        datastore.sessionFactory.statistics.clear()
        (Map) inNewTransaction { Session session ->
            CacheMode previousMode = session.cacheMode
            try {
                session.cacheMode = sessionMode
                List parents = RequestedJoinDeferredLoadCacheParent.findAllWhere([id: cacheIds.parent], [
                        fetch: [children: JoinType.LEFT],
                        sort: sortThroughBadge ? 'children.badge.name' : 'name',
                        'org.hibernate.cacheMode': CacheMode.IGNORE
                ])
                assert parents.size() == 1
                Collection children = parents.first().children
                boolean initialized = Hibernate.isInitialized(children)
                Map observation = [
                        rows: parents.size(),
                        collectionInitialized: initialized,
                        childInitialized: initialized ? children.collect { Hibernate.isInitialized(it) } : [],
                        collectionHits: cachedCollectionHits(),
                        childHits: cachedChildHits(),
                        sessionModeAfterQuery: session.cacheMode,
                        detachedNames: null,
                        detachedFailure: null
                ]
                // without the session, nothing can load what the query did not load
                session.clear()
                try {
                    observation.detachedNames = children.collect { it.name }.sort()
                }
                catch (LazyInitializationException e) {
                    observation.detachedFailure = e.class.name + ': ' + e.message
                }
                observation
            }
            finally {
                session.cacheMode = previousMode
            }
        }
    }

    private void warmCachedFixture() {
        inNewTransaction { Session session ->
            RequestedJoinDeferredLoadCacheParent parent = RequestedJoinDeferredLoadCacheParent.get(cacheIds.parent)
            assert !Hibernate.isInitialized(parent.children)
            Hibernate.initialize(parent.children)
            assert parent.children.collect { it.name }.sort() == [ORIGINAL_CACHED_NAME, SECOND_CACHED_NAME].sort()
        }
        assertCachedFixture()
    }

    private void assertCachedFixture() {
        assert datastore.sessionFactory.cache.containsCollection(CACHED_CHILDREN_ROLE, cacheIds.parent)
        assert datastore.sessionFactory.cache.containsEntity(RequestedJoinDeferredLoadCacheChild, cacheIds.firstChild)
        assert datastore.sessionFactory.cache.containsEntity(RequestedJoinDeferredLoadCacheChild, cacheIds.secondChild)
    }

    private void evictCachedFixture() {
        datastore.sessionFactory.cache.evictCollectionData(CACHED_CHILDREN_ROLE, cacheIds.parent)
        datastore.sessionFactory.cache.evictEntityData(RequestedJoinDeferredLoadCacheChild, cacheIds.firstChild)
        datastore.sessionFactory.cache.evictEntityData(RequestedJoinDeferredLoadCacheChild, cacheIds.secondChild)
    }

    private void updateCachedNameInDatabase() {
        inNewTransaction { Session session ->
            session.doWork { Connection connection ->
                try (PreparedStatement statement = connection.prepareStatement(
                        'update requested_join_deferred_load_cache_child set child_name = ? where id = ?')) {
                    statement.setString(1, UPDATED_CACHED_NAME)
                    statement.setLong(2, (Long) cacheIds.firstChild)
                    assert statement.executeUpdate() == 1
                }
            }
        }
    }

    private String readCachedNameFromDatabase() {
        (String) inNewTransaction { Session session ->
            session.doReturningWork { Connection connection ->
                try (PreparedStatement statement = connection.prepareStatement(
                        'select child_name from requested_join_deferred_load_cache_child where id = ?')) {
                    statement.setLong(1, (Long) cacheIds.firstChild)
                    try (ResultSet rows = statement.executeQuery()) {
                        assert rows.next()
                        return rows.getString(1)
                    }
                }
            }
        }
    }

    private long cachedCollectionHits() {
        datastore.sessionFactory.statistics.getCollectionStatistics(CACHED_CHILDREN_ROLE).cacheHitCount
    }

    private long cachedChildHits() {
        datastore.sessionFactory.statistics.getEntityStatistics(RequestedJoinDeferredLoadCacheChild.name).cacheHitCount
    }

    private static Object inNewTransaction(Closure work) {
        RequestedJoinDeferredLoadBatchParent.withNewSession {
            RequestedJoinDeferredLoadBatchParent.withNewTransaction {
                RequestedJoinDeferredLoadBatchParent.withSession { Session session -> work.call(session) }
            }
        }
    }
}

@Entity
class RequestedJoinDeferredLoadBatchParent {
    String name
    Collection<RequestedJoinDeferredLoadBatchChild> children

    static hasMany = [children: RequestedJoinDeferredLoadBatchChild]

    static mapping = {
        children lazy: true, batchSize: 10, joinTable: [name: 'requested_join_deferred_load_batch_children']
    }
}

@Entity
class RequestedJoinDeferredLoadBatchChild {
    String name
    RequestedJoinDeferredLoadBatchBadge badge
    RequestedJoinDeferredLoadBatchSponsor sponsor

    static mapping = {
        badge lazy: true
        sponsor lazy: false
    }
}

@Entity
class RequestedJoinDeferredLoadBatchBadge {
    String name
}

@Entity
class RequestedJoinDeferredLoadBatchSponsor {
    String name
}

@Entity
class RequestedJoinDeferredLoadCacheParent {
    String name
    Collection<RequestedJoinDeferredLoadCacheChild> children

    static hasMany = [children: RequestedJoinDeferredLoadCacheChild]

    static mapping = {
        children cache: true, lazy: true, joinTable: [name: 'requested_join_deferred_load_cache_children']
    }
}

@Entity
class RequestedJoinDeferredLoadCacheChild {
    String name
    RequestedJoinDeferredLoadCacheBadge badge

    static mapping = {
        table 'requested_join_deferred_load_cache_child'
        name column: 'child_name'
        cache true
        badge lazy: true
    }
}

@Entity
class RequestedJoinDeferredLoadCacheBadge {
    String name
}
