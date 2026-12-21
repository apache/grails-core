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

import java.util.regex.Matcher
import java.util.regex.Pattern

import groovy.transform.CompileStatic

/**
 * Not public API. A name with more than one indexer, such as {@code columns[0][data]}, taken apart after its first indexer:
 * the property {@code columns}, the index {@code 0}, and the entry {@code data} that the element at that index is given.
 */
@CompileStatic
final class MultipleIndexerName {

    private static final Pattern MULTIPLE_INDEXERS = Pattern.compile(/^([^\[\]]+\[[^\[\]]*\])(\[[^\[\]]*\].*)$/)

    private static final Pattern SECOND_INDEXER = Pattern.compile(/^\[\s*([^\s\]]*)\s*\](.*)$/)

    private static final Pattern LAST_INDEXER = Pattern.compile(/\[\s*(['"]?)([^\]'"\s]*)\1\s*\]$/)

    /** The name of the property that the first indexer belongs to, such as {@code columns}. */
    final String property

    /** The first index, without spaces or quotes, such as {@code 0}. */
    final String index

    /** The key of the element in a source, with the filter and an unquoted index, such as {@code columns[0]}. */
    final String element

    /** What the element is given: the second index, unquoted, and what follows it, such as {@code data}. */
    final String entry

    private MultipleIndexerName(String property, String index, String element, String entry) {
        this.property = property
        this.index = index
        this.element = element
        this.entry = entry
    }

    /**
     * @param name a name of a source
     * @param prefix the filter and a dot, or an empty text, that the name has to start with
     * @return the parts of the name, or {@code null} when it has no more than one indexer after the prefix
     */
    static MultipleIndexerName parse(String name, String prefix) {
        if (!name.startsWith(prefix)) {
            return null
        }
        Matcher first = MULTIPLE_INDEXERS.matcher(name.substring(prefix.size()))
        if (!first.matches()) {
            return null
        }
        Matcher second = SECOND_INDEXER.matcher(first.group(2))
        if (!second.matches()) {
            return null
        }
        String firstIndexed = first.group(1)
        int open = firstIndexed.indexOf('[')
        String index = unquoted(firstIndexed.substring(open + 1, firstIndexed.size() - 1).trim())
        new MultipleIndexerName(firstIndexed.substring(0, open), index, unquotedLastIndex(prefix + firstIndexed),
                unquoted(second.group(1)) + second.group(2))
    }

    /** @return whether a name of the source has more than one indexer after the prefix */
    static boolean hasMultipleIndexers(Collection<String> names, String prefix) {
        names.any { String name -> name.startsWith(prefix) && MULTIPLE_INDEXERS.matcher(name.substring(prefix.size())).matches() }
    }

    /** @return the key with the last index unquoted, so {@code cells['a']} and {@code cells[a]} are one key */
    static String unquotedLastIndex(String key) {
        key.replaceFirst(LAST_INDEXER, '[$2]')
    }

    private static String unquoted(String text) {
        text.size() > 2 && ((text.startsWith("'") && text.endsWith("'")) || (text.startsWith('"') && text.endsWith('"'))) ? text.substring(1, text.size() - 1) : text
    }
}
