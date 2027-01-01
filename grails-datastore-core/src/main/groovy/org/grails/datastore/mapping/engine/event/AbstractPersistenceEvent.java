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
package org.grails.datastore.mapping.engine.event;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import org.springframework.context.ApplicationEvent;

import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.engine.EntityAccess;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;

/**
 * @author Burt Beckwith
 */
@SuppressWarnings("serial")
public abstract class AbstractPersistenceEvent extends ApplicationEvent {

    // The value computed for this class before it was declared, which events written by earlier releases carry
    private static final long serialVersionUID = 299172175376368427L;

    public static final String ONLOAD_EVENT = "onLoad";
    public static final String ONLOAD_SAVE = "onSave";
    public static final String BEFORE_LOAD_EVENT = "beforeLoad";
    public static final String BEFORE_INSERT_EVENT = "beforeInsert";
    public static final String AFTER_INSERT_EVENT = "afterInsert";
    public static final String BEFORE_UPDATE_EVENT = "beforeUpdate";
    public static final String AFTER_UPDATE_EVENT = "afterUpdate";
    public static final String BEFORE_DELETE_EVENT = "beforeDelete";
    public static final String AFTER_DELETE_EVENT = "afterDelete";
    public static final String AFTER_LOAD_EVENT = "afterLoad";

    private final PersistentEntity entity;
    private final Object entityObject;
    // Not serializable, and like the source not there after deserialization
    private final transient MappingContext mappingContext;
    private volatile EntityAccess entityAccess;
    private boolean cancelled;
    private List<String> excludedListenerNames;
    private Serializable nativeEvent;

    protected AbstractPersistenceEvent(final Datastore source, final PersistentEntity entity,
            final EntityAccess entityAccess) {
        this((Object) source, entity, entityAccess);
    }

    protected AbstractPersistenceEvent(final Object source, final PersistentEntity entity,
                                       final EntityAccess entityAccess) {
        super(source);
        this.entity = entity;
        this.mappingContext = null;
        this.entityAccess = entityAccess;
        if (entityAccess != null) {
            this.entityObject = entityAccess.getEntity();
        }
        else {
            this.entityObject = null;
        }
    }

    protected AbstractPersistenceEvent(final Object source, final PersistentEntity entity) {
        this(source, entity, null);
    }

    protected AbstractPersistenceEvent(final Datastore source, final Object entity) {
        super(source);
        mappingContext = source.getMappingContext();
        entityObject = mappingContext.getProxyHandler().unwrap(entity);
        this.entity = mappingContext.getPersistentEntity(entityObject.getClass().getName());
    }

    public Object getEntityObject() {
        return entityObject;
    }

    public PersistentEntity getEntity() {
        return entity;
    }

    public EntityAccess getEntityAccess() {
        EntityAccess access = this.entityAccess;
        // Created on first use for an event built from an entity instance, as no listener of an event published for
        // every loaded entity may ask for it. Only such an event has a mapping context.
        if (access == null && mappingContext != null && entity != null) {
            synchronized (this) {
                access = this.entityAccess;
                if (access == null) {
                    access = mappingContext.createEntityAccess(entity, entityObject);
                    this.entityAccess = access;
                }
            }
        }
        return access;
    }

    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public void addExcludedListenerName(final String name) {
        if (excludedListenerNames == null) {
            excludedListenerNames = new ArrayList<>();
        }
        excludedListenerNames.add(name);
    }

    public boolean isListenerExcluded(final String name) {
        return excludedListenerNames != null && excludedListenerNames.contains(name);
    }

    public void setNativeEvent(final Serializable nativeEvent) {
        this.nativeEvent = nativeEvent;
    }

    public Serializable getNativeEvent() {
        return nativeEvent;
    }

    public abstract EventType getEventType();

    /**
     * Creates the entity access first, as it cannot be created any more once the event is read back.
     * The excluded listener names are written as a list even if there are none, as earlier releases do not expect null.
     */
    private void writeObject(ObjectOutputStream out) throws IOException {
        getEntityAccess();
        if (excludedListenerNames == null) {
            excludedListenerNames = new ArrayList<>();
        }
        out.defaultWriteObject();
    }
}
