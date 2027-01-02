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
package grails.plugin.hibernate

import org.hibernate.dialect.H2Dialect

import org.springframework.beans.BeansException
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.support.GenericApplicationContext
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.core.env.MapPropertySource
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.web.context.support.GenericWebApplicationContext

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.util.Environment as GrailsEnvironment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration

/**
 * Starts an application context the way a Grails application starts: plugin discovery promoted, the application
 * class stashed as {@code GrailsApp} stashes it, the plugin lifecycle initializer applied, the application class
 * registered as a configuration class, and the auto-configuration of the Hibernate plugin imported as Spring Boot
 * imports it. The plugins' {@code doWithSpring} and {@code beanRegistrar()} therefore run before the configuration
 * classes are read, the auto-configurations are read after the application's own configuration classes, and the
 * application's {@code doWithSpring} runs after them, as they do in an application.
 */
class HibernatePluginContexts {

    static final String BOOKS = 'books'

    /**
     * The settings of an H2 database of the given name for the default data source, plus an additional
     * {@code books} data source when asked for.
     */
    static Map<String, Object> dataSourceSettings(String database, boolean withBooks) {
        Map<String, Object> settings = [
                'dataSource.url'        : "jdbc:h2:mem:${database};LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1".toString(),
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop'
        ] as Map<String, Object>
        if (withBooks) {
            settings.put("dataSources.${BOOKS}.url".toString(),
                    "jdbc:h2:mem:${database}Books;LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1".toString())
        }
        settings
    }

    /**
     * @param applicationStartup records the start of the context, as Spring Boot gives a context the one an
     *                           application configures, or {@code null} to record nothing
     */
    static ConfigurableApplicationContext start(List<Class> pluginClasses, Class application, Map<String, Object> properties,
                                                boolean allowBeanDefinitionOverriding, boolean web = false,
                                                boolean allowCircularReferences = true, ApplicationStartup applicationStartup = null) {
        GenericApplicationContext context = web ? new GenericWebApplicationContext() : new GenericApplicationContext()
        context.allowBeanDefinitionOverriding = allowBeanDefinitionOverriding
        context.allowCircularReferences = allowCircularReferences
        if (applicationStartup != null) {
            context.applicationStartup = applicationStartup
        }
        context.environment.propertySources.addFirst(new MapPropertySource('hibernatePluginContexts', properties))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [application] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        // Spring Boot registers one in every application, and the Hibernate beans resolve @Value placeholders
        // before the context would fall back to its own resolver when a listener of theirs is created early
        context.registerBean('propertySourcesPlaceholderConfigurer', PropertySourcesPlaceholderConfigurer)
        new AnnotatedBeanDefinitionReader(context).register(application, HibernatePluginAutoConfigurations)
        try {
            context.refresh()
        }
        catch (BeansException | IllegalStateException e) {
            reset()
            throw e
        }
        context
    }

    /**
     * Starts an application context assembled by hand from the application class, as an application that embeds
     * Grails assembles one: plugin discovery registered, and the application class registered as a configuration
     * class with the auto-configuration of the Hibernate plugin, but neither the application class stashed nor the
     * plugin lifecycle initializer applied, which {@code SpringApplication} and {@code GrailsApp} do.
     */
    static ConfigurableApplicationContext startByHand(List<Class> pluginClasses, Class application,
                                                      Map<String, Object> properties, boolean allowBeanDefinitionOverriding) {
        GenericApplicationContext context = new GenericApplicationContext()
        context.allowBeanDefinitionOverriding = allowBeanDefinitionOverriding
        context.environment.propertySources.addFirst(new MapPropertySource('hibernatePluginContexts', properties))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.registerBean('propertySourcesPlaceholderConfigurer', PropertySourcesPlaceholderConfigurer)
        new AnnotatedBeanDefinitionReader(context).register(application, HibernatePluginAutoConfigurations)
        try {
            context.refresh()
        }
        catch (BeansException | IllegalStateException e) {
            reset()
            throw e
        }
        context
    }

    static void close(ConfigurableApplicationContext context) {
        context?.close()
        reset()
    }

    static void reset() {
        Holders.clear()
        GrailsEnvironment.setInitializing(false)
    }

    static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause?.cause != null && !cause.cause.is(cause)) {
            cause = cause.cause
        }
        cause
    }
}

/**
 * Imports the auto-configuration of the Hibernate plugin deferred, with the auto-configurations an application class
 * imports, sorted with them as Spring Boot sorts the auto-configurations of an application.
 */
@ImportAutoConfiguration(HibernateDatastoreAutoConfiguration)
class HibernatePluginAutoConfigurations {
}
