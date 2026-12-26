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
package org.grails.web.mapping.mvc

import ch.qos.logback.classic.Level

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.core.GrailsControllerClass
import grails.web.Action
import grails.web.mapping.UrlMappings
import org.apache.grails.core.testing.support.LogCapture
import org.grails.core.DefaultGrailsControllerClass
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.WebUtils
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * Covers the wording of the messages the Gradle plugin's {@code traceNativeMetadata} reads. Its {@code TracedActions}
 * and its spec have to change with them.
 */
class ControllerLogMessagesSpec extends Specification {

    @AutoCleanup
    LogCapture registrations = new LogCapture(AbstractGrailsControllerUrlMappings, Level.DEBUG)

    @AutoCleanup
    LogCapture invocations = new LogCapture(UrlMappingsInfoHandlerAdapter, Level.DEBUG)

    void 'a controller is named with its actions as it is registered'() {
        when:
        GrailsApplication application = new DefaultGrailsApplication([ShelvedController] as Class[], getClass().classLoader)
        application.initialise()
        new GrailsControllerUrlMappings(application, Mock(UrlMappings))

        then:
        registrations.events*.formattedMessage ==
                ['Registering controller: namespace=admin, name=shelved, plugin=null, actions=[index]']
    }

    void 'both messages name the plugin of the domain class a controller was generated for, here #plugin'() {
        given: 'a controller that does not name it, as the one @Resource generates does not'
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass('package grails.rest\n@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @interface Resource { }')
        loader.parseClass("package shelves\n${annotations}\nclass Shelf { }")
        Class<?> controller = loader.parseClass('package shelves\nclass ShelfController { @grails.web.Action def index() { [:] } }')
        GrailsApplication application = new DefaultGrailsApplication([controller] as Class[], loader)
        application.initialise()

        when:
        new GrailsControllerUrlMappings(application, Mock(UrlMappings))
        invoke(new DefaultGrailsControllerClass(controller), 'index')

        then:
        registrations.events*.formattedMessage ==
                ["Registering controller: namespace=null, name=shelf, plugin=${plugin}, actions=[index]"]
        invocations.events*.formattedMessage ==
                ["Invoking controller: namespace=null, name=shelf, plugin=${plugin}, action=[index]"]

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where: 'a controller written for a domain class of a plugin is not one of the plugin'
        annotations                                                                              | plugin
        "@grails.rest.Resource @grails.plugins.metadata.GrailsPlugin(name='lib', version='1')"   | 'lib'
        '@grails.rest.Resource'                                                                  | null
        "@grails.plugins.metadata.GrailsPlugin(name='lib', version='1')"                         | null
    }

    void 'a controller is named in the same way as one of its actions is invoked, also as the default action'() {
        given:
        GrailsControllerClass controllerClass = new DefaultGrailsControllerClass(ShelvedController)

        when:
        invoke(controllerClass, action)

        then:
        invocations.events*.formattedMessage ==
                ['Invoking controller: namespace=admin, name=shelved, plugin=null, action=[index]']

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        action << ['index', null]
    }

    private void invoke(GrailsControllerClass controllerClass, String action) {
        GrailsControllerUrlMappingInfo info = Mock(GrailsControllerUrlMappingInfo) {
            getControllerClass() >> controllerClass
            getActionName() >> action
        }
        MockHttpServletRequest request = new MockHttpServletRequest(new MockServletContext())
        MockHttpServletResponse response = new MockHttpServletResponse()
        WebUtils.storeGrailsWebRequest(new GrailsWebRequest(request, response, request.servletContext))
        new UrlMappingsInfoHandlerAdapter().handle(request, response, info)
    }
}

class ShelvedController {

    static namespace = 'admin'

    @Action
    Object index() {
        [:]
    }
}
