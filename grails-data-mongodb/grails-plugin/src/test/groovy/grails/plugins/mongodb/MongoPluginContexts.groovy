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
package grails.plugins.mongodb

import de.bwaldvogel.mongo.MongoServer
import de.bwaldvogel.mongo.backend.memory.MemoryBackend

import org.springframework.beans.BeansException
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.support.GenericApplicationContext
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.core.env.MapPropertySource
import org.springframework.web.context.support.GenericWebApplicationContext

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.util.Environment as GrailsEnvironment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.datastore.mapping.mongo.config.MongoSettings
import org.grails.plugins.mongodb.MongoDatastoreAutoConfiguration

/**
 * Starts an application context the way a Grails application starts: plugin discovery promoted, the application
 * class stashed as {@code GrailsApp} stashes it, the plugin lifecycle initializer applied, the application class
 * registered as a configuration class, and the auto-configuration of the MongoDB plugin imported as Spring Boot imports
 * it. The plugins' {@code doWithSpring} and {@code beanRegistrar()} therefore run before the configuration classes are
 * read, the auto-configurations are read after the application's own configuration classes, and the application's
 * {@code doWithSpring} runs after them, as they do in an application.
 */
class MongoPluginContexts {

    private static MongoServer server
    private static InetSocketAddress address

    /**
     * The settings of a database of the given name on an in-memory MongoDB server, which is started for the tests of
     * the fork the first time it is asked for, and stopped when the fork ends.
     */
    static synchronized Map<String, Object> databaseSettings(String databaseName) {
        if (server == null) {
            server = new MongoServer(new MemoryBackend())
            address = server.bind()
            Runtime.runtime.addShutdownHook(new Thread({ server.shutdownNow() }))
        }
        [(MongoSettings.SETTING_URL): "mongodb://${address.hostString}:${address.port}/${databaseName}".toString()] as Map<String, Object>
    }

    /**
     * @param lazy whether every bean is initialized lazily, as {@code spring.main.lazy-initialization} makes them, so
     * that a bean is created only when it is asked for
     */
    static ConfigurableApplicationContext start(List<Class> pluginClasses, Class application, Map<String, Object> properties,
                                                boolean allowBeanDefinitionOverriding, boolean web = false,
                                                boolean allowCircularReferences = true, boolean lazy = false) {
        GenericApplicationContext context = web ? new GenericWebApplicationContext() : new GenericApplicationContext()
        context.allowBeanDefinitionOverriding = allowBeanDefinitionOverriding
        context.allowCircularReferences = allowCircularReferences
        if (lazy) {
            context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor())
        }
        context.environment.propertySources.addFirst(new MapPropertySource('mongoPluginContexts', properties))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [application] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.registerBean('propertySourcesPlaceholderConfigurer', PropertySourcesPlaceholderConfigurer)
        new AnnotatedBeanDefinitionReader(context).register(application, MongoPluginAutoConfigurations)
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
     * class with the auto-configuration of the MongoDB plugin, but neither the application class stashed nor the plugin
     * lifecycle initializer applied.
     */
    static ConfigurableApplicationContext startByHand(List<Class> pluginClasses, Class application, Map<String, Object> properties) {
        GenericApplicationContext context = new GenericApplicationContext()
        context.allowBeanDefinitionOverriding = false
        context.environment.propertySources.addFirst(new MapPropertySource('mongoPluginContexts', properties))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.registerBean('propertySourcesPlaceholderConfigurer', PropertySourcesPlaceholderConfigurer)
        new AnnotatedBeanDefinitionReader(context).register(application, MongoPluginAutoConfigurations)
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
 * Imports the auto-configuration of the MongoDB plugin deferred, with the auto-configurations an application class
 * imports, sorted with them as Spring Boot sorts the auto-configurations of an application.
 */
@ImportAutoConfiguration(MongoDatastoreAutoConfiguration)
class MongoPluginAutoConfigurations {
}
