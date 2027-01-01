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
package org.grails.datastore.mapping.mongo

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import com.mongodb.MongoNamespace
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.MongoDatabase
import jakarta.persistence.FlushModeType
import org.bson.Document
import org.bson.codecs.configuration.CodecRegistry
import spock.lang.Specification

import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.mongo.config.MongoMappingContext
import org.grails.datastore.mapping.mongo.config.MongoSettings
import org.grails.datastore.mapping.mongo.engine.MongoCodecEntityPersister

class AbstractMongoSessionCollectionCacheSpec extends Specification {

    private static MongoCollection<Document> fakeCollection(String dbName, String collName) {
        MongoNamespace namespace = new MongoNamespace(dbName, collName)
        InvocationHandler handler = { Object proxy, Method method, Object[] args ->
            switch (method.name) {
                case 'getNamespace':
                    return namespace
                case 'withCodecRegistry':
                    return fakeCollection(dbName, collName)
                case 'toString':
                    return "FakeMongoCollection(${namespace})"
                case 'hashCode':
                    return System.identityHashCode(proxy)
                case 'equals':
                    return proxy.is(args[0])
                default:
                    throw new UnsupportedOperationException(method.name)
            }
        } as InvocationHandler
        (MongoCollection<Document>) Proxy.newProxyInstance(
                MongoCollection.classLoader,
                [MongoCollection] as Class<?>[],
                handler
        )
    }

    void 'concurrent getCollection calls for distinct entities never return the wrong collection'() {
        given:
        MongoDatabase database = (MongoDatabase) Proxy.newProxyInstance(
                MongoDatabase.classLoader,
                [MongoDatabase] as Class<?>[],
                { Object proxy, Method method, Object[] args ->
                    if (method.name == 'getCollection' && args?.length == 1) {
                        return fakeCollection('testDb', args[0] as String)
                    }
                    throw new UnsupportedOperationException(method.name)
                } as InvocationHandler
        )
        MongoClient client = (MongoClient) Proxy.newProxyInstance(
                MongoClient.classLoader,
                [MongoClient] as Class<?>[],
                { Object proxy, Method method, Object[] args ->
                    if (method.name == 'getDatabase' && args?.length == 1) {
                        return database
                    }
                    throw new UnsupportedOperationException(method.name)
                } as InvocationHandler
        )
        MongoMappingContext mappingContext = new MongoMappingContext('testDb')
        PersistentEntity bookEntity = mappingContext.addPersistentEntity(CacheTestBook)
        PersistentEntity otherEntity = mappingContext.addPersistentEntity(CacheTestOther)
        MongoDatastore datastore = new MongoDatastore(
                client,
                DatastoreUtils.createPropertyResolver([
                        (MongoSettings.SETTING_DATABASE_NAME): 'testDb',
                        (MongoSettings.SETTING_BUILD_INDEXES): false
                ]),
                mappingContext,
                new DefaultApplicationEventPublisher()
        )
        AbstractMongoSession session = AbstractMongoSessionTestHelpers.createMinimalSession(datastore, mappingContext)

        int threads = 8
        int iterationsPerThread = 2000
        def pool = Executors.newFixedThreadPool(threads)
        def ready = new CountDownLatch(threads)
        def start = new CountDownLatch(1)
        def mismatches = new AtomicInteger()
        String bookCollectionName = datastore.getCollectionName(bookEntity)
        String otherCollectionName = datastore.getCollectionName(otherEntity)

        when:
        try {
            List<Future<?>> futures = (0..<threads).collect { int idx ->
                boolean isBook = (idx % 2 == 0)
                PersistentEntity target = isBook ? bookEntity : otherEntity
                String expectedCollection = isBook ? bookCollectionName : otherCollectionName
                pool.submit({
                    ready.countDown()
                    start.await(5, TimeUnit.SECONDS)
                    iterationsPerThread.times {
                        MongoCollection<Document> coll = session.getCollection(target)
                        if (coll.namespace.collectionName != expectedCollection) {
                            mismatches.incrementAndGet()
                        }
                    }
                } as Callable<Void>)
            }
            assert ready.await(5, TimeUnit.SECONDS)
            start.countDown()
            futures.each { it.get(15, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
            datastore.close()
        }

        then:
        mismatches.get() == 0
    }

    void 'getMongoCollection returns the requested entity document class and bypasses session getCollection overrides'() {
        given:
        CodecRegistry registry = Stub(CodecRegistry)
        MongoCollection<Document> rawBooks = Stub(MongoCollection)
        MongoCollection<CacheTestBook> typedBooks = Stub(MongoCollection) {
            getDocumentClass() >> CacheTestBook
            getCodecRegistry() >> registry
            getNamespace() >> new MongoNamespace('testDb', 'cacheTestBook')
        }
        rawBooks.getNamespace() >> new MongoNamespace('testDb', 'cacheTestBook')
        rawBooks.getDocumentClass() >> Document
        rawBooks.getCodecRegistry() >> registry
        rawBooks.withCodecRegistry(registry) >> rawBooks
        rawBooks.withDocumentClass(CacheTestBook) >> typedBooks
        typedBooks.withCodecRegistry(registry) >> typedBooks

        MongoCollection<CacheTestOther> typedOthers = Stub(MongoCollection) {
            getDocumentClass() >> CacheTestOther
            getCodecRegistry() >> registry
            getNamespace() >> new MongoNamespace('testDb', 'cacheTestOther')
        }
        typedOthers.withCodecRegistry(registry) >> typedOthers

        MongoDatabase database = Stub(MongoDatabase) {
            getCollection('cacheTestBook') >> rawBooks
            getCollection('cacheTestOther', CacheTestOther) >> typedOthers
        }
        MongoClient client = Stub(MongoClient) {
            getDatabase('testDb') >> database
        }
        MongoMappingContext mappingContext = new MongoMappingContext('testDb')
        PersistentEntity bookEntity = mappingContext.addPersistentEntity(CacheTestBook)
        PersistentEntity otherEntity = mappingContext.addPersistentEntity(CacheTestOther)
        MongoDatastore datastore = Stub(MongoDatastore) {
            getMongoClient() >> client
            getCodecRegistry() >> registry
            getDefaultFlushMode() >> FlushModeType.AUTO
            getDatabaseName(_) >> 'testDb'
            getCollectionName(bookEntity) >> 'cacheTestBook'
            getCollectionName(otherEntity) >> 'cacheTestOther'
        }
        def session = new AbstractMongoSessionTestHelpers.FailingGetCollectionCodecSession(datastore, mappingContext)
        MongoCodecEntityPersister bookPersister = new MongoCodecEntityPersister(mappingContext, bookEntity, session, null, null)

        when:
        MongoCollection bookCollection = bookPersister.getMongoCollection(bookEntity)
        MongoCollection otherCollection = bookPersister.getMongoCollection(otherEntity)

        then:
        session.getCollectionOverrideCalls == 0
        bookCollection.documentClass == CacheTestBook
        otherCollection.documentClass == CacheTestOther
    }

    private static class CacheTestBook {
        String id
        String title
    }

    private static class CacheTestOther {
        String id
        String label
    }
}
