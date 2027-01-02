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

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Supplier

import org.hibernate.SessionFactory
import org.hibernate.SessionFactoryObserver
import org.hibernate.dialect.H2Dialect
import org.hibernate.tool.schema.spi.SchemaManagementException
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.core.metrics.StartupStep

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import grails.gorm.multitenancy.Tenants
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.AllTenantsResolver
import org.grails.datastore.mapping.core.connections.ConnectionSourceSettings
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.BackgroundSessionFactory
import org.grails.orm.hibernate.cfg.HibernateMappingContextConfiguration

/**
 * The {@code grails.gorm.hibernate.asyncBootstrap} setting: the session factory is built on another thread while the
 * thread that creates the datastore goes on, and a failure of the build is thrown to whoever waits for it. Without it,
 * the mapping and the build are recorded as startup tasks of the thread that creates the datastore when the start of
 * the application context is recorded.
 */
@RestoreSystemProperties
class AsyncBootstrapSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    @AutoCleanup
    GenericApplicationContext applicationContext

    void setup() {
        BuildThreads.names.clear()
        BuildThreads.hold = null
        BuildThreads.duringBuild = null
    }

    void cleanup() {
        BuildThreads.hold?.countDown()
    }

    void 'without the setting the session factory is built on the thread that creates the datastore'() {
        when:
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config('plain')), BackgroundBook)

        then:
        BuildThreads.names == [Thread.currentThread().name]
    }

    void 'without the setting a recorded start has the mapping and the build of the session factory as tasks of the thread creating the datastore'() {
        given: 'an application context whose start is recorded, with a datastore created from its beans'
        StartupRecorder startup = new StartupRecorder()
        applicationContext = new GenericApplicationContext()
        applicationContext.applicationStartup = startup
        applicationContext.registerBean('hibernateConnectionSourceFactory', HibernateConnectionSourceFactory, {
            new HibernateConnectionSourceFactory(BackgroundBook)
        } as Supplier<HibernateConnectionSourceFactory>)
        applicationContext.registerBean('hibernateDatastore', HibernateDatastore, {
            new HibernateDatastore(
                    DatastoreUtils.createPropertyResolver(config('recorded')),
                    applicationContext.getBean(HibernateConnectionSourceFactory),
                    new ConfigurableApplicationContextEventPublisher(applicationContext))
        } as Supplier<HibernateDatastore>)

        when:
        applicationContext.refresh()
        RecordedStartupStep datastoreStep = startup.steps.find { it.name == 'spring.beans.instantiate' && it.tagValues.beanName == 'hibernateDatastore' }
        List<RecordedStartupStep> tasks = startup.steps.findAll { it.name == 'grails.startup.task' }

        then: 'the domain classes were mapped, then the session factory built, as tasks of this thread while the datastore was created'
        tasks*.tagValues*.description == ['Mapping the domain classes', 'Building the session factory of data source [default]']
        tasks.every { it.thread == Thread.currentThread().name && it.tagValues.thread == it.thread }
        tasks.every { it.startNanos >= datastoreStep.startNanos && it.endNanos > 0 && it.endNanos <= datastoreStep.endNanos }
        tasks.every { !it.tagValues.containsKey('exception') }

        and: 'nothing waited for them'
        !startup.steps.any { it.name == 'grails.startup.task.wait' }

        and: 'the session factory was built on this thread, as a start nothing records builds it, and works'
        BuildThreads.names == [Thread.currentThread().name]
        BackgroundSessionFactory.of(applicationContext.getBean(HibernateDatastore).sessionFactory) == null
        BackgroundBook.withTransaction { BackgroundBook.count() } == 0
    }

    void 'without the setting a recorded start records a failure to build the session factory with its task'() {
        given: 'an application context whose start is recorded, with a datastore whose session factory cannot be built'
        StartupRecorder startup = new StartupRecorder()
        Map settings = config('recordedFailure') + ['dataSource.dbCreate': 'validate', 'hibernate.hbm2ddl.auto': 'validate']
        applicationContext = new GenericApplicationContext()
        applicationContext.applicationStartup = startup
        applicationContext.registerBean('hibernateConnectionSourceFactory', HibernateConnectionSourceFactory, {
            new HibernateConnectionSourceFactory(BackgroundBook)
        } as Supplier<HibernateConnectionSourceFactory>)
        applicationContext.registerBean('hibernateDatastore', HibernateDatastore, {
            new HibernateDatastore(
                    DatastoreUtils.createPropertyResolver(settings),
                    applicationContext.getBean(HibernateConnectionSourceFactory),
                    new ConfigurableApplicationContextEventPublisher(applicationContext))
        } as Supplier<HibernateDatastore>)

        when:
        applicationContext.refresh()

        then: 'the refresh fails with what Hibernate threw'
        Exception e = thrown()
        causes(e).any { it instanceof SchemaManagementException && it.message.contains('missing table') }

        and: 'the task of the build, on this thread, records it'
        RecordedStartupStep build = startup.steps.find {
            it.name == 'grails.startup.task' && it.tagValues.description == 'Building the session factory of data source [default]'
        }
        build.thread == Thread.currentThread().name
        build.tagValues.exception
        build.tagValues.message.contains('missing table')
        build.endNanos > 0
    }

    void 'with the setting the session factory is built on a thread of its own and the datastore is usable'() {
        when:
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config('background') + ['grails.gorm.hibernate.asyncBootstrap': true]),
                BackgroundBook)
        Long count = BackgroundBook.withTransaction {
            new BackgroundBook(title: 'The Stand').save(flush: true)
            BackgroundBook.count()
        }

        then: 'the session factory was built on a thread named after its data source'
        BuildThreads.names == ['hibernate-bootstrap-default']

        and: 'the datastore works as one whose session factory was built before it'
        count == 1
        datastore.metadata.getEntityBinding(BackgroundBook.name) != null
        !datastore.sessionFactory.closed
        BackgroundBook.withNewSession { BackgroundBook.findByTitle('The Stand') } != null
    }

    void 'the datastore is created while its session factory is still being built'() {
        given: 'a session factory whose build does not end until the latch is released'
        BuildThreads.hold = new CountDownLatch(1)

        when:
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config('held') + ['grails.gorm.hibernate.asyncBootstrap': true]),
                BackgroundBook)

        then: 'the constructor returned with the mapping metadata, the transaction manager and the GORM API in place'
        BuildThreads.names.empty
        datastore.metadata.getEntityBinding(BackgroundBook.name) != null
        datastore.transactionManager != null
        datastore.mappingContext.getPersistentEntity(BackgroundBook.name) != null
        datastore.sessionFactory.toString().contains('being built')

        when: 'the build ends'
        BuildThreads.hold.countDown()
        Long count = BackgroundBook.withTransaction { BackgroundBook.count() }

        then: 'the first use of the session factory waited for it'
        count == 0
        BuildThreads.names == ['hibernate-bootstrap-default']
    }

    void 'the session factory of the datastore is equal to the one Hibernate built and hands to its listeners'() {
        given:
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config('events') + ['grails.gorm.hibernate.asyncBootstrap': true]),
                BackgroundBook)

        when:
        BackgroundBook book = BackgroundBook.withTransaction { new BackgroundBook(title: 'Christine').save(flush: true) }

        then: 'the events of the entity are triggered'
        book.inserted

        and: 'the listener that compares the two finds the session factory of the datastore'
        datastore.sessionFactory == datastore.sessionFactory.unwrap(SessionFactory)
    }

    void 'a use of the session factory on the thread that builds it fails the build and does not wait for itself'() {
        given: 'a build that is held, and that uses the session factory of the datastore before it ends'
        BuildThreads.hold = new CountDownLatch(1)
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config('reentrant') + ['grails.gorm.hibernate.asyncBootstrap': true]),
                BackgroundBook)
        SessionFactory sessionFactory = datastore.sessionFactory
        BuildThreads.duringBuild = { sessionFactory.openSession() }

        when:
        BuildThreads.hold.countDown()
        datastore.afterSingletonsInstantiated()

        then:
        IllegalStateException e = thrown()
        e.message.contains('on the thread that is building it')
    }

    void 'a failure of the build is thrown to the first use of the session factory and to the wait for it'() {
        given: 'a schema that does not match the mapping, which Hibernate finds as it builds the session factory'
        Map settings = config('failing') + [
                'grails.gorm.hibernate.asyncBootstrap': true,
                'dataSource.dbCreate'          : 'validate',
                'hibernate.hbm2ddl.auto'       : 'validate',
        ]

        when:
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(settings), BackgroundBook)

        then: 'the datastore is created, since the build runs in the background'
        datastore != null

        when:
        datastore.afterSingletonsInstantiated()

        then: 'the wait throws what Hibernate threw'
        SchemaManagementException waited = thrown()
        waited.message.contains('missing table')

        when:
        datastore.sessionFactory.openSession()

        then: 'and so does each use of the session factory'
        SchemaManagementException used = thrown()
        used.is(waited)

        when: 'the datastore is closed'
        datastore.close()
        datastore = null

        then: 'there is no session factory to close, and nothing is thrown'
        noExceptionThrown()
    }

    void 'an application context does not start when the build of a session factory fails'() {
        given:
        Map settings = config('context') + [
                'grails.gorm.hibernate.asyncBootstrap': true,
                'dataSource.dbCreate'          : 'validate',
                'hibernate.hbm2ddl.auto'       : 'validate',
        ]
        applicationContext = new GenericApplicationContext()
        applicationContext.registerBean('hibernateDatastore', HibernateDatastore, {
            new HibernateDatastore(DatastoreUtils.createPropertyResolver(settings), BackgroundBook)
        } as Supplier<HibernateDatastore>)

        when:
        applicationContext.refresh()

        then: 'the refresh fails with what Hibernate threw'
        SchemaManagementException e = thrown()
        e.message.contains('missing table')
        !applicationContext.active
    }

    void 'the bootstrapExecutor bean of the application context runs the build'() {
        given:
        List<Runnable> submitted = new CopyOnWriteArrayList<>()
        Executor bootstrapExecutor = { Runnable build ->
            submitted << build
            new Thread(build, 'context-bootstrap-executor').start()
        } as Executor
        applicationContext = new GenericApplicationContext()
        applicationContext.registerBean('bootstrapExecutor', Executor, { bootstrapExecutor } as Supplier<Executor>)
        applicationContext.registerBean('hibernateConnectionSourceFactory', HibernateConnectionSourceFactory, {
            new HibernateConnectionSourceFactory(BackgroundBook)
        } as Supplier<HibernateConnectionSourceFactory>)
        applicationContext.registerBean('hibernateDatastore', HibernateDatastore, {
            new HibernateDatastore(
                    DatastoreUtils.createPropertyResolver(config('executor') + ['grails.gorm.hibernate.asyncBootstrap': true]),
                    applicationContext.getBean(HibernateConnectionSourceFactory),
                    new ConfigurableApplicationContextEventPublisher(applicationContext))
        } as Supplier<HibernateDatastore>)

        when:
        applicationContext.refresh()

        then: 'the context started with the session factory built on the thread of that executor'
        submitted.size() == 1
        BuildThreads.names == ['context-bootstrap-executor']
        BackgroundBook.withTransaction { BackgroundBook.count() } == 0
    }

    void 'each data source has its session factory built on a thread of its own'() {
        given:
        Map settings = config('multiple') + [
                'grails.gorm.hibernate.asyncBootstrap': true,
                'dataSources.archive.url'      : "jdbc:h2:mem:asyncBootstrapArchive;LOCK_TIMEOUT=10000",
        ]

        when:
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(settings), BackgroundBook, BackgroundArchivedBook)
        Long books = BackgroundBook.withTransaction {
            new BackgroundBook(title: 'It').save(flush: true)
            BackgroundBook.count()
        }
        Long archived = BackgroundArchivedBook.withTransaction {
            new BackgroundArchivedBook(title: 'Carrie').save(flush: true)
            BackgroundArchivedBook.count()
        }

        then:
        BuildThreads.names as Set == ['hibernate-bootstrap-default', 'hibernate-bootstrap-archive'] as Set
        books == 1
        archived == 1
        BackgroundArchivedBook.withNewSession { session ->
            session.doReturningWork { it.metaData.URL }
        } == 'jdbc:h2:mem:asyncBootstrapArchive'
    }

    void 'multi-tenancy in #mode mode works with session factories built in the background'() {
        given:
        BackgroundTenantResolver.tenantIds = tenants
        Map settings = config("tenancy${mode}") + [
                'grails.gorm.hibernate.asyncBootstrap'               : true,
                'grails.gorm.multiTenancy.mode'               : mode,
                'grails.gorm.multiTenancy.tenantResolverClass': BackgroundTenantResolver,
        ] + extra

        when:
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(settings), entity)
        datastore.afterSingletonsInstantiated()
        Tenants.withId('one') {
            entity.withTransaction { entity.newInstance(title: 'Misery').save(flush: true) }
        }

        then: 'each tenant sees its own rows'
        Tenants.withId('one') { entity.withTransaction { entity.count() } } == 1
        Tenants.withId('two') { entity.withTransaction { entity.count() } } == 0

        and: 'every session factory was built on a thread of its own'
        BuildThreads.names.size() == sessionFactories
        BuildThreads.names.every { it.startsWith('hibernate-bootstrap-') }

        where:
        mode                                                | entity                    | tenants        | sessionFactories | extra
        MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR | BackgroundPartitionedBook | []             | 1                | [:]
        MultiTenancySettings.MultiTenancyMode.SCHEMA        | BackgroundTenantBook      | ['one', 'two'] | 3                | [:]
        MultiTenancySettings.MultiTenancyMode.DATABASE      | BackgroundTenantBook      | []             | 3                | [
                'dataSources.one.url': 'jdbc:h2:mem:asyncBootstrapOne;LOCK_TIMEOUT=10000',
                'dataSources.two.url': 'jdbc:h2:mem:asyncBootstrapTwo;LOCK_TIMEOUT=10000',
        ]
    }

    void 'a tenant schema added to a running datastore is built before the method returns'() {
        given:
        BackgroundTenantResolver.tenantIds = ['one']
        Map settings = config('addTenant') + [
                'grails.gorm.hibernate.asyncBootstrap'               : true,
                'grails.gorm.multiTenancy.mode'               : MultiTenancySettings.MultiTenancyMode.SCHEMA,
                'grails.gorm.multiTenancy.tenantResolverClass': BackgroundTenantResolver,
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(settings), BackgroundTenantBook)
        datastore.afterSingletonsInstantiated()
        BuildThreads.names.clear()

        when:
        datastore.addTenantForSchema('three')

        then:
        BuildThreads.names == ['hibernate-bootstrap-three']
        Tenants.withId('three') { BackgroundTenantBook.withTransaction { BackgroundTenantBook.count() } } == 0
    }

    void 'the setting is read from grails.gorm.hibernate.asyncBootstrap and is off by default'() {
        when:
        def factory = new HibernateConnectionSourceFactory()
        HibernateConnectionSourceSettings on = factory.buildSettings(
                'default', DatastoreUtils.createPropertyResolver(['grails.gorm.hibernate.asyncBootstrap': 'true']),
                new ConnectionSourceSettings(), true)
        HibernateConnectionSourceSettings off = factory.buildSettings(
                'default', DatastoreUtils.createPropertyResolver([:]), new ConnectionSourceSettings(), true)

        then:
        on.asyncBootstrap
        !off.asyncBootstrap
        !new HibernateConnectionSourceSettings().asyncBootstrap
    }

    void 'a data source overrides the setting with its own key and no other key turns it on'() {
        when:
        def factory = new HibernateConnectionSourceFactory()
        HibernateConnectionSourceSettings settings = factory.buildSettings(
                name, DatastoreUtils.createPropertyResolver(config), new ConnectionSourceSettings(), name == 'default')

        then:
        settings.asyncBootstrap == expected

        where:
        name      | config                                                                                       || expected
        'default' | ['grails.gorm.hibernate.asyncBootstrap': true]                                               || true
        'second'  | ['grails.gorm.hibernate.asyncBootstrap': true]                                               || true
        'default' | ['hibernate.asyncBootstrap': true]                                                           || false
        'second'  | ['hibernate.asyncBootstrap': true]                                                           || false
        'second'  | ['dataSources.second.hibernate.asyncBootstrap': true]                                        || true
        'third'   | ['dataSources.second.hibernate.asyncBootstrap': true]                                        || false
        'second'  | ['dataSources.second.asyncBootstrap': true]                                                  || false
        'default' | ['asyncBootstrap': true]                                                                     || false
        'second'  | ['grails.gorm.hibernate.asyncBootstrap': true, 'dataSources.second.hibernate.asyncBootstrap': false] || false
        'second'  | ['grails.gorm.hibernate.asyncBootstrap': false, 'dataSources.second.hibernate.asyncBootstrap': true]  || true
        'third'   | ['grails.gorm.hibernate.asyncBootstrap': true, 'dataSources.second.hibernate.asyncBootstrap': false]  || true
    }

    void 'a data source added at runtime keeps the value of the settings it falls back to'() {
        given:
        def factory = new HibernateConnectionSourceFactory()
        HibernateConnectionSourceSettings fallback = new HibernateConnectionSourceSettings(asyncBootstrap: true)

        expect:
        factory.buildRuntimeSettings('added', DatastoreUtils.createPropertyResolver([:]), fallback).asyncBootstrap
        !factory.buildRuntimeSettings('added', DatastoreUtils.createPropertyResolver(
                ['grails.gorm.hibernate.asyncBootstrap': false]), fallback).asyncBootstrap
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> causes = []
        for (Throwable cause = failure; cause != null && !causes.contains(cause); cause = cause.cause) {
            causes << cause
        }
        causes
    }

    private static Map config(String database) {
        [
                'dataSource.url'                    : "jdbc:h2:mem:asyncBootstrap_${database};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'               : 'create-drop',
                'dataSource.dialect'                : H2Dialect.name,
                'hibernate.hbm2ddl.auto'            : 'create-drop',
                'hibernate.configClass'             : ObservedConfiguration,
        ]
    }
}

/**
 * Records each step of a start, with its tags, the thread it began on, and when it began and ended.
 */
class StartupRecorder implements ApplicationStartup {

    final List<RecordedStartupStep> steps = new CopyOnWriteArrayList<>()

    private final AtomicLong ids = new AtomicLong()

    @Override
    StartupStep start(String name) {
        RecordedStartupStep step = new RecordedStartupStep(name, ids.incrementAndGet())
        steps << step
        step
    }
}

class RecordedStartupStep implements StartupStep {

    final String name
    final long id
    final String thread = Thread.currentThread().name
    final long startNanos = System.nanoTime()
    final Map<String, String> tagValues = Collections.synchronizedMap(new LinkedHashMap<String, String>())
    volatile long endNanos

    RecordedStartupStep(String name, long id) {
        this.name = name
        this.id = id
    }

    @Override
    Long getParentId() {
        null
    }

    @Override
    StartupStep tag(String key, String value) {
        tagValues[key] = value
        this
    }

    @Override
    StartupStep tag(String key, Supplier<String> value) {
        tag(key, value.get())
    }

    @Override
    StartupStep.Tags getTags() {
        { -> Collections.emptyIterator() } as StartupStep.Tags
    }

    @Override
    void end() {
        endNanos = System.nanoTime()
    }
}

/**
 * The configuration of the spec, whose session factories report the thread they are built on.
 */
class ObservedConfiguration extends HibernateMappingContextConfiguration {

    ObservedConfiguration() {
        sessionFactoryObserver = new BuildThreads()
    }
}

/**
 * Records the thread each session factory of the spec is built on, and holds the build while a latch is set.
 */
class BuildThreads implements SessionFactoryObserver {

    static final List<String> names = new CopyOnWriteArrayList<>()
    static volatile CountDownLatch hold
    static volatile Closure duringBuild

    @Override
    void sessionFactoryCreated(SessionFactory factory) {
        CountDownLatch latch = hold
        if (latch != null && !latch.await(60, TimeUnit.SECONDS)) {
            throw new IllegalStateException('The build of the session factory was not released')
        }
        names << Thread.currentThread().name
        duringBuild?.call()
    }
}

class BackgroundTenantResolver extends SystemPropertyTenantResolver implements AllTenantsResolver {

    static List<Serializable> tenantIds = []

    @Override
    Iterable<Serializable> resolveTenantIds() {
        tenantIds
    }
}

@Entity
class BackgroundBook implements GormEntity<BackgroundBook> {

    Long id
    Long version
    String title
    transient boolean inserted

    def beforeInsert() {
        inserted = true
    }
}

@Entity
class BackgroundArchivedBook implements GormEntity<BackgroundArchivedBook> {

    Long id
    Long version
    String title

    static mapping = {
        datasource 'archive'
    }
}

@Entity
class BackgroundTenantBook implements GormEntity<BackgroundTenantBook>, MultiTenant<BackgroundTenantBook> {

    Long id
    Long version
    String title
}

@Entity
class BackgroundPartitionedBook implements GormEntity<BackgroundPartitionedBook>, MultiTenant<BackgroundPartitionedBook> {

    Long id
    Long version
    String title
    String tenantId
}
