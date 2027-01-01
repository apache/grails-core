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
package org.grails.datastore.mapping.dirty.checking;

import java.io.Serializable;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The changes of a tracked instance, by property name. Every loaded entity gets one and most entities never change, so
 * the map that holds the changes is only created when it is needed.
 *
 * @since 10.0
 */
final class LazyDirtyCheckMap implements Map<String, Object>, Serializable {

    private static final long serialVersionUID = 1L;

    private Map<String, Object> changes;

    @Override
    public int size() {
        return changes == null ? 0 : changes.size();
    }

    @Override
    public boolean isEmpty() {
        return changes == null || changes.isEmpty();
    }

    @Override
    public boolean containsKey(Object key) {
        return changes != null && changes.containsKey(key);
    }

    @Override
    public boolean containsValue(Object value) {
        return changes != null && changes.containsValue(value);
    }

    @Override
    public Object get(Object key) {
        return changes == null ? null : changes.get(key);
    }

    @Override
    public Object put(String key, Object value) {
        return changes().put(key, value);
    }

    @Override
    public Object remove(Object key) {
        return changes == null ? null : changes.remove(key);
    }

    @Override
    public void putAll(Map<? extends String, ?> map) {
        changes().putAll(map);
    }

    @Override
    public void clear() {
        if (changes != null) {
            changes.clear();
        }
    }

    // The views have to show later changes, so they need the map they are views of

    @Override
    public Set<String> keySet() {
        return changes().keySet();
    }

    @Override
    public Collection<Object> values() {
        return changes().values();
    }

    @Override
    public Set<Map.Entry<String, Object>> entrySet() {
        return changes().entrySet();
    }

    @Override
    public boolean equals(Object other) {
        return other == this || current().equals(other);
    }

    @Override
    public int hashCode() {
        return current().hashCode();
    }

    @Override
    public String toString() {
        return current().toString();
    }

    private Map<String, Object> changes() {
        if (changes == null) {
            changes = new LinkedHashMap<>();
        }
        return changes;
    }

    private Map<String, Object> current() {
        return changes == null ? Collections.emptyMap() : changes;
    }
}
