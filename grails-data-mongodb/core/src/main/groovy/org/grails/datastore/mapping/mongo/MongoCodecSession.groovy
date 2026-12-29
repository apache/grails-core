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

import java.util.concurrent.ConcurrentHashMap

import groovy.transform.CompileStatic

import jakarta.persistence.FlushModeType

import com.mongodb.MongoBulkWriteException
import com.mongodb.MongoNamespace
import com.mongodb.WriteConcern
import com.mongodb.bulk.BulkWriteResult
import com.mongodb.client.FindIterable
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.DeleteManyModel
import com.mongodb.client.model.DeleteOneModel
import com.mongodb.client.model.InsertOneModel
import com.mongodb.client.model.UpdateOneModel
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.WriteModel
import com.mongodb.client.result.DeleteResult
import com.mongodb.client.result.UpdateResult
import org.bson.BsonDocumentReader
import org.bson.BsonDocumentWrapper
import org.bson.Document
import org.bson.codecs.DecoderContext
import org.bson.conversions.Bson

import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException

import org.grails.datastore.bson.query.BsonQuery
import org.grails.datastore.mapping.core.OptimisticLockingException
import org.grails.datastore.mapping.core.impl.PendingDelete
import org.grails.datastore.mapping.core.impl.PendingInsert
import org.grails.datastore.mapping.core.impl.PendingOperation
import org.grails.datastore.mapping.core.impl.PendingUpdate
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.grails.datastore.mapping.document.config.DocumentMappingContext
import org.grails.datastore.mapping.engine.EntityAccess
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.ToOne
import org.grails.datastore.mapping.mongo.engine.AssignedIdVersion
import org.grails.datastore.mapping.mongo.engine.MongoCodecEntityPersister
import org.grails.datastore.mapping.mongo.engine.MongoEntityPersister
import org.grails.datastore.mapping.mongo.engine.MongoIdCoercion
import org.grails.datastore.mapping.mongo.engine.StoredRow
import org.grails.datastore.mapping.mongo.engine.codecs.PersistentEntityCodec
import org.grails.datastore.mapping.mongo.query.MongoQuery
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.api.QueryableCriteria
import org.grails.datastore.mapping.transactions.SessionOnlyTransaction
import org.grails.datastore.mapping.transactions.Transaction

/**
 * A MongoDB session for codec mapping style
 *
 * @author Graeme Rocher
 * @since 4.1
 */
@CompileStatic
class MongoCodecSession extends AbstractMongoSession {

    protected Map<Class, MongoCodecEntityPersister> mongoCodecEntityPersisterMap = new ConcurrentHashMap<Class, MongoCodecEntityPersister>().withDefault { Class type ->
        def context = getDocumentMappingContext()
        def entity = context.getPersistentEntity(type.name)
        if (entity) {
            return new MongoCodecEntityPersister(context, entity, this, publisher, cacheAdapterRepository)
        }
        throw new IllegalArgumentException("Type [$type] is not an entity")
    }

    MongoCodecSession(MongoDatastore datastore, MappingContext mappingContext, ApplicationEventPublisher publisher) {
        this(datastore, mappingContext, publisher, false)
    }
    MongoCodecSession(MongoDatastore datastore, MappingContext mappingContext, ApplicationEventPublisher publisher, boolean stateless) {
        super(datastore, mappingContext, publisher, stateless)

        FlushModeType defaultFlushMode = datastore.getDefaultFlushMode()
        setFlushMode(defaultFlushMode)
    }

    @Override
    MongoDatastore getDatastore() {
        return (MongoDatastore) super.getDatastore()
    }

    @Override
    void flush(WriteConcern writeConcern) {
        WriteConcern currentWriteConcern = this.getWriteConcern()
        Map<PendingInsert, Object> previousVersions = new IdentityHashMap<>()
        Map<WriteModel, PendingInsert> insertWrites = new IdentityHashMap<>()
        Map<PendingUpdate, Object> updateVersions = new IdentityHashMap<>()
        Map<WriteModel, PendingUpdate> updateWrites = new IdentityHashMap<>()
        Set<Object> writtenInstances = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>())
        try {
            this.writeConcern = writeConcern
            final Map<PersistentEntity, Collection<PendingUpdate>> pendingUpdates = getPendingUpdates()
            final Map<PersistentEntity, Collection<PendingInsert>> pendingInserts = getPendingInserts()
            final Map<PersistentEntity, Collection<PendingDelete>> pendingDeletes = getPendingDeletes()

            if (pendingUpdates.isEmpty() && pendingInserts.isEmpty() && pendingDeletes.isEmpty()) {
                return
            }

            Map<String,Integer> numberOfOptimisticUpdates = [:].withDefault { 0 }
            Map<String,Integer> numberOfPessimisticUpdates = [:].withDefault { 0 }

            Map<PersistentEntity, List<WriteModel<Document>>> writeModels = [:]
            for (PersistentEntity persistentEntity in pendingInserts.keySet()) {
                final Collection<PendingInsert> inserts = pendingInserts[persistentEntity]
                if (inserts) {
                    List<WriteModel<?>> entityWrites = getWriteModelsForEntity(persistentEntity, writeModels)
                    for (PendingInsert insert in inserts) {
                        // the insert event sets the version before the write: kept here until the database confirms the write
                        if (AssignedIdVersion.tellsWhetherStored(persistentEntity)) {
                            previousVersions.put(insert, insert.entityAccess.getProperty(persistentEntity.version.name))
                        }
                        insert.run()

                        if (insert.vetoed) continue

                        def object = insert.nativeEntry
                        InsertOneModel write = new InsertOneModel<?>(object)
                        entityWrites << write
                        insertWrites.put(write, insert)

                        final List<PendingOperation> cascadeOperations = insert.cascadeOperations
                        addPostFlushOperations(cascadeOperations)
                    }
                }
            }

            for (PersistentEntity persistentEntity in pendingUpdates.keySet()) {

                final String name = persistentEntity.isRoot() ? persistentEntity.name : persistentEntity.rootEntity.name

                final Collection<PendingUpdate> updates = pendingUpdates[persistentEntity]
                if (updates) {
                    List<WriteModel<?>> entityWrites = getWriteModelsForEntity(persistentEntity, writeModels)
                    for (PendingUpdate update in updates) {
                        update.run()

                        if (update.vetoed) continue

                        DirtyCheckable changedObject = (DirtyCheckable) update.getNativeEntry()
                        PersistentEntityCodec codec = (PersistentEntityCodec) datastore.codecRegistry.get(changedObject.getClass())

                        final Object nativeKey = coerceIdToStoredType(update.nativeKey, persistentEntity)
                        final Document id = new Document(MongoEntityPersister.MONGO_ID_FIELD, nativeKey)

                        EntityAccess entityAccess = update.entityAccess
                        boolean isVersioned = persistentEntity.isVersioned()
                        def currentVersion = null
                        if (isVersioned) {
                            currentVersion = entityAccess.getProperty(persistentEntity.version.name)
                        }
                        // a detached instance is written only where its row was looked up: the flush may run in another scope
                        if (detachedInstances.containsKey(changedObject) &&
                                getCollection(persistentEntity).namespace != detachedInstances.get(changedObject)) {
                            throw new OptimisticLockingException(persistentEntity, nativeKey)
                        }
                        def updateDoc = codec.encodeUpdate(changedObject, entityAccess)

                        if (updateDoc) {

                            if (isVersioned) {
                                // if the entity is versioned we add to the query the current version
                                // if the query doesn't match a result this means the document has been updated by
                                // another thread and an optimistic locking exception should be thrown
                                if (currentVersion == null) {
                                    currentVersion = entityAccess.getProperty(persistentEntity.version.name)
                                }
                                id[GormProperties.VERSION] = currentVersion
                                numberOfOptimisticUpdates[name]++
                            }
                            else {
                                numberOfPessimisticUpdates[name]++
                            }
                            final options = new UpdateOptions()

                            // a detached instance was checked against a row of its own class, so only that row is written
                            Document filter = id
                            if (detachedInstances.containsKey(changedObject)) {
                                filter = StoredRow.query(update.entity, (Serializable) nativeKey)
                                filter.putAll(id)
                            }

                            UpdateOneModel<Document> write = new UpdateOneModel<Document>(filter, updateDoc, options.upsert(false))
                            entityWrites << write
                            // the instance gets the version it had back, unless the write is confirmed
                            if (AssignedIdVersion.tellsWhetherStored(update.entity)) {
                                updateVersions.put(update, currentVersion)
                                updateWrites.put(write, update)
                            }

                            final List cascadeOperations = update.cascadeOperations
                            addPostFlushOperations(cascadeOperations)
                        }

                    }
                }
            }

            for (PersistentEntity persistentEntity in pendingDeletes.keySet()) {
                final Collection<PendingDelete> deletes = pendingDeletes[persistentEntity]
                if (deletes) {
                    List<WriteModel<?>> entityWrites = getWriteModelsForEntity(persistentEntity, writeModels)
                    List<Object> nativeKeys = []
                    for (PendingDelete delete in deletes) {
                        delete.run()

                        if (delete.vetoed) continue

                        final Object k = coerceIdToStoredType(delete.nativeKey, persistentEntity)
                        if (k) {
                            nativeKeys << k
                            final List cascadeOperations = delete.cascadeOperations
                            addPostFlushOperations(cascadeOperations)
                        }

                    }
                    if (nativeKeys.size() == 1) {
                        entityWrites << new DeleteOneModel<Document>(new Document(MongoEntityPersister.MONGO_ID_FIELD, nativeKeys.get(0)))
                    }
                    else {
                        entityWrites << new DeleteManyModel<Document>(new Document(MongoEntityPersister.MONGO_ID_FIELD, new Document(BsonQuery.IN_OPERATOR, nativeKeys)))
                    }
                }
            }

            for (PersistentEntity persistentEntity : writeModels.keySet()) {
                MongoCollection collection = getCollection(persistentEntity)
                                                .withDocumentClass(persistentEntity.javaClass)

                WriteConcern wc = writeConcern
                if (wc == null) {
                    org.grails.datastore.mapping.mongo.config.MongoCollection mapping = (org.grails.datastore.mapping.mongo.config.MongoCollection) persistentEntity.mapping.mappedForm
                    wc = mapping.writeConcern
                }
                if (wc != null) {
                    collection = collection.withWriteConcern(wc)
                }
                else {
                    wc = collection.writeConcern
                }
                final List<WriteModel<?>> writes = writeModels[persistentEntity]
                if (writes) {

                    final boolean isAcknowledged = wc.isAcknowledged()
                    final BulkWriteResult bulkWriteResult
                    try {
                        bulkWriteResult = collection.bulkWrite(writes)
                    }
                    catch (MongoBulkWriteException e) {
                        // the writes are ordered, so those before the first rejected one were written
                        // a write concern error does not undo a write
                        if (isAcknowledged && (e.writeErrors || e.writeConcernError != null)) {
                            List<WriteModel<?>> written = e.writeErrors ? writes.subList(0, e.writeErrors.get(0).index) : writes
                            // which updates matched a row is not known, so none of them keeps its new version
                            keepVersions(written, insertWrites, previousVersions)
                        }
                        throw e
                    }
                    // an unacknowledged write is taken as written, as it was before
                    if (!isAcknowledged || bulkWriteResult.wasAcknowledged()) {
                        keepVersions(writes, insertWrites, previousVersions)
                    }
                    if (!isAcknowledged) {
                        keepUpdateVersions(writes, updateWrites, updateVersions)
                        writes.each { WriteModel<?> write -> writtenInstances.add(updateWrites.get(write)?.nativeEntry) }
                    }

                    if (!bulkWriteResult.wasAcknowledged() && isAcknowledged) {
                        errorOccured = true
                        throw new DataIntegrityViolationException('Write operation was not acknowledged')
                    }
                    else if (isAcknowledged) {
                        final int matchedCount = bulkWriteResult.matchedCount
                        final String name = persistentEntity.name
                        final Integer numOptimistic = numberOfOptimisticUpdates[name]
                        final Integer numPessimistic = numberOfPessimisticUpdates[name]
                        if ((matchedCount - numPessimistic) != numOptimistic) {
                            setFlushMode(FlushModeType.COMMIT)
                            throw new OptimisticLockingException(persistentEntity, null)
                        }
                        keepUpdateVersions(writes, updateWrites, updateVersions)
                        writes.each { WriteModel<?> write -> writtenInstances.add(updateWrites.get(write)?.nativeEntry) }
                    }
                }
            }

            for (Runnable postFlushOperation : postFlushOperations) {
                postFlushOperation.run()
            }
        } finally {
            updateVersions.each { PendingUpdate update, Object version ->
                update.entityAccess.setProperty(update.entity.version.name, version)
            }
            // a detached instance that was not written leaves the session, so that a later save checks it again
            for (Object instance in detachedInstances.keySet()) {
                if (!writtenInstances.contains(instance)) {
                    clear(instance)
                }
            }
            detachedInstances.clear()
            // the inserts that were not confirmed leave their instances as new as they were
            previousVersions.each { PendingInsert insert, Object version ->
                insert.entityAccess.setProperty(insert.entity.version.name, version)
                // and out of the session, where a later save would take them for stored ones
                clear(insert.nativeEntry)
            }
            clearPendingOperations()
            postFlushOperations.clear()
            firstLevelCollectionCache.clear()
            this.writeConcern = currentWriteConcern
        }
    }

    private static void keepVersions(List<WriteModel<?>> written, Map<WriteModel, PendingInsert> insertWrites,
                                     Map<PendingInsert, Object> previousVersions) {
        for (WriteModel<?> write in written) {
            previousVersions.remove(insertWrites.get(write))
        }
    }

    private static void keepUpdateVersions(List<WriteModel<?>> written, Map<WriteModel, PendingUpdate> updateWrites,
                                           Map<PendingUpdate, Object> updateVersions) {
        for (WriteModel<?> write in written) {
            updateVersions.remove(updateWrites.get(write))
        }
    }

    @Override
    void clear() {
        // the marks belong to updates that clearing drops
        detachedInstances.clear()
        super.clear()
    }

    // each detached instance with the collection its row was looked up in
    private final Map<Object, MongoNamespace> detachedInstances = new IdentityHashMap<>()

    /**
     * Marks a detached instance with an assigned id, which is updated by the next flush.
     */
    void markDetached(Object instance, MongoNamespace namespace) {
        detachedInstances.put(instance, namespace)
    }

    @Override
    MongoClient getNativeInterface() {
        return mongoDatastore.mongoClient
    }

    DocumentMappingContext getDocumentMappingContext() {
        return (DocumentMappingContext) getMappingContext()
    }

    protected List<WriteModel<?>> getWriteModelsForEntity(PersistentEntity persistentEntity, Map<PersistentEntity, List<WriteModel<?>>> writeModels) {
        PersistentEntity key = persistentEntity.root ? persistentEntity : persistentEntity.rootEntity
        List<WriteModel<?>> entityWrites = writeModels[key]
        if (entityWrites == null) {
            entityWrites = new ArrayList<WriteModel<?>>()
            writeModels[key] = entityWrites
        }
        return entityWrites
    }

    /**
     * If the entity's id mapping declares {@code storedAs} and it differs from the in-memory
     * native key type, coerce the key so that update/delete filters target BSON values of
     * the correct type (otherwise {@code {_id: "<hex>"}} sent as a BSON String would never
     * match an {@code _id: ObjectId(...)} document on disk, and the write would silently miss,
     * surfacing as a misleading {@link OptimisticLockingException}).
     *
     * <p>Exercised end-to-end by {@code StringIdWithObjectIdStorageSpec}:
     * <ul>
     *   <li>"with storedAs ObjectId, updates persist (no phantom OptimisticLockingException)" — happy path on update filter</li>
     *   <li>"with storedAs ObjectId, update of a non-hex id document lands on the right row" — null-return fallback on update filter</li>
     *   <li>"with storedAs ObjectId, delete of a non-hex id document removes the row" — null-return fallback on delete filter</li>
     *   <li>"with storedAs ObjectId, legacy documents written directly as BSON ObjectId are fully accessible" — update path against legacy BSON ObjectId _id</li>
     * </ul>
     */
    protected Object coerceIdToStoredType(Object nativeKey, PersistentEntity entity) {
        MongoIdCoercion.coerceIdToStoredType(nativeKey, entity)
    }

    @Override
    protected Transaction beginTransactionInternal() {
        return new SessionOnlyTransaction<MongoClient>(getNativeInterface(), this)
    }

    @Override
    protected MongoCodecEntityPersister createPersister(Class cls, MappingContext mappingContext) {
        return mongoCodecEntityPersisterMap[cls]
    }

    @Override
    long deleteAll(QueryableCriteria criteria) {
        final PersistentEntity entity = criteria.getPersistentEntity()
        final Document nativeQuery = buildNativeDocumentQueryFromCriteria(criteria, entity)

        final MongoCollection collection = getCollection(entity)
        final DeleteResult deleteResult = collection.deleteMany((Bson) nativeQuery)
        if (deleteResult.wasAcknowledged()) {
            return deleteResult.deletedCount
        }
        else {
            return 0
        }
    }

    @Override
    long updateAll(QueryableCriteria criteria, Map<String, Object> properties) {
        final PersistentEntity entity = criteria.persistentEntity
        final Document nativeQuery = buildNativeDocumentQueryFromCriteria(criteria, entity)
        final MongoCollection collection = getCollection(entity)
        final updateOptions = new UpdateOptions()
        updateOptions.upsert(false)
        for (Association association in entity.associations) {
            String associationName = association.name
            if (association instanceof ToOne && properties.containsKey(associationName)) {
                def value = properties.get(associationName)
                if (value != null) {
                    properties.put(associationName, association.associatedEntity.reflector.getIdentifier(value))
                }
            }
        }
        final UpdateResult updateResult = collection.updateMany(nativeQuery, new Document(MONGO_SET_OPERATOR, properties), updateOptions)
        if (updateResult.wasAcknowledged()) {
            try {
                return updateResult.modifiedCount
            } catch (UnsupportedOperationException e) {
                // not supported on versions of MongoDB earlier than 2.6
                return -1
            }
        }
        else {
            return 0
        }
    }

    @Override
    Object decode(Class type, Object nativeObject) {
        if (nativeObject instanceof FindIterable) {
            return decode(type, ((FindIterable) nativeObject).first())
        }
        else if (nativeObject instanceof Document) {

            def registry = datastore.getCodecRegistry()
            def codec = registry.get(type)

            def reader = new BsonDocumentReader(new BsonDocumentWrapper(nativeObject, registry.get(Document)))
            return codec.decode(reader, DecoderContext.builder().build())
        }
        return null
    }

    private Document buildNativeDocumentQueryFromCriteria(QueryableCriteria criteria, PersistentEntity entity) {
        def mongoQuery = new MongoQuery(this, entity)
        for (Query.Criterion c in criteria.criteria) {
            mongoQuery.add(c)
        }

        return mongoQuery.mongoQuery
    }
}
