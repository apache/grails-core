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

import groovy.transform.CompileStatic

/**
 * Not public API. What a name with two indexers would bind into: the type of the property that its first indexer belongs
 * to, the type of the elements it holds when the binder can tell, the first index, and the entry.
 */
@CompileStatic
final class GroupingDestination {

    /** The type of the property, or {@code null} when it has none. */
    final Class<?> containerType

    /** The type of the elements, or {@code null} when the property is not generic. */
    final Class<?> elementType

    /** The first index, without spaces or quotes. */
    final String index

    /** What the element is given, such as {@code data}, or {@code data.name}. */
    final String entry

    GroupingDestination(Class<?> containerType, Class<?> elementType, String index, String entry) {
        this.containerType = containerType
        this.elementType = elementType
        this.index = index
        this.entry = entry
    }

    boolean isList() {
        containerType != null && List.isAssignableFrom(containerType)
    }
}
