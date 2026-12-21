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
import groovy.transform.TupleConstructor

/**
 * Not public API. Puts the names that have more than one indexer under their first indexer, as a map: {@code columns[0][data]}
 * binds as {@code columns[0]} given {@code [data: ...]}, the way an element that the source supplies as a map binds. An
 * element that the source supplies as a map, under either spelling of its index ({@code cells['a']} or {@code cells[a]}), is
 * extended and not replaced. An element that the source supplies as anything else, null included, keeps its names as they
 * are, and so does a name that the rule refuses.
 */
@CompileStatic
@TupleConstructor(includeFields = true)
final class MultipleIndexerGrouper {

    /** Decides which destinations take the grouped entries. */
    private final GroupingRule rule

    /** Tells what the first indexer of a name belongs to, or {@code null} when it belongs to nothing that is known. */
    private final Closure<GroupingDestination> destinations

    /**
     * @param names the names of the source, in order
     * @param prefix the filter and a dot, or an empty text
     * @param valueOf the value of a name
     * @return the grouped names and values, or {@code null} when no name has more than one indexer
     */
    Map<String, Object> group(Collection<String> names, String prefix, Closure<Object> valueOf) {
        if (!MultipleIndexerName.hasMultipleIndexers(names, prefix)) {
            return null
        }
        Map<String, Object> grouped = [:]
        Map<String, Map<String, Object>> entriesOf = [:]
        Map<String, Map<String, Object>> namesOf = [:]
        for (String name in names) {
            MultipleIndexerName parsed = MultipleIndexerName.parse(name, prefix)
            if (parsed && accepted(parsed)) {
                (entriesOf[parsed.element] ?= [:])[parsed.entry] = valueOf(name)
                (namesOf[parsed.element] ?= [:])[name] = valueOf(name)
            } else {
                grouped[name] = valueOf(name)
            }
        }
        entriesOf.each { String element, Map<String, Object> entries ->
            List<String> supplied = grouped.keySet().findAll { MultipleIndexerName.unquotedLastIndex(it) == element }.toList()
            if (supplied.any { !(grouped[it] instanceof Map) }) {
                grouped << namesOf[element]
            } else {
                Map<String, Object> merged = [:]
                supplied.each { merged << (grouped.remove(it) as Map) }
                grouped[element] = merged << entries
            }
        }
        grouped
    }

    private boolean accepted(MultipleIndexerName name) {
        GroupingDestination destination = destinations(name)
        destination && rule.accepts(destination)
    }
}
