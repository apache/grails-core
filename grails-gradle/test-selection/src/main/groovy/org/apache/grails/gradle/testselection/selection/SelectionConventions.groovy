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
import org.apache.grails.gradle.testselection.layout.BuildLayout

/**
 * What one framework contributes to a selection: path patterns, rules, and a way to widen the change before the rules
 * run. {@link SelectionSettings#conventions} holds one object per framework; every method has a default that
 * contributes nothing, so a subclass overrides only what its framework needs.
 *
 * <ul>
 *   <li>{@link #getIgnorablePaths()} and {@link #getFullRunPaths()} are matched before the settings' own patterns
 *   ({@link SelectionSettings#ignorablePaths}, {@link SelectionSettings#fullRunPaths}), and the last pattern that
 *   matches decides, so a build's own patterns can take a convention's pattern out again with {@code !}.</li>
 *   <li>{@link #getRules()} are tried after the built-in ignorable, full-run and test-source rules and before the
 *   production-class rule, in the order of the conventions and of each list.</li>
 *   <li>{@link #expandChanges} runs before any rule, in the order of the conventions, each on what the one before it
 *   returned.</li>
 * </ul>
 *
 * <p>The settings are a task input and are stored in the configuration cache, so a conventions object and its rules
 * must be serializable, and should hold no state of their own. Two conventions objects of the same class are equal.</p>
 */
@CompileStatic
abstract class SelectionConventions implements Serializable {

    private static final long serialVersionUID = 1L

    /** Path patterns of changes that select nothing, in addition to {@link SelectionSettings#ignorablePaths}. */
    List<String> getIgnorablePaths() {
        []
    }

    /** Path patterns of changes that run everything, in addition to {@link SelectionSettings#fullRunPaths}. */
    List<String> getFullRunPaths() {
        []
    }

    /** The framework's rules, tried after the test-source rule and before the production-class rule. */
    List<SelectionRule> getRules() {
        []
    }

    /**
     * Widens the change before the rules run, for a file whose change also changes other files' behaviour in a way
     * coverage cannot see, such as a template the views that render it include. Each added change should carry the
     * file it was derived from in {@link ChangedFile#via}. The default returns the changes as they are.
     *
     * @param rootDir the build's root directory, which the layout's directories and the changed paths are relative to
     * @param layout the layout of the group's projects
     * @param changes the changes so far
     * @return the changes, with any derived ones added
     */
    List<ChangedFile> expandChanges(File rootDir, BuildLayout layout, List<ChangedFile> changes) {
        changes
    }

    @Override
    boolean equals(Object other) {
        other != null && other.getClass() == getClass()
    }

    @Override
    int hashCode() {
        getClass().name.hashCode()
    }

    @Override
    String toString() {
        getClass().simpleName
    }
}
