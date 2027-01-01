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
package org.grails.plugin.hibernate

import groovy.transform.CompileStatic

import org.hibernate.Interceptor
import org.hibernate.SessionFactory

import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.SearchStrategy
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager

import grails.compiler.beans.GrailsBeans
import grails.core.GrailsApplication
import grails.core.GrailsClass
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory
import org.grails.datastore.gorm.proxy.ProxyHandlerAdapter
import org.grails.datastore.mapping.engine.types.CustomTypeMarshaller
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.HibernateEventListeners
import org.grails.orm.hibernate.cfg.HibernateMappingContext
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.orm.hibernate.proxy.GrailsBytecodeProvider
import org.grails.orm.hibernate.proxy.HibernateProxyHandler
import org.grails.plugin.hibernate.support.AggregatePersistenceContextInterceptor
import org.grails.plugin.hibernate.support.GrailsOpenSessionInViewInterceptor

/**
 * Declares the beans of GORM for Hibernate, each under its name only when the context has no bean of that name, so
 * a bean that another plugin or the application registers under one of the names, by any route read before this
 * configuration, is the one the context keeps and the one the other beans are built from.
 *
 * <p>The beans whose names are computed, from the data sources and the data services, are registered by
 * {@link HibernateDatastoreBeanDefinitionRegistrar} under the same rule, and so is {@code autoTimestampEventListener},
 * the alias of {@code hibernateAutoTimestampEventListener}: a bean of that name is kept, and the listener of the
 * datastore stays registered under its own name.</p>
 *
 * <p>The datastore is built from a {@link HibernateDatastoreSetup}: the singleton a context that is not a Grails
 * application registers, or in a Grails application the one built from the {@code grailsApplication}. With
 * {@code grails.gorm.hibernate.asyncBootstrap}, the connection source factory is handed the mapping context that the
 * {@link HibernateMappingContextPreinitializer} a Grails application registers started building in the background,
 * and takes it when it is built from the same inputs.</p>
 *
 * <p>A Grails application reads it through {@link HibernateDatastoreAutoConfiguration}, while the Hibernate plugin is
 * loaded; any other context through {@link HibernateDatastoreConfigurationPostProcessor}, which
 * {@code HibernateDatastoreSpringInitializer} registers. The {@code dataSource} bean of the default data source is not
 * one of its beans: the plugin and the initializer each register a {@code HibernateDatastoreConnectionSourcesRegistrar}
 * post-processor, which registers it after the configuration classes are read.</p>
 */
@CompileStatic
@GrailsBeans
@Configuration(proxyBeanMethods = false)
@Import(HibernateDatastoreBeanDefinitionRegistrar)
class HibernateDatastoreConfiguration {

    def beans = {
        bean('hibernateProxyHandler', HibernateProxyHandler).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('hibernateBytecodeProvider', GrailsBytecodeProvider).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('grailsDatastoreEventPublisher', ConfigurableApplicationContextEventPublisher).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('dataSourceConnectionSourceFactory', CachedDataSourceConnectionSourceFactory).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        // Given, by their names, the beans that the definition the initializer describes is autowired with by name
        bean('hibernateConnectionSourceFactory', HibernateConnectionSourceFactory).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier(HibernateDatastoreSetup.BEAN_NAME) HibernateDatastoreSetup setup,
            @Qualifier('hibernateBytecodeProvider') GrailsBytecodeProvider bytecodeProvider,
            @Qualifier('dataSourceConnectionSourceFactory') DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory,
            @Qualifier('tenantResolver') ObjectProvider<TenantResolver> tenantResolver,
            @Qualifier('customTypes') ObjectProvider<List<CustomTypeMarshaller>> customTypes,
            @Qualifier('hibernateEventListeners') ObjectProvider<HibernateEventListeners> hibernateEventListeners,
            @Qualifier('interceptor') ObjectProvider<Interceptor> interceptor,
            @Qualifier(HibernateMappingContextPreinitializer.BEAN_NAME) ObjectProvider<HibernateMappingContextPreinitializer> mappingContextPreinitializer ->
            HibernateConnectionSourceFactory factory = new HibernateConnectionSourceFactory(bytecodeProvider, setup.persistentClasses)
            HibernateMappingContextPreinitializer preinitializer = mappingContextPreinitializer.getIfAvailable()
            if (preinitializer != null) {
                factory.backgroundMappingContext = preinitializer.backgroundMappingContext
            }
            factory.dataSourceConnectionSourceFactory = dataSourceConnectionSourceFactory
            TenantResolver resolver = tenantResolver.getIfAvailable()
            if (resolver != null) {
                factory.tenantResolver = resolver
            }
            List<CustomTypeMarshaller> types = customTypes.getIfAvailable()
            if (types != null) {
                factory.customTypes = types
            }
            HibernateEventListeners listeners = hibernateEventListeners.getIfAvailable()
            if (listeners != null) {
                factory.hibernateEventListeners = listeners
            }
            Interceptor hibernateInterceptor = interceptor.getIfAvailable()
            if (hibernateInterceptor != null) {
                factory.interceptor = hibernateInterceptor
            }
            factory
        }

        bean('hibernateAutoTimestampEventListenerFactory', AutoTimestampEventListenerFactory, DefaultAutoTimestampEventListenerFactory).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('hibernateDatastore', HibernateDatastore).primary().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier(HibernateDatastoreSetup.BEAN_NAME) HibernateDatastoreSetup setup,
            @Qualifier('hibernateConnectionSourceFactory') HibernateConnectionSourceFactory connectionSourceFactory,
            @Qualifier('grailsDatastoreEventPublisher') ConfigurableApplicationEventPublisher eventPublisher,
            @Qualifier('hibernateAutoTimestampEventListenerFactory') AutoTimestampEventListenerFactory autoTimestampEventListenerFactory ->
            new HibernateDatastore(setup.configuration, connectionSourceFactory, eventPublisher, autoTimestampEventListenerFactory)
        }

        bean('sessionFactory', SessionFactory).primary().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore ->
            hibernateDatastore.sessionFactory
        }

        bean('transactionManager', PlatformTransactionManager).primary().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore ->
            hibernateDatastore.transactionManager
        }

        // the listener of the default data source, which autoTimestampEventListener, the name it had before, still names
        // where the context has no bean of that name: HibernateDatastoreBeanDefinitionRegistrar registers the alias
        bean('hibernateAutoTimestampEventListener', AutoTimestampEventListener).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore ->
            hibernateDatastore.autoTimestampEventListener
        }

        bean('grailsDomainClassMappingContext', HibernateMappingContext).lazy().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore ->
            hibernateDatastore.mappingContext
        }

        // the beans that take part in a Grails application, which need Grails. The plugin's beanRegistrar() has
        // prepared the configuration of the application before the configuration classes are read.
        group('grails').conditionalOnClass('grails.core.DefaultGrailsApplication') {
            bean(HibernateDatastoreSetup.BEAN_NAME, HibernateDatastoreSetup).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                @Qualifier('grailsApplication') GrailsApplication grailsApplication ->
                List<Class> domainClasses = []
                for (GrailsClass domainClass : grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE)) {
                    domainClasses.add(domainClass.clazz)
                }
                new HibernateDatastoreSetup(grailsApplication.config, domainClasses)
            }

            bean('persistenceInterceptor', AggregatePersistenceContextInterceptor).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                @Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore ->
            }

            bean('proxyHandler', ProxyHandlerAdapter).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                @Qualifier('hibernateProxyHandler') HibernateProxyHandler hibernateProxyHandler ->
            }
        }

        // the interceptor that opens a session for each request of a web application, which needs Grails and the Servlet API
        group('openSessionInView').conditionalOnClass('grails.core.DefaultGrailsApplication', 'org.grails.plugin.hibernate.support.GrailsOpenSessionInViewInterceptor').annotate(Conditional, value: HibernateOpenSessionInViewCondition) {
            bean('openSessionInViewInterceptor', GrailsOpenSessionInViewInterceptor).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                @Qualifier(HibernateDatastoreSetup.BEAN_NAME) HibernateDatastoreSetup setup,
                @Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore ->
                GrailsOpenSessionInViewInterceptor interceptor = new GrailsOpenSessionInViewInterceptor()
                interceptor.hibernateDatastore = hibernateDatastore
                interceptor.lazy = setup.configuration != null && setup.configuration.getProperty(HibernateOpenSessionInViewCondition.LAZY_PROPERTY, Boolean, false)
                interceptor
            }
        }
    }
}
