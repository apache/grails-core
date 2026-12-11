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
package org.grails.orm.hibernate.dirty

import java.util.concurrent.ConcurrentHashMap

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.hibernate.CustomEntityDirtinessStrategy
import org.hibernate.Hibernate
import org.hibernate.Session
import org.hibernate.engine.spi.EntityEntry
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.engine.spi.Status
import org.hibernate.persister.entity.EntityPersister
import org.hibernate.type.Type
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.apache.grails.data.hibernate5.core.json.JsonUserType

import org.grails.datastore.gorm.GormEnhancer
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.grails.datastore.mapping.dirty.checking.DirtyCheckingSupport
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.model.types.Embedded

/**
 * A class to customize Hibernate dirtiness based on Grails {@link DirtyCheckable} interface
 *
 * @author James Kleeh
 * @author Graeme Rocher
 *
 * @since 6.0.3
 */
@CompileStatic
class GrailsEntityDirtinessStrategy implements CustomEntityDirtinessStrategy {

    protected static final Logger LOG = LoggerFactory.getLogger(GrailsEntityDirtinessStrategy)

    /**
     * The indexes of the properties of each entity that hold a JSON document, which can change in place
     * without the entity knowing.
     */
    private final Map<EntityPersister, int[]> jsonProperties = new ConcurrentHashMap<>()

    @Override
    boolean canDirtyCheck(Object entity, EntityPersister persister, Session session) {
        return entity instanceof DirtyCheckable
    }

    @Override
    boolean isDirty(Object entity, EntityPersister persister, Session session) {
        !session.contains(entity) || cast(entity).hasChanged() ||
                DirtyCheckingSupport.areEmbeddedDirty(GormEnhancer.findEntity(Hibernate.getClass(entity)), entity) ||
                isJsonDirty(entity, persister, session)
    }

    /**
     * Whether a JSON document the entity holds differs from the one it was loaded with or last written:
     * a value changed in place, a key put in a map or a field of an object set, calls no setter that
     * would mark the entity dirty. An entity reattached by an update has no loaded state to compare
     * with, so its documents are written, as Hibernate writes every property of such an entity.
     */
    private boolean isJsonDirty(Object entity, EntityPersister persister, Session session) {
        int[] indexes = jsonPropertiesOf(persister)
        if (indexes.length == 0) {
            return false
        }
        SessionImplementor sessionImplementor = (SessionImplementor) session
        EntityEntry entry = sessionImplementor.persistenceContext.getEntry(entity)
        Object[] loadedState = entry?.loadedState
        if (loadedState == null) {
            return true
        }
        Type[] types = persister.propertyTypes
        for (int index : indexes) {
            if (types[index].isDirty(loadedState[index], persister.getPropertyValue(entity, index), sessionImplementor)) {
                return true
            }
        }
        false
    }

    private int[] jsonPropertiesOf(EntityPersister persister) {
        jsonProperties.computeIfAbsent(persister) { EntityPersister entityPersister ->
            Type[] types = entityPersister.propertyTypes
            List<Integer> indexes = []
            for (int i = 0; i < types.length; i++) {
                if (JsonUserType.holdsJson(types[i])) {
                    indexes << i
                }
            }
            indexes as int[]
        }
    }

    @Override
    void resetDirty(Object entity, EntityPersister persister, Session session) {
        if (canDirtyCheck(entity, persister, session)) {
            cast(entity).trackChanges()
            try {
                PersistentEntity persistentEntity = GormEnhancer.findEntity(Hibernate.getClass(entity))
                if (persistentEntity != null) {
                    resetDirtyEmbeddedObjects(persistentEntity, entity, persister, session)
                }
            } catch (IllegalStateException e) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug(e.message, e)
                }
            }
        }
    }

    private void resetDirtyEmbeddedObjects(PersistentEntity persistentEntity,
                                           Object entity,
                                           EntityPersister persister,
                                           Session session) {

        if (DirtyCheckingSupport.areEmbeddedDirty(persistentEntity, entity)) {
            final associations = persistentEntity.getEmbedded()
            for (Embedded a in associations) {
                final value = a.reader.read(entity)
                resetDirty(value, persister, session)
            }
        }
    }

    @Override
    void findDirty(Object entity, EntityPersister persister, Session session, CustomEntityDirtinessStrategy.DirtyCheckContext dirtyCheckContext) {
        Status status = getStatus(session, entity)
        if (entity instanceof DirtyCheckable) {
            dirtyCheckContext.doDirtyChecking(
                    new CustomEntityDirtinessStrategy.AttributeChecker() {
                        @Override
                        boolean isDirty(CustomEntityDirtinessStrategy.AttributeInformation attributeInformation) {
                            String propertyName = attributeInformation.name
                            if (status != null) {
                                if (status == Status.MANAGED) {
                                    // perform dirty check
                                    DirtyCheckable dirtyCheckable = cast(entity)
                                    if (GormProperties.LAST_UPDATED == propertyName) {
                                        return dirtyCheckable.hasChanged() || isJsonDirty(entity, persister, session)
                                    }
                                    else {
                                        if (dirtyCheckable.hasChanged(propertyName)) {
                                            return true
                                        }
                                        else {
                                            PersistentEntity gormEntity = GormEnhancer.findEntity(Hibernate.getClass(entity))
                                            PersistentProperty prop = gormEntity.getPropertyByName(attributeInformation.name)
                                            if (prop instanceof Embedded) {
                                                def val = prop.reader.read(entity)
                                                if (val instanceof DirtyCheckable && ((DirtyCheckable) val).hasChanged()) {
                                                    return true
                                                }
                                            }
                                            return isJsonAttributeDirty(entity, attributeInformation, session)
                                        }
                                    }
                                }
                                else {
                                    // either deleted or in a state that cannot be regarded as dirty
                                    return false
                                }
                            }
                            else {
                                // a new object not within the session
                                return true
                            }
                        }
                    }
            )
        }
    }

    /**
     * Whether the JSON document of a property, or of a property of a component, differs from the one it was
     * loaded with or last written. The loaded value comes from the entry of the entity in the persistence
     * context: the one the attribute offers is read from a snapshot of the database that a flush takes only
     * to select before an update.
     */
    private static boolean isJsonAttributeDirty(Object entity, CustomEntityDirtinessStrategy.AttributeInformation attribute, Session session) {
        Type type = attribute.type
        if (!JsonUserType.holdsJson(type)) {
            return false
        }
        SessionImplementor sessionImplementor = (SessionImplementor) session
        Object[] loadedState = sessionImplementor.persistenceContext.getEntry(entity)?.loadedState
        loadedState == null || type.isDirty(loadedState[attribute.attributeIndex], attribute.currentValue, sessionImplementor)
    }

    @CompileDynamic
    Status getStatus(Session session, Object entity) {
        SessionImplementor si = (SessionImplementor) session
        return si.getPersistenceContext().getEntry(entity)?.getStatus()
    }

    private DirtyCheckable cast(Object entity) {
        return DirtyCheckable.cast(entity)
    }
}
