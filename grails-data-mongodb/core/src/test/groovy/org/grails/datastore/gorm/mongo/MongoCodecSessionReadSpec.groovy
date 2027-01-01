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
package org.grails.datastore.gorm.mongo

import java.lang.reflect.Proxy

import com.mongodb.ReadConcern
import com.mongodb.client.MongoCollection
import org.bson.Document
import org.bson.types.ObjectId
import spock.lang.AutoCleanup
import spock.lang.Shared

import grails.gorm.PagedResultList
import grails.gorm.annotation.Entity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.gorm.GormStaticApi
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.core.SessionCallback
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.engine.MongoCodecEntityPersister

class MongoCodecSessionReadSpec extends AutoStartedMongoSpec {

    @Shared
    @AutoCleanup
    MongoDatastore datastore

    @Shared
    ObjectId key

    @Override
    boolean shouldInitializeDatastore() { false }

    void setupSpec() {
        datastore = new MongoDatastore(['grails.mongodb.url': dbContainer.getReplicaSetUrl('codecReads')], CodecReadBook, CodecReadAuthor)
        datastore.start()
        key = CodecReadBook.withNewSession {
            new CodecReadBook(title: 'original').save(flush: true, failOnError: true).id
        }
    }

    void 'id, list and single-result reads share the typed collection and keep read concern local to a query'() {
        given:
        def session = new RecordingMongoCodecSession(datastore)
        DatastoreUtils.bindSession(session)

        when:
        def book = session.retrieve(CodecReadBook, key)
        def results = session.createQuery(CodecReadBook).list()
        def one = session.createQuery(CodecReadBook).eq('title', 'original').singleResult()
        def query = session.createQuery(CodecReadBook)
        query.setArguments([readConcern: ReadConcern.MAJORITY])
        query.list().size()
        session.createQuery(CodecReadBook).list().size()

        then:
        book.title == 'original'
        results*.id == [key]
        one.id == key
        session.reads.size() == 5
        session.reads[0].is(session.reads[1])
        session.reads[0].is(session.reads[2])
        session.reads[3].readConcern == ReadConcern.MAJORITY
        session.reads[0].is(session.reads[4])
        session.bound.every()
        datastore.currentSession.is(session)

        cleanup:
        DatastoreUtils.unbindSession(session)
    }

    void 'unbound reads bind only while decoding and follow database and collection changes'() {
        given:
        def session = new RecordingMongoCodecSession(datastore)
        def entity = datastore.mappingContext.getPersistentEntity(CodecReadBook.name)
        String database = session.getDatabase(entity)
        String collection = session.getCollectionName(entity)

        expect:
        !datastore.hasCurrentSession()
        session.retrieve(CodecReadBook, key).title == 'original'
        !datastore.hasCurrentSession()

        when:
        session.clear()
        session.useDatabase(entity, 'otherCodecTenant')

        then:
        session.retrieve(CodecReadBook, key) == null
        session.createQuery(CodecReadBook).list().isEmpty()
        session.reads.last().namespace.databaseName == 'otherCodecTenant'
        !datastore.hasCurrentSession()

        when:
        session.useDatabase(entity, database)
        session.useCollection(entity, 'otherBooks')

        then:
        session.createQuery(CodecReadBook).list().isEmpty()
        session.retrieve(CodecReadBook, key) == null
        session.reads.last().namespace.collectionName == 'otherBooks'

        when:
        session.useCollection(entity, collection)

        then:
        session.createQuery(CodecReadBook).list()*.title == ['original']
        session.bound.every()
        !datastore.hasCurrentSession()

        cleanup:
        session.disconnect()
    }

    void 'retrieve honors a persister getCollectionName override instead of reusing the default collection'() {
        given:
        String database = datastore.defaultDatabase
        datastore.mongoClient.getDatabase(database)
                .getCollection('alternateBooks')
                .insertOne(new Document('_id', key).append('title', 'alternate'))
        def session = new RecordingMongoCodecSession(datastore, 'alternateBooks')

        when:
        CodecReadBook book = session.retrieve(CodecReadBook, key) as CodecReadBook

        then:
        book.title == 'alternate'
        session.reads.size() == 1
        session.reads[0].namespace.collectionName == 'alternateBooks'

        cleanup:
        session.disconnect()
        datastore.mongoClient.getDatabase(database).getCollection('alternateBooks').drop()
    }

    void 'overriding persister getMongoCollection with a plain Document collection still decodes typed entities'() {
        given:
        String database = datastore.defaultDatabase
        datastore.mongoClient.getDatabase(database)
                .getCollection('plainPersisterBooks')
                .insertOne(new Document('_id', key).append('title', 'from-plain-persister'))
        def session = RecordingMongoCodecSession.withPlainPersisterCollection(datastore, 'plainPersisterBooks')

        when:
        CodecReadBook book = session.retrieve(CodecReadBook, key) as CodecReadBook

        then:
        book instanceof CodecReadBook
        book.id == key
        book.title == 'from-plain-persister'

        cleanup:
        session.disconnect()
        datastore.mongoClient.getDatabase(database).getCollection('plainPersisterBooks').drop()
    }

    void 'overriding session getCollection with a plain Document collection decodes queries via codec without redirecting retrieve'() {
        given:
        String database = datastore.defaultDatabase
        datastore.mongoClient.getDatabase(database)
                .getCollection('overrideQueryBooks')
                .insertOne(new Document('_id', key).append('title', 'from-session-override'))
        def session = RecordingMongoCodecSession.withPlainSessionCollection(datastore, 'overrideQueryBooks')

        when:
        List<CodecReadBook> queried = session.createQuery(CodecReadBook).list() as List<CodecReadBook>
        CodecReadBook single = session.createQuery(CodecReadBook).eq('title', 'from-session-override').singleResult() as CodecReadBook
        session.clear()
        int callsBeforeRetrieve = session.getCollectionCalls
        CodecReadBook retrieved = session.retrieve(CodecReadBook, key) as CodecReadBook

        then:
        queried.size() == 1
        queried[0] instanceof CodecReadBook
        queried[0].title == 'from-session-override'
        single instanceof CodecReadBook
        single.title == 'from-session-override'
        and: 'retrieve(id) uses non-overridable collection resolution matching 10.0.x'
        retrieved instanceof CodecReadBook
        retrieved.title == 'original'
        callsBeforeRetrieve >= 2
        session.getCollectionCalls == callsBeforeRetrieve

        cleanup:
        session.disconnect()
        datastore.mongoClient.getDatabase(database).getCollection('overrideQueryBooks').drop()
    }

    void 'getMongoCollection(otherEntity) returns the document class of the requested entity'() {
        given:
        def session = new RecordingMongoCodecSession(datastore)
        PersistentEntity bookEntity = datastore.mappingContext.getPersistentEntity(CodecReadBook.name)
        PersistentEntity authorEntity = datastore.mappingContext.getPersistentEntity(CodecReadAuthor.name)
        MongoCodecEntityPersister bookPersister = session.getPersister(CodecReadBook) as MongoCodecEntityPersister

        when:
        MongoCollection bookCollection = bookPersister.getMongoCollection(bookEntity)
        MongoCollection authorCollection = bookPersister.getMongoCollection(authorEntity)

        then:
        bookCollection.documentClass == CodecReadBook
        authorCollection.documentClass == CodecReadAuthor
        authorCollection.namespace.collectionName == session.getCollectionName(authorEntity)

        cleanup:
        session.disconnect()
    }

    void 'static API calls pass concrete callbacks to execute and preserve session scope and results'() {
        given:
        def api = new RecordingStaticApi(datastore)

        expect:
        api.withSession { Session session -> session.is(datastore.currentSession) }
        api.withDatastoreSession { Session session -> session.datastore }.is(datastore)
        api.get(key).title == 'original'
        api.list()*.id == [key]
        api.list(max: 1) instanceof PagedResultList
        api.count() == 1L
        api.callbacks.size() == 6
        api.callbacks.every { !Proxy.isProxyClass(it.getClass()) }
        !GormRegistry.insideConnectionScope()
        GormRegistry.withConnectionScope(CodecReadBook, 'other') {
            api.withSession { CodecReadBook.count() }
        } == 1L
        !GormRegistry.insideConnectionScope()
        !datastore.hasCurrentSession()
    }

    private static class RecordingStaticApi extends GormStaticApi<CodecReadBook> {
        final List<SessionCallback> callbacks = []

        RecordingStaticApi(MongoDatastore datastore) {
            super(CodecReadBook, datastore, [])
        }

        @Override
        protected <T> T execute(SessionCallback<T> callback) {
            callbacks.add(callback)
            super.execute(callback)
        }
    }
}

@Entity
class CodecReadBook {
    ObjectId id
    String title
}

@Entity
class CodecReadAuthor {
    ObjectId id
    String name
}
