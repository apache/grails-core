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

import java.lang.reflect.Method
import java.lang.reflect.Modifier

import org.hibernate.internal.SessionFactoryImpl

import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy

import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory
import org.grails.datastore.gorm.proxy.ProxyHandlerAdapter
import org.grails.datastore.gorm.services.DefaultTenantService
import org.grails.datastore.gorm.services.DefaultTransactionService
import org.grails.orm.hibernate.GrailsHibernateTransactionManager
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.HibernateMappingContext
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.orm.hibernate.proxy.HibernateProxyHandler
import org.grails.orm.hibernate.support.HibernateDatastoreConnectionSourcesRegistrar
import org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration
import org.grails.plugin.hibernate.HibernateDatastoreSetup
import org.grails.plugin.hibernate.support.AggregatePersistenceContextInterceptor
import org.grails.plugin.hibernate.support.GrailsOpenSessionInViewInterceptor

/**
 * The beans the Hibernate 5 path registers, as the plugin's auto-configuration, the registrar it imports, the plugin's
 * {@code beanRegistrar()} and the post-processor that registers register them: each name with the type the context
 * resolves it to, whether it is primary and lazy, which method the context calls on it when it closes, and the object
 * it is.
 *
 * <p>This is the oracle a change to how the beans are registered is judged against. {@link #expected} says what
 * the current path registers, and {@link #configurationClassNames} which configuration classes it adds as beans;
 * {@link #describe} and {@link #identities} read the same from a started context.</p>
 */
class HibernateBeanInventory {

    static final String BOOKS = HibernatePluginContexts.BOOKS

    /** The context calls nothing on the bean when it closes. */
    static final String NOT_DESTROYED = 'nothing'

    /**
     * What the Hibernate path registers, by name: the type the context resolves the bean to once it is started,
     * whether its definition is primary and lazy, and what the context calls on the bean when it closes.
     * {@code grailsDomainClassMappingContext} is lazy, as the domain class plugin declares its own, and
     * {@code hibernateDatastoreSetup} holds what the datastore is built from.
     *
     * @param withBooks whether an additional {@code books} data source is configured
     * @param openSessionInView whether the open-session-in-view interceptor is registered: a web application, or a
     * {@code grailsControllerHelper} bean definition, with {@code hibernate.osiv.enabled} left on
     */
    static Map<String, Map<String, Object>> expected(boolean withBooks, boolean openSessionInView) {
        Map<String, Map<String, Object>> beans = [
                hibernateProxyHandler                       : bean(HibernateProxyHandler),
                grailsDatastoreEventPublisher               : bean(ConfigurableApplicationContextEventPublisher),
                dataSourceConnectionSourceFactory           : bean(CachedDataSourceConnectionSourceFactory),
                hibernateConnectionSourceFactory            : bean(HibernateConnectionSourceFactory),
                hibernateAutoTimestampEventListenerFactory  : bean(DefaultAutoTimestampEventListenerFactory),
                hibernateDatastore                          : bean(HibernateDatastore, true, false, 'close'),
                sessionFactory                              : bean(SessionFactoryImpl, true, false, 'close'),
                transactionManager                          : bean(GrailsHibernateTransactionManager, true),
                hibernateAutoTimestampEventListener         : bean(AutoTimestampEventListener),
                hibernateDatastoreConnectionSourcesRegistrar: bean(HibernateDatastoreConnectionSourcesRegistrar),
                grailsDomainClassMappingContext             : bean(HibernateMappingContext, false, true),
                hibernateDatastoreSetup                     : bean(HibernateDatastoreSetup),
                dataSource                                  : bean(TransactionAwareDataSourceProxy),
                defaultTransactionService                   : bean(DefaultTransactionService),
                defaultTenantService                        : bean(DefaultTenantService),
                persistenceInterceptor                      : bean(AggregatePersistenceContextInterceptor),
                proxyHandler                                : bean(ProxyHandlerAdapter)
        ]
        if (withBooks) {
            beans["dataSource_${BOOKS}".toString()] = bean(TransactionAwareDataSourceProxy)
            beans["sessionFactory_${BOOKS}".toString()] = bean(SessionFactoryImpl)
            beans["transactionManager_${BOOKS}".toString()] = bean(GrailsHibernateTransactionManager)
        }
        if (openSessionInView) {
            beans.openSessionInViewInterceptor = bean(GrailsOpenSessionInViewInterceptor)
        }
        beans
    }

    /**
     * The configuration classes the Hibernate path adds as beans: the plugin's auto-configuration, the configuration
     * it imports and the configurations of its groups, that of the open-session-in-view interceptor only where the
     * interceptor is registered.
     */
    static Set<String> configurationClassNames(boolean openSessionInView) {
        String configuration = HibernateDatastoreConfiguration.name
        Set<String> names = [HibernateDatastoreAutoConfiguration.name, configuration,
                             "${configuration}\$GrailsConfiguration".toString()] as Set<String>
        if (openSessionInView) {
            names << "${configuration}\$OpenSessionInViewConfiguration".toString()
        }
        names
    }

    static Map<String, Object> bean(Class type, boolean primary = false, boolean lazy = false, String destroy = NOT_DESTROYED) {
        [type: type, primary: primary, lazy: lazy, destroy: destroy]
    }

    /**
     * Reads the given names from a started context: the type the context resolves each to, whether its definition
     * is primary and lazy, and the method the context calls on it when it closes.
     */
    static Map<String, Map<String, Object>> describe(ConfigurableApplicationContext context, Collection<String> names) {
        ConfigurableListableBeanFactory beanFactory = context.beanFactory
        names.collectEntries { String name ->
            BeanDefinition definition = beanFactory.containsBeanDefinition(name) ? beanFactory.getMergedBeanDefinition(name) : null
            [(name): [type   : context.getType(name),
                      primary: definition?.primary ?: false,
                      lazy   : definition?.lazyInit ?: false,
                      destroy: destruction(context, name, definition)]]
        } as Map<String, Map<String, Object>>
    }

    /**
     * The method the context calls on a singleton when it closes, by the rules Spring applies: {@code destroy} of a
     * {@code DisposableBean}; otherwise the definition's destroy method, where an inferred one, or none given for an
     * {@code AutoCloseable}, is {@code close}, or else a public {@code close} or {@code shutdown} the bean has. The
     * object a factory bean produces is not destroyed, only the factory bean, so a name a factory bean defines
     * answers for the factory bean.
     */
    static String destruction(ConfigurableApplicationContext context, String name, BeanDefinition definition) {
        ConfigurableListableBeanFactory beanFactory = context.beanFactory
        boolean factoryBean = beanFactory.isFactoryBean(name)
        Object bean = beanFactory.getSingleton(factoryBean ? "&${name}".toString() : name) ?: beanFactory.getSingleton(name)
        if (bean == null) {
            return 'not created'
        }
        String destroyed = destroyMethod(bean, definition)
        factoryBean && destroyed != NOT_DESTROYED ? "${destroyed} of the factory bean".toString() : destroyed
    }

    private static String destroyMethod(Object bean, BeanDefinition definition) {
        if (bean instanceof DisposableBean) {
            return 'destroy'
        }
        String destroyMethodName = definition instanceof AbstractBeanDefinition ? ((AbstractBeanDefinition) definition).destroyMethodName : null
        boolean autoCloseable = bean instanceof AutoCloseable
        if (destroyMethodName == AbstractBeanDefinition.INFER_METHOD || (destroyMethodName == null && autoCloseable)) {
            if (autoCloseable) {
                return 'close'
            }
            for (String candidate : ['close', 'shutdown']) {
                Method method = bean.class.methods.find { it.name == candidate && it.parameterCount == 0 }
                if (method != null && Modifier.isPublic(method.modifiers)) {
                    return candidate
                }
            }
            return NOT_DESTROYED
        }
        destroyMethodName ?: NOT_DESTROYED
    }

    /**
     * The names the Hibernate path added to a context: those of the context that one started the same way
     * without the Hibernate plugin does not have.
     */
    static Set<String> addedNames(ConfigurableApplicationContext context, ConfigurableApplicationContext withoutHibernate) {
        names(context) - names(withoutHibernate)
    }

    static Set<String> names(ConfigurableApplicationContext context) {
        ConfigurableListableBeanFactory beanFactory = context.beanFactory
        (beanFactory.beanDefinitionNames.toList() + beanFactory.singletonNames.toList()) as Set<String>
    }

    /**
     * For each bean that is an object of the datastore's, or that another bean is built from, whether it is that
     * object: an entry that maps to {@code false} is a bean the datastore, or the bean built from it, does not use.
     */
    static Map<String, Boolean> identities(ConfigurableApplicationContext context, boolean withBooks, boolean openSessionInView) {
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)
        HibernateConnectionSourceFactory connectionSourceFactory = context.getBean('hibernateConnectionSourceFactory', HibernateConnectionSourceFactory)
        Map<String, Boolean> identities = [
                'hibernateDatastore is the primary HibernateDatastore'                       : datastore.is(context.getBean(HibernateDatastore)),
                'sessionFactory is the datastore\'s'                                         : context.getBean('sessionFactory').is(datastore.sessionFactory),
                'transactionManager is the datastore\'s'                                     : context.getBean('transactionManager').is(datastore.transactionManager),
                'hibernateAutoTimestampEventListener is the datastore\'s'                    : context.getBean('hibernateAutoTimestampEventListener').is(datastore.autoTimestampEventListener),
                'autoTimestampEventListener names the datastore\'s'                          : context.getBean('autoTimestampEventListener').is(datastore.autoTimestampEventListener),
                'grailsDomainClassMappingContext is the datastore\'s'                        : context.getBean('grailsDomainClassMappingContext').is(datastore.mappingContext),
                'dataSource is the datastore\'s'                                             : context.getBean('dataSource').is(datastore.dataSource),
                // the Hibernate 5 datastore publishes through a publisher of its own, which it creates when it is given the context
                'grailsDatastoreEventPublisher is not the datastore\'s'                      : !context.getBean('grailsDatastoreEventPublisher').is(datastore.applicationEventPublisher),
                'hibernateConnectionSourceFactory is the datastore\'s'                       : connectionSourceFactory.is(datastore.connectionSources.factory),
                'dataSourceConnectionSourceFactory is the connection source factory\'s'     : context.getBean('dataSourceConnectionSourceFactory').is(connectionSourceFactory.@dataSourceConnectionSourceFactory),
                'the connection source factory\'s message source is the application context': connectionSourceFactory.@messageSource.is(context),
                'defaultTransactionService is the datastore\'s service'                      : context.getBean('defaultTransactionService').is(datastore.getService(DefaultTransactionService)),
                'defaultTenantService is the datastore\'s service'                           : context.getBean('defaultTenantService').is(datastore.getService(DefaultTenantService)),
                'persistenceInterceptor is built from the datastore'                         : context.getBean('persistenceInterceptor').@hibernateDatastore.is(datastore),
                'proxyHandler adapts hibernateProxyHandler'                                  : context.getBean('proxyHandler').@delegate.is(context.getBean('hibernateProxyHandler'))
        ]
        if (withBooks) {
            HibernateDatastore books = datastore.getDatastoreForConnection(BOOKS)
            identities['dataSource_books is the one dataSourceConnectionSourceFactory created'] =
                    context.getBean("dataSource_${BOOKS}".toString()).is(context.getBean('dataSourceConnectionSourceFactory').create(BOOKS, context.environment).source)
            identities['dataSource_books is the books datastore\'s'] = context.getBean("dataSource_${BOOKS}".toString()).is(books.dataSource)
            identities['sessionFactory_books is the books datastore\'s'] = context.getBean("sessionFactory_${BOOKS}".toString()).is(books.sessionFactory)
            identities['transactionManager_books is the books datastore\'s'] = context.getBean("transactionManager_${BOOKS}".toString()).is(books.transactionManager)
        }
        if (openSessionInView) {
            identities['openSessionInViewInterceptor opens sessions of the datastore\'s session factory'] =
                    context.getBean('openSessionInViewInterceptor', GrailsOpenSessionInViewInterceptor).sessionFactory.is(datastore.sessionFactory)
        }
        identities
    }
}
