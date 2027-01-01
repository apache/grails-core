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

import spock.lang.Specification
import testing.included.GatedGreeting

import grails.plugins.GrailsPluginManager

/**
 * A bean of an included plugin's {@code beans} block that carries {@code @ConditionalOnGrailsPlugin} is
 * registered in a unit test, as it is in an application: the plugin manager is registered before the
 * configuration classes are read, with the beans of the included plugins.
 */
class IncludedPluginGatedBeansSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    void "a bean conditional on the included plugin is registered"() {
        expect:
        applicationContext.getBean('gatedGreeting', GatedGreeting).text == 'registered while the plugin is loaded'
    }

    void 'the plugin manager the condition finds is the one the test application uses'() {
        expect:
        applicationContext.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).getGrailsPlugin('includedBeans') != null
        applicationContext.getBean(GrailsPluginManager.BEAN_NAME).is(grailsApplication.mainContext.getBean(GrailsPluginManager))
    }
}
