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

import javax.sql.DataSource

import org.hibernate.SessionFactory

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanDefinitionStoreException
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.core.type.AnnotationMetadata

import grails.boot.config.GrailsAutoConfiguration
import grails.compiler.beans.GrailsBeans
import grails.util.Holders
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration

import spock.lang.Specification
import spock.lang.Unroll

/**
 * The routes of {@link HibernateBeanOverrideRoutesSpec}, against {@link HibernateDatastoreConfiguration} read as an
 * auto-configuration is read, after the application's own configuration classes, instead of the plugin: a bean that
 * a plugin or the application registers under one of its names before the configuration is read is the bean under
 * the name whether or not overriding is allowed; one the application's {@code doWithSpring}, where
 * {@code resources.groovy} is read, registers afterwards replaces the configuration's, which a context that does not
 * allow overriding refuses.
 */
class HibernateDatastoreConfigurationRoutesSpec extends Specification {

    static final String ROUTE = HibernateBeanOverrideRoutesSpec.ROUTE
    static final String CONFIGURATION = 'the bean of the configuration'
    static final String FAILS = HibernateBeanOverrideRoutesSpec.FAILS

    static final String PLUGIN_DO_WITH_SPRING = HibernateBeanOverrideRoutesSpec.PLUGIN_DO_WITH_SPRING_BEFORE
    static final String PLUGIN_REGISTRAR = HibernateBeanOverrideRoutesSpec.PLUGIN_REGISTRAR_BEFORE
    static final String APPLICATION_BEAN_METHOD = HibernateBeanOverrideRoutesSpec.APPLICATION_BEAN_METHOD
    static final String APPLICATION_BEANS_BLOCK = HibernateBeanOverrideRoutesSpec.APPLICATION_BEANS_BLOCK
    static final String APPLICATION_DO_WITH_SPRING = HibernateBeanOverrideRoutesSpec.APPLICATION_DO_WITH_SPRING

    private static final Map<String, List<Class>> PLUGINS = [
            (PLUGIN_DO_WITH_SPRING)     : [RoutesEarlierDoWithSpringGrailsPlugin],
            (PLUGIN_REGISTRAR)          : [RoutesEarlierRegistrarGrailsPlugin],
            (APPLICATION_BEAN_METHOD)   : [],
            (APPLICATION_BEANS_BLOCK)   : [],
            (APPLICATION_DO_WITH_SPRING): []
    ]

    private static final Map<String, Class> APPLICATIONS = [
            (PLUGIN_DO_WITH_SPRING)     : ConfigurationRoutesApplication,
            (PLUGIN_REGISTRAR)          : ConfigurationRoutesApplication,
            (APPLICATION_BEAN_METHOD)   : ConfigurationRoutesBeanMethodApplication,
            (APPLICATION_BEANS_BLOCK)   : ConfigurationRoutesBeansBlockApplication,
            (APPLICATION_DO_WITH_SPRING): ConfigurationRoutesDoWithSpringApplication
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
        route                      | name                        || allowed | disabled
        PLUGIN_DO_WITH_SPRING      | 'transactionManager'        || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING      | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING      | 'defaultTransactionService' || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING      | 'dataSource'                || ROUTE   | ROUTE
        PLUGIN_DO_WITH_SPRING      | 'sessionFactory_books'      || ROUTE   | ROUTE

        PLUGIN_REGISTRAR           | 'transactionManager'        || ROUTE   | ROUTE
        PLUGIN_REGISTRAR           | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        PLUGIN_REGISTRAR           | 'defaultTransactionService' || ROUTE   | ROUTE
        PLUGIN_REGISTRAR           | 'dataSource'                || ROUTE   | ROUTE
        PLUGIN_REGISTRAR           | 'sessionFactory_books'      || ROUTE   | ROUTE

        APPLICATION_BEAN_METHOD    | 'transactionManager'        || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD    | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD    | 'defaultTransactionService' || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD    | 'dataSource'                || ROUTE   | ROUTE
        APPLICATION_BEAN_METHOD    | 'sessionFactory_books'      || ROUTE   | ROUTE

        APPLICATION_BEANS_BLOCK    | 'transactionManager'        || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK    | 'hibernateProxyHandler'     || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK    | 'defaultTransactionService' || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK    | 'dataSource'                || ROUTE   | ROUTE
        APPLICATION_BEANS_BLOCK    | 'sessionFactory_books'      || ROUTE   | ROUTE

        APPLICATION_DO_WITH_SPRING | 'transactionManager'        || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING | 'hibernateProxyHandler'     || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING | 'defaultTransactionService' || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING | 'dataSource'                || ROUTE   | FAILS
        APPLICATION_DO_WITH_SPRING | 'sessionFactory_books'      || ROUTE   | FAILS
    }

    void 'the beans of the configuration are built from a hibernateProxyHandler a route registers'() {
        given:
        Map<String, Object> properties = HibernatePluginContexts.dataSourceSettings('configurationRoutesBuiltFrom', false)
        properties.put(RouteBeans.NAME_PROPERTY, 'hibernateProxyHandler')

        when:
        context = HibernatePluginContexts.start(PLUGINS[PLUGIN_REGISTRAR], APPLICATIONS[PLUGIN_REGISTRAR], properties, false)

        then:
        context.getBean('proxyHandler').@delegate.is(context.getBean('hibernateProxyHandler'))
        RouteBeans.sourceOf(context.getBean('hibernateProxyHandler')) == PLUGIN_REGISTRAR
    }

    private String outcome(String route, String name, boolean allowBeanDefinitionOverriding) {
        HibernatePluginContexts.close(context)
        context = null
        Map<String, Object> properties = HibernatePluginContexts.dataSourceSettings(
                "configurationRoutes${Math.abs((route + name + allowBeanDefinitionOverriding).hashCode())}", name.endsWith('_books'))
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
            return CONFIGURATION
        }
        assert source == route
        ROUTE
    }
}

/** Imports the configuration deferred, after the application's own configuration classes, as Spring Boot imports an auto-configuration. */
class DeferredHibernateDatastoreConfiguration implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        [HibernateDatastoreConfiguration.name] as String[]
    }
}

@Import(DeferredHibernateDatastoreConfiguration)
class ConfigurationRoutesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [RoutesBook]
    }
}

class ConfigurationRoutesBeanMethodApplication extends ConfigurationRoutesApplication {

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
class ConfigurationRoutesBeansBlockApplication extends ConfigurationRoutesApplication {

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

class ConfigurationRoutesDoWithSpringApplication extends ConfigurationRoutesApplication {

    @Override
    Closure doWithSpring() {
        RouteBeans.doWithSpring(HibernateBeanOverrideRoutesSpec.APPLICATION_DO_WITH_SPRING, Holders.grailsApplication.config)
    }
}
