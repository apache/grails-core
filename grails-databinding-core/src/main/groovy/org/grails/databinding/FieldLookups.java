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
package org.grails.databinding;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Looks up the fields of a class as {@link Class#getDeclaredField(String)} and {@link Class#getField(String)} do,
 * answering {@code null} instead of throwing where there is none of that name, which binding asks for on every bind
 * for each property a class inherits. The names of the fields of each class are read once; a class loaded again is
 * a class of its own, whose names are read anew.
 */
public final class FieldLookups {

    private static final ClassValue<Set<String>> DECLARED_FIELD_NAMES = new ClassValue<>() {
        @Override
        protected Set<String> computeValue(final Class<?> type) {
            return namesOf(type.getDeclaredFields());
        }
    };

    private static final ClassValue<Set<String>> PUBLIC_FIELD_NAMES = new ClassValue<>() {
        @Override
        protected Set<String> computeValue(final Class<?> type) {
            return namesOf(type.getFields());
        }
    };

    private FieldLookups() {
    }

    /**
     * The field of that name the class declares, as {@link Class#getDeclaredField(String)} finds it, or {@code null}.
     */
    public static Field declaredField(final Class<?> type, final String name) {
        if (!DECLARED_FIELD_NAMES.get(type).contains(name)) {
            return null;
        }
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    /**
     * The field of that name the class, or the nearest of its superclasses up to the given one, declares, or
     * {@code null}; the given superclass itself is not searched, and the search ends at the top of the hierarchy.
     */
    public static Field declaredFieldInHierarchy(final Class<?> type, final String name, final Class<?> stopAt) {
        for (Class<?> current = type; current != null && current != stopAt; current = current.getSuperclass()) {
            final Field field = declaredField(current, name);
            if (field != null) {
                return field;
            }
        }
        return null;
    }

    /**
     * The public field of that name, as {@link Class#getField(String)} finds it, or {@code null}.
     */
    public static Field publicField(final Class<?> type, final String name) {
        if (!PUBLIC_FIELD_NAMES.get(type).contains(name)) {
            return null;
        }
        try {
            return type.getField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Set<String> namesOf(final Field[] fields) {
        final Set<String> names = new HashSet<>(fields.length * 2);
        for (Field field : fields) {
            names.add(field.getName());
        }
        return Collections.unmodifiableSet(names);
    }
}
