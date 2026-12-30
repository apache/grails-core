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
import org.apache.grails.gradle.testselection.plugin.TestSelectionAggregatePlugin
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Makes a project the aggregator of a group of Grails projects: applies {@link GrailsTestSelectionPlugin}
 * ({@value GrailsTestSelectionPlugin#ID}), whose conventions the aggregator's {@code selectTests} then selects with,
 * and the generic aggregate plugin {@link TestSelectionAggregatePlugin} ({@value TestSelectionAggregatePlugin#ID}),
 * which registers the aggregate tasks. The project counts as an aggregator like one that applies the generic plugin.
 */
@CompileStatic
class GrailsTestSelectionAggregatePlugin implements Plugin<Project> {

    static final String ID = 'org.apache.grails.gradle.grails-test-selection-aggregate'

    @Override
    void apply(Project project) {
        project.pluginManager.apply(GrailsTestSelectionPlugin)
        project.pluginManager.apply(TestSelectionAggregatePlugin)
    }
}
