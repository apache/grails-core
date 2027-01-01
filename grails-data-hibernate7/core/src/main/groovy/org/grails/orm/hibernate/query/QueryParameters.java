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
package org.grails.orm.hibernate.query;

import java.lang.reflect.Array;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;
import java.util.function.BiConsumer;

import groovy.lang.GString;

import jakarta.annotation.Nullable;

/**
 * Immutable value object holding resolved query parameters (both named and positional)
 * and providing expansion of {@link GString} queries and value conversion.
 *
 * @since 8.0.1
 */
public record QueryParameters(
        Map<String, Object> namedParams,
        List<Object> positionalParams) {

    private static final Class<?> SINGLETON_MAP_CLASS = Collections.singletonMap("", null).getClass();
    private static final Class<?> SINGLETON_LIST_CLASS = Collections.singletonList(null).getClass();
    private static final QueryParameters EMPTY = new QueryParameters(Collections.emptyMap(), Collections.emptyList());

    public record Expanded(String query, QueryParameters parameters) {}

    public QueryParameters {
        if (namedParams == null || namedParams.isEmpty()) {
            namedParams = Collections.emptyMap();
        } else if (namedParams.getClass() != SINGLETON_MAP_CLASS && !(namedParams instanceof OwnedUnmodifiableMap)) {
            namedParams = Collections.unmodifiableMap(new HashMap<>(namedParams));
        }

        if (positionalParams == null || positionalParams.isEmpty()) {
            positionalParams = Collections.emptyList();
        } else if (positionalParams.getClass() != SINGLETON_LIST_CLASS && !(positionalParams instanceof OwnedUnmodifiableList)) {
            positionalParams = Collections.unmodifiableList(new ArrayList<>(positionalParams));
        }
    }

    public static QueryParameters of(Map<String, Object> named, Collection<Object> positional) {
        boolean hasNamed = named != null && !named.isEmpty();
        boolean hasPositional = positional != null && !positional.isEmpty();
        if (!hasNamed && !hasPositional) {
            return EMPTY;
        }
        Map<String, Object> namedCopy = hasNamed ? copyAndConvertNamed(named) : Collections.emptyMap();
        List<Object> positionalCopy = hasPositional ? copyAndConvertPositional(positional) : Collections.emptyList();
        return new QueryParameters(namedCopy, positionalCopy);
    }

    static QueryParameters ofOwned(Map<String, Object> ownedNamed, List<Object> positional) {
        Map<String, Object> wrappedNamed;
        if (ownedNamed == null || ownedNamed.isEmpty()) {
            wrappedNamed = Collections.emptyMap();
        } else if (ownedNamed.getClass() == SINGLETON_MAP_CLASS || ownedNamed instanceof OwnedUnmodifiableMap) {
            wrappedNamed = ownedNamed;
        } else {
            wrappedNamed = new OwnedUnmodifiableMap(ownedNamed);
        }
        return new QueryParameters(wrappedNamed, positional);
    }

    public static QueryParameters empty() {
        return EMPTY;
    }

    public Map<String, Object> named() {
        return namedParams;
    }

    public List<Object> positional() {
        return positionalParams;
    }

    public boolean hasNamed() {
        return !namedParams.isEmpty();
    }

    public boolean hasPositional() {
        return !positionalParams.isEmpty();
    }

    public boolean isEmpty() {
        return namedParams.isEmpty() && positionalParams.isEmpty();
    }

    boolean hasMultiValuedNamed() {
        if (namedParams.isEmpty()) {
            return false;
        }
        if (namedParams instanceof OwnedUnmodifiableMap owned) {
            for (Object value : owned.delegate.values()) {
                if (value instanceof Collection<?> || value instanceof Object[]) {
                    return true;
                }
            }
            return false;
        }
        for (Object value : namedParams.values()) {
            if (value instanceof Collection<?> || value instanceof Object[]) {
                return true;
            }
        }
        return false;
    }

    /**
     * Expands any {@link GString} expressions in the query into bound parameters and converts all
     * parameter values.
     */
    public static Expanded expand(
            CharSequence queryCharseq,
            Map<String, Object> namedParams,
            Collection<Object> positionalParams,
            boolean isNative) {

        if (!(queryCharseq instanceof GString)) {
            String raw = queryCharseq instanceof String s ?
                    s :
                    (queryCharseq != null ? queryCharseq.toString() : "");
            String resolved = normalizeMultiLineQueryString(raw);
            return new Expanded(resolved, of(namedParams, positionalParams));
        }

        boolean hasPositional = positionalParams != null && !positionalParams.isEmpty();
        if (!hasPositional) {
            Map<String, Object> namedCopy = namedParams != null && !namedParams.isEmpty() ?
                    new HashMap<>(namedParams) :
                    new HashMap<>(4);
            String resolved = resolveHql(queryCharseq, namedCopy);
            namedCopy.replaceAll((k, v) -> convertValue(v));
            Map<String, Object> finalNamed = namedCopy.isEmpty() ?
                    Collections.emptyMap() :
                    new OwnedUnmodifiableMap(namedCopy);
            return new Expanded(resolved, new QueryParameters(finalNamed, Collections.emptyList()));
        }

        List<Object> positionalCopy = new ArrayList<>(positionalParams);
        String resolved = resolveHql(queryCharseq, isNative, positionalCopy);
        positionalCopy.replaceAll(QueryParameters::convertValue);
        Map<String, Object> finalNamed = namedParams != null && !namedParams.isEmpty() ?
                copyAndConvertNamed(namedParams) :
                Collections.emptyMap();
        return new Expanded(resolved, new QueryParameters(finalNamed, new OwnedUnmodifiableList(positionalCopy)));
    }

    private static Map<String, Object> copyAndConvertNamed(Map<String, Object> named) {
        if (named.size() == 1) {
            Map.Entry<String, Object> entry = named.entrySet().iterator().next();
            return Collections.singletonMap(entry.getKey(), convertValue(entry.getValue()));
        }
        Map<String, Object> copy = HashMap.newHashMap(named.size());
        for (Map.Entry<String, Object> entry : named.entrySet()) {
            copy.put(entry.getKey(), convertValue(entry.getValue()));
        }
        return new OwnedUnmodifiableMap(copy);
    }

    private static List<Object> copyAndConvertPositional(Collection<Object> positional) {
        if (positional.size() == 1) {
            Object single = positional instanceof List<Object> list ? list.get(0) : positional.iterator().next();
            return Collections.singletonList(convertValue(single));
        }
        List<Object> copy = new ArrayList<>(positional.size());
        for (Object item : positional) {
            copy.add(convertValue(item));
        }
        return new OwnedUnmodifiableList(copy);
    }

    static @Nullable String resolveHql(CharSequence queryCharseq, Map<String, Object> namedParams) {
        String raw = queryCharseq instanceof GString gstr ?
                buildNamedParameterQueryFromGString(gstr, namedParams) :
                queryCharseq != null ? queryCharseq.toString() : "";
        return normalizeMultiLineQueryString(raw);
    }

    static @Nullable String resolveHql(
            CharSequence queryCharseq, boolean isNative, Collection<Object> positionalParams) {
        String raw = queryCharseq instanceof GString gstr ?
                buildPositionalParameterQueryFromGString(gstr, positionalParams, isNative) :
                queryCharseq != null ? queryCharseq.toString() : "";
        return normalizeMultiLineQueryString(raw);
    }

    static String normalizeMultiLineQueryString(String query) {
        if (query == null || query.indexOf('\n') == -1) {
            return query;
        }
        return query.trim().replace("\n", " ");
    }

    private static String buildNamedParameterQueryFromGString(GString query, Map<String, Object> params) {
        StringBuilder sql = new StringBuilder();
        Object[] values = query.getValues();
        String[] strings = query.getStrings();
        for (int i = 0; i < strings.length; i++) {
            sql.append(strings[i]);
            if (i < values.length) {
                if (!sql.isEmpty() && !Character.isWhitespace(sql.charAt(sql.length() - 1))) {
                    sql.append(' ');
                }
                String name = "p" + i;
                sql.append(':').append(name);
                params.put(name, values[i]);
            }
        }
        return sql.toString();
    }

    private static String buildPositionalParameterQueryFromGString(
            GString query, Collection<Object> positionalParams, boolean isNative) {
        StringBuilder sql = new StringBuilder();
        Object[] values = query.getValues();
        String[] strings = query.getStrings();
        for (int i = 0; i < strings.length; i++) {
            sql.append(strings[i]);
            if (i < values.length) {
                if (!sql.isEmpty() && !Character.isWhitespace(sql.charAt(sql.length() - 1))) {
                    sql.append(' ');
                }
                if (isNative) {
                    sql.append('?');
                } else {
                    sql.append('?').append(positionalParams.size() + 1);
                }
                Object value = values[i];
                positionalParams.add(value);
            }
        }
        return sql.toString();
    }

    public static Object convertValue(Object value) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof CharSequence) {
            return value.toString();
        }
        if (value instanceof Collection<?> coll) {
            if (coll.isEmpty()) {
                return coll;
            }
            if (coll instanceof List<?> list) {
                int size = list.size();
                List<Object> converted = null;
                for (int i = 0; i < size; i++) {
                    Object elem = list.get(i);
                    Object conv = convertValue(elem);
                    if (converted == null && conv != elem) {
                        converted = new ArrayList<>(size);
                        for (int j = 0; j < i; j++) {
                            converted.add(list.get(j));
                        }
                    }
                    if (converted != null) {
                        converted.add(conv);
                    }
                }
                return converted != null ? converted : coll;
            }
            List<Object> converted = null;
            int index = 0;
            for (Object elem : coll) {
                Object conv = convertValue(elem);
                if (converted == null && conv != elem) {
                    converted = new ArrayList<>(coll.size());
                    int j = 0;
                    for (Object prev : coll) {
                        if (j++ == index) {
                            break;
                        }
                        converted.add(prev);
                    }
                }
                if (converted != null) {
                    converted.add(conv);
                }
                index++;
            }
            return converted != null ? converted : coll;
        }
        if (value.getClass().isArray()) {
            Class<?> componentType = value.getClass().getComponentType();
            if (componentType.isPrimitive() || componentType == String.class) {
                return value;
            }
            Object[] arr = (Object[]) value;
            boolean narrowToString = CharSequence.class.isAssignableFrom(componentType);
            Class<?> targetComponent = narrowToString ? String.class : componentType;
            Object[] converted = narrowToString ? (Object[]) Array.newInstance(targetComponent, arr.length) : null;
            for (int i = 0; i < arr.length; i++) {
                Object elem = arr[i];
                Object conv = convertValue(elem);
                if (converted == null && conv != elem) {
                    converted = (Object[]) Array.newInstance(targetComponent, arr.length);
                    System.arraycopy(arr, 0, converted, 0, i);
                }
                if (converted != null) {
                    converted[i] = conv;
                }
            }
            return converted != null ? converted : value;
        }
        return value;
    }

    private static final class OwnedUnmodifiableMap extends AbstractMap<String, Object> {

        private final Map<String, Object> delegate;
        private transient Set<Entry<String, Object>> entrySetView;

        OwnedUnmodifiableMap(Map<String, Object> owned) {
            this.delegate = owned;
        }

        @Override
        public int size() {
            return delegate.size();
        }

        @Override
        public boolean isEmpty() {
            return delegate.isEmpty();
        }

        @Override
        public boolean containsKey(Object key) {
            return delegate.containsKey(key);
        }

        @Override
        public boolean containsValue(Object value) {
            return delegate.containsValue(value);
        }

        @Override
        public Object get(Object key) {
            return delegate.get(key);
        }

        @Override
        public Set<Entry<String, Object>> entrySet() {
            if (entrySetView == null) {
                entrySetView = Collections.unmodifiableMap(delegate).entrySet();
            }
            return entrySetView;
        }

        @Override
        public void forEach(BiConsumer<? super String, ? super Object> action) {
            delegate.forEach(action);
        }
    }

    private static final class OwnedUnmodifiableList extends AbstractList<Object> implements RandomAccess {

        private final List<Object> delegate;

        OwnedUnmodifiableList(List<Object> owned) {
            this.delegate = owned;
        }

        @Override
        public Object get(int index) {
            return delegate.get(index);
        }

        @Override
        public int size() {
            return delegate.size();
        }
    }
}
