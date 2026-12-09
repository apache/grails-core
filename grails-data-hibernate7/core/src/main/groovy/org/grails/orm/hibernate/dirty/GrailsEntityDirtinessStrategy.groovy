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
import org.hibernate.type.BasicType
import org.hibernate.type.CompositeType
import org.hibernate.type.Type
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

    @Override
    boolean canDirtyCheck(Object entity, EntityPersister persister, Session session) {
        return entity instanceof DirtyCheckable
    }

    @Override
    boolean isDirty(Object entity, EntityPersister persister, Session session) {
        !session.contains(entity) || cast(entity).hasChanged() ||
                DirtyCheckingSupport.areEmbeddedDirty(GormEnhancer.findEntity(Hibernate.getClass(entity)), entity) ||
                isJsonValueChanged(entity, persister, session)
    }

    /**
     * Whether a value stored as JSON differs from the one that was loaded. Such a value is changed in place,
     * as in {@code book.attributes.color = 'red'}, which calls no setter of the entity and so marks nothing.
     */
    private static boolean isJsonValueChanged(Object entity, EntityPersister persister, Session session) {
        if (persister == null) {
            return false
        }
        Type[] types = persister.propertyTypes
        Object[] loadedState = null
        for (int index = 0; index < types.length; index++) {
            if (!holdsJson(types[index])) {
                continue
            }
            if (loadedState == null) {
                loadedState = ((SessionImplementor) session).persistenceContext.getEntry(entity)?.loadedState
                if (loadedState == null) {
                    return false
                }
            }
            if (types[index].isDirty(loadedState[index], persister.getValue(entity, index), (SessionImplementor) session)) {
                return true
            }
        }
        false
    }

    /**
     * Whether a property is stored as JSON, or is a component with such a property, at any depth.
     */
    private static boolean holdsJson(Type type) {
        if (type instanceof BasicType) {
            return ((BasicType) type).jdbcType.isJson()
        }
        if (type instanceof CompositeType) {
            for (Type subtype : ((CompositeType) type).subtypes) {
                if (holdsJson(subtype)) {
                    return true
                }
            }
        }
        false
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
    void findDirty(Object entity, EntityPersister persister, Session session, DirtyCheckContext dirtyCheckContext) {
        if (!(entity instanceof DirtyCheckable)) return
        Status status = getStatus(session, entity)
        DirtyCheckable dirtyCheckable = cast(entity)
        dirtyCheckContext.doDirtyChecking({ AttributeInformation info ->
            // new object not yet in session — always dirty
            if (status == null) return true
            // deleted/gone/loading — not dirty
            if (status != Status.MANAGED) return false
            // lastUpdated is refreshed whenever anything changes
            if (GormProperties.LAST_UPDATED == info.name) return dirtyCheckable.hasChanged()
            // property-level check
            if (dirtyCheckable.hasChanged(info.name)) return true
            // embedded component — delegate to the embedded object's dirty tracking
            PersistentProperty prop = GormEnhancer.findEntity(Hibernate.getClass(entity))?.getPropertyByName(info.name)
            if (prop instanceof Embedded) {
                def val = prop.reader.read(entity)
                if (val instanceof DirtyCheckable && val.hasChanged()) return true
            }
            // a value stored as JSON, or a component that holds one, is changed in place
            if (holdsJson(info.type)) {
                Object[] loadedState = ((SessionImplementor) session).persistenceContext.getEntry(entity)?.loadedState
                return loadedState != null && info.type.isDirty(
                        loadedState[info.attributeIndex], info.currentValue, (SessionImplementor) session)
            }
            return false
        } as AttributeChecker)
    }

    static Status getStatus(Session session, Object entity) {
        SessionImplementor si = (SessionImplementor) session
        EntityEntry entry = si.getPersistenceContext().getEntry(entity)
        return entry != null ? entry.getStatus() : null
    }

    private static DirtyCheckable cast(Object entity) {
        return DirtyCheckable.cast(entity)
    }
}
