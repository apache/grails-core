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
 * Not public API. The names of a source that belong to one element, such as {@code columns[0][data]} and
 * {@code columns[0][name]} for the element {@code columns[0]}: the entries it is given, and the names they came from.
 */
@CompileStatic
final class GroupedElement {

    /** The key of the element in a source, with an unquoted last index, such as {@code columns[0]}. */
    final String key

    private final Map<String, Object> entries = [:]

    private final Map<String, Object> names = [:]

    GroupedElement(String key) {
        this.key = key
    }

    void add(MultipleIndexerName parsed, String name, Object value) {
        entries[parsed.entry] = value
        names[name] = value
    }

    /**
     * Puts the element in the source that is being grouped. A map that the source supplies for the element, under either
     * spelling of its index ({@code cells['a']} or {@code cells[a]}), is extended by the entries, which win over its keys. When
     * the source supplies the element as anything else, null included, the names stay as they were.
     *
     * @param grouped the source that is being grouped
     * @param supplied the keys of the source that spell this element, in the order of the source
     */
    void putInto(Map<String, Object> grouped, List<String> supplied) {
        if (supplied.any { !(grouped[it] instanceof Map) }) {
            grouped << names
        } else {
            Map<String, Object> merged = [:]
            supplied.each { merged << (grouped.remove(it) as Map) }
            grouped[key] = merged << entries
        }
    }
}
