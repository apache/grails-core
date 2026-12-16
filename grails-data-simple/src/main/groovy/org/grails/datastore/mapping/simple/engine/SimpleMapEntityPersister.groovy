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
package org.grails.datastore.mapping.simple.engine

import java.util.function.Supplier

import org.springframework.context.ApplicationEventPublisher

import org.apache.grails.data.simple.querytail.SimpleMapQueryTail
import org.apache.grails.data.simple.querytail.SimpleMapStatements
import org.apache.grails.datastore.core.json.JsonValueCodec
import org.grails.datastore.mapping.config.Property
import org.grails.datastore.mapping.core.IdentityGenerationException
import org.grails.datastore.mapping.core.OptimisticLockingException
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.core.SessionImplementor
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.grails.datastore.mapping.engine.AssociationIndexer
import org.grails.datastore.mapping.engine.EntityAccess
import org.grails.datastore.mapping.engine.EntityPersister
import org.grails.datastore.mapping.engine.PropertyValueIndexer
import org.grails.datastore.mapping.keyvalue.engine.AbstractKeyValueEntityPersister
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.ManyToMany
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.datastore.mapping.simple.query.SimpleMapQuery

/**
 * A simple implementation of the {@link org.grails.datastore.mapping.engine.EntityPersister} abstract class that backs onto an in-memory map.
 * Mainly used for mocking and testing scenarios
 *
 * @author Graeme Rocher
 * @since 1.0
 */
class SimpleMapEntityPersister extends AbstractKeyValueEntityPersister<Map, Object> {

    Map<String, Map> datastore
    Map indices
    def lastKey
    String family
    private final SimpleMapDatastore simpleMapDatastore

    SimpleMapEntityPersister(MappingContext context, PersistentEntity entity, Session session,
                             SimpleMapDatastore datastore, ApplicationEventPublisher publisher) {
        super(context, entity, session, publisher)
        this.simpleMapDatastore = datastore
        this.datastore = datastore.backingMap
        this.indices = datastore.indices
        family = getFamily(entity, entity.getMapping())
        final identity = entity.getIdentity()
        def idType = identity?.type
        if (this.datastore[family] == null) this.datastore[family] = [:]

        if (idType == Integer) {
            lastKey = this.datastore[family].size()
        }
        else {
            lastKey = this.datastore[family].size().longValue()
        }
    }

    protected PersistentEntity discriminatePersistentEntity(PersistentEntity persistentEntity, Map nativeEntry) {
        def disc = nativeEntry?.discriminator
        if (disc) {
            def childEntity = getMappingContext().getChildEntityByDiscriminator(persistentEntity.rootEntity, disc)
            if (childEntity) return childEntity
        }
        return persistentEntity
    }

    Query createQuery() {
        return new SimpleMapQuery(session, getPersistentEntity(), this)
    }

    protected void deleteEntry(String family, key, entry) {
        simpleMapDatastore.queryTail?.write({ SimpleMapStatements.delete(persistentEntity, family) } as Supplier<String>)
        datastore[family].remove(key)
        def parent = persistentEntity.parentEntity
        while (parent != null) {
            def f = getFamily(parent, parent.mapping)
            datastore[f].remove(key)
            parent = parent.parentEntity
        }
    }

    @Override
    protected boolean isPropertyIndexed(Property mappedProperty) {
        return true // index all
    }

    PropertyValueIndexer getPropertyIndexer(PersistentProperty property) {
        return new PropertyValueIndexer() {

            String getIndexRoot() {
                return "~${property.owner.rootEntity.name}:${property.name}"
            }

            void deindex(value, primaryKey) {
                def index = getIndexName(value)
                List indexed = indices[index]
                if (indexed) {
                    indexed.removeElement(primaryKey)
                }
            }

            void index(value, primaryKey) {

                def index = getIndexName(value)
                def indexed = indices[index]
                if (indexed == null) {
                    indexed = []
                    indices[index] = indexed
                }
                if (!indexed.contains(primaryKey)) {
                    indexed << primaryKey
                }
            }

            List query(value) {
                query(value, 0, -1)
            }

            List query(value, int offset, int max) {
                def index = getIndexName(value)

                def indexed = indices[index]
                if (!indexed) {
                    return Collections.emptyList()
                }
                return indexed[offset..max]
            }

            String getIndexName(value) {
                return "${indexRoot}:$value"
            }
        }
    }

    AssociationIndexer getAssociationIndexer(Map nativeEntry, Association association) {
        if (association?.associatedEntity == null) {
            return null
        }

        return new AssociationIndexer() {

            private getIndexName(primaryKey) {
                "~${association.owner.name}:${association.name}:$primaryKey"
            }

            @Override
            boolean doesReturnKeys() {
                return true
            }

            @Override
            void preIndex(Object primaryKey, List foreignKeys) {
                // handled by index below.
            }

            void index(primaryKey, List foreignKeys) {
                def indexed = getIndex(primaryKey)

                indexed.addAll(foreignKeys)
                def index = getIndexName(primaryKey)
                indexed = indexed.unique()
                indices[index] = indexed
            }

            private List getIndex(primaryKey) {
                def index = getIndexName(primaryKey)
                def indexed = indices[index]
                if (indexed == null) {
                    indexed = []
                    indices[index] = indexed
                }
                return indexed
            }

            void index(primaryKey, foreignKey) {
                def indexed = getIndex(primaryKey)
                if (!indexed.contains(foreignKey))
                    indexed.add(foreignKey)
            }

            List query(primaryKey) {
                def index = getIndexName(primaryKey)
                def indexed = indices[index]
                if (indexed == null) {
                    return Collections.emptyList()
                }
                return indexed
            }

            PersistentEntity getIndexedEntity() {
                return association.associatedEntity
            }
        }
    }

    @Override
    protected void setManyToMany(PersistentEntity persistentEntity, Object obj, Map nativeEntry, ManyToMany manyToMany, Collection associatedObjects, Map<Association, List<Serializable>> toManyKeys) {

        def identifiers
        if (manyToMany.isOwningSide()) {
            identifiers = session.persist(associatedObjects)
        }
        else {
            identifiers = associatedObjects.collect {
                EntityPersister persister = session.getPersister(it)
                persister.getObjectIdentifier(it)
            }
        }
        toManyKeys.put(manyToMany, identifiers)
    }

    @Override
    protected Collection getManyToManyKeys(PersistentEntity persistentEntity, Object obj, Serializable nativeKey, Map nativeEntry, ManyToMany manyToMany) {
        final indexer = getAssociationIndexer(nativeEntry, manyToMany)
        final primaryKey = getObjectIdentifier(obj)
        indexer.query(primaryKey)
    }

    protected Map createNewEntry(String family) {
        return [:]
    }

    protected getEntryValue(Map nativeEntry, String property) {
        return nativeEntry[property]
    }

    protected void setEntryValue(Map nativeEntry, String key, value) {
        if (mappingContext.isPersistentEntity(value)) {
            EntityPersister persister = session.getPersister(value)
            value = persister.getObjectIdentifier(value)
        }
        nativeEntry[key] = value
    }

    protected void setEmbedded(Map nativeEntry, String key, Map values) {
        nativeEntry[key] = values
    }

    protected Map getEmbedded(Map nativeEntry, String key) {
        nativeEntry[key]
    }

    protected Map retrieveEntry(PersistentEntity persistentEntity, String family, Serializable key) {
        simpleMapDatastore.queryTail?.read({ SimpleMapStatements.lookup(persistentEntity, family) } as Supplier<String>)
        Map entry = datastore[family].get(key)
        if (entry != null) {
            // returning a copy is important here so that updates are applied to the copy and not the original
            return new LinkedHashMap<>(entry)
        }
        return null
    }

    protected generateIdentifier(PersistentEntity persistentEntity, Map id) {
        final isRoot = persistentEntity.root
        final type = isRoot ? persistentEntity.identity.type : persistentEntity.rootEntity.identity.type
        if ((String.isAssignableFrom(type)) || (Number.isAssignableFrom(type))) {
            SimpleMapEntityPersister rootPersister = isRoot ? this :
                    (SimpleMapEntityPersister) session.getPersister(persistentEntity.rootEntity)
            long key = rootPersister.nextKey()
            if (type == String) {
                return Long.toString(key)
            }
            // Stored under the identifier's own type, or get(1) would not find an Integer key
            if (type == Integer) {
                return Integer.valueOf((int) key)
            }
            return Long.valueOf(key)
        }
        else if (UUID.isAssignableFrom(type)) {
            return UUID.randomUUID()
        }
        else {
            try {
                return type.newInstance()
            } catch (e) {
                throw new IdentityGenerationException("Cannot generator identity for entity $persistentEntity with type $type")
            }
        }
    }

    /**
     * The next identifier for this persister's family, from the count the datastore shares between its
     * sessions: counted per session, two sessions open at once gave their inserts the same identifier,
     * and the one flushed last overwrote the other.
     */
    private long nextKey() {
        long key = simpleMapDatastore.nextIdentifier(family)
        if (lastKey instanceof Integer) {
            lastKey = Integer.valueOf((int) key)
        }
        else {
            lastKey = Long.valueOf(key)
        }
        return key
    }

    protected storeEntry(PersistentEntity persistentEntity, EntityAccess entityAccess, storeId, Map nativeEntry) {
        simpleMapDatastore.queryTail?.write({ SimpleMapStatements.insert(family) } as Supplier<String>)
        if (!persistentEntity.root) {
            nativeEntry.discriminator = persistentEntity.discriminator
        }
        datastore[family].put(storeId, nativeEntry)
        indexIdentifier(persistentEntity, storeId)
        updateInheritanceHierarchy(persistentEntity, storeId, nativeEntry)
        return storeId
    }

    protected def indexIdentifier(PersistentEntity persistentEntity, storeId) {
        final indexer = getPropertyIndexer(persistentEntity.identity)
        indexer.index(storeId, storeId)
    }

    private updateInheritanceHierarchy(PersistentEntity persistentEntity, storeId, Map nativeEntry) {
        def parent = persistentEntity.parentEntity
        while (parent != null) {

            def f = getFamily(parent, parent.mapping)
            def parentEntry = datastore[f]
            if (parentEntry == null) {
                parentEntry = [:]
                datastore[f] = parentEntry
            }
            parentEntry.put(storeId, nativeEntry)
            parent = parent.parentEntity
        }
    }

    protected void updateEntry(PersistentEntity persistentEntity, EntityAccess entityAccess, key, Map entry) {
        def family = getFamily(persistentEntity, persistentEntity.getMapping())
        simpleMapDatastore.queryTail?.write({ SimpleMapStatements.update(persistentEntity, family) } as Supplier<String>)
        def existing = datastore[family].get(key)

        if (isVersioned(entityAccess)) {
            if (existing == null) {
                setVersion(entityAccess)
            }
            else {
                def oldVersion = existing.version
                def currentVersion = entityAccess.getProperty('version')
                if (Number.isAssignableFrom(entityAccess.getPropertyType('version'))) {
                    oldVersion = existing.version?.toLong()
                    currentVersion = entityAccess.getProperty('version')?.toLong()
                    if (currentVersion == null && oldVersion == null) {
                        currentVersion = 0L
                        entityAccess.setProperty('version', currentVersion)
                        entry['version'] = currentVersion
                    }
                }
                if (oldVersion != null && currentVersion != null && !oldVersion.equals(currentVersion)) {
                    throw new OptimisticLockingException(persistentEntity, key)
                }
                incrementVersion(entityAccess)
            }
        }

        indexIdentifier(persistentEntity, key)
        if (existing == null) {
            datastore[family].put(key, entry)
        }
        else {
            existing.putAll(entry)
        }
        updateInheritanceHierarchy(persistentEntity, key, entry)
    }

    protected void deleteEntries(String family, List<Object> keys) {
        keys?.each {
            deleteEntry(family, it, null)
        }
    }

    /**
     * Persists an entity; an entry it reads to do so, as one it updates, is part of the write. A property
     * stored as JSON that was changed in place counts as changed, as one set to another value does.
     */
    @Override
    protected Serializable persistEntity(PersistentEntity persistentEntity, Object obj, boolean isInsert) {
        markJsonChangedInPlace(persistentEntity, getProxyFactory().unwrap(obj))
        if (simpleMapDatastore.queryTail == null) {
            return super.persistEntity(persistentEntity, obj, isInsert)
        }
        SimpleMapQueryTail.enter()
        try {
            return super.persistEntity(persistentEntity, obj, isInsert)
        }
        finally {
            SimpleMapQueryTail.exit()
        }
    }

    /**
     * The entry holds the JSON document of a property stored as JSON, as a database column of that type would,
     * so the entry shares no state with the entity that was saved.
     */
    @Override
    protected Object writeJsonEntryValue(PersistentProperty property, Object value) {
        simpleMapDatastore.jsonValueCodec.write(value, JsonValueCodec.typeOf(property))
    }

    /**
     * Each load reads the document of a property stored as JSON again, so the value shares no state with the entry
     * or with another load, and has the types the document gives back.
     */
    @Override
    protected void readJsonEntryValue(EntityAccess entityAccess, PersistentProperty property, Object entryValue) {
        entityAccess.setPropertyNoConversion(property.name, readJson(property, entryValue))
    }

    /**
     * The value an entry holds for a value of a property, which a query compares with the entries: the JSON
     * document for a property stored as JSON, and the value itself for any other.
     *
     * @param property the property
     * @param value the value
     * @return the value as an entry holds it
     * @since 10.0.0
     */
    Object entryValueOf(PersistentProperty property, Object value) {
        isStoredAsJson(property) ? writeJsonEntryValue(property, value) : value
    }

    private Object readJson(PersistentProperty property, Object entryValue) {
        simpleMapDatastore.jsonValueCodec.read((String) entryValue, JsonValueCodec.typeOf(property))
    }

    /**
     * Marks the properties stored as JSON whose value was changed in place since the entity was loaded as changed,
     * with the value that was loaded as their original value: the entity sees only the properties set to another
     * value, and a change in place would not be saved when an explicit save does not mark the whole entity.
     */
    private void markJsonChangedInPlace(PersistentEntity persistentEntity, Object obj) {
        if (!(obj instanceof DirtyCheckable)) {
            return
        }
        List<PersistentProperty> jsonProperties = []
        for (PersistentProperty property : persistentEntity.persistentProperties) {
            if (isStoredAsJson(property)) {
                jsonProperties << property
            }
        }
        if (jsonProperties.isEmpty()) {
            return
        }
        EntityAccess access = createEntityAccess(persistentEntity, obj)
        Serializable id = (Serializable) access.identifier
        Map cachedEntry = id != null ? (Map) ((SessionImplementor) session).getCachedEntry(persistentEntity, id) : null
        if (cachedEntry == null) {
            return
        }
        DirtyCheckable entity = (DirtyCheckable) obj
        List<String> changed = entity.listDirtyPropertyNames()
        for (PersistentProperty property : jsonProperties) {
            if (changed.contains(property.name)) {
                continue
            }
            Object value = access.getProperty(property.name)
            Object loaded = cachedEntry.get(getPropertyKey(property))
            if (writeJsonEntryValue(property, value) != loaded) {
                entity.markDirty(property.name, value, readJson(property, loaded))
            }
        }
    }

    /**
     * @param property the property
     * @return whether its value is stored as one JSON document
     * @since 10.0.0
     */
    boolean isStoredAsJson(PersistentProperty property) {
        Property mappedForm = property?.mapping?.mappedForm
        mappedForm != null && mappedForm.isJson()
    }

    /**
     * Loads an entity from its entry; an association it loads as it does is part of the read that found the entry.
     */
    @Override
    protected void refreshObjectStateFromNativeEntry(PersistentEntity persistentEntity, Object obj, Serializable nativeKey,
                                                     Map nativeEntry, boolean isEmbedded) {
        if (simpleMapDatastore.queryTail == null) {
            super.refreshObjectStateFromNativeEntry(persistentEntity, obj, nativeKey, nativeEntry, isEmbedded)
            return
        }
        SimpleMapQueryTail.enter()
        try {
            super.refreshObjectStateFromNativeEntry(persistentEntity, obj, nativeKey, nativeEntry, isEmbedded)
        }
        finally {
            SimpleMapQueryTail.exit()
        }
    }

    /**
     * Reads entities by their keys together, which query-tail records as one read.
     */
    @Override
    protected List<Object> retrieveAllEntities(PersistentEntity persistentEntity, Iterable<Serializable> keys) {
        SimpleMapQueryTail queryTail = simpleMapDatastore.queryTail
        if (queryTail == null) {
            return super.retrieveAllEntities(persistentEntity, keys)
        }
        queryTail.enterBatch({ SimpleMapStatements.lookupAll(persistentEntity, family) } as Supplier<String>)
        try {
            return super.retrieveAllEntities(persistentEntity, keys)
        }
        finally {
            SimpleMapQueryTail.exit()
        }
    }

    /**
     * Reads entities by their keys together, which query-tail records as one read.
     */
    @Override
    protected List<Object> retrieveAllEntities(PersistentEntity persistentEntity, Serializable[] keys) {
        retrieveAllEntities(persistentEntity, Arrays.asList(keys) as Iterable<Serializable>)
    }
}
