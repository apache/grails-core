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

import java.lang.reflect.Modifier

import groovy.transform.CompileStatic

/**
 * Not public API. The steps of the decision, and the chain that the binder uses.
 */
@CompileStatic
final class GroupingRules {

    private static final List<String> VALUE_TYPE_PACKAGES = ['java.', 'javax.', 'jdk.']

    private GroupingRules() {
    }

    /** @return the chain: a list, a valid position, an element that takes the map, and an entry that the element knows */
    static GroupingRule standard() {
        list().and(validPosition()).and(elementOfGroupedMap()).and(knownEntry())
    }

    /**
     * A property that holds a list. An array, a set, a map, and a property of any other type keep their names: a list is
     * indexed by a position, and the binder writes the element into the list at that position.
     */
    static GroupingRule list() {
        { GroupingDestination destination -> destination.list } as GroupingRule
    }

    /** A position is a whole number from 0 up to what an {@code int} holds. */
    static GroupingRule validPosition() {
        { GroupingDestination destination -> destination.index ==~ /\d+/ && destination.index.isInteger() } as GroupingRule
    }

    /**
     * The element of a list takes the map of its entries when the list is not generic, when its type accepts a map, or when
     * it is a public bean with a public constructor without arguments, which the binder builds and binds the entries into.
     */
    static GroupingRule elementOfGroupedMap() {
        { GroupingDestination destination -> takesMap(destination.elementType) || isBean(destination.elementType) } as GroupingRule
    }

    /**
     * An entry has a name. When the element is a bean, the name is a property of it: an entry that no property takes would
     * add an element that nothing is bound into.
     */
    static GroupingRule knownEntry() {
        { GroupingDestination destination ->
            String name = destination.entry.split(/[.\[]/, 2)[0]
            name && (takesMap(destination.elementType) || GroovySystem.metaClassRegistry.getMetaClass(destination.elementType).getMetaProperty(name))
        } as GroupingRule
    }

    private static boolean takesMap(Class type) {
        type == null || type.isAssignableFrom(LinkedHashMap)
    }

    private static boolean isBean(Class type) {
        !(type.interface || type.enum || type.array || type.primitive || Modifier.isAbstract(type.modifiers) || !Modifier.isPublic(type.modifiers) ||
                Collection.isAssignableFrom(type) || Map.isAssignableFrom(type) || VALUE_TYPE_PACKAGES.any { type.name.startsWith(it) }) &&
                type.constructors.any { it.parameterCount == 0 }
    }
}
