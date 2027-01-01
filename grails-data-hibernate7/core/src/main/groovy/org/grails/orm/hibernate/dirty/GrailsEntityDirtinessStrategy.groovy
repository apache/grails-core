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
/*
 * Copyright 2004-2005 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.grails.orm.hibernate.dirty

import groovy.transform.CompileStatic

import org.hibernate.CustomEntityDirtinessStrategy
import org.hibernate.Hibernate
import org.hibernate.Session
import org.hibernate.engine.spi.EntityEntry
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.engine.spi.Status
import org.hibernate.persister.entity.EntityPersister
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.grails.datastore.gorm.GormEnhancer
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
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

    @Override
    boolean canDirtyCheck(Object entity, EntityPersister persister, Session session) {
        if (!(entity instanceof DirtyCheckable)) {
            return false
        }
        if (session instanceof SessionImplementor && getStatus(session, entity) == Status.MANAGED) {
            return isTrackingChanges(entity)
        }
        return true
    }

    @Override
    boolean isDirty(Object entity, EntityPersister persister, Session session) {
        if (!canDirtyCheck(entity, persister, session)) {
            return false
        }
        !session.contains(entity) || cast(entity).hasChanged() || hasDirtyEmbedded(findPersistentEntity(entity), entity)
    }

    @Override
    void resetDirty(Object entity, EntityPersister persister, Session session) {
        if (entity instanceof DirtyCheckable) {
            if (session instanceof SessionImplementor && getStatus(session, entity) == Status.READ_ONLY) {
                return
            }
            cast(entity).trackChanges()
            PersistentEntity persistentEntity = findPersistentEntity(entity)
            if (persistentEntity != null) {
                resetDirtyEmbeddedObjects(persistentEntity, entity, null)
            }
        }
    }

    private static void resetDirtyEmbeddedObjects(PersistentEntity persistentEntity,
                                                  Object entity,
                                                  Set<Object> visited) {
        List<Embedded> associations = persistentEntity.getEmbedded()
        if (associations.isEmpty()) {
            return
        }
        for (Embedded a in associations) {
            Object value = a.reader.read(entity)
            if (value == null) {
                continue
            }
            if (value instanceof DirtyCheckable) {
                DirtyCheckable embeddedCheck = (DirtyCheckable) value
                if (embeddedCheck.hasChanged()) {
                    embeddedCheck.trackChanges()
                }
            }
            PersistentEntity embeddedEntity = a.associatedEntity
            if (embeddedEntity != null && !embeddedEntity.getEmbedded().isEmpty()) {
                if (visited == null) {
                    visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>())
                }
                if (visited.add(value)) {
                    resetDirtyEmbeddedObjects(embeddedEntity, value, visited)
                }
            }
        }
    }

    @Override
    void findDirty(Object entity, EntityPersister persister, Session session, DirtyCheckContext dirtyCheckContext) {
        if (!(entity instanceof DirtyCheckable)) return
        Status status = getStatus(session, entity)
        if (status == Status.MANAGED && !isTrackingChanges(entity)) return
        DirtyCheckable dirtyCheckable = cast(entity)
        PersistentEntity persistentEntity = status == Status.MANAGED ? findPersistentEntity(entity) : null
        dirtyCheckContext.doDirtyChecking({ AttributeInformation info ->
            // new object not yet in session — always dirty
            if (status == null) return true
            // deleted/gone/loading — not dirty
            if (status != Status.MANAGED) return false
            // lastUpdated is refreshed whenever anything changes
            if (GormProperties.LAST_UPDATED == info.name) {
                return dirtyCheckable.hasChanged() || hasDirtyEmbedded(persistentEntity, entity)
            }
            // property-level check
            if (dirtyCheckable.hasChanged(info.name)) return true
            // embedded component — delegate recursively to the embedded object's dirty tracking
            PersistentProperty prop = persistentEntity?.getPropertyByName(info.name)
            if (prop instanceof Embedded) {
                Embedded<?> embeddedProp = (Embedded<?>) prop
                Object val = embeddedProp.reader.read(entity)
                return isEmbeddedValueDirty(embeddedProp.associatedEntity, val, null)
            }
            return false
        } as AttributeChecker)
    }

    private static boolean hasDirtyEmbedded(PersistentEntity persistentEntity, Object entity) {
        if (persistentEntity == null || entity == null) {
            return false
        }
        List<Embedded> associations = persistentEntity.getEmbedded()
        if (associations.isEmpty()) {
            return false
        }
        for (Embedded a in associations) {
            Object value = a.reader.read(entity)
            if (isEmbeddedValueDirty(a.associatedEntity, value, null)) {
                return true
            }
        }
        return false
    }

    private static boolean isEmbeddedValueDirty(PersistentEntity embeddedEntity, Object value, Set<Object> visited) {
        if (value == null) {
            return false
        }
        if (value instanceof DirtyCheckable && ((DirtyCheckable) value).hasChanged()) {
            return true
        }
        if (embeddedEntity == null) {
            return false
        }
        List<Embedded> nested = embeddedEntity.getEmbedded()
        if (nested.isEmpty()) {
            return false
        }
        if (visited == null) {
            visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>())
        }
        if (!visited.add(value)) {
            return false
        }
        for (Embedded a in nested) {
            Object nestedValue = a.reader.read(value)
            if (isEmbeddedValueDirty(a.associatedEntity, nestedValue, visited)) {
                return true
            }
        }
        return false
    }

    static Status getStatus(Session session, Object entity) {
        SessionImplementor si = (SessionImplementor) session
        EntityEntry entry = si.getPersistenceContext().getEntry(entity)
        return entry != null ? entry.getStatus() : null
    }

    private static PersistentEntity findPersistentEntity(Object entity) {
        try {
            return GormEnhancer.findEntity(Hibernate.getClass(entity))
        } catch (IllegalStateException e) {
            if (LOG.isDebugEnabled()) {
                LOG.debug(e.message, e)
            }
            return null
        }
    }

    private static boolean isTrackingChanges(Object entity) {
        PersistentEntity persistentEntity = findPersistentEntity(entity)
        if (persistentEntity == null) {
            return true
        }
        Object unwrapped = Hibernate.isInitialized(entity) ? Hibernate.unproxy(entity) : entity
        return persistentEntity.reflector.getDirtyCheckingState(unwrapped) != null
    }

    private static DirtyCheckable cast(Object entity) {
        return DirtyCheckable.cast(entity)
    }
}
