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
package org.grails.plugins.web.controllers

import ch.qos.logback.classic.Level

import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.event.EventListener
import org.springframework.core.env.MapPropertySource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.context.request.RequestContextHolder

import spock.lang.Specification
import spock.lang.Unroll

import grails.artefact.Controller
import grails.boot.config.GrailsAutoConfiguration
import grails.core.GrailsApplication
import grails.util.Environment
import grails.util.GrailsWebMockUtil
import grails.util.Holders
import grails.web.mapping.LinkGenerator
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.testing.support.LogCapture
import org.grails.plugins.CoreGrailsPlugin

/**
 * What an {@code @EventListener} method of a Grails controller does: with Spring's own processor, the listener is
 * registered, and the event creates the controller, outside any request, once for a controller of the default
 * scope and once for each event for a prototype-scoped one; a listener that reads the request fails the event's
 * publication, or, when a request is bound, reads the request of whichever action published the event. With {@code grails.spring.eventListeners.preCheck}, the listeners of the controllers are not
 * registered by default, and a warning names each; with no artefact type left out, they are registered as Spring
 * registers them.
 */
class ControllerEventListenerSpec extends Specification {

    static final String PRE_CHECK = 'grails.spring.eventListeners.preCheck'
    static final String EXCLUDED = 'grails.spring.eventListeners.excludedArtefactTypes'

    ConfigurableApplicationContext context
    LogCapture log

    void setup() {
        ListeningControllers.reset()
        RequestContextHolder.resetRequestAttributes()
        log = new LogCapture('org.grails.spring.context.event.GrailsEventListenerMethodProcessor', Level.INFO)
    }

    void cleanup() {
        log?.close()
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        ListeningControllers.reset()
    }

    void 'a controller is a lazily created singleton by default'() {
        when:
        start([:])

        then:
        context.beanFactory.getBeanDefinition(PingingController.name).singleton
        context.beanFactory.getBeanDefinition(PingingController.name).lazyInit
        context.beanFactory.getBeanDefinition(PrototypePingingController.name).prototype
    }

    @Unroll
    void 'the events a controller listens to create it outside any request, #how'() {
        given:
        start(settings)

        expect: 'no controller is created while the application starts'
        ListeningControllers.CREATED.empty

        when: 'two events are published, with no request bound'
        context.publishEvent(new ControllerPing())
        context.publishEvent(new ControllerPing())

        then: 'the controller of the default scope is created by the first event and hears both'
        ListeningControllers.CREATED.count { it instanceof PingingController } == 1
        ListeningControllers.HEARD.findAll { it.controller instanceof PingingController }*.controller.unique().size() == 1

        and: 'a prototype-scoped controller is created for each event'
        ListeningControllers.CREATED.count { it instanceof PrototypePingingController } == 2
        ListeningControllers.HEARD.findAll { it.controller instanceof PrototypePingingController }*.controller.unique().size() == 2

        and: 'no request is bound while they listen'
        ListeningControllers.HEARD.size() == 4
        ListeningControllers.HEARD.every { !it.requestBound }

        when: 'a controller that reads its request parameters hears an event'
        context.publishEvent(new ParamsPing())

        then: 'the publication fails'
        IllegalStateException failure = thrown()
        failure.message.startsWith('No thread-bound request found')

        and:
        !log.events.any { it.level == Level.WARN }

        where:
        how                                                                  | settings
        'with Spring\'s own processor'                                       | [:]
        'with grails.spring.eventListeners.preCheck and no type left out'   | [(PRE_CHECK): 'true', (EXCLUDED): '']
    }

    void 'a controller that hears an event published while a request is handled reads the parameters of that request'() {
        given: 'Spring\'s own processor, and the request of another action bound, as when that action publishes the event'
        start([:])
        MockHttpServletRequest request = new MockHttpServletRequest()
        request.addParameter('id', 'of another action')
        GrailsWebMockUtil.bindMockWebRequest(context, request, new MockHttpServletResponse())

        when:
        context.publishEvent(new ParamsPing())

        then:
        ListeningControllers.HEARD*.controller == ['of another action']

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'with grails.spring.eventListeners.preCheck, the listeners of controllers are not registered, and a warning names each'() {
        given:
        start([(PRE_CHECK): 'true'])

        when:
        context.publishEvent(new ControllerPing())
        context.publishEvent(new ParamsPing())

        then: 'no controller is created, and the publication that failed succeeds'
        ListeningControllers.CREATED.empty
        ListeningControllers.HEARD.empty

        and:
        log.events.findAll { it.level == Level.WARN }*.formattedMessage.sort() == [
                PingingController.name + '.onControllerPing(ControllerPing)',
                ParamsReadingController.name + '.onParamsPing(ParamsPing)',
                PrototypePingingController.name + '.onControllerPing(ControllerPing)'].sort().collect { String method ->
            String controller = method.substring(0, method.lastIndexOf('.'))
            "The @EventListener methods ${method} of bean '${controller}' are not registered: it is a Grails Controller " +
                    'artefact, and grails.spring.eventListeners.excludedArtefactTypes lists Controller. Handle these events ' +
                    'in a service or another bean, or remove Controller from grails.spring.eventListeners.excludedArtefactTypes ' +
                    'to register them.'
        }.sort()
    }

    private ConfigurableApplicationContext start(Map<String, Object> settings) {
        AnnotationConfigApplicationContext started = new AnnotationConfigApplicationContext()
        context = started
        started.allowBeanDefinitionOverriding = false
        started.environment.propertySources.addFirst(new MapPropertySource('eventListenerSettings', settings))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([CoreGrailsPlugin] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(started.environment)
        started.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        started.register(ListeningControllersApplication)
        started.refresh()
        started
    }
}

class ControllerPing {
}

class ParamsPing {
}

class ListeningControllers {

    static final List<Object> CREATED = Collections.synchronizedList([])
    static final List<Map<String, Object>> HEARD = Collections.synchronizedList([])

    static void reset() {
        CREATED.clear()
        HEARD.clear()
    }

    static void heard(Object controller) {
        HEARD.add([controller: controller, requestBound: RequestContextHolder.requestAttributes != null])
    }
}

class PingingController implements Controller {

    PingingController() {
        ListeningControllers.CREATED.add(this)
    }

    @EventListener
    void onControllerPing(ControllerPing ping) {
        ListeningControllers.heard(this)
    }

    def index() {
        [:]
    }
}

class PrototypePingingController implements Controller {

    static scope = 'prototype'

    PrototypePingingController() {
        ListeningControllers.CREATED.add(this)
    }

    @EventListener
    void onControllerPing(ControllerPing ping) {
        ListeningControllers.heard(this)
    }

    def index() {
        [:]
    }
}

class ParamsReadingController implements Controller {

    @EventListener
    void onParamsPing(ParamsPing ping) {
        ListeningControllers.heard(params.id)
    }

    def index() {
        [:]
    }
}

/** The controllers, registered as the controllers plugin registers them. */
class ListeningControllersApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [PingingController, PrototypePingingController, ParamsReadingController]
    }

    /** A controller is given the link generator the URL mappings plugin registers, which this application has not. */
    @Bean
    LinkGenerator grailsLinkGenerator() {
        [:] as LinkGenerator
    }

    @Bean
    static ControllerBeanDefinitionsPostProcessor controllerBeanDefinitionsPostProcessor(GrailsApplication grailsApplication) {
        new ControllerBeanDefinitionsPostProcessor(grailsApplication, false)
    }
}
