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
 * What Grails contributes to a selection, in five parts, each a default a build can turn off by its name
 * ({@code testSelection.defaultsOff}):
 *
 * <ul>
 *   <li>{@value #FULL_RUN_PATHS_DEFAULT}: the full-run paths {@link #FULL_RUN_PATHS}, the application's configuration,
 *   bootstrap code and database migrations, which every test depends on, and the URL mappings, which are read once
 *   while the application starts, so that coverage credits them to the first test of each JVM only, while every later
 *   test depends on them;</li>
 *   <li>{@value #ADDED_INTERCEPTORS}: an interceptor added under {@code grails-app} runs everything
 *   ({@link GrailsAddedInterceptorRule});</li>
 *   <li>{@value #VIEWS}: a view selects the tests of its controller ({@link ViewRule});</li>
 *   <li>{@value #BROWSER_RESOURCES}: an asset or a message bundle selects the browser tests
 *   ({@link BrowserResourceRule});</li>
 *   <li>{@value #TEMPLATES}: a changed GSP template also changes the views and classes that render it by its absolute
 *   path ({@link ViewTemplates}).</li>
 * </ul>
 *
 * <p>The Grails plugin {@value GrailsTestSelectionPlugin#ID} adds these conventions to the
 * {@code testSelection.conventions} of the project it is applied to; they take effect in the aggregator.</p>
 */
@CompileStatic
class GrailsSelectionConventions extends SelectionConventions {

    private static final long serialVersionUID = 1L

    /** The name of the part that contributes {@link #FULL_RUN_PATHS}. */
    static final String FULL_RUN_PATHS_DEFAULT = 'grails-full-run-paths'
    /** The name of the part that runs everything for an added interceptor. */
    static final String ADDED_INTERCEPTORS = 'grails-added-interceptors'
    /** The name of the part that maps a view to the tests of its controller. */
    static final String VIEWS = 'grails-views'
    /** The name of the part that maps an asset or a message bundle to the browser tests. */
    static final String BROWSER_RESOURCES = 'grails-browser-resources'
    /** The name of the part that follows a changed template to the views and classes that render it. */
    static final String TEMPLATES = 'grails-templates'

    /** The Grails files every test depends on. */
    static final List<String> FULL_RUN_PATHS = [
            '**/grails-app/conf/**',
            '**/grails-app/init/**',
            '**/grails-app/migrations/**',
            '**/grails-app/**/*UrlMappings.groovy',
    ].asImmutable()

    private static final List<SelectionConventions> PARTS = [
            new FullRunPaths(), new AddedInterceptors(), new Views(), new BrowserResources(), new Templates(),
    ].asImmutable() as List<SelectionConventions>

    @Override
    List<SelectionConventions> getParts() {
        PARTS
    }

    /** {@value #FULL_RUN_PATHS_DEFAULT}: the Grails files every test depends on run everything. */
    static class FullRunPaths extends SelectionConventions {

        private static final long serialVersionUID = 1L

        @Override
        String getName() {
            FULL_RUN_PATHS_DEFAULT
        }

        @Override
        List<String> getFullRunPaths() {
            FULL_RUN_PATHS
        }
    }

    /** {@value #ADDED_INTERCEPTORS}: an interceptor added under {@code grails-app} runs everything. */
    static class AddedInterceptors extends SelectionConventions {

        private static final long serialVersionUID = 1L

        @Override
        String getName() {
            ADDED_INTERCEPTORS
        }

        @Override
        List<SelectionRule> getRules() {
            [new GrailsAddedInterceptorRule()] as List<SelectionRule>
        }
    }

    /** {@value #VIEWS}: a view selects the tests of its controller. */
    static class Views extends SelectionConventions {

        private static final long serialVersionUID = 1L

        @Override
        String getName() {
            VIEWS
        }

        @Override
        List<SelectionRule> getRules() {
            [new ViewRule()] as List<SelectionRule>
        }
    }

    /** {@value #BROWSER_RESOURCES}: an asset or a message bundle selects the browser tests. */
    static class BrowserResources extends SelectionConventions {

        private static final long serialVersionUID = 1L

        @Override
        String getName() {
            BROWSER_RESOURCES
        }

        @Override
        List<SelectionRule> getRules() {
            [new BrowserResourceRule()] as List<SelectionRule>
        }
    }

    /** {@value #TEMPLATES}: a changed template also changes the views and classes that render it. */
    static class Templates extends SelectionConventions {

        private static final long serialVersionUID = 1L

        @Override
        String getName() {
            TEMPLATES
        }

        @Override
        List<ChangedFile> expandChanges(File rootDir, BuildLayout layout, List<ChangedFile> changes) {
            ViewTemplates.expand(rootDir, layout, changes)
        }
    }
}
