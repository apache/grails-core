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
package org.apache.grails.gradle.testselection.selection

import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

import groovy.transform.CompileStatic

/**
 * Matches paths relative to the build's root against Ant-style glob patterns, with gitignore-style negation.
 *
 * <p>{@code *} matches within one path segment, {@code ?} one character of a segment, {@code **} any number of
 * segments ({@code docs/**}, {@code **}{@code /*.md}), and {@code {a,b}} either alternative. A pattern without
 * {@code **} or a directory matches files at the root only: {@code *.gradle} is a root build script. The patterns
 * apply in order and the last one that matches decides; one that starts with {@code !} takes the path out again, so
 * {@code ['*', '!*.gradle']} is every file at the root but the build scripts.</p>
 */
@CompileStatic
final class PathPatterns {

    private static final Map<String, Pattern> COMPILED = new ConcurrentHashMap<>()

    private PathPatterns() {
    }

    static boolean matches(Collection<String> patterns, String path) {
        boolean matched = false
        for (String pattern : patterns) {
            boolean negated = pattern.startsWith('!')
            if (compile(negated ? pattern.substring(1) : pattern).matcher(path).matches()) {
                matched = !negated
            }
        }
        matched
    }

    static Pattern compile(String glob) {
        COMPILED.computeIfAbsent(glob) { String g -> Pattern.compile(toRegex(g)) }
    }

    static String toRegex(String glob) {
        StringBuilder regex = new StringBuilder()
        boolean inAlternatives = false
        int i = 0
        while (i < glob.length()) {
            String c = glob.substring(i, i + 1)
            if (glob.startsWith('**/', i)) {
                regex.append('(?:.*/)?')
                i += 3
                continue
            }
            if (glob.startsWith('**', i)) {
                regex.append('.*')
                i += 2
                continue
            }
            if (c == '*') {
                regex.append('[^/]*')
            } else if (c == '?') {
                regex.append('[^/]')
            } else if (c == '{') {
                regex.append('(?:')
                inAlternatives = true
            } else if (c == '}' && inAlternatives) {
                regex.append(')')
                inAlternatives = false
            } else if (c == ',' && inAlternatives) {
                regex.append('|')
            } else if (Character.isLetterOrDigit(c.charAt(0)) || c == '/' || c == '_' || c == '-') {
                regex.append(c)
            } else {
                regex.append('\\').append(c)
            }
            i++
        }
        regex.toString()
    }
}
