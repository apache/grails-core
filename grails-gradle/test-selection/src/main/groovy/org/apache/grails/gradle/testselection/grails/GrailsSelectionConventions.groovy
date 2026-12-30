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
package org.apache.grails.gradle.testselection.grails

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.selection.ChangedFile
import org.apache.grails.gradle.testselection.selection.SelectionConventions
import org.apache.grails.gradle.testselection.selection.SelectionRule

/**
 * What Grails contributes to a selection:
 *
 * <ul>
 *   <li>full-run paths ({@link #FULL_RUN_PATHS}): the application's configuration, bootstrap code and database
 *   migrations, which every test depends on, and the URL mappings, which are read once while the application starts,
 *   so that coverage credits them to the first test of each JVM only, while every later test depends on them;</li>
 *   <li>rules: an interceptor added under {@code grails-app} runs everything ({@link GrailsAddedInterceptorRule}),
 *   a view selects the tests of its controller ({@link ViewRule}), and an asset or a message bundle the browser
 *   tests ({@link BrowserResourceRule});</li>
 *   <li>a changed GSP template also changes the views and classes that render it by its absolute path
 *   ({@link ViewTemplates}).</li>
 * </ul>
 *
 * <p>The Grails plugin {@value GrailsTestSelectionPlugin#ID} adds these conventions to the
 * {@code testSelection.conventions} of the project it is applied to; they take effect in the aggregator.</p>
 */
@CompileStatic
class GrailsSelectionConventions extends SelectionConventions {

    private static final long serialVersionUID = 1L

    /** The Grails files every test depends on. */
    static final List<String> FULL_RUN_PATHS = [
            '**/grails-app/conf/**',
            '**/grails-app/init/**',
            '**/grails-app/migrations/**',
            '**/grails-app/**/*UrlMappings.groovy',
    ].asImmutable()

    @Override
    List<String> getFullRunPaths() {
        FULL_RUN_PATHS
    }

    @Override
    List<SelectionRule> getRules() {
        [new GrailsAddedInterceptorRule(), new ViewRule(), new BrowserResourceRule()] as List<SelectionRule>
    }

    @Override
    List<ChangedFile> expandChanges(File rootDir, BuildLayout layout, List<ChangedFile> changes) {
        ViewTemplates.expand(rootDir, layout, changes)
    }
}
