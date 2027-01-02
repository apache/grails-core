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
import org.apache.grails.gradle.testselection.plugin.TestSelectionExtension
import org.apache.grails.gradle.testselection.plugin.TestSelectionPlugin
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Test selection for a Grails project: applies the generic per-project plugin {@link TestSelectionPlugin}
 * ({@value TestSelectionPlugin#ID}) and contributes the Grails conventions to it.
 *
 * <ul>
 *   <li>The project's layout gets the conventional Grails directories when it has a {@code grails-app} directory, and
 *   its test tasks with a {@code grails-geb} dependency are reported as browser tasks
 *   ({@link GrailsLayoutContribution}).</li>
 *   <li>{@link GrailsSelectionConventions} is added to {@code testSelection.conventions}. The conventions are read
 *   from the aggregator, so they take effect when the aggregator applies this plugin, as
 *   {@link GrailsTestSelectionAggregatePlugin} ({@value GrailsTestSelectionAggregatePlugin#ID}) does.</li>
 * </ul>
 */
@CompileStatic
class GrailsTestSelectionPlugin implements Plugin<Project> {

    static final String ID = 'org.apache.grails.gradle.grails-test-selection'

    @Override
    void apply(Project project) {
        project.pluginManager.apply(TestSelectionPlugin)
        TestSelectionExtension extension = project.extensions.getByType(TestSelectionExtension)
        extension.conventions.add(new GrailsSelectionConventions())
        extension.layoutContribution(new GrailsLayoutContribution())
    }
}
