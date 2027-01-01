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

import groovy.transform.CompileStatic

import org.neo4j.driver.Driver

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.SearchStrategy
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import

import grails.compiler.beans.GrailsBeans
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.plugins.GrailsPluginManager
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.neo4j.connections.Neo4jConnectionSourceFactory
import org.grails.datastore.gorm.plugin.support.DatastoreBeanDefinitions
import org.grails.datastore.gorm.plugin.support.DatastoreWebApplicationCondition
import org.grails.datastore.gorm.plugin.support.PersistenceContextInterceptorAggregator
import org.grails.datastore.gorm.support.DatastorePersistenceContextInterceptor
import org.grails.datastore.mapping.web.support.OpenSessionInViewInterceptor

/**
 * Declares the beans of GORM for Neo4j, each under its name only when the context has no bean of its name, so a bean
 * that another plugin, GORM for Hibernate or the application registers under one of the names, by any route read
 * before this configuration, is the one the context keeps and the one the other beans are built from.
 *
 * <p>The beans whose names are computed, one per data service, and the aliases {@code transactionManager} and
 * {@code grailsDomainClassMappingContext}, are registered by {@link Neo4jDatastoreBeanDefinitionRegistrar} under the
 * same rule.</p>
 *
 * <p>The datastore is built from a {@link Neo4jDatastoreSetup}: the singleton a context that is not a Grails
 * application registers, or in a Grails application the one built from the {@code grailsApplication}.</p>
 *
 * <p>A Grails application reads it through {@link Neo4jDatastoreAutoConfiguration}, while the Neo4j plugin is loaded;
 * any other context through {@link Neo4jDatastoreConfigurationPostProcessor}, which
 * {@code Neo4jDataStoreSpringInitializer} registers.</p>
 *
 * @since 10.0
 */
@CompileStatic
@GrailsBeans
@Configuration(proxyBeanMethods = false)
@Import(Neo4jDatastoreBeanDefinitionRegistrar)
class Neo4jDatastoreConfiguration {

    def beans = {
        bean('grailsDatastoreEventPublisher', ConfigurableApplicationContextEventPublisher).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        // given, by their names, the beans that the definition the initializer describes is autowired with by name
        bean('neo4jConnectionSourceFactory', Neo4jConnectionSourceFactory).autowireByName().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('neo4jAutoTimestampEventListenerFactory', AutoTimestampEventListenerFactory, DefaultAutoTimestampEventListenerFactory).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('neo4jDatastore', Neo4jDatastore).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier(Neo4jDatastoreSetup.BEAN_NAME) Neo4jDatastoreSetup setup,
            @Qualifier('neo4jConnectionSourceFactory') Neo4jConnectionSourceFactory connectionSourceFactory,
            @Qualifier('grailsDatastoreEventPublisher') ConfigurableApplicationEventPublisher eventPublisher,
            @Qualifier('neo4jAutoTimestampEventListenerFactory') AutoTimestampEventListenerFactory autoTimestampEventListenerFactory ->
            new Neo4jDatastore(setup.configuration, connectionSourceFactory, eventPublisher, autoTimestampEventListenerFactory, setup.persistentClasses)
        }

        bean('neo4jMappingContext', Neo4jMappingContext).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore ->
            neo4jDatastore.mappingContext
        }

        bean('neo4jTransactionManager', Neo4jDatastoreTransactionManager).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore ->
            neo4jDatastore.transactionManager
        }

        bean('neo4jAutoTimestampEventListener', AutoTimestampEventListener).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore ->
            neo4jDatastore.autoTimestampEventListener
        }

        bean('neo4jDriver', Driver).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore ->
            neo4jDatastore.boltDriver
        }

        bean('neo4jPersistenceInterceptor', DatastorePersistenceContextInterceptor).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore ->
        }

        bean('neo4jPersistenceContextInterceptorAggregator', PersistenceContextInterceptorAggregator).staticMethod().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        // the setup of a Grails application, which needs Grails. The plugin's beanRegistrar() has prepared the
        // configuration of the application before the configuration classes are read.
        group('grails').conditionalOnClass('grails.core.DefaultGrailsApplication') {
            bean(Neo4jDatastoreSetup.BEAN_NAME, Neo4jDatastoreSetup).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                @Qualifier('grailsApplication') GrailsApplication grailsApplication,
                @Qualifier(GrailsPluginManager.BEAN_NAME) GrailsPluginManager pluginManager ->
                List<Class> domainClasses = []
                for (GrailsClass domainClass : grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE)) {
                    domainClasses.add(domainClass.clazz)
                }
                Neo4jDatastoreSetup.of(grailsApplication.config, domainClasses, DatastoreBeanDefinitions.isSecondaryToHibernate(pluginManager))
            }
        }

        // the interceptor that opens a session for each request of a web application
        group('openSessionInView').conditionalOnClass('org.grails.datastore.mapping.web.support.OpenSessionInViewInterceptor').annotate(Conditional, value: DatastoreWebApplicationCondition) {
            bean('neo4jOpenSessionInViewInterceptor', OpenSessionInViewInterceptor).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                @Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore ->
                OpenSessionInViewInterceptor interceptor = new OpenSessionInViewInterceptor()
                interceptor.datastore = neo4jDatastore
                interceptor
            }
        }
    }
}
