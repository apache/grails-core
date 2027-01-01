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
package org.grails.testing

import org.grails.testing.classgated.ClassGatedGreeting

import spock.lang.Specification

/**
 * An auto-configuration that carries {@code @ConditionalOnGrailsPlugin} on its class is read in a unit test that
 * includes the plugin, as the auto-configurations of the GORM plugins are in an application: the auto-configurations
 * are registered once the plugin manager is, and in the order Spring Boot reads them in, so one read before another
 * is, whatever order the imports list them in.
 */
class IncludedPluginGatedAutoConfigurationSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    void 'the auto-configuration conditional on the included plugin is read, before the one it declares it is read before'() {
        expect:
        applicationContext.getBean('classGatedGreeting', ClassGatedGreeting).text == 'gated'
    }
}

/** Without the plugin the auto-configuration conditional on it is not read, and the fallback registers its bean. */
class ExcludedPluginGatedAutoConfigurationSpec extends Specification implements GrailsUnitTest {

    void 'the auto-configuration conditional on a plugin the test does not include is not read'() {
        expect:
        applicationContext.getBean('classGatedGreeting', ClassGatedGreeting).text == 'fallback'
    }
}
