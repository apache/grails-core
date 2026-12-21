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

import java.util.function.Function

import groovy.transform.CompileStatic

/**
 * Not public API. Puts the names that have more than one indexer under their first indexer, as a map: {@code columns[0][data]}
 * binds as {@code columns[0]} given {@code [data: ...]}, the way an element that the source supplies as a map binds. An
 * element that the source supplies as a map, under either spelling of its index ({@code cells['a']} or {@code cells[a]}), is
 * extended and not replaced. An element that the source supplies as anything else keeps its names as they are, and so does a
 * name that the rule refuses.
 */
@CompileStatic
final class MultipleIndexerGrouper {

    private final GroupingRule rule

    private final Function<MultipleIndexerName, GroupingDestination> destinations

    /**
     * @param rule decides which destinations take the grouped entries
     * @param destinations tells what the first indexer of a name belongs to
     */
    MultipleIndexerGrouper(GroupingRule rule, Function<MultipleIndexerName, GroupingDestination> destinations) {
        this.rule = rule
        this.destinations = destinations
    }

    /**
     * @param names the names of the source, in order
     * @param prefix the filter and a dot, or an empty text
     * @param valueOf the value of a name
     * @return the grouped names and values, or {@code null} when no name has more than one indexer
     */
    Map<String, Object> group(Collection<String> names, String prefix, Function<String, Object> valueOf) {
        if (!MultipleIndexerName.hasMultipleIndexers(names, prefix)) {
            return null
        }
        Map<String, Object> grouped = new LinkedHashMap<String, Object>()
        Map<String, Map<String, Object>> entriesOf = new LinkedHashMap<String, Map<String, Object>>()
        Map<String, Map<String, Object>> namesOf = new LinkedHashMap<String, Map<String, Object>>()
        for (String name in names) {
            MultipleIndexerName parsed = MultipleIndexerName.parse(name, prefix)
            if (parsed != null && accepted(parsed)) {
                Object value = valueOf.apply(name)
                entriesOf.computeIfAbsent(parsed.element) { new LinkedHashMap<String, Object>() }.put(parsed.entry, value)
                namesOf.computeIfAbsent(parsed.element) { new LinkedHashMap<String, Object>() }.put(name, value)
            } else {
                grouped.put(name, valueOf.apply(name))
            }
        }
        entriesOf.each { String element, Map<String, Object> entries ->
            List<String> supplied = new ArrayList<String>(grouped.keySet().findAll { String key -> MultipleIndexerName.unquotedLastIndex(key) == element })
            if (supplied.any { String key -> grouped.get(key) != null && !(grouped.get(key) instanceof Map) }) {
                grouped.putAll(namesOf.get(element))
                return
            }
            Map<String, Object> merged = new LinkedHashMap<String, Object>()
            supplied.each { String key ->
                Object value = grouped.remove(key)
                if (value instanceof Map) {
                    merged.putAll((Map) value)
                }
            }
            merged.putAll(entries)
            grouped.put(element, merged)
        }
        grouped
    }

    private boolean accepted(MultipleIndexerName name) {
        GroupingDestination destination = destinations.apply(name)
        destination != null && rule.accepts(destination)
    }
}
