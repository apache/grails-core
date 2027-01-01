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

import javax.sql.DataSource

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.core.support.proxy.DefaultProxyHandler
import grails.core.support.proxy.ProxyHandler
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPlugin
import org.grails.config.PropertySourcesConfig
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.gorm.proxy.ProxyHandlerAdapter
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.engine.event.DatastoreInitializedEvent
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.proxy.HibernateProxyHandler
import org.grails.plugins.CoreAutoConfiguration
import org.grails.plugins.CoreGrailsPlugin
import org.grails.plugins.DefaultGrailsPlugin
import org.hibernate.SessionFactory
import org.hibernate.dialect.H2Dialect
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.context.support.GenericApplicationContext
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * Drives {@link HibernateGrailsPlugin#beanRegistrar()} the way the plugin lifecycle does: after the
 * beans of every plugin's {@code doWithSpring}, through the adapter Spring applies a
 * {@link BeanRegistrar} with, against the context the plugin is given. The contexts here do not allow
 * a bean to be defined twice, so a name the plugin registered twice fails them.
 */
class HibernateGrailsPluginSpec extends Specification {

    @AutoCleanup
    GenericApplicationContext applicationContext = new GenericApplicationContext()

    void setup() {
        applicationContext.allowBeanDefinitionOverriding = false
    }

    void "beanRegistrar registers the Hibernate beans once and prepares the config for class conversion"() {
        given: "a Grails application with one domain class and an H2 test datasource"
        def config = config('hibernateGrailsPluginSpec', ['some.class': PluginSpecBook.name])
        GrailsPlugin grailsPlugin = hibernatePlugin(config)

        expect: "the class value cannot be resolved before the plugin registers its beans"
        config.getProperty('some.class', Class) == null

        when: "the plugin registers its beans and the context starts"
        register(grailsPlugin)
        applicationContext.refresh()

        then: "the Hibernate beans registered by the plugin are present"
        applicationContext.getBean('sessionFactory', SessionFactory).metamodel.entities.size() == 1
        applicationContext.getBean(PlatformTransactionManager).is(applicationContext.getBean(HibernateDatastore).transactionManager)
        applicationContext.getBean('grailsDatastoreEventPublisher') instanceof ConfigurableApplicationContextEventPublisher
        applicationContext.getBean('grailsDomainClassMappingContext').is(applicationContext.getBean(HibernateDatastore).mappingContext)
        applicationContext.getBean('dataSource', DataSource).is(applicationContext.getBean(HibernateDatastore).dataSource)

        and: "the factory-method beans keep their factory method and primary flag"
        applicationContext.getBeanDefinition('sessionFactory').factoryBeanName == 'hibernateDatastore'
        applicationContext.getBeanDefinition('sessionFactory').factoryMethodName == 'getSessionFactory'
        applicationContext.getBeanDefinition('sessionFactory').primary
        applicationContext.getBeanDefinition('transactionManager').primary

        and: "the proxy handler unwraps Hibernate's proxies"
        applicationContext.getBean('proxyHandler') instanceof ProxyHandlerAdapter
        applicationContext.getBean('hibernateProxyHandler') instanceof HibernateProxyHandler

        and: "the config can now resolve a String value as a Class"
        config.getProperty('some.class', Class) == PluginSpecBook

        and: "the plugin recorded the configured data source names"
        (grailsPlugin.instance as HibernateGrailsPlugin).dataSourceNames == [ConnectionSource.DEFAULT] as Set
    }

    void "beanRegistrar registers the beans of an additional data source once"() {
        given:
        def config = config('hibernateGrailsPluginSpecPeople',
                ['dataSources.books.url': 'jdbc:h2:mem:hibernateGrailsPluginSpecBooks;LOCK_TIMEOUT=10000'])
        GrailsPlugin grailsPlugin = hibernatePlugin(config)

        when:
        register(grailsPlugin)
        applicationContext.refresh()

        then:
        def datastore = applicationContext.getBean(HibernateDatastore).getDatastoreForConnection('books')
        applicationContext.getBean('sessionFactory_books', SessionFactory).is(datastore.sessionFactory)
        applicationContext.getBean('transactionManager_books', PlatformTransactionManager).is(datastore.transactionManager)
        applicationContext.getBean('dataSource_books', DataSource).connection.withCloseable { it.metaData.URL } ==
                'jdbc:h2:mem:hibernateGrailsPluginSpecBooks'
        (grailsPlugin.instance as HibernateGrailsPlugin).dataSourceNames == [ConnectionSource.DEFAULT, 'books'] as Set
    }

    void "a #beanName bean of an additional data source registered before the plugin's, as a doWithSpring bean is, is kept"() {
        given: "the bean another plugin or the application provides under the name"
        def provided = Stub(type)
        applicationContext.registerBeanDefinition(beanName, new RootBeanDefinition(type, { provided }))

        when:
        register(hibernatePlugin(config("hibernateGrailsPluginSpecKeeps${beanName.capitalize()}",
                ['dataSources.books.url': "jdbc:h2:mem:hibernateGrailsPluginSpecBooksOf${beanName.capitalize()};LOCK_TIMEOUT=10000".toString()])))
        applicationContext.refresh()

        then: "the context starts, and the name is the provided bean"
        applicationContext.getBean(beanName).is(provided)

        and: "the other bean of the data source is the datastore's"
        def datastore = applicationContext.getBean(HibernateDatastore).getDatastoreForConnection('books')
        applicationContext.getBean(otherBeanName).is(datastore."$otherProperty")

        where:
        beanName                   | type                       | otherBeanName              | otherProperty
        'sessionFactory_books'     | SessionFactory             | 'transactionManager_books' | 'transactionManager'
        'transactionManager_books' | PlatformTransactionManager | 'sessionFactory_books'     | 'sessionFactory'
    }

    void "the transaction manager of an additional data source that a @Bean method of the application declares is kept"() {
        given: "a configuration class of the application that declares the transaction manager of the books data source"
        applicationContext.registerBeanDefinition(AnnotationConfigUtils.CONFIGURATION_ANNOTATION_PROCESSOR_BEAN_NAME,
                new RootBeanDefinition(ConfigurationClassPostProcessor))
        applicationContext.registerBeanDefinition('booksTransactionManagerConfiguration', new RootBeanDefinition(BooksTransactionManagerConfiguration))

        when:
        register(hibernatePlugin(config('hibernateGrailsPluginSpecApplicationBean',
                ['dataSources.books.url': 'jdbc:h2:mem:hibernateGrailsPluginSpecApplicationBeanBooks;LOCK_TIMEOUT=10000'])))
        applicationContext.refresh()

        then: "the context starts, and the name is the application's bean"
        applicationContext.getBean('transactionManager_books').is(applicationContext.getBean(BooksTransactionManagerConfiguration).transactionManager)

        and: "the session factory of the data source is the datastore's"
        applicationContext.getBean('sessionFactory_books').is(applicationContext.getBean(HibernateDatastore).getDatastoreForConnection('books').sessionFactory)
    }

    void "a #beanName bean registered before the plugin's, as a doWithSpring bean is, is kept"() {
        given: "the bean another plugin or the application provides under one of the names"
        applicationContext.registerBeanDefinition(beanName, new RootBeanDefinition(type, { provided }))

        when:
        register(hibernatePlugin(config("hibernateGrailsPluginSpecKeeps${beanName.capitalize()}")))
        applicationContext.refresh()

        then: "the context starts, and the name is the provided bean"
        applicationContext.getBean(beanName).is(provided)

        and: "the Hibernate beans are there all the same"
        applicationContext.getBean('sessionFactory', SessionFactory).metamodel.entities.size() == 1

        where:
        beanName                        | type                             | provided
        'proxyHandler'                  | ProxyHandler                     | new DefaultProxyHandler()
        'hibernateProxyHandler'         | HibernateProxyHandler            | new HibernateProxyHandler()
        'grailsDatastoreEventPublisher' | DefaultApplicationEventPublisher | new DefaultApplicationEventPublisher()
    }

    void "the proxy handler of a Hibernate application is Hibernate's, though Hibernate registers it after core"() {
        given: "a context with the core auto-configuration, as Spring Boot imports it"
        GrailsApplication application = new DefaultGrailsApplication([PluginSpecBook] as Class[], getClass().classLoader)
        application.initialise()
        application.config = config('hibernateGrailsPluginSpecCore')
        def context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = false
        application.mainContext = context
        context.beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID, application)
        context.register(CoreAutoConfiguration)
        applicationContext = context

        and: "the core plugin and the Hibernate plugin registering their beans in that order"
        def core = new DefaultGrailsPlugin(CoreGrailsPlugin, application)
        core.applicationContext = context
        register(core)
        def hibernate = new DefaultGrailsPlugin(HibernateGrailsPlugin, application)
        hibernate.applicationContext = context
        register(hibernate)

        when:
        context.refresh()

        then: "the proxy handler unwraps Hibernate's proxies, and the default backed off"
        context.getBean('proxyHandler') instanceof ProxyHandlerAdapter
        context.getBeanNamesForType(DefaultProxyHandler).length == 0
    }

    void "the plugin's beans, and a listener bean that needs the datastore, start in a context that does not allow circular references"() {
        given: "a listener bean of the application that needs the datastore"
        applicationContext.allowCircularReferences = false
        applicationContext.registerBean('initializedEventRecorder', PluginSpecEventRecorder)

        when:
        register(hibernatePlugin(config('hibernateGrailsPluginSpecCircular',
                ['dataSources.books.url': 'jdbc:h2:mem:hibernateGrailsPluginSpecCircularBooks;LOCK_TIMEOUT=10000'])))
        applicationContext.refresh()
        HibernateDatastore datastore = applicationContext.getBean(HibernateDatastore)
        HibernateDatastore books = datastore.getDatastoreForConnection('books')

        then: "hibernateAutoTimestampEventListener, which autoTimestampEventListener names too, is the listener of the default data source"
        applicationContext.getBean('hibernateAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        applicationContext.getBean('autoTimestampEventListener').is(datastore.autoTimestampEventListener)
        !books.autoTimestampEventListener.is(datastore.autoTimestampEventListener)

        and: "the listener bean heard the datastore of each data source initialized"
        applicationContext.getBean(PluginSpecEventRecorder).sources == [books, datastore]
    }

    void "a factory registered before the plugin's, as a doWithSpring bean is, creates the listener of each data source"() {
        given:
        applicationContext.registerBeanDefinition('hibernateAutoTimestampEventListenerFactory', new RootBeanDefinition(PluginSpecListenerFactory))

        when:
        register(hibernatePlugin(config('hibernateGrailsPluginSpecFactory',
                ['dataSources.books.url': 'jdbc:h2:mem:hibernateGrailsPluginSpecFactoryBooks;LOCK_TIMEOUT=10000'])))
        applicationContext.refresh()
        HibernateDatastore datastore = applicationContext.getBean(HibernateDatastore)

        then:
        applicationContext.getBean(PluginSpecListenerFactory).datastores == [datastore, datastore.getDatastoreForConnection('books')]
        applicationContext.getBean('autoTimestampEventListener').is(datastore.autoTimestampEventListener)
    }

    private static PropertySourcesConfig config(String database, Map<String, Object> settings = [:]) {
        new PropertySourcesConfig((Map<String, Object>) ([
                'dataSource.url'        : "jdbc:h2:mem:${database};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop'
        ] + settings))
    }

    private GrailsPlugin hibernatePlugin(PropertySourcesConfig config) {
        def app = new DefaultGrailsApplication([PluginSpecBook] as Class[], getClass().classLoader)
        app.initialise()
        app.setConfig(config)
        def grailsPlugin = new DefaultGrailsPlugin(HibernateGrailsPlugin, app)
        grailsPlugin.applicationContext = applicationContext
        grailsPlugin
    }

    private void register(GrailsPlugin grailsPlugin) {
        BeanRegistrar registrar = grailsPlugin.beanRegistrar
        new BeanRegistryAdapter(applicationContext, applicationContext.beanFactory, applicationContext.environment, registrar.getClass())
                .register(registrar)
    }
}

@Configuration
class BooksTransactionManagerConfiguration {

    final PlatformTransactionManager transactionManager =
            new DataSourceTransactionManager(new DriverManagerDataSource('jdbc:h2:mem:booksTransactionManagerConfiguration'))

    @Bean('transactionManager_books')
    PlatformTransactionManager booksTransactionManager() {
        transactionManager
    }
}

class PluginSpecEventRecorder implements ApplicationListener<DatastoreInitializedEvent> {

    final HibernateDatastore datastore
    final List<Object> sources = []

    PluginSpecEventRecorder(HibernateDatastore datastore) {
        this.datastore = datastore
    }

    @Override
    void onApplicationEvent(DatastoreInitializedEvent event) {
        sources << event.source
    }
}

class PluginSpecListenerFactory implements AutoTimestampEventListenerFactory {

    final List<Datastore> datastores = []

    @Override
    AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
        datastores << datastore
        new AutoTimestampEventListener(datastore)
    }
}

@Entity
class PluginSpecBook {
    String title
}
