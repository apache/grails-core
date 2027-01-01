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
package org.grails.plugins.mongodb

import groovy.transform.CompileStatic

import com.mongodb.client.MongoClient

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.SearchStrategy
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager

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
import org.grails.datastore.gorm.plugin.support.DatastoreBeanDefinitions
import org.grails.datastore.gorm.plugin.support.DatastoreWebApplicationCondition
import org.grails.datastore.gorm.plugin.support.PersistenceContextInterceptorAggregator
import org.grails.datastore.gorm.support.DatastorePersistenceContextInterceptor
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoMappingContext
import org.grails.datastore.mapping.mongo.connections.MongoConnectionSourceFactory
import org.grails.datastore.mapping.web.support.OpenSessionInViewInterceptor

/**
 * Declares the beans of GORM for MongoDB, each under its name only when the context has no bean of its name, so a bean
 * that another plugin, GORM for Hibernate or the application registers under one of the names, by any route read
 * before this configuration, is the one the context keeps and the one the other beans are built from.
 *
 * <p>The beans whose names are computed, one per data service, and the aliases {@code transactionManager} and
 * {@code grailsDomainClassMappingContext}, are registered by {@link MongoDatastoreBeanDefinitionRegistrar} under the
 * same rule.</p>
 *
 * <p>The datastore is built from the {@link MongoDatastoreSetup} the configuration builds from the
 * {@code grailsApplication}, or from the singleton of that name a context registers before the configuration is
 * read. A Grails application reads it through {@link MongoDatastoreAutoConfiguration}, while the MongoDB plugin is
 * loaded.</p>
 *
 * @since 10.0
 */
@CompileStatic
@GrailsBeans
@Configuration(proxyBeanMethods = false)
@Import(MongoDatastoreBeanDefinitionRegistrar)
class MongoDatastoreConfiguration {

    def beans = {
        bean('grailsDatastoreEventPublisher', ConfigurableApplicationContextEventPublisher).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('mongoAutoTimestampEventListenerFactory', AutoTimestampEventListenerFactory, DefaultAutoTimestampEventListenerFactory).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        // given, by their names, the beans that the definition the initializer describes is autowired with by name
        bean('mongoConnectionSourceFactory', MongoConnectionSourceFactory).autowireByName().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean('mongoDatastore', MongoDatastore).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier(MongoDatastoreSetup.BEAN_NAME) MongoDatastoreSetup setup,
            @Qualifier('mongoConnectionSourceFactory') MongoConnectionSourceFactory connectionSourceFactory,
            @Qualifier('grailsDatastoreEventPublisher') ConfigurableApplicationEventPublisher eventPublisher,
            @Qualifier('mongoAutoTimestampEventListenerFactory') AutoTimestampEventListenerFactory autoTimestampEventListenerFactory ->
            new MongoDatastore(setup.configuration, connectionSourceFactory, eventPublisher, autoTimestampEventListenerFactory, setup.persistentClasses)
        }

        bean('mongo', MongoClient).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('mongoDatastore') MongoDatastore mongoDatastore ->
            mongoDatastore.mongoClient
        }

        bean('mongoMappingContext', MongoMappingContext).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('mongoDatastore') MongoDatastore mongoDatastore ->
            mongoDatastore.mappingContext
        }

        bean('mongoTransactionManager', PlatformTransactionManager).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('mongoDatastore') MongoDatastore mongoDatastore ->
            mongoDatastore.transactionManager
        }

        bean('mongoAutoTimestampEventListener', AutoTimestampEventListener).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('mongoDatastore') MongoDatastore mongoDatastore ->
            mongoDatastore.autoTimestampEventListener
        }

        bean('mongoPersistenceInterceptor', DatastorePersistenceContextInterceptor).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('mongoDatastore') MongoDatastore mongoDatastore ->
        }

        bean('mongoPersistenceContextInterceptorAggregator', PersistenceContextInterceptorAggregator).staticMethod().conditionalOnMissingBeanName(search: SearchStrategy.CURRENT)

        bean(MongoDatastoreSetup.BEAN_NAME, MongoDatastoreSetup).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
            @Qualifier('grailsApplication') GrailsApplication grailsApplication,
            @Qualifier(GrailsPluginManager.BEAN_NAME) GrailsPluginManager pluginManager ->
            List<Class> domainClasses = []
            for (GrailsClass domainClass : grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE)) {
                domainClasses.add(domainClass.clazz)
            }
            MongoDatastoreSetup.of(grailsApplication.config, domainClasses, DatastoreBeanDefinitions.isSecondaryToHibernate(pluginManager))
        }

        // the interceptor that opens a session for each request of a web application
        group('openSessionInView').conditionalOnClass('org.grails.datastore.mapping.web.support.OpenSessionInViewInterceptor').annotate(Conditional, value: DatastoreWebApplicationCondition) {
            bean('mongoOpenSessionInViewInterceptor', OpenSessionInViewInterceptor).conditionalOnMissingBeanName(search: SearchStrategy.CURRENT) {
                @Qualifier('mongoDatastore') MongoDatastore mongoDatastore ->
                OpenSessionInViewInterceptor interceptor = new OpenSessionInViewInterceptor()
                interceptor.datastore = mongoDatastore
                interceptor
            }
        }
    }
}
