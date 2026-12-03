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
package org.apache.grails.gradle.testselection.plugin

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.selection.TestSelection

/**
 * Hands the results to a GitHub Actions job through the files the runner names in its environment: the Markdown
 * report goes to the job summary ({@code GITHUB_STEP_SUMMARY}) and, for a selection, the step outputs
 * ({@code GITHUB_OUTPUT}) are {@code mode} ({@code full} or {@code selected}), {@code selected} (the number of selected
 * test classes, {@code -1} for a full run) and {@code advisory} (the paths of the recommended advisory tasks, separated
 * by spaces, empty when none is). Nothing happens outside GitHub Actions.
 */
@CompileStatic
final class GitHubActions {

    static final String SUMMARY = 'GITHUB_STEP_SUMMARY'
    static final String OUTPUT = 'GITHUB_OUTPUT'

    private GitHubActions() {
    }

    /** Appends the Markdown to the job summary. */
    static void summary(Map<String, String> environment, String markdown) {
        String path = environment.get(SUMMARY)
        if (path) {
            new File(path) << markdown + '\n'
        }
    }

    /** Writes the selection's step outputs. */
    static void outputs(Map<String, String> environment, TestSelection selection) {
        String path = environment.get(OUTPUT)
        if (path) {
            String selected = selection.selective ? String.valueOf(selection.selectedCount()) : '-1'
            new File(path) << "mode=${selection.mode}\nselected=${selected}\nadvisory=${selection.advisoryTasks.keySet().join(' ')}\n".toString()
        }
    }
}
