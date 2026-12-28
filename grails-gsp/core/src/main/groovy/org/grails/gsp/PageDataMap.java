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
package org.grails.gsp;

import java.util.AbstractMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Small, insertion-ordered map for generated tag arguments and page bindings.
 * Most renders only put and look up a few names. Switch permanently to a
 * LinkedHashMap on overflow or when a caller needs a live collection view.
 */
final class PageDataMap extends AbstractMap<Object, Object> {
    private Object[] pairs;
    private int used;
    private Map<Object, Object> expanded;

    PageDataMap(int capacity) {
        pairs = new Object[capacity * 2];
    }

    private int find(Object key) {
        for (int i = 0; i < used; i += 2) {
            if (Objects.equals(key, pairs[i])) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int size() {
        return expanded == null ? used / 2 : expanded.size();
    }

    @Override
    public boolean containsKey(Object key) {
        return expanded == null ? find(key) >= 0 : expanded.containsKey(key);
    }

    @Override
    public Object get(Object key) {
        if (expanded != null) {
            return expanded.get(key);
        }
        int index = find(key);
        return index < 0 ? null : pairs[index + 1];
    }

    @Override
    public Object put(Object key, Object value) {
        if (expanded != null) {
            return expanded.put(key, value);
        }
        int index = find(key);
        if (index >= 0) {
            Object old = pairs[index + 1];
            pairs[index + 1] = value;
            return old;
        }
        if (used == pairs.length) {
            return expand().put(key, value);
        }
        pairs[used++] = key;
        pairs[used++] = value;
        return null;
    }

    @Override
    public Set<Entry<Object, Object>> entrySet() {
        return expand().entrySet();
    }

    private Map<Object, Object> expand() {
        if (expanded == null) {
            expanded = new LinkedHashMap<>();
            for (int i = 0; i < used; i += 2) {
                expanded.put(pairs[i], pairs[i + 1]);
            }
            pairs = null;
        }
        return expanded;
    }
}
