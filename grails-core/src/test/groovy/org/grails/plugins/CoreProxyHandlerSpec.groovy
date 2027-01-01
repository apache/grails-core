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

package org.grails.plugins

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.core.env.Environment

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.core.support.proxy.DefaultProxyHandler
import grails.core.support.proxy.ProxyHandler
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.util.Environment as GrailsEnvironment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

import spock.lang.Specification

/**
 * Boots the core plugin the way a Grails application starts, through the plugin lifecycle and the
 * core auto-configuration, to show which {@code proxyHandler} an application ends up with: the one a
 * plugin registers, whichever hook it uses and wherever it loads relative to core, or the default.
 * The same holds for a context assembled by hand from the application class, where the plugin
 * lifecycle runs after the auto-configurations have been read.
 */
class CoreProxyHandlerSpec extends Specification {

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        GrailsEnvironment.setInitializing(false)
    }

    void 'an application whose plugins register no proxy handler gets the default'() {
        when:
        context = start(CoreGrailsPlugin)

        then:
        context.getBean('proxyHandler').getClass() == DefaultProxyHandler
        context.getBeanNamesForType(ProxyHandler) as List == ['proxyHandler']
    }

    void 'the proxy handler a plugin registers from #hook is kept, though the plugin loads after core'() {
        when: 'the context does not allow a bean to be defined twice'
        context = start(CoreGrailsPlugin, pluginClass)

        then: 'it starts, and the proxy handler is the plugin\'s'
        context.getBean('proxyHandler') instanceof PluginProxyHandler
        context.getBeanNamesForType(ProxyHandler) as List == ['proxyHandler']

        and: 'the plugin did load after core'
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == ['core', pluginName]

        where:
        hook                 | pluginClass                           | pluginName
        'beanRegistrar()'    | ProxyHandlerRegistrarGrailsPlugin     | 'proxyHandlerRegistrar'
        'doWithSpring'       | ProxyHandlerDoWithSpringGrailsPlugin  | 'proxyHandlerDoWithSpring'
    }

    void 'an application whose context is not started through SpringApplication gets the default too'() {
        when: 'the context is assembled from the application class, with no plugin that registers a proxy handler'
        context = startWithoutLifecycleInitializer(ApplicationWithoutProxyHandler, CoreGrailsPlugin)

        then: 'the core plugin\'s block stood down, the Grails application not existing yet when it was read'
        !context.containsBean('grailsConfigProperties')

        and: 'the application has the default proxy handler all the same'
        context.getBean('proxyHandler').getClass() == DefaultProxyHandler
        context.getBeanNamesForType(ProxyHandler) as List == ['proxyHandler']
    }

    void 'the proxy handler #registration registers is kept in a context not started through SpringApplication'() {
        when: 'the context does not allow a bean to be defined twice'
        context = startWithoutLifecycleInitializer(applicationClass, pluginClasses as Class<?>[])

        then: 'it starts, and the proxy handler is that one'
        context.getBean('proxyHandler') instanceof PluginProxyHandler
        context.getBeanNamesForType(ProxyHandler) as List == ['proxyHandler']

        where:
        registration                             | applicationClass                     | pluginClasses
        'a plugin, from beanRegistrar(),'        | ApplicationWithoutProxyHandler       | [CoreGrailsPlugin, ProxyHandlerRegistrarGrailsPlugin]
        'a plugin, from doWithSpring,'           | ApplicationWithoutProxyHandler       | [CoreGrailsPlugin, ProxyHandlerDoWithSpringGrailsPlugin]
        'the application, from a @Bean method,'  | ApplicationWithProxyHandlerBean      | [CoreGrailsPlugin]
        'the application, from beanRegistrar(),' | ApplicationWithProxyHandlerRegistrar | [CoreGrailsPlugin]
    }

    /**
     * Starts a context with the given plugins, promoting plugin discovery and stashing the
     * application sources as a Grails application's bootstrap does, and registering the core
     * auto-configuration, which Spring Boot would import.
     */
    private static AnnotationConfigApplicationContext start(Class<?>... pluginClasses) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = false
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses)
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [CoreAutoConfiguration] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(CoreAutoConfiguration)
        context.refresh()
        context
    }

    /**
     * Starts a context with the given plugins from the application class alone, as a context assembled
     * by hand is, rather than by {@code SpringApplication}: plugin discovery is promoted, but the
     * context initializer that runs the plugin lifecycle before the configuration classes are read is
     * not applied, so the application's {@code GrailsApplicationPostProcessor} runs it, after the core
     * auto-configuration the application class imports has been read.
     */
    private static AnnotationConfigApplicationContext startWithoutLifecycleInitializer(Class<?> applicationClass,
                                                                                      Class<?>... pluginClasses) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = false
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses)
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.register(applicationClass)
        context.refresh()
        context
    }

    @ImportAutoConfiguration(CoreAutoConfiguration)
    static class ApplicationWithoutProxyHandler extends GrailsAutoConfiguration {

        @Override
        Collection<Class> classes() {
            []
        }
    }

    static class ApplicationWithProxyHandlerBean extends ApplicationWithoutProxyHandler {

        @Bean
        PluginProxyHandler proxyHandler() {
            new PluginProxyHandler()
        }
    }

    static class ApplicationWithProxyHandlerRegistrar extends ApplicationWithoutProxyHandler {

        @Override
        BeanRegistrar beanRegistrar() {
            { BeanRegistry registry, Environment environment ->
                registry.registerBean('proxyHandler', PluginProxyHandler)
            } as BeanRegistrar
        }
    }
}

class PluginProxyHandler extends DefaultProxyHandler {
}

class ProxyHandlerRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['core']

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean('proxyHandler', PluginProxyHandler)
        } as BeanRegistrar
    }
}

class ProxyHandlerDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['core']

    @Override
    Closure doWithSpring() {
        { ->
            proxyHandler(PluginProxyHandler)
        }
    }
}
