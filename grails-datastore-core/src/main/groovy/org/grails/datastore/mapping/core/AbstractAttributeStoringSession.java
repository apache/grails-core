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

package org.grails.datastore.mapping.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import org.grails.datastore.mapping.transactions.SessionHolder;

public abstract class AbstractAttributeStoringSession implements Session {

    protected Map<Integer, Map<String, Object>> attributes;
    protected Map<String, Object> sessionPropertyMap;
    private boolean connected = true;

    public void setAttribute(Object entity, String attributeName, Object value) {
        if (entity == null || attributeName == null) {
            return;
        }
        int id = System.identityHashCode(entity);
        if (value == null) {
            Map<String, Object> attrs = attributes == null ? null : attributes.get(id);
            if (attrs != null) {
                attrs.remove(attributeName);
            }
            return;
        }
        if (attributes == null) {
            attributes = new ConcurrentHashMap<>();
        }
        attributes.computeIfAbsent(id, key -> new ConcurrentHashMap<>(2)).put(attributeName, value);
    }

    void clearAttributes() {
        if (attributes != null) {
            attributes.clear();
        }
    }

    public Object getAttribute(Object entity, String attributeName) {
        if (entity == null || attributes == null) {
            return null;
        }

        final Map<String, Object> attrs = attributes.get(System.identityHashCode(entity));
        if (attrs == null || attributeName == null) {
            return null;
        }

        return attrs.get(attributeName);
    }

    protected void removeAttributesForEntity(Object entity) {
        if (entity == null || attributes == null) {
            return;
        }
        attributes.remove(System.identityHashCode(entity));
    }

    /**
     * Set a property on this session. Note that properties are not cleared out when a session is cleared.
     *
     * @param property The property name.
     * @param value    The property value.
     */
    @Override
    public Object setSessionProperty(String property, Object value) {
        if (sessionPropertyMap == null) {
            sessionPropertyMap = new ConcurrentHashMap<>(2);
        }
        return sessionPropertyMap.put(property, value);
    }

    /**
     * Get the value of a property of the session.
     *
     * @param property The name of the property.
     * @return The value.
     */
    @Override
    public Object getSessionProperty(String property) {
        return sessionPropertyMap == null ? null : sessionPropertyMap.get(property);
    }

    /**
     * Clear a property in a session.
     *
     * @param property The property name.
     * @return The property value, if there was one (or null).
     */
    @Override
    public Object clearSessionProperty(String property) {
        return sessionPropertyMap == null ? null : sessionPropertyMap.remove(property);
    }

    /**
     * Performs clear up. Subclasses should always call into this super
     * implementation.
     */
    public void disconnect() {
        connected = false;
        try {
            clear();
            clearAttributes();
        }
        finally {
            SessionHolder sessionHolder = (SessionHolder) TransactionSynchronizationManager.getResource(getDatastore());
            if (sessionHolder != null) {
                sessionHolder.removeSession(this);
                if (sessionHolder.isEmpty()) {
                    try {
                        TransactionSynchronizationManager.unbindResource(getDatastore());
                    } catch (IllegalStateException e) {
                        // ignore session disconnected by a another thread
                    }
                }
            }
        }
    }

    public boolean isConnected() {
        return connected;
    }
}
