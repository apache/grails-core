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
 * a name the Mongo plugin also registers: the route's bean is the one the context has, the Mongo plugin's bean is, or
 * the context does not start. Each row is started twice, allowing bean definition overriding, as a Grails application
 * does unless told otherwise, and not allowing it, as {@code spring.main.allow-bean-definition-overriding} set to
 * {@code false} does.
 *
 * <p>The names are of each kind the plugin registers: fixed names its auto-configuration declares
 * ({@code grailsDatastoreEventPublisher}, {@code mongoAutoTimestampEventListenerFactory}), the name of a data service
 * ({@code defaultTransactionService}), and the names that are aliases of its beans where no other bean has them
 * ({@code transactionManager}, {@code grailsDomainClassMappingContext}), which the registrar the
 * auto-configuration imports registers.</p>
 *
 * <p>The auto-configuration is read after every plugin's {@code doWithSpring} and {@code beanRegistrar()} and after the
 * application's own configuration classes, and registers each bean only when the context has none of its name, so
 * every route but one keeps its bean whether or not overriding is allowed. The application's {@code doWithSpring},
 * where {@code grails-app/conf/spring/resources.groovy} is read, so its rows are those of {@code resources.groovy} as
 * well, registers its beans afterwards and replaces the plugin's, which needs overriding. The contexts initialize their
 * beans lazily, so a row creates the datastore only when the Mongo plugin's bean is asked for.</p>
 */
class MongoBeanOverrideRoutesSpec extends Specification {

    /** The route's bean is the bean under the name. */
    static final String ROUTE = 'the bean of the route'
    /** The Mongo plugin's bean is the bean under the name; the route's bean is dropped. */
    static final String DATASTORE = 'the Mongo bean'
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
            (PLUGIN_DO_WITH_SPRING_BEFORE): [MongoRoutesEarlierDoWithSpringGrailsPlugin, MongodbGrailsPlugin],
            (PLUGIN_DO_WITH_SPRING_AFTER) : [MongodbGrailsPlugin, MongoRoutesLaterDoWithSpringGrailsPlugin],
            (PLUGIN_REGISTRAR_BEFORE)     : [MongoRoutesEarlierRegistrarGrailsPlugin, MongodbGrailsPlugin],
            (PLUGIN_REGISTRAR_AFTER)      : [MongodbGrailsPlugin, MongoRoutesLaterRegistrarGrailsPlugin],
            (APPLICATION_BEAN_METHOD)     : [MongodbGrailsPlugin],
            (APPLICATION_BEANS_BLOCK)     : [MongodbGrailsPlugin],
            (APPLICATION_DO_WITH_SPRING)  : [MongodbGrailsPlugin]
    ]

    private static final Map<String, Class> APPLICATIONS = [
            (PLUGIN_DO_WITH_SPRING_BEFORE): MongoRoutesApplication,
            (PLUGIN_DO_WITH_SPRING_AFTER) : MongoRoutesApplication,
            (PLUGIN_REGISTRAR_BEFORE)     : MongoRoutesApplication,
            (PLUGIN_REGISTRAR_AFTER)      : MongoRoutesApplication,
            (APPLICATION_BEAN_METHOD)     : MongoRoutesBeanMethodApplication,
            (APPLICATION_BEANS_BLOCK)     : MongoRoutesBeansBlockApplication,
            (APPLICATION_DO_WITH_SPRING)  : MongoRoutesDoWithSpringApplication
    ]

    ConfigurableApplicationContext context

    void cleanup() {
        MongoPluginContexts.close(context)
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
        PLUGIN_DO_WITH_SPRING_BEFORE | 'mongoAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        PLUGIN_DO_WITH_SPRING_AFTER  | 'transactionManager'                     || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'mongoAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        PLUGIN_REGISTRAR_BEFORE      | 'transactionManager'                     || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'mongoAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        PLUGIN_REGISTRAR_AFTER       | 'transactionManager'                     || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'mongoAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'defaultTransactionService'              || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        APPLICATION_BEAN_METHOD      | 'transactionManager'                     || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'mongoAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'defaultTransactionService'              || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        APPLICATION_BEANS_BLOCK      | 'transactionManager'                     || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'grailsDatastoreEventPublisher'          || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'mongoAutoTimestampEventListenerFactory' || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'defaultTransactionService'              || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'grailsDomainClassMappingContext'        || ROUTE   | ROUTE

        APPLICATION_DO_WITH_SPRING   | 'transactionManager'                     || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'grailsDatastoreEventPublisher'          || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'mongoAutoTimestampEventListenerFactory' || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'defaultTransactionService'              || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'grailsDomainClassMappingContext'        || ROUTE   | FAILS
    }

    void 'the plugins that register the other bean load where their names say'() {
        when:
        context = MongoPluginContexts.start([MongoRoutesEarlierRegistrarGrailsPlugin, MongodbGrailsPlugin, MongoRoutesLaterRegistrarGrailsPlugin,
                                                 MongoRoutesEarlierDoWithSpringGrailsPlugin, MongoRoutesLaterDoWithSpringGrailsPlugin],
                MongoRoutesApplication, MongoPluginContexts.databaseSettings('routes'), true, false, true, true)

        then:
        List<String> names = context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name
        names.indexOf('mongoRoutesEarlierRegistrar') < names.indexOf('mongodb')
        names.indexOf('mongoRoutesEarlierDoWithSpring') < names.indexOf('mongodb')
        names.indexOf('mongoRoutesLaterRegistrar') > names.indexOf('mongodb')
        names.indexOf('mongoRoutesLaterDoWithSpring') > names.indexOf('mongodb')
    }

    @Unroll
    void 'with no other bean of the names #route leaves the Mongo beans in place'() {
        when:
        context = MongoPluginContexts.start(PLUGINS[route], APPLICATIONS[route], MongoPluginContexts.databaseSettings('routes'), false, false, true, true)

        then:
        MongoRouteBeans.NAMES.every { MongoRouteBeans.sourceOf(context.getBean(it)) == null }

        where:
        route << PLUGINS.keySet()
    }

    /**
     * Starts the context of the row and says what became of the name: the route's bean, the Mongo bean, or a
     * context that does not start because one definition would replace the other.
     */
    private String outcome(String route, String name, boolean allowBeanDefinitionOverriding) {
        MongoPluginContexts.close(context)
        context = null
        Map<String, Object> properties = MongoPluginContexts.databaseSettings('routes') + [(MongoRouteBeans.NAME_PROPERTY): name]
        try {
            context = MongoPluginContexts.start(PLUGINS[route], APPLICATIONS[route], properties, allowBeanDefinitionOverriding, false, true, true)
        }
        catch (BeansException e) {
            Throwable cause = MongoPluginContexts.rootCause(e)
            assert cause instanceof BeanDefinitionStoreException: "the context failed for another reason than a second definition of the name: $e"
            return FAILS
        }
        String source = MongoRouteBeans.sourceOf(context.getBean(name))
        if (source == null) {
            return DATASTORE
        }
        assert source == route
        ROUTE
    }
}

/** A bean registered by a route, which says which. */
interface MongoRouteSourced {

    String getSource()
}

class MongoRouteTransactionManager extends AbstractPlatformTransactionManager implements MongoRouteSourced {

    final String source

    MongoRouteTransactionManager(String source) {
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

class MongoRouteEventPublisher extends ConfigurableApplicationContextEventPublisher implements MongoRouteSourced {

    final String source

    MongoRouteEventPublisher(String source) {
        this.source = source
    }
}

class MongoRouteListenerFactory extends DefaultAutoTimestampEventListenerFactory implements MongoRouteSourced {

    final String source

    MongoRouteListenerFactory(String source) {
        this.source = source
    }
}

class MongoRouteTransactionService extends DefaultTransactionService implements MongoRouteSourced {

    final String source

    MongoRouteTransactionService(String source) {
        this.source = source
    }
}

class MongoRouteMappingContext extends KeyValueMappingContext implements MongoRouteSourced {

    final String source

    MongoRouteMappingContext(String source) {
        super('routes')
        this.source = source
    }
}

/**
 * Creates the bean a route registers under each contested name, of the type the Mongo plugin registers under it, and
 * tells such a bean from the Mongo plugin's.
 */
class MongoRouteBeans {

    static final String NAME_PROPERTY = 'routes.name'
    static final List<String> NAMES = ['transactionManager', 'grailsDatastoreEventPublisher', 'mongoAutoTimestampEventListenerFactory',
                                       'defaultTransactionService', 'grailsDomainClassMappingContext'].asImmutable()

    private static final Map<String, Class> TYPES = [
            transactionManager             : MongoRouteTransactionManager,
            grailsDatastoreEventPublisher  : MongoRouteEventPublisher,
            mongoAutoTimestampEventListenerFactory: MongoRouteListenerFactory,
            defaultTransactionService      : MongoRouteTransactionService,
            grailsDomainClassMappingContext: MongoRouteMappingContext
    ]

    static Object create(String name, String source) {
        TYPES[name].getDeclaredConstructor(String).newInstance(source)
    }

    static Class typeOf(String name) {
        TYPES[name]
    }

    static String sourceOf(Object bean) {
        bean instanceof MongoRouteSourced ? ((MongoRouteSourced) bean).source : null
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
                    it.supplier { MongoRouteBeans.create(name, source) }
                }
            }
        } as BeanRegistrar
    }
}

class MongoRoutesEarlierDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['mongodb']

    @Override
    Closure doWithSpring() {
        MongoRouteBeans.doWithSpring(MongoBeanOverrideRoutesSpec.PLUGIN_DO_WITH_SPRING_BEFORE, config)
    }
}

class MongoRoutesLaterDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['mongodb']

    @Override
    Closure doWithSpring() {
        MongoRouteBeans.doWithSpring(MongoBeanOverrideRoutesSpec.PLUGIN_DO_WITH_SPRING_AFTER, config)
    }
}

class MongoRoutesEarlierRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['mongodb']

    @Override
    BeanRegistrar beanRegistrar() {
        MongoRouteBeans.registrar(MongoBeanOverrideRoutesSpec.PLUGIN_REGISTRAR_BEFORE)
    }
}

class MongoRoutesLaterRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['mongodb']

    @Override
    BeanRegistrar beanRegistrar() {
        MongoRouteBeans.registrar(MongoBeanOverrideRoutesSpec.PLUGIN_REGISTRAR_AFTER)
    }
}

class MongoRoutesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [MongoRoutesBook]
    }
}

class MongoRoutesBeanMethodApplication extends MongoRoutesApplication {

    private static final String SOURCE = MongoBeanOverrideRoutesSpec.APPLICATION_BEAN_METHOD

    @Bean('transactionManager')
    @ConditionalOnProperty(name = MongoRouteBeans.NAME_PROPERTY, havingValue = 'transactionManager')
    MongoRouteTransactionManager routeTransactionManager() {
        new MongoRouteTransactionManager(SOURCE)
    }

    @Bean('grailsDatastoreEventPublisher')
    @ConditionalOnProperty(name = MongoRouteBeans.NAME_PROPERTY, havingValue = 'grailsDatastoreEventPublisher')
    MongoRouteEventPublisher routeEventPublisher() {
        new MongoRouteEventPublisher(SOURCE)
    }

    @Bean('mongoAutoTimestampEventListenerFactory')
    @ConditionalOnProperty(name = MongoRouteBeans.NAME_PROPERTY, havingValue = 'mongoAutoTimestampEventListenerFactory')
    MongoRouteListenerFactory routeListenerFactory() {
        new MongoRouteListenerFactory(SOURCE)
    }

    @Bean('defaultTransactionService')
    @ConditionalOnProperty(name = MongoRouteBeans.NAME_PROPERTY, havingValue = 'defaultTransactionService')
    MongoRouteTransactionService routeTransactionService() {
        new MongoRouteTransactionService(SOURCE)
    }

    @Bean('grailsDomainClassMappingContext')
    @ConditionalOnProperty(name = MongoRouteBeans.NAME_PROPERTY, havingValue = 'grailsDomainClassMappingContext')
    MongoRouteMappingContext routeMappingContext() {
        new MongoRouteMappingContext(SOURCE)
    }
}

@GrailsBeans
class MongoRoutesBeansBlockApplication extends MongoRoutesApplication {

    def beans = {
        bean('transactionManager', MongoRouteTransactionManager).conditionalOnProperty(MongoRouteBeans.NAME_PROPERTY, havingValue: 'transactionManager') {
            new MongoRouteTransactionManager(MongoBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('grailsDatastoreEventPublisher', MongoRouteEventPublisher).conditionalOnProperty(MongoRouteBeans.NAME_PROPERTY, havingValue: 'grailsDatastoreEventPublisher') {
            new MongoRouteEventPublisher(MongoBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('mongoAutoTimestampEventListenerFactory', MongoRouteListenerFactory).conditionalOnProperty(MongoRouteBeans.NAME_PROPERTY, havingValue: 'mongoAutoTimestampEventListenerFactory') {
            new MongoRouteListenerFactory(MongoBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('defaultTransactionService', MongoRouteTransactionService).conditionalOnProperty(MongoRouteBeans.NAME_PROPERTY, havingValue: 'defaultTransactionService') {
            new MongoRouteTransactionService(MongoBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('grailsDomainClassMappingContext', MongoRouteMappingContext).conditionalOnProperty(MongoRouteBeans.NAME_PROPERTY, havingValue: 'grailsDomainClassMappingContext') {
            new MongoRouteMappingContext(MongoBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
    }
}

class MongoRoutesDoWithSpringApplication extends MongoRoutesApplication {

    @Override
    Closure doWithSpring() {
        MongoRouteBeans.doWithSpring(MongoBeanOverrideRoutesSpec.APPLICATION_DO_WITH_SPRING, Holders.grailsApplication.config)
    }
}

@Entity
class MongoRoutesBook {

    String title
}
