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

package org.grails.databinding.grouping

import java.lang.reflect.Constructor
import java.lang.reflect.Modifier

import groovy.transform.CompileStatic

/**
 * Not public API. The steps of the decision, and the chain that the binder uses.
 */
@CompileStatic
final class GroupingRules {

    private static final Class<?> GROUPED_MAP = LinkedHashMap

    private GroupingRules() {
    }

    /** @return the chain: a list, collection or map, a valid position, and an element that the map can be given to */
    static GroupingRule standard() {
        collectionOrMap().and(validPosition()).and(elementOfGroupedMap())
    }

    /** A property that holds a collection or a map. An array, and a property of any other type, keep their names. */
    static GroupingRule collectionOrMap() {
        { GroupingDestination destination -> destination.collection || destination.map } as GroupingRule
    }

    /**
     * A list, a set or another collection is indexed by a position, which is a whole number from 0 up to what an {@code int}
     * holds. A map has any text as a key.
     */
    static GroupingRule validPosition() {
        { GroupingDestination destination ->
            if (!destination.collection) {
                return true
            }
            try {
                destination.index ==~ /\d+/ && Integer.parseInt(destination.index) >= 0
            } catch (NumberFormatException ignored) {
                false
            }
        } as GroupingRule
    }

    /**
     * The element of a collection takes the map of its entries when it is not generic, when its type accepts a map, or when
     * it is a bean that is built from one. The element of a map takes it when it is a bean, as the value of a map that the
     * source supplies is built from its entries.
     */
    static GroupingRule elementOfGroupedMap() {
        { GroupingDestination destination ->
            Class<?> element = destination.elementType
            if (element == null) {
                return true
            }
            (destination.collection && element.isAssignableFrom(GROUPED_MAP)) || isBean(element)
        } as GroupingRule
    }

    private static boolean isBean(Class<?> type) {
        if (type.isInterface() || type.isEnum() || type.isArray() || type.isPrimitive() || Modifier.isAbstract(type.modifiers) ||
                Collection.isAssignableFrom(type) || Map.isAssignableFrom(type)) {
            return false
        }
        String name = type.name
        if (name.startsWith('java.') || name.startsWith('javax.') || name.startsWith('jdk.')) {
            return false
        }
        try {
            Constructor<?> constructor = type.getDeclaredConstructor()
            constructor != null
        } catch (NoSuchMethodException ignored) {
            false
        }
    }
}
