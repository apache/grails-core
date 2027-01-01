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
package org.grails.datastore.gorm.neo4j

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanDefinitionStoreException
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus

import grails.boot.config.GrailsAutoConfiguration
import grails.compiler.beans.GrailsBeans
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.util.Holders
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.services.DefaultTransactionService
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins, for each route an application or a plugin can register a bean by, what becomes of a bean registered under
 * a name the Neo4j plugin also registers: the route's bean is the one the context has, the Neo4j plugin's bean is, or
 * the context does not start. Each row is started twice, allowing bean definition overriding, as a Grails application
 * does unless told otherwise, and not allowing it, as {@code spring.main.allow-bean-definition-overriding} set to
 * {@code false} does.
 *
 * <p>The names are of each kind the plugin registers: fixed names its auto-configuration declares
 * ({@code grailsDatastoreEventPublisher}, {@code neo4jAutoTimestampEventListenerFactory}), the name of a data service
 * ({@code defaultTransactionService}), and the names that are aliases of its beans where no other bean has them
 * ({@code transactionManager}, {@code grailsDomainClassMappingContext}), which the registrar the
 * auto-configuration imports registers.</p>
 *
 * <p>The auto-configuration is read after every plugin's {@code doWithSpring} and {@code beanRegistrar()} and after the
 * application's own configuration classes, and registers each bean only when the context has none of its name, so
 * every route but one keeps its bean whether or not overriding is allowed. The application's {@code doWithSpring},
 * where {@code grails-app/conf/spring/resources.groovy} is read, so its rows are those of {@code resources.groovy} as
 * well, registers its beans afterwards and replaces the plugin's, which needs overriding. The contexts initialize their
 * beans lazily, so a row creates the datastore only when the Neo4j plugin's bean is asked for.</p>
 */
class Neo4jBeanOverrideRoutesSpec extends Specification {

    /** The route's bean is the bean under the name. */
    static final String ROUTE = 'the bean of the route'
    /** The Neo4j plugin's bean is the bean under the name; the route's bean is dropped. */
    static final String DATASTORE = 'the Neo4j bean'
    /** The context refuses to start: one registration would replace the other. */
    static final String FAILS = 'the context does not start'

    static final String PLUGIN_DO_WITH_SPRING_BEFORE = 'the doWithSpring of a plugin loaded before'
    static final String PLUGIN_DO_WITH_SPRING_AFTER = 'the doWithSpring of a plugin loaded after'
    static final String PLUGIN_REGISTRAR_BEFORE = 'the beanRegistrar() of a plugin loaded before'
    static final String PLUGIN_REGISTRAR_AFTER = 'the beanRegistrar() of a plugin loaded after'
    static final String APPLICATION_BEAN_METHOD = 'an @Bean method of the application'
    static final String APPLICATION_BEANS_BLOCK = 'the beans block of the application'
    static final String APPLICATION_DO_WITH_SPRING = 'the doWithSpring of the application'

    private static final Map<String, List<Class>> PLUGINS = [
            (PLUGIN_DO_WITH_SPRING_BEFORE): [Neo4jRoutesEarlierDoWithSpringGrailsPlugin, Neo4jGrailsPlugin],
            (PLUGIN_DO_WITH_SPRING_AFTER) : [Neo4jGrailsPlugin, Neo4jRoutesLaterDoWithSpringGrailsPlugin],
            (PLUGIN_REGISTRAR_BEFORE)     : [Neo4jRoutesEarlierRegistrarGrailsPlugin, Neo4jGrailsPlugin],
            (PLUGIN_REGISTRAR_AFTER)      : [Neo4jGrailsPlugin, Neo4jRoutesLaterRegistrarGrailsPlugin],
            (APPLICATION_BEAN_METHOD)     : [Neo4jGrailsPlugin],
            (APPLICATION_BEANS_BLOCK)     : [Neo4jGrailsPlugin],
            (APPLICATION_DO_WITH_SPRING)  : [Neo4jGrailsPlugin]
    ]

    private static final Map<String, Class> APPLICATIONS = [
            (PLUGIN_DO_WITH_SPRING_BEFORE): Neo4jRoutesApplication,
            (PLUGIN_DO_WITH_SPRING_AFTER) : Neo4jRoutesApplication,
            (PLUGIN_REGISTRAR_BEFORE)     : Neo4jRoutesApplication,
            (PLUGIN_REGISTRAR_AFTER)      : Neo4jRoutesApplication,
            (APPLICATION_BEAN_METHOD)     : Neo4jRoutesBeanMethodApplication,
            (APPLICATION_BEANS_BLOCK)     : Neo4jRoutesBeansBlockApplication,
            (APPLICATION_DO_WITH_SPRING)  : Neo4jRoutesDoWithSpringApplication
    ]

    ConfigurableApplicationContext context

    void cleanup() {
        Neo4jPluginContexts.close(context)
    }

    @Unroll
    void '#name registered by #route: #allowed when overriding is allowed, #disabled when it is not'() {
        expect:
        outcome(route, name, true) == allowed
        outcome(route, name, false) == disabled

        where:
        route                        | name                                     || allowed | disabled
        PLUGIN_DO_WITH_SPRING_BEFORE | 'transactionManager'                     || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'neo4jAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        PLUGIN_DO_WITH_SPRING_AFTER  | 'transactionManager'                     || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'neo4jAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        PLUGIN_REGISTRAR_BEFORE      | 'transactionManager'                     || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'neo4jAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        PLUGIN_REGISTRAR_AFTER       | 'transactionManager'                     || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'neo4jAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        APPLICATION_BEAN_METHOD      | 'transactionManager'                     || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'neo4jAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'defaultTransactionService'              || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        APPLICATION_BEANS_BLOCK      | 'transactionManager'                     || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'neo4jAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'defaultTransactionService'              || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        APPLICATION_DO_WITH_SPRING   | 'transactionManager'                     || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'grailsDatastoreEventPublisher'          || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'neo4jAutoTimestampEventListenerFactory' || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'defaultTransactionService'              || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'grailsDomainClassMappingContext'        || ROUTE   | FAILS
    }

    void 'the plugins that register the other bean load where their names say'() {
        when:
        context = Neo4jPluginContexts.start([Neo4jRoutesEarlierRegistrarGrailsPlugin, Neo4jGrailsPlugin, Neo4jRoutesLaterRegistrarGrailsPlugin,
                                                 Neo4jRoutesEarlierDoWithSpringGrailsPlugin, Neo4jRoutesLaterDoWithSpringGrailsPlugin],
                Neo4jRoutesApplication, Neo4jPluginContexts.embeddedSettings(), true, false, true, true)

        then:
        List<String> names = context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name
        names.indexOf('neo4jRoutesEarlierRegistrar') < names.indexOf('neo4j')
        names.indexOf('neo4jRoutesEarlierDoWithSpring') < names.indexOf('neo4j')
        names.indexOf('neo4jRoutesLaterRegistrar') > names.indexOf('neo4j')
        names.indexOf('neo4jRoutesLaterDoWithSpring') > names.indexOf('neo4j')
    }

    @Unroll
    void 'with no other bean of the names #route leaves the Neo4j beans in place'() {
        when:
        context = Neo4jPluginContexts.start(PLUGINS[route], APPLICATIONS[route], Neo4jPluginContexts.embeddedSettings(), false, false, true, true)

        then:
        Neo4jRouteBeans.NAMES.every { Neo4jRouteBeans.sourceOf(context.getBean(it)) == null }

        where:
        route << PLUGINS.keySet()
    }

    /**
     * Starts the context of the row and says what became of the name: the route's bean, the Neo4j bean, or a
     * context that does not start because one definition would replace the other.
     */
    private String outcome(String route, String name, boolean allowBeanDefinitionOverriding) {
        Neo4jPluginContexts.close(context)
        context = null
        Map<String, Object> properties = Neo4jPluginContexts.embeddedSettings() + [(Neo4jRouteBeans.NAME_PROPERTY): name]
        try {
            context = Neo4jPluginContexts.start(PLUGINS[route], APPLICATIONS[route], properties, allowBeanDefinitionOverriding, false, true, true)
        }
        catch (BeansException e) {
            Throwable cause = Neo4jPluginContexts.rootCause(e)
            assert cause instanceof BeanDefinitionStoreException: "the context failed for another reason than a second definition of the name: $e"
            return FAILS
        }
        String source = Neo4jRouteBeans.sourceOf(context.getBean(name))
        if (source == null) {
            return DATASTORE
        }
        assert source == route
        ROUTE
    }
}

/** A bean registered by a route, which says which. */
interface Neo4jRouteSourced {

    String getSource()
}

class Neo4jRouteTransactionManager extends AbstractPlatformTransactionManager implements Neo4jRouteSourced {

    final String source

    Neo4jRouteTransactionManager(String source) {
        this.source = source
    }

    @Override
    protected Object doGetTransaction() {
        new Object()
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
    }
}

class Neo4jRouteEventPublisher extends ConfigurableApplicationContextEventPublisher implements Neo4jRouteSourced {

    final String source

    Neo4jRouteEventPublisher(String source) {
        this.source = source
    }
}

class Neo4jRouteListenerFactory extends DefaultAutoTimestampEventListenerFactory implements Neo4jRouteSourced {

    final String source

    Neo4jRouteListenerFactory(String source) {
        this.source = source
    }
}

class Neo4jRouteTransactionService extends DefaultTransactionService implements Neo4jRouteSourced {

    final String source

    Neo4jRouteTransactionService(String source) {
        this.source = source
    }
}

class Neo4jRouteMappingContext extends KeyValueMappingContext implements Neo4jRouteSourced {

    final String source

    Neo4jRouteMappingContext(String source) {
        super('routes')
        this.source = source
    }
}

/**
 * Creates the bean a route registers under each contested name, of the type the Neo4j plugin registers under it, and
 * tells such a bean from the Neo4j plugin's.
 */
class Neo4jRouteBeans {

    static final String NAME_PROPERTY = 'routes.name'
    static final List<String> NAMES = ['transactionManager', 'grailsDatastoreEventPublisher', 'neo4jAutoTimestampEventListenerFactory',
                                       'defaultTransactionService', 'grailsDomainClassMappingContext'].asImmutable()

    private static final Map<String, Class> TYPES = [
            transactionManager             : Neo4jRouteTransactionManager,
            grailsDatastoreEventPublisher  : Neo4jRouteEventPublisher,
            neo4jAutoTimestampEventListenerFactory: Neo4jRouteListenerFactory,
            defaultTransactionService      : Neo4jRouteTransactionService,
            grailsDomainClassMappingContext: Neo4jRouteMappingContext
    ]

    static Object create(String name, String source) {
        TYPES[name].getDeclaredConstructor(String).newInstance(source)
    }

    static Class typeOf(String name) {
        TYPES[name]
    }

    static String sourceOf(Object bean) {
        bean instanceof Neo4jRouteSourced ? ((Neo4jRouteSourced) bean).source : null
    }

    /** The contested name the row registers, or {@code null} when it registers none. */
    static String contested(PropertyResolver config) {
        config.getProperty(NAME_PROPERTY)
    }

    static Closure doWithSpring(String source, PropertyResolver config) {
        String name = contested(config)
        Class type = name ? typeOf(name) : null
        return { ->
            if (name) {
                "$name"(type, source)
            }
        }
    }

    static BeanRegistrar registrar(String source) {
        { BeanRegistry registry, Environment environment ->
            String name = contested(environment)
            if (name) {
                Class type = typeOf(name)
                registry.registerBean(name, type) {
                    it.supplier { Neo4jRouteBeans.create(name, source) }
                }
            }
        } as BeanRegistrar
    }
}

class Neo4jRoutesEarlierDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['neo4j']

    @Override
    Closure doWithSpring() {
        Neo4jRouteBeans.doWithSpring(Neo4jBeanOverrideRoutesSpec.PLUGIN_DO_WITH_SPRING_BEFORE, config)
    }
}

class Neo4jRoutesLaterDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['neo4j']

    @Override
    Closure doWithSpring() {
        Neo4jRouteBeans.doWithSpring(Neo4jBeanOverrideRoutesSpec.PLUGIN_DO_WITH_SPRING_AFTER, config)
    }
}

class Neo4jRoutesEarlierRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['neo4j']

    @Override
    BeanRegistrar beanRegistrar() {
        Neo4jRouteBeans.registrar(Neo4jBeanOverrideRoutesSpec.PLUGIN_REGISTRAR_BEFORE)
    }
}

class Neo4jRoutesLaterRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['neo4j']

    @Override
    BeanRegistrar beanRegistrar() {
        Neo4jRouteBeans.registrar(Neo4jBeanOverrideRoutesSpec.PLUGIN_REGISTRAR_AFTER)
    }
}

class Neo4jRoutesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [Neo4jRoutesBook]
    }
}

class Neo4jRoutesBeanMethodApplication extends Neo4jRoutesApplication {

    private static final String SOURCE = Neo4jBeanOverrideRoutesSpec.APPLICATION_BEAN_METHOD

    @Bean('transactionManager')
    @ConditionalOnProperty(name = Neo4jRouteBeans.NAME_PROPERTY, havingValue = 'transactionManager')
    Neo4jRouteTransactionManager routeTransactionManager() {
        new Neo4jRouteTransactionManager(SOURCE)
    }

    @Bean('grailsDatastoreEventPublisher')
    @ConditionalOnProperty(name = Neo4jRouteBeans.NAME_PROPERTY, havingValue = 'grailsDatastoreEventPublisher')
    Neo4jRouteEventPublisher routeEventPublisher() {
        new Neo4jRouteEventPublisher(SOURCE)
    }

    @Bean('neo4jAutoTimestampEventListenerFactory')
    @ConditionalOnProperty(name = Neo4jRouteBeans.NAME_PROPERTY, havingValue = 'neo4jAutoTimestampEventListenerFactory')
    Neo4jRouteListenerFactory routeListenerFactory() {
        new Neo4jRouteListenerFactory(SOURCE)
    }

    @Bean('defaultTransactionService')
    @ConditionalOnProperty(name = Neo4jRouteBeans.NAME_PROPERTY, havingValue = 'defaultTransactionService')
    Neo4jRouteTransactionService routeTransactionService() {
        new Neo4jRouteTransactionService(SOURCE)
    }

    @Bean('grailsDomainClassMappingContext')
    @ConditionalOnProperty(name = Neo4jRouteBeans.NAME_PROPERTY, havingValue = 'grailsDomainClassMappingContext')
    Neo4jRouteMappingContext routeMappingContext() {
        new Neo4jRouteMappingContext(SOURCE)
    }
}

@GrailsBeans
class Neo4jRoutesBeansBlockApplication extends Neo4jRoutesApplication {

    def beans = {
        bean('transactionManager', Neo4jRouteTransactionManager).conditionalOnProperty(Neo4jRouteBeans.NAME_PROPERTY, havingValue: 'transactionManager') {
            new Neo4jRouteTransactionManager(Neo4jBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('grailsDatastoreEventPublisher', Neo4jRouteEventPublisher).conditionalOnProperty(Neo4jRouteBeans.NAME_PROPERTY, havingValue: 'grailsDatastoreEventPublisher') {
            new Neo4jRouteEventPublisher(Neo4jBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('neo4jAutoTimestampEventListenerFactory', Neo4jRouteListenerFactory).conditionalOnProperty(Neo4jRouteBeans.NAME_PROPERTY, havingValue: 'neo4jAutoTimestampEventListenerFactory') {
            new Neo4jRouteListenerFactory(Neo4jBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('defaultTransactionService', Neo4jRouteTransactionService).conditionalOnProperty(Neo4jRouteBeans.NAME_PROPERTY, havingValue: 'defaultTransactionService') {
            new Neo4jRouteTransactionService(Neo4jBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('grailsDomainClassMappingContext', Neo4jRouteMappingContext).conditionalOnProperty(Neo4jRouteBeans.NAME_PROPERTY, havingValue: 'grailsDomainClassMappingContext') {
            new Neo4jRouteMappingContext(Neo4jBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
    }
}

class Neo4jRoutesDoWithSpringApplication extends Neo4jRoutesApplication {

    @Override
    Closure doWithSpring() {
        Neo4jRouteBeans.doWithSpring(Neo4jBeanOverrideRoutesSpec.APPLICATION_DO_WITH_SPRING, Holders.grailsApplication.config)
    }
}

@Entity
class Neo4jRoutesBook {

    String title
}
