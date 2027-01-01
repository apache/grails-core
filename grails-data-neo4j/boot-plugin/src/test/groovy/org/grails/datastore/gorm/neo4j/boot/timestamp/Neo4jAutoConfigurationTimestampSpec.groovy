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
package org.grails.datastore.gorm.neo4j.boot.timestamp

import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfigurationPackage
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.boot.autoconfigure.Neo4jAutoConfiguration
import org.grails.datastore.gorm.neo4j.config.Settings
import org.grails.datastore.gorm.timestamp.TimestampProvider
import org.grails.datastore.mapping.core.Datastore

/**
 * In a Spring Boot application, GORM for Neo4j gives its datastore the {@code neo4jAutoTimestampEventListenerFactory}
 * bean, which creates the auto-timestamp listener of each of its connections: the application's bean of that name, or
 * a {@link DefaultAutoTimestampEventListenerFactory} when it declares none. Every application starts without circular
 * references, with an embedded Neo4j server of its own.
 */
class Neo4jAutoConfigurationTimestampSpec extends Specification {

    static final String FACTORY = 'neo4jAutoTimestampEventListenerFactory'

    static final Date FIXED = new Date(120_000_000_000L)

    @AutoCleanup
    ConfigurableApplicationContext context

    void 'without a factory of its own, the application is given a default factory, which creates the listener of the datastore'() {
        when:
        context = start(ProviderOfDefaultFactoryConfiguration)

        then: 'the factory is a bean, to which a bean post processor of the application gave a timestamp provider'
        context.getBeansOfType(AutoTimestampEventListenerFactory).keySet() == [FACTORY] as Set
        context.getBean(FACTORY) instanceof DefaultAutoTimestampEventListenerFactory

        and: 'the datastore created its listener with it'
        saved().dateCreated == FIXED
    }

    void 'the factory the application declares creates the listener of the datastore'() {
        when:
        context = start(DeclaredFactoryConfiguration)

        then: 'it is the only factory'
        context.getBeansOfType(AutoTimestampEventListenerFactory) == [(FACTORY): context.getBean(DeclaredFactoryConfiguration).factory]

        and: 'its timestamp provider creates the timestamps'
        BootNeo4jTimestampNote note = saved()
        note.dateCreated == FIXED
        note.lastUpdated == FIXED
    }

    void 'a factory of the application\'s own class creates the listener of the datastore'() {
        when:
        context = start(OwnFactoryConfiguration)
        RecordingFactory factory = context.getBean(FACTORY, RecordingFactory)
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then:
        factory.datastores == [datastore]
        datastore.autoTimestampEventListener.is(factory.listeners[0])
        BootNeo4jTimestampNote.autoTimestampEventListener.is(factory.listeners[0])
    }

    private static ConfigurableApplicationContext start(Class configuration) {
        new SpringApplicationBuilder(TimestampApplication, configuration)
                .web(WebApplicationType.NONE)
                .run('--spring.main.allow-circular-references=false',
                        "--${Settings.SETTING_NEO4J_TYPE}=${Settings.DATABASE_TYPE_EMBEDDED}".toString(),
                        "--${Settings.SETTING_NEO4J_EMBEDDED_EPHEMERAL}=true".toString())
    }

    private static BootNeo4jTimestampNote saved() {
        BootNeo4jTimestampNote note = new BootNeo4jTimestampNote(text: 'default')
        BootNeo4jTimestampNote.withTransaction {
            note.save(flush: true, failOnError: true)
        }
        note
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration(Neo4jAutoConfiguration)
    static class TimestampApplication {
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
        DefaultAutoTimestampEventListenerFactory neo4jAutoTimestampEventListenerFactory() {
            factory
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnFactoryConfiguration {

        @Bean
        RecordingFactory neo4jAutoTimestampEventListenerFactory() {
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
class BootNeo4jTimestampNote {

    String text
    Date dateCreated
    Date lastUpdated
}
