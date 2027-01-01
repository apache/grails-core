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

import java.lang.reflect.Field

import org.neo4j.driver.Driver

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.transaction.PlatformTransactionManager

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.neo4j.connections.Neo4jConnectionSourceFactory
import org.grails.datastore.gorm.services.DefaultTransactionService
import org.grails.datastore.gorm.support.DatastorePersistenceContextInterceptor
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.AbstractConnectionSourceFactory
import org.grails.datastore.mapping.engine.event.DatastoreInitializedEvent
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.datastore.mapping.multitenancy.resolvers.NoTenantResolver
import org.grails.datastore.mapping.web.support.OpenSessionInViewInterceptor

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Starts applications with the Neo4j plugin the way a Grails application starts, through the plugin lifecycle and with
 * the plugin's auto-configuration imported as Spring Boot imports it, in contexts that do not allow a bean to be
 * defined twice, so a name registered twice fails them.
 */
class Neo4jGrailsPluginSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        Neo4jPluginContexts.close(context)
    }

    void "exposes the expected Grails plugin descriptor metadata"() {
        given:
        Neo4jGrailsPlugin plugin = new Neo4jGrailsPlugin()

        expect:
        plugin.title == 'Neo4j GORM'
        plugin.loadAfter == ['domainClass', 'hibernate', 'services', 'converters']
        plugin.observe == ['services', 'domainClass']
    }

    void "the plugin registers the Neo4j beans once, and they start an embedded Neo4j datastore"() {
        when:
        context = Neo4jPluginContexts.start([Neo4jGrailsPlugin], Neo4jPluginSpecApplication, Neo4jPluginContexts.embeddedSettings(), false)
        Neo4jDatastore datastore = context.getBean('neo4jDatastore', Neo4jDatastore)

        then: 'the Neo4j beans are the datastore\'s'
        context.getBean('neo4jMappingContext').is(datastore.mappingContext)
        context.getBean('neo4jTransactionManager').is(datastore.transactionManager)
        context.getBean('neo4jAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        context.getBean('neo4jDriver', Driver).is(datastore.boltDriver)
        context.getBean('neo4jConnectionSourceFactory', Neo4jConnectionSourceFactory).is(datastore.connectionSources.factory)
        context.getBean('neo4jPersistenceInterceptor', DatastorePersistenceContextInterceptor).datastore.is(datastore)
        context.getBean('neo4jAutoTimestampEventListenerFactory') instanceof DefaultAutoTimestampEventListenerFactory
        context.getBean('grailsDatastoreEventPublisher').is(datastore.applicationEventPublisher)
        context.getBean('grailsDatastoreEventPublisher') instanceof ConfigurableApplicationContextEventPublisher

        and: 'with no other datastore, the default names are aliases of its beans'
        context.getAliases('neo4jTransactionManager') as List == ['transactionManager']
        context.getAliases('neo4jMappingContext') as List == ['grailsDomainClassMappingContext']
        context.getBean(PlatformTransactionManager).is(datastore.transactionManager)

        and: 'each data service is a bean, under its own name'
        context.getBean('defaultTransactionService').is(datastore.getService(DefaultTransactionService))

        and: 'outside a web application it opens no session for each request'
        !context.containsBean('neo4jOpenSessionInViewInterceptor')

        and: 'the datastore maps the domain class'
        Neo4jPluginSpecBook.withNewSession { Neo4jPluginSpecBook.count() } == 0
    }

    void "in a web application the open-session-in-view interceptor opens the datastore's sessions"() {
        when:
        context = Neo4jPluginContexts.start([Neo4jGrailsPlugin], Neo4jPluginSpecApplication, Neo4jPluginContexts.embeddedSettings(), false, true)

        then:
        context.getBean('neo4jOpenSessionInViewInterceptor', OpenSessionInViewInterceptor).datastore.is(context.getBean(Neo4jDatastore))
    }

    void "the plugin adds its type converters to the mapping context once the context has started"() {
        when:
        context = Neo4jPluginContexts.start([Neo4jGrailsPlugin], Neo4jPluginSpecApplication, Neo4jPluginContexts.embeddedSettings(), false)

        then:
        context.getBean(Neo4jMappingContext).conversionService.canConvert(Long, java.time.LocalDate)
    }

    void "the connection source factory is given the beans named after its properties"() {
        when:
        context = Neo4jPluginContexts.start([Neo4jGrailsPlugin], Neo4jPluginSpecTenantResolverApplication, Neo4jPluginContexts.embeddedSettings(), false)

        then:
        tenantResolverOf(context.getBean(Neo4jConnectionSourceFactory)).is(context.getBean('tenantResolver'))
    }

    void "with a Hibernate plugin loaded, the datastore is secondary: its data services are named after it and grailsDomainClassMappingContext is not its"() {
        when:
        context = Neo4jPluginContexts.start([org.grails.datastore.gorm.neo4j.standin.HibernateGrailsPlugin, Neo4jGrailsPlugin],
                Neo4jPluginSpecApplication, Neo4jPluginContexts.embeddedSettings(), false)
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then:
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == ['hibernate', 'neo4j']
        context.getBean('neo4jDefaultTransactionService').is(datastore.getService(DefaultTransactionService))
        !context.containsBean('defaultTransactionService')
        !context.containsBean('grailsDomainClassMappingContext')
        context.getAliases('neo4jMappingContext').length == 0
    }

    @Unroll
    void "a #beanName bean that the doWithSpring of another plugin registers is kept"() {
        when:
        context = Neo4jPluginContexts.start([Neo4jPluginSpecProvidingGrailsPlugin, Neo4jGrailsPlugin], Neo4jPluginSpecApplication,
                Neo4jPluginContexts.embeddedSettings() + [(Neo4jPluginSpecProvidingGrailsPlugin.NAME_PROPERTY): beanName], false)

        then: 'the name is the provided bean, and no alias'
        context.getBean(beanName).class == type
        !context.isAlias(beanName)

        and: 'the Neo4j beans are there all the same'
        context.getBean(Neo4jDatastore).mappingContext.getPersistentEntity(Neo4jPluginSpecBook.name) != null

        where:
        beanName                          | type
        'grailsDatastoreEventPublisher'   | ConfigurableApplicationContextEventPublisher
        'transactionManager'              | Neo4jPluginSpecTransactionManager
        'grailsDomainClassMappingContext' | Neo4jPluginSpecObject
    }

    @Unroll
    void "the beans the plugin registers, and a listener bean that needs the datastore registered by #route, start without circular references"() {
        when:
        context = Neo4jPluginContexts.start(plugins, application, Neo4jPluginContexts.embeddedSettings() +
                [(Neo4jPluginSpecProvidingGrailsPlugin.NAME_PROPERTY): 'initializedEventRecorder'], false, false, false)
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then: 'the listener bean heard the datastore initialized'
        context.getBean(Neo4jPluginSpecEventRecorder).datastore.is(datastore)
        context.getBean('neo4jAutoTimestampEventListener').is(datastore.autoTimestampEventListener)

        where:
        route                                  | plugins                                                    | application
        'the doWithSpring of a plugin'         | [Neo4jPluginSpecProvidingGrailsPlugin, Neo4jGrailsPlugin] | Neo4jPluginSpecApplication
        'an @Bean method of the application'   | [Neo4jGrailsPlugin]                                        | Neo4jPluginSpecRecorderApplication
    }

    @Unroll
    void "a factory registered by #route creates the listener of the datastore, which starts without circular references"() {
        when:
        context = Neo4jPluginContexts.start(plugins, application, Neo4jPluginContexts.embeddedSettings() +
                [(Neo4jPluginSpecProvidingGrailsPlugin.NAME_PROPERTY): 'neo4jAutoTimestampEventListenerFactory'], overriding, false, false)
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then:
        context.getBean('neo4jAutoTimestampEventListenerFactory', RecordingNeo4jListenerFactory).datastores == [datastore]
        context.getBean('neo4jAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        Neo4jPluginSpecBook.autoTimestampEventListener.is(datastore.autoTimestampEventListener)

        where:
        route                                  | plugins                                                    | application                           | overriding
        'the doWithSpring of a plugin'         | [Neo4jPluginSpecProvidingGrailsPlugin, Neo4jGrailsPlugin] | Neo4jPluginSpecApplication            | false
        'an @Bean method of the application'   | [Neo4jGrailsPlugin]                                        | Neo4jPluginSpecFactoryApplication     | false
        'the doWithSpring of the application'  | [Neo4jGrailsPlugin]                                        | Neo4jPluginSpecDoWithSpringApplication | true
    }

    /** The tenant resolver the connection source factory was given, which it keeps in a field of its own. */
    private static Object tenantResolverOf(Neo4jConnectionSourceFactory factory) {
        Field field = AbstractConnectionSourceFactory.getDeclaredField('tenantResolver')
        field.accessible = true
        field.get(factory)
    }
}

class Neo4jPluginSpecApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [Neo4jPluginSpecBook]
    }
}

class Neo4jPluginSpecTenantResolverApplication extends Neo4jPluginSpecApplication {

    @Bean
    TenantResolver tenantResolver() {
        new NoTenantResolver()
    }
}

class Neo4jPluginSpecRecorderApplication extends Neo4jPluginSpecApplication {

    @Bean
    Neo4jPluginSpecEventRecorder initializedEventRecorder(@Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore) {
        new Neo4jPluginSpecEventRecorder(neo4jDatastore)
    }
}

class Neo4jPluginSpecFactoryApplication extends Neo4jPluginSpecApplication {

    @Bean
    AutoTimestampEventListenerFactory neo4jAutoTimestampEventListenerFactory() {
        new RecordingNeo4jListenerFactory()
    }
}

/** Registers, from its doWithSpring, as {@code grails-app/conf/spring/resources.groovy} does, the factory of the listeners. */
class Neo4jPluginSpecDoWithSpringApplication extends Neo4jPluginSpecApplication {

    @Override
    Closure doWithSpring() {
        { ->
            neo4jAutoTimestampEventListenerFactory(RecordingNeo4jListenerFactory)
        }
    }
}

/** Registers, from its doWithSpring, a bean under the name the configuration gives. */
class Neo4jPluginSpecProvidingGrailsPlugin extends Plugin {

    static final String NAME_PROPERTY = 'providing.name'

    def version = '1.0'
    def loadBefore = ['neo4j']

    @Override
    Closure doWithSpring() {
        String name = config.getProperty(NAME_PROPERTY)
        return { ->
            switch (name) {
                case 'grailsDatastoreEventPublisher':
                    grailsDatastoreEventPublisher(ConfigurableApplicationContextEventPublisher)
                    break
                case 'transactionManager':
                    transactionManager(Neo4jPluginSpecTransactionManager)
                    break
                case 'grailsDomainClassMappingContext':
                    grailsDomainClassMappingContext(Neo4jPluginSpecObject)
                    break
                case 'initializedEventRecorder':
                    initializedEventRecorder(Neo4jPluginSpecEventRecorder, ref('neo4jDatastore'))
                    break
                case 'neo4jAutoTimestampEventListenerFactory':
                    neo4jAutoTimestampEventListenerFactory(RecordingNeo4jListenerFactory)
                    break
            }
        }
    }
}

class Neo4jPluginSpecObject extends KeyValueMappingContext {

    Neo4jPluginSpecObject() {
        super('neo4jPluginSpec')
    }
}

class Neo4jPluginSpecTransactionManager extends org.springframework.transaction.support.AbstractPlatformTransactionManager {

    @Override
    protected Object doGetTransaction() {
        new Object()
    }

    @Override
    protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
    }

    @Override
    protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {
    }

    @Override
    protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {
    }
}

/** Hears the datastore initialized, and needs the Neo4j datastore to be created. */
class Neo4jPluginSpecEventRecorder implements ApplicationListener<DatastoreInitializedEvent> {

    final Neo4jDatastore datastore
    final List<Object> sources = []

    Neo4jPluginSpecEventRecorder(Neo4jDatastore datastore) {
        this.datastore = datastore
    }

    @Override
    void onApplicationEvent(DatastoreInitializedEvent event) {
        sources << event.source
    }
}

class RecordingNeo4jListenerFactory implements AutoTimestampEventListenerFactory {

    final List<Datastore> datastores = []

    @Override
    AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
        datastores << datastore
        new AutoTimestampEventListener(datastore)
    }
}

@Entity
class Neo4jPluginSpecBook {
    String title
}
