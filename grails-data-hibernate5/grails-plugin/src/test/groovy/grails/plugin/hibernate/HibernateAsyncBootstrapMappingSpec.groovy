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

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import org.springframework.aot.AotDetector
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.aot.AbstractAotProcessor
import org.springframework.core.SpringProperties

import grails.boot.config.GrailsAutoConfiguration
import grails.core.GrailsApplication
import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import grails.gorm.multitenancy.Tenants
import grails.plugins.Plugin
import grails.util.Holders
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.engine.types.CustomTypeMarshaller
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.datastore.mapping.query.Query
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.BackgroundMappingContext
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.plugin.hibernate.HibernateDatastoreSetup
import org.grails.plugin.hibernate.HibernateMappingContextPreinitializer

import spock.lang.Specification
import spock.lang.Unroll

/**
 * With {@code grails.gorm.hibernate.asyncBootstrap}, the domain classes of an application are mapped on a thread of
 * their own from the moment the Hibernate plugin registers its beans, while the application context goes on reading
 * its bean definitions, and the datastore uses that mapping context. A failure of the mapping stops the startup with
 * what the mapping threw, a bean of the application that changes what the classes are mapped from has them mapped
 * again on the thread that creates the datastore, and the thread has ended once the context has failed to start. An
 * application processed ahead of time, or running on what that generated, has them mapped on the thread that creates
 * the datastore.
 *
 * <p>Each domain class is mapped to a table named after the thread that maps it, so the table the datastore binds
 * tells which mapping context it uses.</p>
 */
class HibernateAsyncBootstrapMappingSpec extends Specification {

    static final String ASYNC_BOOTSTRAP = 'grails.gorm.hibernate.asyncBootstrap'
    static final String BACKGROUND = 'background_author'
    static final String FOREGROUND = 'foreground_author'

    ConfigurableApplicationContext context

    void setup() {
        AsyncMappings.reset()
    }

    void cleanup() {
        AsyncMappings.hold?.countDown()
        HibernatePluginContexts.close(context)
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
    }

    void 'without the setting the domain classes are mapped on the thread that starts the context'() {
        when:
        context = start(AsyncMappingApplication, 'withoutSetting', [:])

        then:
        tableOf(AsyncMappedAuthor) == FOREGROUND
        AsyncMappings.threads.every { it == Thread.currentThread().name }
        !context.containsBean(HibernateMappingContextPreinitializer.BEAN_NAME)
        AsyncMappedAuthor.withTransaction { AsyncMappedAuthor.count() } == 0
    }

    void 'with the setting the domain classes are mapped on a thread of their own while the bean definitions are read'() {
        when:
        context = start(AsyncMappingWhileReadApplication, 'withSetting', [(ASYNC_BOOTSTRAP): true])
        Long count = AsyncMappedAuthor.withTransaction {
            new AsyncMappedAuthor(name: 'Shirley Jackson').save(flush: true)
            AsyncMappedAuthor.count()
        }

        then: 'the mapping was done before the application registered its beans'
        AsyncMappings.mappedWhileBeansRead

        and: 'by the thread of the background mapping context, with the context class loader of the thread that started it'
        AsyncMappings.threads.first() == BackgroundMappingContext.THREAD_NAME
        AsyncMappings.loaders.first().is(Thread.currentThread().contextClassLoader)

        and: 'the datastore binds and uses that mapping'
        tableOf(AsyncMappedAuthor) == BACKGROUND
        count == 1
        context.getBean('grailsDomainClassMappingContext').is(context.getBean(HibernateDatastore).mappingContext)

        and: 'the thread has ended'
        !mappingThreadAlive()
    }

    @Unroll
    void 'with the setting the domain classes are mapped on the thread that starts the context when the application #how'() {
        given:
        SpringProperties.setProperty(flag, 'true')

        when:
        context = start(AsyncMappingApplication, "aheadOfTime${database}", [(ASYNC_BOOTSTRAP): true])

        then:
        tableOf(AsyncMappedAuthor) == FOREGROUND
        AsyncMappings.threads.every { it == Thread.currentThread().name }
        !context.containsBean(HibernateMappingContextPreinitializer.BEAN_NAME)
        !mappingThreadAlive()
        AsyncMappedAuthor.withTransaction { AsyncMappedAuthor.count() } == 0

        cleanup:
        SpringProperties.setProperty(flag, null)

        where:
        how                                                    | flag                                | database
        'is processed ahead of time'                           | AbstractAotProcessor.AOT_PROCESSING | 'Processed'
        'runs on the bean definitions generated ahead of time' | AotDetector.AOT_ENABLED             | 'Generated'
    }

    void 'with the setting a failure to map the domain classes stops the startup with what the mapping threw'() {
        when:
        context = start(AsyncMappingUnmappableApplication, 'unmappable', [(ASYNC_BOOTSTRAP): true])

        then:
        Exception e = thrown()
        Throwable cause = HibernatePluginContexts.rootCause(e)
        cause instanceof IllegalStateException
        cause.message == 'AsyncUnmappableBook cannot be mapped'
        AsyncMappings.threads == [BackgroundMappingContext.THREAD_NAME]
        !mappingThreadAlive()
    }

    void 'with the setting the thread that maps the domain classes has ended when the context fails to start before the datastore is created'() {
        given: 'a mapping that goes on until the application fails'
        AsyncMappings.hold = new CountDownLatch(1)

        when:
        context = start(AsyncMappingFailingApplication, 'failing', [(ASYNC_BOOTSTRAP): true])

        then:
        Exception e = thrown()
        HibernatePluginContexts.rootCause(e).message == 'The application failed to start'
        AsyncMappings.threads == [BackgroundMappingContext.THREAD_NAME]
        !mappingThreadAlive()
    }

    @Unroll
    void 'with the setting #route has the domain classes mapped again on the thread that creates the datastore'() {
        when:
        context = start(application, "override${application.simpleName}", [(ASYNC_BOOTSTRAP): true], overriding)

        then: 'the mapping was started in the background, and the datastore uses the one mapped afterwards'
        AsyncMappings.threads.first() == BackgroundMappingContext.THREAD_NAME
        AsyncMappings.threads.last() == Thread.currentThread().name
        tableOf(AsyncMappedAuthor) == FOREGROUND
        AsyncMappedAuthor.withTransaction { AsyncMappedAuthor.count() } == 0
        !mappingThreadAlive()

        where:
        route                                                               | application                          | overriding
        'a customTypes bean of the application'                             | AsyncMappingCustomTypesApplication   | false
        'a hibernateDatastoreSetup bean of the application with other classes' | AsyncMappingSetupApplication      | false
        'a hibernateConnectionSourceFactory bean of the application'        | AsyncMappingFactoryApplication       | false
        'a hibernateDatastore bean of resources.groovy'                     | AsyncMappingDatastoreApplication     | true
    }

    void 'with the setting a connection source factory of the application has the mapping given up, and its thread ended, before the beans are created'() {
        given: 'a mapping that goes on for a while after the bean definitions are read'
        AsyncMappings.hold = new CountDownLatch(1)
        Thread release = Thread.start {
            Thread.sleep(3000)
            AsyncMappings.hold.countDown()
        }

        when:
        context = start(AsyncMappingFactoryApplication, 'factoryGivenUp', [(ASYNC_BOOTSTRAP): true])
        release.join()

        then: 'the thread had ended when the factory was created'
        AsyncMappings.aliveWhenFactoryCreated == Boolean.FALSE
        tableOf(AsyncMappedAuthor) == FOREGROUND
    }

    void 'with the setting a connection source factory a plugin registers before has the domain classes mapped only on the thread that creates the datastore'() {
        when:
        context = HibernatePluginContexts.start([AsyncMappingFactoryGrailsPlugin, HibernateGrailsPlugin], AsyncMappingApplication,
                settings('pluginFactory', [(ASYNC_BOOTSTRAP): true], false), false)

        then:
        !context.containsBean(HibernateMappingContextPreinitializer.BEAN_NAME)
        AsyncMappings.threads.every { it == Thread.currentThread().name }
        tableOf(AsyncMappedAuthor) == FOREGROUND
    }

    void 'with the setting each data source uses the mapping context built in the background'() {
        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], AsyncMappingShelfApplication,
                settings('dataSources', [(ASYNC_BOOTSTRAP): true], true), false)
        HibernateDatastore datastore = context.getBean(HibernateDatastore)
        HibernateDatastore books = datastore.getDatastoreForConnection(HibernatePluginContexts.BOOKS)
        AsyncMappedShelf.withTransaction { new AsyncMappedShelf(label: 'Horror').save(flush: true) }
        AsyncMappedShelf.books.withTransaction { new AsyncMappedShelf(label: 'Gothic').books.save(flush: true) }

        then:
        AsyncMappings.threads.first() == BackgroundMappingContext.THREAD_NAME
        books.mappingContext.is(datastore.mappingContext)
        datastore.metadata.getEntityBinding(AsyncMappedShelf.name).table.name == 'background_shelf'
        books.metadata.getEntityBinding(AsyncMappedShelf.name).table.name == 'background_shelf'
        AsyncMappedShelf.withTransaction { AsyncMappedShelf.count() } == 1
        AsyncMappedShelf.books.withTransaction { AsyncMappedShelf.books.count() } == 1
    }

    @Unroll
    void 'with the setting multi-tenancy in #mode mode uses the mapping context built in the background'() {
        given:
        Map<String, Object> properties = [
                (ASYNC_BOOTSTRAP)                             : true,
                'grails.gorm.multiTenancy.mode'               : mode.name(),
                'grails.gorm.multiTenancy.tenantResolverClass': SystemPropertyTenantResolver.name
        ] as Map<String, Object>
        properties.putAll(extra)

        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], AsyncMappingTenantApplication,
                settings("tenancy${mode}", properties, withBooks), false)
        Tenants.withId(tenant) {
            AsyncMappedTenantBook.withTransaction { new AsyncMappedTenantBook(title: 'The Haunting').save(flush: true) }
        }

        then:
        AsyncMappings.threads.first() == BackgroundMappingContext.THREAD_NAME
        context.getBean(HibernateDatastore).mappingContext.multiTenancyMode == mode
        Tenants.withId(tenant) { AsyncMappedTenantBook.withTransaction { AsyncMappedTenantBook.count() } } == 1
        Tenants.withId(otherTenant) { AsyncMappedTenantBook.withTransaction { AsyncMappedTenantBook.count() } } == 0

        where:
        mode                                                | withBooks | tenant                        | otherTenant | extra
        MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR | false     | 'one'                         | 'two'       | [:]
        MultiTenancySettings.MultiTenancyMode.DATABASE      | true      | HibernatePluginContexts.BOOKS | 'films'     | [
                'dataSources.films.url': 'jdbc:h2:mem:asyncMappingTenancyFilms;LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1']
    }

    private static ConfigurableApplicationContext start(Class application, String database, Map<String, Object> properties,
                                                        boolean allowBeanDefinitionOverriding = false) {
        HibernatePluginContexts.start([HibernateGrailsPlugin], application, settings(database, properties, false),
                allowBeanDefinitionOverriding)
    }

    private static Map<String, Object> settings(String database, Map<String, Object> properties, boolean withBooks) {
        Map<String, Object> settings = HibernatePluginContexts.dataSourceSettings("asyncMapping${database}", withBooks)
        settings.putAll(properties)
        settings
    }

    private String tableOf(Class domainClass) {
        context.getBean(HibernateDatastore).metadata.getEntityBinding(domainClass.name).table.name
    }

    static boolean mappingThreadAlive() {
        Thread.allStackTraces.keySet().any { Thread thread -> thread.name == BackgroundMappingContext.THREAD_NAME && thread.alive }
    }
}

/**
 * Records the thread, and its context class loader, each mapping of the spec's domain classes runs on, holds the
 * mapping while a latch is set, and names the table after the thread.
 */
class AsyncMappings {

    static final List<String> threads = new CopyOnWriteArrayList<>()
    static final List<ClassLoader> loaders = new CopyOnWriteArrayList<>()
    static volatile CountDownLatch mapped = new CountDownLatch(1)
    static volatile CountDownLatch hold
    static volatile boolean mappedWhileBeansRead
    static volatile Boolean aliveWhenFactoryCreated

    static void reset() {
        threads.clear()
        loaders.clear()
        mapped = new CountDownLatch(1)
        hold = null
        mappedWhileBeansRead = false
        aliveWhenFactoryCreated = null
    }

    static String table(String name) {
        Thread thread = Thread.currentThread()
        threads << thread.name
        loaders << thread.contextClassLoader
        CountDownLatch latch = hold
        if (latch != null && !latch.await(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException('The mapping was not released')
        }
        mapped.countDown()
        (thread.name == BackgroundMappingContext.THREAD_NAME ? 'background_' : 'foreground_') + name
    }
}

class AsyncMappingApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [AsyncMappedAuthor]
    }
}

/** Records, when its beans are read, whether the domain classes have been mapped. */
class AsyncMappingWhileReadApplication extends AsyncMappingApplication {

    @Override
    Closure doWithSpring() {
        return { ->
            AsyncMappings.mappedWhileBeansRead = AsyncMappings.mapped.await(30, TimeUnit.SECONDS)
        }
    }
}

class AsyncMappingUnmappableApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [AsyncUnmappableBook]
    }
}

/** Fails while its beans are read, after releasing the mapping. */
class AsyncMappingFailingApplication extends AsyncMappingApplication {

    @Override
    Closure doWithSpring() {
        return { ->
            AsyncMappings.hold.countDown()
            throw new IllegalStateException('The application failed to start')
        }
    }
}

class AsyncMappingCustomTypesApplication extends AsyncMappingApplication {

    @Bean
    CustomTypeMarshaller customTypes() {
        new AsyncMappingUnusedMarshaller()
    }
}

class AsyncMappingSetupApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [AsyncMappedAuthor, AsyncMappedPublisher]
    }

    @Bean
    HibernateDatastoreSetup hibernateDatastoreSetup(@Qualifier('grailsApplication') GrailsApplication grailsApplication) {
        new HibernateDatastoreSetup(grailsApplication.config, [AsyncMappedAuthor])
    }
}

class AsyncMappingFactoryApplication extends AsyncMappingApplication {

    @Bean
    HibernateConnectionSourceFactory hibernateConnectionSourceFactory(
            @Qualifier('dataSourceConnectionSourceFactory') DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory) {
        AsyncMappings.aliveWhenFactoryCreated = HibernateAsyncBootstrapMappingSpec.mappingThreadAlive()
        HibernateConnectionSourceFactory factory = new HibernateConnectionSourceFactory(AsyncMappedAuthor)
        factory.dataSourceConnectionSourceFactory = dataSourceConnectionSourceFactory
        factory
    }
}

/** Declares the datastore in its doWithSpring, as {@code grails-app/conf/spring/resources.groovy} does. */
class AsyncMappingDatastoreApplication extends AsyncMappingApplication {

    @Override
    Closure doWithSpring() {
        return { ->
            hibernateDatastore(HibernateDatastore, Holders.grailsApplication.config, ref('hibernateConnectionSourceFactory'))
        }
    }
}

/** Registers, from its doWithSpring, a connection source factory before the Hibernate plugin registers its beans. */
class AsyncMappingFactoryGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['hibernate']

    @Override
    Closure doWithSpring() {
        return { ->
            hibernateConnectionSourceFactory(HibernateConnectionSourceFactory, [AsyncMappedAuthor] as Class[]) {
                dataSourceConnectionSourceFactory = ref('dataSourceConnectionSourceFactory')
            }
        }
    }
}

class AsyncMappingShelfApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [AsyncMappedShelf]
    }
}

class AsyncMappingTenantApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [AsyncMappedTenantBook]
    }
}

/** A custom type that maps nothing, so it only changes the settings the domain classes are mapped from. */
class AsyncMappingUnusedMarshaller implements CustomTypeMarshaller<AsyncMappingUnusedMarshaller, Object, Object> {

    @Override
    boolean supports(MappingContext context) {
        false
    }

    @Override
    boolean supports(Datastore datastore) {
        false
    }

    @Override
    Class<AsyncMappingUnusedMarshaller> getTargetType() {
        AsyncMappingUnusedMarshaller
    }

    @Override
    Object write(PersistentProperty property, AsyncMappingUnusedMarshaller value, Object nativeTarget) {
        nativeTarget
    }

    @Override
    Object query(PersistentProperty property, Query.PropertyCriterion criterion, Object nativeQuery) {
        nativeQuery
    }

    @Override
    AsyncMappingUnusedMarshaller read(PersistentProperty property, Object source) {
        null
    }
}

@Entity
class AsyncMappedAuthor {

    String name

    static mapping = {
        table AsyncMappings.table('author')
    }
}

@Entity
class AsyncMappedPublisher {

    String name
}

@Entity
class AsyncMappedShelf {

    String label

    static mapping = {
        table AsyncMappings.table('shelf')
        datasource 'ALL'
    }
}

@Entity
class AsyncMappedTenantBook implements MultiTenant<AsyncMappedTenantBook> {

    String title
    String tenantId

    static mapping = {
        table AsyncMappings.table('tenant_book')
    }
}

@Entity
class AsyncUnmappableBook {

    String title

    static mapping = {
        AsyncMappings.table('unmappable_book')
        throw new IllegalStateException('AsyncUnmappableBook cannot be mapped')
    }
}
