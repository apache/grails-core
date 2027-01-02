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

import groovy.transform.CompileStatic
import groovy.transform.Immutable

/**
 * One file a change set touches: its status and its path relative to the build's root, with {@code /} separators.
 */
@CompileStatic
@Immutable
class ChangedFile implements Serializable {

    private static final long serialVersionUID = 1L

    static final String ADDED = 'A'
    static final String MODIFIED = 'M'
    static final String DELETED = 'D'

    /** The git name-status letter: {@code A}, {@code M}, {@code D}; any other letter counts as a modification. */
    String status
    String path
    /**
     * The changed file this one was derived from by the conventions (see {@link SelectionConventions#expandChanges}),
     * such as a template a view renders. Null for a real change.
     */
    String via

    /**
     * Parses one line of {@code git diff --name-status -M}. A rename ({@code R100<tab>old<tab>new}) is a deletion of
     * the old path and an addition of the new one, so the tests that covered the old class run and the new name is not
     * counted as missing from the index; a copy is an addition.
     */
    static List<ChangedFile> parse(String line) {
        String[] parts = line.split('\t')
        String status = parts[0]
        if (status.startsWith('R') && parts.length > 2) {
            return [new ChangedFile(status: DELETED, path: parts[1]), new ChangedFile(status: ADDED, path: parts[2])]
        }
        if (status.startsWith('C') && parts.length > 2) {
            return [new ChangedFile(status: ADDED, path: parts[2])]
        }
        if (parts.length != 2 || status.isEmpty()) {
            throw new IllegalArgumentException("Not a line of git diff --name-status: ${line}")
        }
        [new ChangedFile(status: status, path: parts[1])]
    }

    /** Parses the whole output of {@code git diff --name-status -M}, skipping blank lines. */
    static List<ChangedFile> parseAll(String output) {
        output.readLines().findAll { String line -> line.trim() }.collectMany { String line -> parse(line) }
    }

    /**
     * Parses a list of changes written by hand or by another tool: one change per line, either a line of
     * {@code git diff --name-status} (status, tab, path) or a bare path, which counts as modified. Blank lines and lines
     * that start with {@code #} are skipped.
     */
    static List<ChangedFile> parseList(String text) {
        text.readLines().findAll { String line -> line.trim() && !line.trim().startsWith('#') }.collectMany { String line ->
            line.contains('\t') ? parse(line.trim()) : [new ChangedFile(status: MODIFIED, path: line.trim())]
        }
    }

    boolean isDeleted() {
        status == DELETED
    }

    boolean isAdded() {
        status == ADDED
    }
}
