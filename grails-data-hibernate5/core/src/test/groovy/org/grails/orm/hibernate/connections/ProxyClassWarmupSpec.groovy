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
package org.grails.orm.hibernate.connections

import java.util.function.Supplier

import org.hibernate.Hibernate
import org.hibernate.Session
import org.hibernate.boot.registry.BootstrapServiceRegistry
import org.hibernate.boot.registry.StandardServiceRegistryBuilder
import org.hibernate.bytecode.spi.ProxyFactoryFactory
import org.hibernate.dialect.H2Dialect
import org.hibernate.proxy.HibernateProxy
import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.context.support.GenericApplicationContext

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSourceSettings
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.HibernateMappingContextConfiguration
import org.grails.orm.hibernate.proxy.GrailsBytecodeProvider

/**
 * The {@code grails.gorm.hibernate.proxyClassWarmup} setting: the proxy classes of the domain classes are generated on
 * threads of their own while the session factory is built, and Hibernate is given the classes the threads generated
 * as it creates the persisters.
 */
class ProxyClassWarmupSpec extends Specification {

    private static final String TASK = 'Generating the proxy classes of data source [default]'

    @AutoCleanup
    HibernateDatastore datastore

    @AutoCleanup
    GenericApplicationContext applicationContext

    void 'with the setting the proxy classes are generated on threads of their own, which report their work'() {
        given:
        StartupRecorder startup = new StartupRecorder()

        when:
        HibernateDatastore created = recordedDatastore(startup, config('recorded') + ['grails.gorm.hibernate.proxyClassWarmup': true])
        List<RecordedStartupStep> tasks = startup.steps.findAll { it.name == 'grails.startup.task' && it.tagValues.description == TASK }
        List<RecordedStartupStep> items = startup.steps.findAll { it.name == 'grails.startup.task.item' }

        then: 'threads named after the data source generated the proxy classes of the domain classes'
        !tasks.empty
        tasks.every { it.thread.startsWith('hibernate-proxy-warmup-default-') && it.tagValues.thread == it.thread }
        items*.tagValues*.item as Set == [ProxyWarmupAuthor.name, ProxyWarmupBook.name] as Set

        and: 'they had stopped by the time the session factory was built'
        tasks.every { it.endNanos > 0 }
        !liveWarmupThreads()

        and: 'the datastore works'
        ProxyWarmupBook.withTransaction { ProxyWarmupBook.count() } == 0
        created.sessionFactory != null
    }

    void 'without the setting no thread generates the proxy classes'() {
        given:
        StartupRecorder startup = new StartupRecorder()

        when:
        recordedDatastore(startup, config('unset'))

        then:
        !startup.steps.any { it.tagValues.description == TASK }
        !startup.steps.any { it.name == 'grails.startup.task.item' }
        ProxyWarmupBook.withTransaction { ProxyWarmupBook.count() } == 0
    }

    void 'the proxies of the session factory are those it has without the setting, with asyncBootstrap #asyncBootstrap'() {
        given: 'the proxy class of a domain class without the setting'
        Class<?> without = proxyClassOf(new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config("without${asyncBootstrap}") +
                        ['grails.gorm.hibernate.asyncBootstrap': asyncBootstrap]), ProxyWarmupAuthor, ProxyWarmupBook), true)

        when:
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config("with${asyncBootstrap}") + [
                        'grails.gorm.hibernate.proxyClassWarmup': true,
                        'grails.gorm.hibernate.asyncBootstrap'  : asyncBootstrap,
                ]), ProxyWarmupAuthor, ProxyWarmupBook)
        datastore.afterSingletonsInstantiated()
        Session session = datastore.sessionFactory.openSession()
        def proxy = session.load(ProxyWarmupBook, 7L)

        then: 'the proxy has the same class, and answers its id without being initialized'
        proxy.getClass().is(without)
        proxy instanceof HibernateProxy
        proxy.id == 7L
        !Hibernate.isInitialized(proxy)

        and: 'the warm-up threads stopped once the session factory was built'
        !liveWarmupThreads()

        cleanup:
        session?.close()

        where:
        asyncBootstrap << [false, true]
    }

    void 'nothing is generated ahead when the session factory builds its proxies with a proxy factory other than GORM\'s'() {
        given:
        StartupRecorder startup = new StartupRecorder()

        when:
        recordedDatastore(startup, config('otherFactory') + [
                'grails.gorm.hibernate.proxyClassWarmup': true,
                'hibernate.configClass'                 : OtherProxyFactoryConfiguration,
        ])

        then:
        !startup.steps.any { it.tagValues.description == TASK }
        !liveWarmupThreads()
        ProxyWarmupBook.withTransaction { ProxyWarmupBook.count() } == 0
    }

    void 'the setting is read from grails.gorm.hibernate.proxyClassWarmup and is off by default'() {
        when:
        def factory = new HibernateConnectionSourceFactory()
        HibernateConnectionSourceSettings on = factory.buildSettings(
                'default', DatastoreUtils.createPropertyResolver(['grails.gorm.hibernate.proxyClassWarmup': 'true']),
                new ConnectionSourceSettings(), true)
        HibernateConnectionSourceSettings off = factory.buildSettings(
                'default', DatastoreUtils.createPropertyResolver([:]), new ConnectionSourceSettings(), true)

        then:
        on.proxyClassWarmup
        !on.asyncBootstrap
        !off.proxyClassWarmup
        !new HibernateConnectionSourceSettings().proxyClassWarmup
    }

    void 'a data source overrides the setting with its own key and no other key turns it on'() {
        when:
        def factory = new HibernateConnectionSourceFactory()
        HibernateConnectionSourceSettings settings = factory.buildSettings(
                name, DatastoreUtils.createPropertyResolver(config), new ConnectionSourceSettings(), name == 'default')

        then:
        settings.proxyClassWarmup == expected

        where:
        name      | config                                                                                                     || expected
        'default' | ['grails.gorm.hibernate.proxyClassWarmup': true]                                                            || true
        'second'  | ['grails.gorm.hibernate.proxyClassWarmup': true]                                                            || true
        'default' | ['hibernate.proxyClassWarmup': true]                                                                        || false
        'second'  | ['dataSources.second.hibernate.proxyClassWarmup': true]                                                     || true
        'third'   | ['dataSources.second.hibernate.proxyClassWarmup': true]                                                     || false
        'second'  | ['grails.gorm.hibernate.proxyClassWarmup': true, 'dataSources.second.hibernate.proxyClassWarmup': false]    || false
        'third'   | ['grails.gorm.hibernate.proxyClassWarmup': true, 'dataSources.second.hibernate.proxyClassWarmup': false]    || true
        'second'  | ['grails.gorm.hibernate.asyncBootstrap': true]                                                              || false
    }

    void 'a data source added at runtime keeps the value of the settings it falls back to'() {
        given:
        def factory = new HibernateConnectionSourceFactory()
        HibernateConnectionSourceSettings fallback = new HibernateConnectionSourceSettings(proxyClassWarmup: true)

        expect:
        factory.buildRuntimeSettings('added', DatastoreUtils.createPropertyResolver([:]), fallback).proxyClassWarmup
        !factory.buildRuntimeSettings('added', DatastoreUtils.createPropertyResolver(
                ['grails.gorm.hibernate.proxyClassWarmup': false]), fallback).proxyClassWarmup
    }

    private HibernateDatastore recordedDatastore(StartupRecorder startup, Map settings) {
        applicationContext = new GenericApplicationContext()
        applicationContext.applicationStartup = startup
        applicationContext.registerBean('hibernateConnectionSourceFactory', HibernateConnectionSourceFactory, {
            new HibernateConnectionSourceFactory(ProxyWarmupAuthor, ProxyWarmupBook)
        } as Supplier<HibernateConnectionSourceFactory>)
        applicationContext.registerBean('hibernateDatastore', HibernateDatastore, {
            new HibernateDatastore(
                    DatastoreUtils.createPropertyResolver(settings),
                    applicationContext.getBean(HibernateConnectionSourceFactory),
                    new ConfigurableApplicationContextEventPublisher(applicationContext))
        } as Supplier<HibernateDatastore>)
        applicationContext.refresh()
        applicationContext.getBean(HibernateDatastore)
    }

    private static Class<?> proxyClassOf(HibernateDatastore created, boolean close) {
        Session session = created.sessionFactory.openSession()
        try {
            return session.load(ProxyWarmupBook, 7L).getClass()
        }
        finally {
            session.close()
            if (close) {
                created.close()
            }
        }
    }

    private static boolean liveWarmupThreads() {
        Thread.allStackTraces.keySet().any { it.name.startsWith('hibernate-proxy-warmup-') && it.alive }
    }

    private static Map config(String database) {
        [
                'dataSource.url'        : "jdbc:h2:mem:proxyClassWarmup_${database};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'   : 'create-drop',
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop',
        ]
    }
}

/**
 * A configuration whose session factories build their proxies with a proxy factory it registers itself.
 */
class OtherProxyFactoryConfiguration extends HibernateMappingContextConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        super.createStandardServiceRegistryBuilder(bootstrapServiceRegistry)
                .addService(ProxyFactoryFactory, new GrailsBytecodeProvider().getProxyFactoryFactory())
    }
}

@Entity
class ProxyWarmupAuthor implements GormEntity<ProxyWarmupAuthor> {

    Long id
    Long version
    String name

    static hasMany = [books: ProxyWarmupBook]
}

@Entity
class ProxyWarmupBook implements GormEntity<ProxyWarmupBook> {

    Long id
    Long version
    String title
    ProxyWarmupAuthor author

    static constraints = {
        author nullable: true
    }
}
