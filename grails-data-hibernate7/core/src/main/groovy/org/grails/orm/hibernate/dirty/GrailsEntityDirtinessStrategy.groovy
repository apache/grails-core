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

import java.util.concurrent.ConcurrentHashMap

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

    // Hibernate creates a strategy for each session factory, so the cache does not outlive the mapping it was read from
    private final Map<Class<?>, PersistentEntity> entitiesByClass = new ConcurrentHashMap<>()

    @Override
    boolean canDirtyCheck(Object entity, EntityPersister persister, Session session) {
        return entity instanceof DirtyCheckable
    }

    @Override
    boolean isDirty(Object entity, EntityPersister persister, Session session) {
        !session.contains(entity) || cast(entity).hasChanged() || DirtyCheckingSupport.areEmbeddedDirty(findPersistentEntity(entity), entity)
    }

    @Override
    void resetDirty(Object entity, EntityPersister persister, Session session) {
        if (canDirtyCheck(entity, persister, session)) {
            cast(entity).trackChanges()
            try {
                PersistentEntity persistentEntity = findPersistentEntity(entity)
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
    void findDirty(Object entity, EntityPersister persister, Session session, DirtyCheckContext dirtyCheckContext) {
        if (!(entity instanceof DirtyCheckable)) return
        dirtyCheckContext.doDirtyChecking(new GormAttributeChecker(entity, getStatus(session, entity), findPersistentEntity(entity)))
    }

    static Status getStatus(Session session, Object entity) {
        SessionImplementor si = (SessionImplementor) session
        EntityEntry entry = si.getPersistenceContext().getEntry(entity)
        return entry != null ? entry.getStatus() : null
    }

    private PersistentEntity findPersistentEntity(Object entity) {
        Class<?> entityClass = Hibernate.getClass(entity)
        PersistentEntity persistentEntity = entitiesByClass.get(entityClass)
        if (persistentEntity == null) {
            persistentEntity = GormEnhancer.findEntity(entityClass)
            if (persistentEntity != null) {
                entitiesByClass.put(entityClass, persistentEntity)
            }
        }
        persistentEntity
    }

    private static DirtyCheckable cast(Object entity) {
        return DirtyCheckable.cast(entity)
    }

    /**
     * Answers which attributes of one entity are dirty. Everything that is the same for each attribute is read once,
     * as Hibernate asks for every attribute of the entity.
     */
    private static final class GormAttributeChecker implements AttributeChecker {

        private final Object entity
        private final DirtyCheckable dirtyCheckable
        private final boolean inSession
        private final boolean managed
        private final PersistentEntity entityWithEmbedded

        GormAttributeChecker(Object entity, Status status, PersistentEntity persistentEntity) {
            this.entity = entity
            this.dirtyCheckable = DirtyCheckable.cast(entity)
            this.inSession = status != null
            this.managed = Status.MANAGED.is(status)
            this.entityWithEmbedded = persistentEntity?.getEmbedded() ? persistentEntity : null
        }

        @Override
        boolean isDirty(AttributeInformation info) {
            // new object not yet in session — always dirty
            if (!inSession) return true
            // deleted/gone/loading — not dirty
            if (!managed) return false
            String name = info.name
            // lastUpdated is refreshed whenever anything changes
            if (GormProperties.LAST_UPDATED.equals(name)) return dirtyCheckable.hasChanged()
            // property-level check
            if (dirtyCheckable.hasChanged(name)) return true
            // embedded component — delegate to the embedded object's dirty tracking
            PersistentProperty prop = entityWithEmbedded?.getPropertyByName(name)
            if (prop instanceof Embedded) {
                Object value = prop.reader.read(entity)
                return value instanceof DirtyCheckable && value.hasChanged()
            }
            false
        }
    }
}
