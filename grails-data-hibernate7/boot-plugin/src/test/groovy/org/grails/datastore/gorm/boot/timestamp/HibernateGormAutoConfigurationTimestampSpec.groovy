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
package org.grails.datastore.gorm.boot.timestamp

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfigurationPackage
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.logging.LoggingSystem
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.boot.autoconfigure.HibernateGormAutoConfiguration
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.timestamp.TimestampProvider
import org.grails.datastore.mapping.core.Datastore
import org.grails.orm.hibernate.HibernateDatastore

/**
 * In a Spring Boot application, GORM for Hibernate gives its datastore the {@code hibernateAutoTimestampEventListenerFactory}
 * bean, which creates the auto-timestamp listener of the default data source and of every other one: the
 * application's bean of that name, or a {@link DefaultAutoTimestampEventListenerFactory} when it declares none.
 * Every application starts without circular references.
 */
@RestoreSystemProperties
class HibernateGormAutoConfigurationTimestampSpec extends Specification {

    static final String FACTORY = 'hibernateAutoTimestampEventListenerFactory'

    static final Date FIXED = new Date(120_000_000_000L)

    @AutoCleanup
    ConfigurableApplicationContext context

    void setup() {
        // the test classpath has two SLF4J bindings, which Spring Boot's Logback logging system refuses
        System.setProperty(LoggingSystem.SYSTEM_PROPERTY, LoggingSystem.NONE)
    }

    void 'without a factory of its own, the application is given a default factory, which creates the listener of every data source'() {
        when:
        context = start('bootTimestampDefault', ProviderOfDefaultFactoryConfiguration)

        then: 'the factory is a bean, to which a bean post processor of the application gave a timestamp provider'
        context.getBeansOfType(AutoTimestampEventListenerFactory).keySet() == [FACTORY] as Set
        context.getBean(FACTORY) instanceof DefaultAutoTimestampEventListenerFactory

        and: 'the datastore created the listener of each data source with it'
        savedOnDefault().dateCreated == FIXED
        savedOnSecondary().dateCreated == FIXED
    }

    void 'the factory the application declares creates the listener of every data source'() {
        when:
        context = start('bootTimestampDeclared', DeclaredFactoryConfiguration)

        then: 'it is the only factory'
        context.getBeansOfType(AutoTimestampEventListenerFactory) == [(FACTORY): context.getBean(DeclaredFactoryConfiguration).factory]

        and: 'its timestamp provider creates the timestamps of every data source'
        BootTimestampNote onDefault = savedOnDefault()
        onDefault.dateCreated == FIXED
        onDefault.lastUpdated == FIXED
        BootTimestampNote onSecondary = savedOnSecondary()
        onSecondary.dateCreated == FIXED
        onSecondary.lastUpdated == FIXED
    }

    void 'a factory of the application\'s own class creates a listener for the datastore of each data source'() {
        when:
        context = start('bootTimestampOwnClass', OwnFactoryConfiguration)
        RecordingFactory factory = context.getBean(FACTORY, RecordingFactory)
        HibernateDatastore datastore = context.getBean(HibernateDatastore)
        HibernateDatastore secondary = datastore.getDatastoreForConnection('secondary')

        then:
        factory.datastores == [datastore, secondary]
        datastore.autoTimestampEventListener.is(factory.listeners[0])
        secondary.autoTimestampEventListener.is(factory.listeners[1])
        BootTimestampNote.autoTimestampEventListener.is(factory.listeners[0])
        BootTimestampNote.secondary.autoTimestampEventListener.is(factory.listeners[1])
    }

    private static ConfigurableApplicationContext start(String database, Class configuration) {
        new SpringApplicationBuilder(TimestampApplication, configuration)
                .web(WebApplicationType.NONE)
                .run('--spring.main.allow-circular-references=false',
                        "--spring.datasource.url=jdbc:h2:mem:${database};LOCK_TIMEOUT=10000",
                        '--dataSource.dbCreate=create-drop',
                        "--dataSources.secondary.url=jdbc:h2:mem:${database}Secondary;LOCK_TIMEOUT=10000")
    }

    private static BootTimestampNote savedOnDefault() {
        BootTimestampNote note = new BootTimestampNote(text: 'default')
        BootTimestampNote.withTransaction {
            note.save(flush: true, failOnError: true)
        }
        note
    }

    private static BootTimestampNote savedOnSecondary() {
        BootTimestampNote note = new BootTimestampNote(text: 'secondary')
        BootTimestampNote.secondary.withTransaction {
            note.secondary.save(flush: true, failOnError: true)
        }
        note
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration([DataSourceAutoConfiguration, HibernateGormAutoConfiguration])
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
        DefaultAutoTimestampEventListenerFactory hibernateAutoTimestampEventListenerFactory() {
            factory
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnFactoryConfiguration {

        @Bean
        RecordingFactory hibernateAutoTimestampEventListenerFactory() {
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
class BootTimestampNote {

    String text
    Date dateCreated
    Date lastUpdated

    static mapping = {
        datasource 'ALL'
    }
}
