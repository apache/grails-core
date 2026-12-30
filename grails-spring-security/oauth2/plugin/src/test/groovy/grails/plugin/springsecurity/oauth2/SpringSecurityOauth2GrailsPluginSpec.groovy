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

package grails.plugin.springsecurity.oauth2

import spock.lang.Issue
import spock.lang.Specification

import grails.core.DefaultGrailsApplication
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugins.DefaultGrailsPluginManager
import grails.testing.web.GrailsWebUnitTest

@Issue('https://github.com/apache/grails-core/issues/17543')
class SpringSecurityOauth2GrailsPluginSpec extends Specification implements GrailsWebUnitTest {

    private static final int DIRECTORY_FILTER_ORDER = SecurityFilterPosition.FORM_LOGIN_FILTER.order + 1

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the plugin keeps what a plugin loaded after Spring Security Core registered and configured (deployed as a WAR: #warDeployed)'() {
        given: 'Spring Security Core has set up the security configuration'
        defineBeans(new SpringSecurityCoreGrailsPlugin(grailsApplication: grailsApplication).doWithSpring())

        and: 'a plugin loaded after it has registered a provider and a filter and added a setting'
        SpringSecurityUtils.registerProvider('directoryAuthenticationProvider')
        SpringSecurityUtils.registerFilter('directoryAuthenticationFilter', DIRECTORY_FILTER_ORDER)
        SpringSecurityUtils.securityConfig.directory.active = true

        and:
        final application = Spy(grailsApplication) {
            isWarDeployed() >> warDeployed
        }

        when:
        defineBeans(new SpringSecurityOauth2GrailsPlugin(grailsApplication: application).doWithSpring())

        then: 'the provider, the filter and the setting are still there'
        SpringSecurityUtils.providerNames == [
                'directoryAuthenticationProvider',
                'daoAuthenticationProvider', 'anonymousAuthenticationProvider', 'rememberMeAuthenticationProvider'
        ]
        SpringSecurityUtils.orderedFilters[DIRECTORY_FILTER_ORDER] == 'directoryAuthenticationFilter'
        SpringSecurityUtils.securityConfig.directory.active == true

        and: 'the configuration of the plugin is added'
        SpringSecurityUtils.securityConfig.oauth2.active == true
        SpringSecurityUtils.securityConfig.controllerAnnotations.staticRules.contains([pattern: '/oauth2/**', access: ['permitAll']])

        where:
        warDeployed << [false, true]
    }

    void 'the plugin loads after Spring Security Core when #firstFound.simpleName is found first'() {
        given:
        final pluginClasses = [firstFound] + ([SpringSecurityCoreGrailsPlugin, SpringSecurityOauth2GrailsPlugin] - firstFound)
        final pluginManager = new DefaultGrailsPluginManager(pluginClasses as Class[], new DefaultGrailsApplication())
        pluginManager.loadCorePlugins = false

        when:
        pluginManager.loadPlugins()
        final pluginNames = pluginManager.allPlugins*.name

        then:
        pluginNames.indexOf('springSecurityOauth2') > pluginNames.indexOf('springSecurityCore')

        where:
        firstFound << [SpringSecurityOauth2GrailsPlugin, SpringSecurityCoreGrailsPlugin]
    }
}
