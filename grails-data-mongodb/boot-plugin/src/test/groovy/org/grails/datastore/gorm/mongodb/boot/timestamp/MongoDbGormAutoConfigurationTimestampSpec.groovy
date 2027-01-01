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
package org.grails.datastore.gorm.mongodb.boot.timestamp

import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import spock.lang.AutoCleanup
import spock.lang.Unroll

import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfigurationPackage
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment

import grails.gorm.annotation.Entity
import org.apache.grails.testing.mongo.AbstractMongoGrailsExtension
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.mongodb.boot.autoconfigure.MongoDbGormAutoConfiguration
import org.grails.datastore.gorm.timestamp.TimestampProvider
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.mongo.MongoDatastore

/**
 * In a Spring Boot application, GORM for MongoDB gives its datastore the {@code mongoAutoTimestampEventListenerFactory}
 * bean, which creates the auto-timestamp listener of each of its connections: the application's bean of that name, or
 * a {@link DefaultAutoTimestampEventListenerFactory} when it declares none, whichever client the datastore uses.
 * Every application starts without circular references.
 */
class MongoDbGormAutoConfigurationTimestampSpec extends AutoStartedMongoSpec {

    static final String FACTORY = 'mongoAutoTimestampEventListenerFactory'

    static final Date FIXED = new Date(120_000_000_000L)

    @AutoCleanup
    ConfigurableApplicationContext context

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void cleanup() {
        MongoClient client = context?.isActive() ? context.getBean(MongoDatastore).mongoClient : null
        client?.listDatabaseNames()?.findAll { String name -> name.startsWith('bootTimestamp') }
                ?.each { String name -> client.getDatabase(name).drop() }
    }

    void 'without a factory of its own, the application is given a default factory, which creates the listener of the datastore'() {
        when:
        context = start('bootTimestampDefault', BootApplication, ProviderOfDefaultFactoryConfiguration)

        then: 'the factory is a bean, to which a bean post processor of the application gave a timestamp provider'
        context.getBeansOfType(AutoTimestampEventListenerFactory).keySet() == [FACTORY] as Set
        context.getBean(FACTORY) instanceof DefaultAutoTimestampEventListenerFactory

        and: 'the datastore created its listener with it'
        saved().dateCreated == FIXED
    }

    @Unroll
    void 'the factory the application declares creates the listener of the datastore when #client'() {
        when:
        context = start(database, *sources, DeclaredFactoryConfiguration)

        then: 'the datastore uses the client meant'
        context.getBeanNamesForType(MongoClient).toList() == [clientBean]

        and: 'the declared factory is the only one'
        context.getBeansOfType(AutoTimestampEventListenerFactory) == [(FACTORY): context.getBean(DeclaredFactoryConfiguration).factory]

        and: 'its timestamp provider creates the timestamps'
        BootMongoTimestampNote note = saved()
        note.dateCreated == FIXED
        note.lastUpdated == FIXED

        where:
        client                                       | database                   | sources                                           | clientBean
        'GORM builds the client from Spring Boot'    | 'bootTimestampBootClient'  | [BootApplication]                                 | 'mongo'
        'the application declares the client'        | 'bootTimestampOwnClient'   | [BootApplication, ApplicationClientConfiguration] | 'applicationMongo'
        'GORM builds the client from grails.mongodb' | 'bootTimestampGormClient'  | [GormOnlyApplication]                             | 'mongo'
    }

    void 'a factory of the application\'s own class creates the listener of the datastore'() {
        when:
        context = start('bootTimestampOwnClass', BootApplication, OwnFactoryConfiguration)
        RecordingFactory factory = context.getBean(FACTORY, RecordingFactory)
        MongoDatastore datastore = context.getBean(MongoDatastore)

        then:
        factory.datastores == [datastore]
        datastore.autoTimestampEventListener.is(factory.listeners[0])
        BootMongoTimestampNote.autoTimestampEventListener.is(factory.listeners[0])
    }

    private ConfigurableApplicationContext start(String database, Class... sources) {
        String uri = "mongodb://${dbContainer.host}:${port()}"
        new SpringApplicationBuilder(sources)
                .web(WebApplicationType.NONE)
                .run(['--spring.main.allow-circular-references=false',
                      "--spring.mongodb.host=${dbContainer.host}",
                      "--spring.mongodb.port=${port()}",
                      "--grails.mongodb.url=${uri}/${database}",
                      "--grails.mongodb.databaseName=${database}",
                      "--test.mongodb.uri=${uri}"]*.toString() as String[])
    }

    private int port() {
        dbContainer.getMappedPort(AbstractMongoGrailsExtension.DEFAULT_MONGO_PORT)
    }

    private static BootMongoTimestampNote saved() {
        BootMongoTimestampNote note = new BootMongoTimestampNote(text: 'default')
        BootMongoTimestampNote.withNewSession {
            note.save(flush: true, failOnError: true)
        }
        note
    }

    /**
     * An application whose MongoDB client GORM builds from Spring Boot settings, unless it declares one.
     */
    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration([MongoDbGormAutoConfiguration, MongoAutoConfiguration])
    static class BootApplication {
    }

    /**
     * An application without Spring Boot's MongoDB support, whose client GORM builds from {@code grails.mongodb}.
     */
    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration(MongoDbGormAutoConfiguration)
    static class GormOnlyApplication {
    }

    @Configuration(proxyBeanMethods = false)
    static class ApplicationClientConfiguration {

        @Bean(destroyMethod = 'close')
        MongoClient applicationMongo(Environment environment) {
            MongoClients.create(environment.getRequiredProperty('test.mongodb.uri'))
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ProviderOfDefaultFactoryConfiguration {

        @Bean
        static BeanPostProcessor timestampProviderOfDefaultFactory() {
            new BeanPostProcessor() {
                @Override
                Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (beanName == FACTORY && bean instanceof DefaultAutoTimestampEventListenerFactory) {
                        ((DefaultAutoTimestampEventListenerFactory) bean).timestampProvider = new FixedTimestampProvider()
                    }
                    bean
                }
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class DeclaredFactoryConfiguration {

        final DefaultAutoTimestampEventListenerFactory factory = new DefaultAutoTimestampEventListenerFactory(
                timestampProvider: new FixedTimestampProvider())

        @Bean
        DefaultAutoTimestampEventListenerFactory mongoAutoTimestampEventListenerFactory() {
            factory
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnFactoryConfiguration {

        @Bean
        RecordingFactory mongoAutoTimestampEventListenerFactory() {
            new RecordingFactory()
        }
    }

    static class RecordingFactory implements AutoTimestampEventListenerFactory {

        final List<Datastore> datastores = []
        final List<AutoTimestampEventListener> listeners = []

        @Override
        AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
            AutoTimestampEventListener listener = new AutoTimestampEventListener(datastore)
            datastores << datastore
            listeners << listener
            listener
        }
    }

    static class FixedTimestampProvider implements TimestampProvider {

        @Override
        boolean supportsCreating(Class<?> dateTimeClass) {
            Date.isAssignableFrom(dateTimeClass)
        }

        @Override
        <T> T createTimestamp(Class<T> dateTimeClass) {
            (T) new Date(FIXED.time)
        }
    }
}

@Entity
class BootMongoTimestampNote {

    String text
    Date dateCreated
    Date lastUpdated
}
