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
package org.apache.grails.core.plugins

import spock.lang.Specification

import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.annotation.Order
import org.springframework.mock.env.MockEnvironment

import grails.core.DefaultGrailsApplication
import grails.plugins.DefaultGrailsPluginManager
import grails.plugins.Plugin
import grails.plugins.PluginContext
import grails.plugins.PluginExtensionPoints
import grails.plugins.event.ConfigChangeEvent
import grails.plugins.event.PluginEventType
import grails.plugins.event.PluginShutdownEvent
import grails.plugins.event.PluginStartupEvent
import grails.plugins.event.ResourceChangeEvent
import grails.plugins.metadata.GrailsPluginDescriptor

class PluginTypedLifecycleAndExtensionPointsSpec extends Specification {

    @GrailsPluginDescriptor
    static class ConstructorInjectedTypedGrailsPlugin extends Plugin {
        final PluginContext injectedContext
        final List<Object> receivedEvents = []

        ConstructorInjectedTypedGrailsPlugin(PluginContext context) {
            super(context)
            this.injectedContext = context
        }

        @Override
        void onStartup(PluginStartupEvent event) {
            receivedEvents << event
        }

        @Override
        void onChange(ResourceChangeEvent event) {
            receivedEvents << event
        }

        @Override
        void onConfigChange(ConfigChangeEvent event) {
            receivedEvents << event
        }

        @Override
        void onShutdown(PluginShutdownEvent event) {
            receivedEvents << event
        }
    }

    @GrailsPluginDescriptor(dependsOn = ['constructorInjectedTyped'], observe = ['constructorInjectedTyped'])
    static class TypedObserverGrailsPlugin extends Plugin {
        final List<ResourceChangeEvent> observedChanges = []

        @Override
        void onChange(ResourceChangeEvent event) {
            observedChanges << event
        }
    }

    interface CustomFilter {
        String label()
    }

    void 'PluginContext constructor injection, typed lifecycle events, and typed observer notifications work'() {
        given:
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(
                TypedObserverGrailsPlugin, ConstructorInjectedTypedGrailsPlugin)
        discovery.loadPluginsFromClasspath = false
        discovery.init(new MockEnvironment())

        DefaultGrailsApplication app = new DefaultGrailsApplication()
        GenericApplicationContext ctx = new GenericApplicationContext()
        ctx.refresh()

        DefaultGrailsPluginManager manager = new DefaultGrailsPluginManager(app, discovery)
        manager.applicationContext = ctx
        manager.loadPlugins()

        when:
        def typedHandle = manager.findPlugin('constructorInjectedTyped').orElseThrow()
        def observerHandle = manager.findPlugin('typedObserver').orElseThrow()
        ConstructorInjectedTypedGrailsPlugin typed = (ConstructorInjectedTypedGrailsPlugin) typedHandle.pluginInstance
        TypedObserverGrailsPlugin observer = (TypedObserverGrailsPlugin) observerHandle.pluginInstance

        manager.onStartup([marker: 'boot'])
        typedHandle.notifyOfEvent(PluginEventType.CHANGE, 'Demo.groovy')
        manager.informPluginsOfConfigChange()
        manager.shutdown()

        then: 'constructor injection populated PluginContext upfront'
        typed.injectedContext != null
        typed.injectedContext.plugin() == typedHandle
        typed.injectedContext.application() == app
        typed.injectedContext.pluginManager() == manager
        typed.plugin == typedHandle
        typed.grailsApplication == app
        typed.pluginManager == manager

        and: 'typed lifecycle hooks received immutable record events'
        typed.receivedEvents.size() == 4
        typed.receivedEvents[0] instanceof PluginStartupEvent
        ((PluginStartupEvent) typed.receivedEvents[0]).attributes()['marker'] == 'boot'
        ((PluginStartupEvent) typed.receivedEvents[0]).application() == app
        ((PluginStartupEvent) typed.receivedEvents[0]).applicationContext() == ctx
        ((PluginStartupEvent) typed.receivedEvents[0]).pluginManager() == manager

        typed.receivedEvents[1] instanceof ResourceChangeEvent
        ((ResourceChangeEvent) typed.receivedEvents[1]).source() == 'Demo.groovy'
        ((ResourceChangeEvent) typed.receivedEvents[1]).plugin() == typedHandle

        typed.receivedEvents[2] instanceof ConfigChangeEvent
        ((ConfigChangeEvent) typed.receivedEvents[2]).plugin() == typedHandle

        typed.receivedEvents[3] instanceof PluginShutdownEvent
        ((PluginShutdownEvent) typed.receivedEvents[3]).plugin() == typedHandle

        and: 'observing plugins received the same typed ResourceChangeEvent'
        observer.observedChanges.size() == 1
        observer.observedChanges[0].source() == 'Demo.groovy'
        observer.observedChanges[0].plugin() == typedHandle

        and: 'modern GrailsPluginManager list/optional/order APIs work'
        manager.plugins*.name == ['constructorInjectedTyped', 'typedObserver']
        manager.findPlugin('missing').isEmpty()
        manager.getPluginOrder('constructorInjectedTyped') == 0
        manager.getPluginOrder('typedObserver') == 1
        manager.getPluginOrder('missing') == -1

        cleanup:
        ctx?.close()
    }

    void 'PluginExtensionPoints orders ObjectProvider extensions by plugin topological order and @Order'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> basePlugin = gcl.parseClass('''
            package demo.ext.base
            @grails.plugins.metadata.GrailsPluginDescriptor(basePackages = ['demo.ext.base'])
            class BaseExtGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> laterPlugin = gcl.parseClass('''
            package demo.ext.later
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['baseExt'], basePackages = ['demo.ext.later'])
            class LaterExtGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> baseFilterLate = gcl.parseClass('''
            package demo.ext.base
            import org.springframework.core.annotation.Order
            import org.apache.grails.core.plugins.PluginTypedLifecycleAndExtensionPointsSpec.CustomFilter
            @Order(20)
            class BaseFilterB implements CustomFilter { String label() { 'base-20' } }
        ''')
        Class<?> baseFilterEarly = gcl.parseClass('''
            package demo.ext.base
            import org.springframework.core.annotation.Order
            import org.apache.grails.core.plugins.PluginTypedLifecycleAndExtensionPointsSpec.CustomFilter
            @Order(10)
            class BaseFilterA implements CustomFilter { String label() { 'base-10' } }
        ''')
        Class<?> laterFilter = gcl.parseClass('''
            package demo.ext.later
            import org.apache.grails.core.plugins.PluginTypedLifecycleAndExtensionPointsSpec.CustomFilter
            class LaterFilter implements CustomFilter { String label() { 'later' } }
        ''')
        Class<?> appFilter = gcl.parseClass('''
            package demo.app
            import org.apache.grails.core.plugins.PluginTypedLifecycleAndExtensionPointsSpec.CustomFilter
            class AppFilter implements CustomFilter { String label() { 'app' } }
        ''')

        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(laterPlugin, basePlugin)
        discovery.loadPluginsFromClasspath = false
        discovery.init(new MockEnvironment())
        DefaultGrailsApplication app = new DefaultGrailsApplication()
        DefaultGrailsPluginManager manager = new DefaultGrailsPluginManager(app, discovery)
        manager.loadPlugins()

        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()
        ctx.register(appFilter, laterFilter, baseFilterLate, baseFilterEarly)
        ctx.refresh()

        when:
        def provider = ctx.getBeanProvider(CustomFilter)
        List<String> forward = PluginExtensionPoints.ordered(provider, manager).collect { it.label() }
        List<String> reversed = PluginExtensionPoints.reversed(provider, manager).collect { it.label() }

        then: 'earliest plugin first (with @Order tie-break), then later plugin, then application'
        forward == ['base-10', 'base-20', 'later', 'app']

        and: 'reversed puts application overrides first, then latest plugin to earliest plugin'
        reversed == ['app', 'later', 'base-20', 'base-10']

        cleanup:
        ctx?.close()
        gcl.close()
    }
}
