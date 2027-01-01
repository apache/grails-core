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
package grails.plugins.mongodb

import java.lang.reflect.Field

import com.mongodb.client.MongoClient

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.mongodb.MongoEntity
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import org.grails.config.PropertySourcesConfig
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.services.DefaultTransactionService
import org.grails.datastore.gorm.support.DatastorePersistenceContextInterceptor
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.AbstractConnectionSourceFactory
import org.grails.datastore.mapping.engine.event.DatastoreInitializedEvent
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoMappingContext
import org.grails.datastore.mapping.mongo.config.MongoSettings
import org.grails.datastore.mapping.mongo.connections.MongoConnectionSourceFactory
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.datastore.mapping.multitenancy.resolvers.NoTenantResolver
import org.grails.datastore.mapping.web.support.OpenSessionInViewInterceptor
import org.grails.plugins.mongodb.MongoDatastoreSetup

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Starts applications with the MongoDB plugin the way a Grails application starts, through the plugin lifecycle and
 * with the plugin's auto-configuration imported as Spring Boot imports it, in contexts that do not allow a bean to be
 * defined twice, so a name registered twice fails them. The datastore connects to an in-memory MongoDB server.
 */
class MongodbGrailsPluginSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        MongoPluginContexts.close(context)
    }

    void "exposes the expected Grails plugin descriptor metadata"() {
        given:
        MongodbGrailsPlugin plugin = new MongodbGrailsPlugin()

        expect:
        plugin.license == 'Apache 2.0 License'
        plugin.title == 'GORM MongoDB'
        plugin.description
        plugin.documentation
        plugin.organization == [name: 'Apache Grails', url: 'https://grails.apache.org/']
        plugin.issueManagement == [system: 'Github', url: 'https://github.com/apache/grails-core/issues']
        plugin.scm == [url: 'https://github.com/apache/grails-core']
        plugin.observe == ['services', 'domainClass']
        plugin.loadAfter == ['domainClass', 'hibernate', 'services']
    }

    void "the plugin registers the MongoDB beans once, and they start a datastore"() {
        when:
        context = MongoPluginContexts.start([MongodbGrailsPlugin], MongoPluginSpecApplication, MongoPluginContexts.databaseSettings('pluginSpecBeans'), false)
        MongoDatastore datastore = context.getBean('mongoDatastore', MongoDatastore)

        then: 'the MongoDB beans are the datastore\'s'
        context.getBean('mongoMappingContext', MongoMappingContext).is(datastore.mappingContext)
        context.getBean('mongoTransactionManager').is(datastore.transactionManager)
        context.getBean('mongoAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        context.getBean('mongo', MongoClient).is(datastore.mongoClient)
        context.getBean('mongoConnectionSourceFactory', MongoConnectionSourceFactory).is(datastore.connectionSources.factory)
        context.getBean('mongoPersistenceInterceptor', DatastorePersistenceContextInterceptor).datastore.is(datastore)
        context.getBean('mongoAutoTimestampEventListenerFactory') instanceof DefaultAutoTimestampEventListenerFactory
        context.getBean('grailsDatastoreEventPublisher').is(datastore.applicationEventPublisher)
        context.getBean('grailsDatastoreEventPublisher') instanceof ConfigurableApplicationContextEventPublisher

        and: 'with no other datastore, the default names are aliases of its beans'
        context.getAliases('mongoTransactionManager') as List == ['transactionManager']
        context.getAliases('mongoMappingContext') as List == ['grailsDomainClassMappingContext']
        context.getBean(PlatformTransactionManager).is(datastore.transactionManager)

        and: 'each data service is a bean, under its own name'
        context.getBean('defaultTransactionService').is(datastore.getService(DefaultTransactionService))

        and: 'outside a web application it opens no session for each request'
        !context.containsBean('mongoOpenSessionInViewInterceptor')

        and: 'the datastore maps the domain class'
        MongoPluginSpecBook.withNewSession { MongoPluginSpecBook.count() } == 0
    }

    void "in a web application the open-session-in-view interceptor opens the datastore's sessions"() {
        when:
        context = MongoPluginContexts.start([MongodbGrailsPlugin], MongoPluginSpecApplication, MongoPluginContexts.databaseSettings('pluginSpecWeb'), false, true)

        then:
        context.getBean('mongoOpenSessionInViewInterceptor', OpenSessionInViewInterceptor).datastore.is(context.getBean(MongoDatastore))
    }

    void "the connection source factory is given the beans named after its properties"() {
        when:
        context = MongoPluginContexts.start([MongodbGrailsPlugin], MongoPluginSpecTenantResolverApplication,
                MongoPluginContexts.databaseSettings('pluginSpecTenantResolver'), false)

        then:
        tenantResolverOf(context.getBean(MongoConnectionSourceFactory)).is(context.getBean('tenantResolver'))
    }

    void "with a Hibernate plugin loaded, the datastore is secondary: its data services are named after it and grailsDomainClassMappingContext is not its"() {
        when:
        context = MongoPluginContexts.start([grails.plugins.mongodb.standin.HibernateGrailsPlugin, MongodbGrailsPlugin],
                MongoPluginSpecSecondaryApplication, MongoPluginContexts.databaseSettings('pluginSpecSecondary'), false)
        MongoDatastore datastore = context.getBean(MongoDatastore)

        then:
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == ['hibernate', 'mongodb']
        datastore.mappingContext.getPersistentEntity(MongoPluginSpecEntity.name) != null
        context.getBean('mongoDefaultTransactionService').is(datastore.getService(DefaultTransactionService))
        !context.containsBean('defaultTransactionService')
        !context.containsBean('grailsDomainClassMappingContext')
        context.getAliases('mongoMappingContext').length == 0
    }

    @Unroll
    void "a datastore secondary #secondary maps #mapped of the domain classes"() {
        expect: 'a secondary datastore maps only the MongoDB entities and the classes mapped with mongo'
        MongoDatastoreSetup.of(new PropertySourcesConfig([:]), [MongoPluginSpecEntity, MongoPluginSpecMappedWithMongo, Object], secondary)
                .persistentClasses as List == mapped

        where:
        secondary || mapped
        false     || [MongoPluginSpecEntity, MongoPluginSpecMappedWithMongo, Object]
        true      || [MongoPluginSpecEntity, MongoPluginSpecMappedWithMongo]
    }

    @Unroll
    void "the database is named after the application #expected when the configuration names #configured and the application is #applicationName"() {
        given:
        PropertySourcesConfig config = new PropertySourcesConfig(configured ? [(MongoSettings.SETTING_DATABASE_NAME): configured] as Map<String, Object> : [:])

        when:
        MongodbGrailsPlugin.applyDatabaseNameFallback(config, applicationName)

        then:
        config.getProperty(MongoSettings.SETTING_DATABASE_NAME) == expected

        where:
        configured | applicationName || expected
        null       | 'books'         || 'books'
        'library'  | 'books'         || 'library'
        null       | 'test'          || null
        null       | ' '             || null
        null       | null            || null
    }

    @Unroll
    void "a #beanName bean that the doWithSpring of another plugin registers is kept"() {
        when:
        context = MongoPluginContexts.start([MongoPluginSpecProvidingGrailsPlugin, MongodbGrailsPlugin], MongoPluginSpecApplication,
                MongoPluginContexts.databaseSettings("pluginSpecKeeps${beanName.capitalize()}") + [(MongoPluginSpecProvidingGrailsPlugin.NAME_PROPERTY): beanName], false)

        then: 'the name is the provided bean, and no alias'
        context.getBean(beanName).class == type
        !context.isAlias(beanName)

        and: 'the MongoDB beans are there all the same'
        context.getBean(MongoDatastore).mappingContext.getPersistentEntity(MongoPluginSpecBook.name) != null

        where:
        beanName                          | type
        'grailsDatastoreEventPublisher'   | ConfigurableApplicationContextEventPublisher
        'transactionManager'              | MongoPluginSpecTransactionManager
        'grailsDomainClassMappingContext' | MongoPluginSpecMappingContext
    }

    @Unroll
    void "the beans the plugin registers, and a listener bean that needs the datastore registered by #route, start without circular references"() {
        when:
        context = MongoPluginContexts.start(plugins, application, MongoPluginContexts.databaseSettings("pluginSpecRecorder${application.simpleName}") +
                [(MongoPluginSpecProvidingGrailsPlugin.NAME_PROPERTY): 'initializedEventRecorder'], false, false, false)
        MongoDatastore datastore = context.getBean(MongoDatastore)

        then: 'the listener bean is given the datastore'
        context.getBean(MongoPluginSpecEventRecorder).datastore.is(datastore)
        context.getBean('mongoAutoTimestampEventListener').is(datastore.autoTimestampEventListener)

        where:
        route                                | plugins                                                     | application
        'the doWithSpring of a plugin'       | [MongoPluginSpecProvidingGrailsPlugin, MongodbGrailsPlugin] | MongoPluginSpecApplication
        'an @Bean method of the application' | [MongodbGrailsPlugin]                                       | MongoPluginSpecRecorderApplication
    }

    @Unroll
    void "a factory registered by #route creates the listener of the datastore, which starts without circular references"() {
        when:
        context = MongoPluginContexts.start(plugins, application, MongoPluginContexts.databaseSettings("pluginSpecFactory${application.simpleName}") +
                [(MongoPluginSpecProvidingGrailsPlugin.NAME_PROPERTY): 'mongoAutoTimestampEventListenerFactory'], overriding, false, false)
        MongoDatastore datastore = context.getBean(MongoDatastore)

        then:
        context.getBean('mongoAutoTimestampEventListenerFactory', RecordingMongoListenerFactory).datastores == [datastore]
        context.getBean('mongoAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        MongoPluginSpecBook.autoTimestampEventListener.is(datastore.autoTimestampEventListener)

        where:
        route                                 | plugins                                                     | application                            | overriding
        'the doWithSpring of a plugin'        | [MongoPluginSpecProvidingGrailsPlugin, MongodbGrailsPlugin] | MongoPluginSpecApplication             | false
        'an @Bean method of the application'  | [MongodbGrailsPlugin]                                       | MongoPluginSpecFactoryApplication      | false
        'the doWithSpring of the application' | [MongodbGrailsPlugin]                                       | MongoPluginSpecDoWithSpringApplication | true
    }

    /** The tenant resolver the connection source factory was given, which it keeps in a field of its own. */
    private static Object tenantResolverOf(MongoConnectionSourceFactory factory) {
        Field field = AbstractConnectionSourceFactory.getDeclaredField('tenantResolver')
        field.accessible = true
        field.get(factory)
    }
}

class MongoPluginSpecApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [MongoPluginSpecBook]
    }
}

class MongoPluginSpecSecondaryApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [MongoPluginSpecBook, MongoPluginSpecEntity]
    }
}

class MongoPluginSpecTenantResolverApplication extends MongoPluginSpecApplication {

    @Bean
    TenantResolver tenantResolver() {
        new NoTenantResolver()
    }
}

class MongoPluginSpecRecorderApplication extends MongoPluginSpecApplication {

    @Bean
    MongoPluginSpecEventRecorder initializedEventRecorder(@Qualifier('mongoDatastore') MongoDatastore mongoDatastore) {
        new MongoPluginSpecEventRecorder(mongoDatastore)
    }
}

class MongoPluginSpecFactoryApplication extends MongoPluginSpecApplication {

    @Bean
    AutoTimestampEventListenerFactory mongoAutoTimestampEventListenerFactory() {
        new RecordingMongoListenerFactory()
    }
}

/** Registers, from its doWithSpring, as {@code grails-app/conf/spring/resources.groovy} does, the factory of the listeners. */
class MongoPluginSpecDoWithSpringApplication extends MongoPluginSpecApplication {

    @Override
    Closure doWithSpring() {
        { ->
            mongoAutoTimestampEventListenerFactory(RecordingMongoListenerFactory)
        }
    }
}

/** Registers, from its doWithSpring, a bean under the name the configuration gives. */
class MongoPluginSpecProvidingGrailsPlugin extends Plugin {

    static final String NAME_PROPERTY = 'providing.name'

    def version = '1.0'
    def loadBefore = ['mongodb']

    @Override
    Closure doWithSpring() {
        String name = config.getProperty(NAME_PROPERTY)
        return { ->
            switch (name) {
                case 'grailsDatastoreEventPublisher':
                    grailsDatastoreEventPublisher(ConfigurableApplicationContextEventPublisher)
                    break
                case 'transactionManager':
                    transactionManager(MongoPluginSpecTransactionManager)
                    break
                case 'grailsDomainClassMappingContext':
                    grailsDomainClassMappingContext(MongoPluginSpecMappingContext)
                    break
                case 'initializedEventRecorder':
                    initializedEventRecorder(MongoPluginSpecEventRecorder, ref('mongoDatastore'))
                    break
                case 'mongoAutoTimestampEventListenerFactory':
                    mongoAutoTimestampEventListenerFactory(RecordingMongoListenerFactory)
                    break
            }
        }
    }
}

class MongoPluginSpecMappingContext extends KeyValueMappingContext {

    MongoPluginSpecMappingContext() {
        super('mongoPluginSpec')
    }
}

class MongoPluginSpecTransactionManager extends AbstractPlatformTransactionManager {

    @Override
    protected Object doGetTransaction() {
        new Object()
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
    }
}

/** Hears the datastore initialized, and needs the MongoDB datastore to be created. */
class MongoPluginSpecEventRecorder implements ApplicationListener<DatastoreInitializedEvent> {

    final MongoDatastore datastore
    final List<Object> sources = []

    MongoPluginSpecEventRecorder(MongoDatastore datastore) {
        this.datastore = datastore
    }

    @Override
    void onApplicationEvent(DatastoreInitializedEvent event) {
        sources << event.source
    }
}

class RecordingMongoListenerFactory implements AutoTimestampEventListenerFactory {

    final List<Datastore> datastores = []

    @Override
    AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
        datastores << datastore
        new AutoTimestampEventListener(datastore)
    }
}

@Entity
class MongoPluginSpecBook {
    String title
}

/** A MongoDB entity, which a datastore secondary to GORM for Hibernate maps. */
@Entity
class MongoPluginSpecEntity implements MongoEntity<MongoPluginSpecEntity> {
    String name
}

/** A class that is mapped with mongo, without being a MongoDB entity. */
class MongoPluginSpecMappedWithMongo {
    static String mapWith = 'mongo'
}
