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

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

import javax.sql.DataSource

import org.hibernate.SessionFactory

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanDefinitionStoreException
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus

import grails.boot.config.GrailsAutoConfiguration
import grails.compiler.beans.GrailsBeans
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.util.Holders
import org.grails.datastore.gorm.services.DefaultTransactionService
import org.grails.orm.hibernate.proxy.HibernateProxyHandler

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins, for each route an application or a plugin can register a bean by, what becomes of a bean registered under
 * a name the Hibernate plugin also registers: the route's bean is the one the context has, the Hibernate plugin's
 * bean is, or the context does not start. Each row is started twice, allowing bean definition overriding, as a
 * Grails application does unless told otherwise, and not allowing it, as {@code spring.main.allow-bean-definition-overriding}
 * set to {@code false} does.
 *
 * <p>The names are of each kind the plugin registers: fixed names its auto-configuration declares
 * ({@code transactionManager}, {@code hibernateProxyHandler}), the name of a data service
 * ({@code defaultTransactionService}) and the name of a bean of an additional data source ({@code sessionFactory_books}),
 * which the registrar the auto-configuration imports computes, and the {@code dataSource} of the default data source,
 * which the post-processor the plugin's {@code beanRegistrar()} registers computes after the configuration classes are
 * read.</p>
 *
 * <p>The auto-configuration is read after every plugin's {@code doWithSpring} and {@code beanRegistrar()} and after the
 * application's own configuration classes, and registers each bean only when the context has none of its name, so
 * every route but one keeps its bean whether or not overriding is allowed. The application's {@code doWithSpring},
 * where {@code grails-app/conf/spring/resources.groovy} is read, so its rows are those of {@code resources.groovy} as
 * well, registers its beans afterwards and replaces the plugin's, which needs overriding.</p>
 */
class HibernateBeanOverrideRoutesSpec extends Specification {

    /** The route's bean is the bean under the name. */
    static final String ROUTE = 'the bean of the route'
    /** The Hibernate plugin's bean is the bean under the name; the route's bean is dropped. */
    static final String HIBERNATE = 'the Hibernate bean'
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
            (PLUGIN_DO_WITH_SPRING_BEFORE): [RoutesEarlierDoWithSpringGrailsPlugin, HibernateGrailsPlugin],
            (PLUGIN_DO_WITH_SPRING_AFTER) : [HibernateGrailsPlugin, RoutesLaterDoWithSpringGrailsPlugin],
            (PLUGIN_REGISTRAR_BEFORE)     : [RoutesEarlierRegistrarGrailsPlugin, HibernateGrailsPlugin],
            (PLUGIN_REGISTRAR_AFTER)      : [HibernateGrailsPlugin, RoutesLaterRegistrarGrailsPlugin],
            (APPLICATION_BEAN_METHOD)     : [HibernateGrailsPlugin],
            (APPLICATION_BEANS_BLOCK)     : [HibernateGrailsPlugin],
            (APPLICATION_DO_WITH_SPRING)  : [HibernateGrailsPlugin]
    ]

    private static final Map<String, Class> APPLICATIONS = [
            (PLUGIN_DO_WITH_SPRING_BEFORE): RoutesApplication,
            (PLUGIN_DO_WITH_SPRING_AFTER) : RoutesApplication,
            (PLUGIN_REGISTRAR_BEFORE)     : RoutesApplication,
            (PLUGIN_REGISTRAR_AFTER)      : RoutesApplication,
            (APPLICATION_BEAN_METHOD)     : RoutesBeanMethodApplication,
            (APPLICATION_BEANS_BLOCK)     : RoutesBeansBlockApplication,
            (APPLICATION_DO_WITH_SPRING)  : RoutesDoWithSpringApplication
    ]

    ConfigurableApplicationContext context

    void cleanup() {
        HibernatePluginContexts.close(context)
    }

    @Unroll
    void '#name registered by #route: #allowed when overriding is allowed, #disabled when it is not'() {
        expect:
        outcome(route, name, true) == allowed
        outcome(route, name, false) == disabled

        where:
        route                        | name                        || allowed | disabled
        PLUGIN_DO_WITH_SPRING_BEFORE | 'transactionManager'        || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'defaultTransactionService' || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'dataSource'                || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_BEFORE | 'sessionFactory_books'      || ROUTE   | ROUTE

        PLUGIN_DO_WITH_SPRING_AFTER  | 'transactionManager'        || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'defaultTransactionService' || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'dataSource'                || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING_AFTER  | 'sessionFactory_books'      || ROUTE   | ROUTE

        PLUGIN_REGISTRAR_BEFORE      | 'transactionManager'        || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'defaultTransactionService' || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'dataSource'                || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_BEFORE      | 'sessionFactory_books'      || ROUTE   | ROUTE

        PLUGIN_REGISTRAR_AFTER       | 'transactionManager'        || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'defaultTransactionService' || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'dataSource'                || ROUTE   | ROUTE
        PLUGIN_REGISTRAR_AFTER       | 'sessionFactory_books'      || ROUTE   | ROUTE

        APPLICATION_BEAN_METHOD      | 'transactionManager'        || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'defaultTransactionService' || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'dataSource'                || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD      | 'sessionFactory_books'      || ROUTE   | ROUTE

        APPLICATION_BEANS_BLOCK      | 'transactionManager'        || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'defaultTransactionService' || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'dataSource'                || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK      | 'sessionFactory_books'      || ROUTE   | ROUTE

        APPLICATION_DO_WITH_SPRING   | 'transactionManager'        || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'hibernateProxyHandler'     || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'defaultTransactionService' || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'dataSource'                || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING   | 'sessionFactory_books'      || ROUTE   | FAILS
    }

    void 'the plugins that register the other bean load where their names say'() {
        when:
        context = HibernatePluginContexts.start([RoutesEarlierRegistrarGrailsPlugin, HibernateGrailsPlugin, RoutesLaterRegistrarGrailsPlugin,
                                                 RoutesEarlierDoWithSpringGrailsPlugin, RoutesLaterDoWithSpringGrailsPlugin],
                RoutesApplication, HibernatePluginContexts.dataSourceSettings('routesOrder', false), true)

        then:
        List<String> names = context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name
        names.indexOf('routesEarlierRegistrar') < names.indexOf('hibernate')
        names.indexOf('routesEarlierDoWithSpring') < names.indexOf('hibernate')
        names.indexOf('routesLaterRegistrar') > names.indexOf('hibernate')
        names.indexOf('routesLaterDoWithSpring') > names.indexOf('hibernate')
    }

    void 'with no other bean of the names every route leaves the Hibernate beans in place'() {
        when:
        context = HibernatePluginContexts.start(PLUGINS[route], APPLICATIONS[route],
                HibernatePluginContexts.dataSourceSettings("routesNone${route.hashCode().abs()}", true), false)

        then:
        RouteBeans.NAMES.every { RouteBeans.sourceOf(context.getBean(it)) == null }

        where:
        route << PLUGINS.keySet()
    }

    /**
     * Starts the context of the row and says what became of the name: the route's bean, the Hibernate bean, or a
     * context that does not start because one definition would replace the other.
     */
    private String outcome(String route, String name, boolean allowBeanDefinitionOverriding) {
        HibernatePluginContexts.close(context)
        context = null
        Map<String, Object> properties = HibernatePluginContexts.dataSourceSettings(
                "routes${Math.abs((route + name + allowBeanDefinitionOverriding).hashCode())}", name.endsWith('_books'))
        properties.put(RouteBeans.NAME_PROPERTY, name)
        try {
            context = HibernatePluginContexts.start(PLUGINS[route], APPLICATIONS[route], properties, allowBeanDefinitionOverriding)
        }
        catch (BeansException e) {
            Throwable cause = HibernatePluginContexts.rootCause(e)
            assert cause instanceof BeanDefinitionStoreException: "the context failed for another reason than a second definition of the name: $e"
            return FAILS
        }
        String source = RouteBeans.sourceOf(context.getBean(name))
        if (source == null) {
            return HIBERNATE
        }
        assert source == route
        ROUTE
    }
}

/** A bean registered by a route, which says which. */
interface RouteSourced {

    String getSource()
}

class RouteTransactionManager extends AbstractPlatformTransactionManager implements RouteSourced {

    final String source

    RouteTransactionManager(String source) {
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

class RouteProxyHandler extends HibernateProxyHandler implements RouteSourced {

    final String source

    RouteProxyHandler(String source) {
        this.source = source
    }
}

class RouteDataSource extends DriverManagerDataSource implements RouteSourced {

    final String source

    RouteDataSource(String source) {
        super('jdbc:h2:mem:routeDataSource;DB_CLOSE_DELAY=-1')
        this.source = source
    }
}

class RouteTransactionService extends DefaultTransactionService implements RouteSourced {

    final String source

    RouteTransactionService(String source) {
        this.source = source
    }
}

/** Answers the route's name for {@code getSource()} and nothing of substance for anything else. */
class RouteSessionFactoryHandler implements InvocationHandler {

    final String source

    RouteSessionFactoryHandler(String source) {
        this.source = source
    }

    @Override
    Object invoke(Object proxy, Method method, Object[] args) {
        switch (method.name) {
            case 'getSource': return source
            case 'toString': return "RouteSessionFactory[$source]".toString()
            case 'hashCode': return System.identityHashCode(proxy)
            case 'equals': return proxy.is(args[0])
            case 'isClosed': return false
            default: return null
        }
    }
}

/**
 * Creates the bean a route registers under each contested name, of the type the Hibernate plugin registers under
 * it, and tells such a bean from the Hibernate plugin's.
 */
class RouteBeans {

    static final String NAME_PROPERTY = 'routes.name'
    static final List<String> NAMES = ['transactionManager', 'hibernateProxyHandler', 'defaultTransactionService', 'dataSource',
                                       'sessionFactory_books'].asImmutable()

    private static final Map<String, String> FACTORY_METHODS = [
            transactionManager       : 'transactionManager',
            hibernateProxyHandler    : 'hibernateProxyHandler',
            defaultTransactionService: 'transactionService',
            dataSource               : 'dataSource',
            sessionFactory_books     : 'sessionFactory'
    ]

    private static final Map<String, Class> TYPES = [
            transactionManager       : RouteTransactionManager,
            hibernateProxyHandler    : RouteProxyHandler,
            defaultTransactionService: RouteTransactionService,
            dataSource               : RouteDataSource,
            sessionFactory_books     : SessionFactory
    ]

    static RouteTransactionManager transactionManager(String source) {
        new RouteTransactionManager(source)
    }

    static RouteProxyHandler hibernateProxyHandler(String source) {
        new RouteProxyHandler(source)
    }

    static RouteTransactionService transactionService(String source) {
        new RouteTransactionService(source)
    }

    static DataSource dataSource(String source) {
        new RouteDataSource(source)
    }

    static SessionFactory sessionFactory(String source) {
        (SessionFactory) Proxy.newProxyInstance(RouteBeans.classLoader, [SessionFactory, RouteSourced] as Class[],
                new RouteSessionFactoryHandler(source))
    }

    static Object create(String name, String source) {
        RouteBeans."${FACTORY_METHODS[name]}"(source)
    }

    static Class typeOf(String name) {
        TYPES[name]
    }

    static String factoryMethodOf(String name) {
        FACTORY_METHODS[name]
    }

    static String sourceOf(Object bean) {
        bean instanceof RouteSourced ? ((RouteSourced) bean).source : null
    }

    /** The contested name the row registers, or {@code null} when it registers none. */
    static String contested(PropertyResolver config) {
        config.getProperty(NAME_PROPERTY)
    }

    static Closure doWithSpring(String source, PropertyResolver config) {
        String name = contested(config)
        String factoryMethod = name ? factoryMethodOf(name) : null
        return { ->
            if (name) {
                "$name"(RouteBeans, source) { bean ->
                    bean.factoryMethod = factoryMethod
                }
            }
        }
    }

    static BeanRegistrar registrar(String source) {
        { BeanRegistry registry, Environment environment ->
            String name = contested(environment)
            if (name) {
                Class type = typeOf(name)
                registry.registerBean(name, type) {
                    it.supplier { RouteBeans.create(name, source) }
                }
            }
        } as BeanRegistrar
    }
}

class RoutesEarlierDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['hibernate']

    @Override
    Closure doWithSpring() {
        RouteBeans.doWithSpring(HibernateBeanOverrideRoutesSpec.PLUGIN_DO_WITH_SPRING_BEFORE, config)
    }
}

class RoutesLaterDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['hibernate']

    @Override
    Closure doWithSpring() {
        RouteBeans.doWithSpring(HibernateBeanOverrideRoutesSpec.PLUGIN_DO_WITH_SPRING_AFTER, config)
    }
}

class RoutesEarlierRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['hibernate']

    @Override
    BeanRegistrar beanRegistrar() {
        RouteBeans.registrar(HibernateBeanOverrideRoutesSpec.PLUGIN_REGISTRAR_BEFORE)
    }
}

class RoutesLaterRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['hibernate']

    @Override
    BeanRegistrar beanRegistrar() {
        RouteBeans.registrar(HibernateBeanOverrideRoutesSpec.PLUGIN_REGISTRAR_AFTER)
    }
}

class RoutesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [RoutesBook]
    }
}

class RoutesBeanMethodApplication extends RoutesApplication {

    private static final String SOURCE = HibernateBeanOverrideRoutesSpec.APPLICATION_BEAN_METHOD

    @Bean('transactionManager')
    @ConditionalOnProperty(name = RouteBeans.NAME_PROPERTY, havingValue = 'transactionManager')
    RouteTransactionManager routeTransactionManager() {
        RouteBeans.transactionManager(SOURCE)
    }

    @Bean('hibernateProxyHandler')
    @ConditionalOnProperty(name = RouteBeans.NAME_PROPERTY, havingValue = 'hibernateProxyHandler')
    RouteProxyHandler routeHibernateProxyHandler() {
        RouteBeans.hibernateProxyHandler(SOURCE)
    }

    @Bean('defaultTransactionService')
    @ConditionalOnProperty(name = RouteBeans.NAME_PROPERTY, havingValue = 'defaultTransactionService')
    RouteTransactionService routeTransactionService() {
        RouteBeans.transactionService(SOURCE)
    }

    @Bean('dataSource')
    @ConditionalOnProperty(name = RouteBeans.NAME_PROPERTY, havingValue = 'dataSource')
    DataSource routeDataSource() {
        RouteBeans.dataSource(SOURCE)
    }

    @Bean('sessionFactory_books')
    @ConditionalOnProperty(name = RouteBeans.NAME_PROPERTY, havingValue = 'sessionFactory_books')
    SessionFactory routeSessionFactory() {
        RouteBeans.sessionFactory(SOURCE)
    }
}

@GrailsBeans
class RoutesBeansBlockApplication extends RoutesApplication {

    def beans = {
        bean('transactionManager', RouteTransactionManager).conditionalOnProperty(RouteBeans.NAME_PROPERTY, havingValue: 'transactionManager') {
            RouteBeans.transactionManager(HibernateBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('hibernateProxyHandler', RouteProxyHandler).conditionalOnProperty(RouteBeans.NAME_PROPERTY, havingValue: 'hibernateProxyHandler') {
            RouteBeans.hibernateProxyHandler(HibernateBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('defaultTransactionService', RouteTransactionService).conditionalOnProperty(RouteBeans.NAME_PROPERTY, havingValue: 'defaultTransactionService') {
            RouteBeans.transactionService(HibernateBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('dataSource', DataSource).conditionalOnProperty(RouteBeans.NAME_PROPERTY, havingValue: 'dataSource') {
            RouteBeans.dataSource(HibernateBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
        bean('sessionFactory_books', SessionFactory).conditionalOnProperty(RouteBeans.NAME_PROPERTY, havingValue: 'sessionFactory_books') {
            RouteBeans.sessionFactory(HibernateBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK)
        }
    }
}

class RoutesDoWithSpringApplication extends RoutesApplication {

    @Override
    Closure doWithSpring() {
        RouteBeans.doWithSpring(HibernateBeanOverrideRoutesSpec.APPLICATION_DO_WITH_SPRING, Holders.grailsApplication.config)
    }
}

@Entity
class RoutesBook {

    String title
}
