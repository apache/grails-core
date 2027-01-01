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

import org.hibernate.SessionFactory

import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager

import grails.boot.config.GrailsAutoConfiguration
import grails.core.GrailsApplication
import grails.config.Config
import grails.core.support.proxy.DefaultProxyHandler
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory
import org.grails.datastore.gorm.proxy.ProxyHandlerAdapter
import org.grails.datastore.gorm.timestamp.DefaultTimestampProvider
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.proxy.HibernateProxyHandler
import org.grails.plugins.CoreAutoConfiguration
import org.grails.plugins.CoreGrailsPlugin

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Starts applications with the Hibernate plugin the way a Grails application starts, through the plugin lifecycle and
 * with the plugin's auto-configuration imported as Spring Boot imports it, in contexts that do not allow a bean to be
 * defined twice, so a name registered twice fails them.
 */
class HibernateGrailsPluginSpec extends Specification {

    ConfigurableApplicationContext context
    ConfigurableApplicationContext withoutHibernate

    void cleanup() {
        HibernatePluginContexts.close(context)
        HibernatePluginContexts.close(withoutHibernate)
    }

    void 'the plugin registers the Hibernate beans once and prepares the config for class conversion'() {
        given: 'a Grails application with one domain class, an H2 data source and a setting that names a class'
        Map<String, Object> settings = HibernatePluginContexts.dataSourceSettings('hibernateGrailsPluginSpec', false)
        settings.put('some.class', PluginSpecBook.name)

        when: 'the application starts without the plugin'
        withoutHibernate = HibernatePluginContexts.start([], PluginSpecApplication, settings, false)

        then: 'its configuration cannot resolve the setting as a class'
        configOf(withoutHibernate).getProperty('some.class', Class) == null

        when: 'the application starts with the plugin'
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], PluginSpecApplication, settings, false)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then: 'the Hibernate beans are the datastore\'s'
        context.getBean('sessionFactory', SessionFactory).metamodel.entities.size() == 1
        context.getBean(PlatformTransactionManager).is(datastore.transactionManager)
        context.getBean('grailsDatastoreEventPublisher') instanceof ConfigurableApplicationContextEventPublisher
        context.getBean('grailsDomainClassMappingContext').is(datastore.mappingContext)
        context.getBean('dataSource', DataSource).is(datastore.dataSource)

        and: 'the datastore, its session factory and its transaction manager are primary'
        context.beanFactory.getMergedBeanDefinition('hibernateDatastore').primary
        context.beanFactory.getMergedBeanDefinition('sessionFactory').primary
        context.beanFactory.getMergedBeanDefinition('transactionManager').primary

        and: 'the proxy handler unwraps Hibernate\'s proxies'
        context.getBean('proxyHandler') instanceof ProxyHandlerAdapter
        context.getBean('hibernateProxyHandler') instanceof HibernateProxyHandler

        and: 'the configuration now resolves the setting as a class'
        configOf(context).getProperty('some.class', Class) == PluginSpecBook

        and: 'the plugin recorded the configured data source names'
        hibernatePlugin(context).dataSourceNames == [ConnectionSource.DEFAULT] as Set
    }

    void 'the plugin registers the beans of an additional data source once'() {
        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], PluginSpecApplication,
                HibernatePluginContexts.dataSourceSettings('hibernateGrailsPluginSpecPeople', true), false)

        then:
        HibernateDatastore datastore = context.getBean(HibernateDatastore).getDatastoreForConnection(HibernatePluginContexts.BOOKS)
        context.getBean('sessionFactory_books', SessionFactory).is(datastore.sessionFactory)
        context.getBean('transactionManager_books', PlatformTransactionManager).is(datastore.transactionManager)
        context.getBean('dataSource_books', DataSource).is(createdDataSource(context, HibernatePluginContexts.BOOKS))
        hibernatePlugin(context).dataSourceNames == [ConnectionSource.DEFAULT, HibernatePluginContexts.BOOKS] as Set
    }

    void 'a data source configured under dataSources as dataSource is the default one, and has no bean, session factory or transaction manager of its own'() {
        given: 'the default data source configured under dataSources, beside an additional one'
        Map<String, Object> settings = [
                'dataSources.dataSource.url': 'jdbc:h2:mem:hibernateGrailsPluginSpecUnderDataSources;LOCK_TIMEOUT=10000',
                'dataSources.books.url'     : 'jdbc:h2:mem:hibernateGrailsPluginSpecUnderDataSourcesBooks;LOCK_TIMEOUT=10000',
                'hibernate.hbm2ddl.auto'    : 'create-drop'
        ] as Map<String, Object>

        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], PluginSpecApplication, settings, false)
        HibernateDatastore datastore = context.getBean(HibernateDatastore)

        then: 'the plugin records it as a data source'
        hibernatePlugin(context).dataSourceNames == [ConnectionSource.DEFAULT, 'dataSource', HibernatePluginContexts.BOOKS] as Set

        and: 'it has no bean of its own, as the additional data source has'
        !context.containsBean('dataSource_dataSource')
        context.getBean('dataSource_books', DataSource).is(createdDataSource(context, HibernatePluginContexts.BOOKS))

        and: 'only the additional data source has a session factory and a transaction manager of its own'
        !context.containsBean('sessionFactory_dataSource')
        !context.containsBean('transactionManager_dataSource')
        context.containsBean('sessionFactory_books')
        context.containsBean('transactionManager_books')
    }

    void 'the transaction manager of an additional data source that a @Bean method of the application declares is kept'() {
        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], BooksTransactionManagerApplication,
                HibernatePluginContexts.dataSourceSettings('hibernateGrailsPluginSpecApplicationBean', true), false)

        then: 'the name is the application\'s bean'
        context.getBean('transactionManager_books').is(BooksTransactionManagerApplication.TRANSACTION_MANAGER)

        and: 'the session factory of the data source is the datastore\'s'
        context.getBean('sessionFactory_books').is(context.getBean(HibernateDatastore).getDatastoreForConnection(HibernatePluginContexts.BOOKS).sessionFactory)
    }

    @Unroll
    void 'a #beanName bean that the doWithSpring of another plugin registers is kept'() {
        when:
        context = HibernatePluginContexts.start([ProvidingGrailsPlugin, HibernateGrailsPlugin], PluginSpecApplication,
                HibernatePluginContexts.dataSourceSettings("hibernateGrailsPluginSpecKeeps${beanName.capitalize()}", false) +
                        [(ProvidingGrailsPlugin.NAME_PROPERTY): beanName], false)

        then: 'the name is the provided bean'
        context.getBean(beanName).class == type

        and: 'the Hibernate beans are there all the same'
        context.getBean('sessionFactory', SessionFactory).metamodel.entities.size() == 1

        where:
        beanName                        | type
        'proxyHandler'                  | DefaultProxyHandler
        'hibernateProxyHandler'         | ProvidedHibernateProxyHandler
        'grailsDatastoreEventPublisher' | DefaultApplicationEventPublisher
    }

    void 'the proxy handler of a Hibernate application is Hibernate\'s, though the core auto-configuration declares one'() {
        when: 'the core auto-configuration is imported with the plugin\'s, as Spring Boot imports both'
        context = HibernatePluginContexts.start([CoreGrailsPlugin, HibernateGrailsPlugin], CoreAutoConfigurationApplication,
                HibernatePluginContexts.dataSourceSettings('hibernateGrailsPluginSpecCore', false), true)

        then: 'the core auto-configuration was read'
        context.containsBean('grailsResourceLocator')

        and: 'the proxy handler unwraps Hibernate\'s proxies, and the default backed off'
        context.getBean('proxyHandler') instanceof ProxyHandlerAdapter
        context.getBeanNamesForType(DefaultProxyHandler).length == 0
    }

    @Unroll
    void 'a timestampProvider set under beans.#beanName reaches the listeners of the data sources #reached'() {
        given: 'the provider set in the beans block of the configuration, which the core plugin applies to the bean of the name'
        PluginSpecTimestampProvider provider = new PluginSpecTimestampProvider()
        Map<String, Object> settings = HibernatePluginContexts.dataSourceSettings("hibernateGrailsPluginSpecBeans${beanName.capitalize()}", true)
        settings.put("beans.${beanName}.timestampProvider".toString(), provider)

        when:
        context = HibernatePluginContexts.start([CoreGrailsPlugin, HibernateGrailsPlugin], PluginSpecApplication, settings, true)
        HibernateDatastore datastore = context.getBean(HibernateDatastore)
        Map<String, AutoTimestampEventListener> listeners = [
                (ConnectionSource.DEFAULT)    : datastore.autoTimestampEventListener,
                (HibernatePluginContexts.BOOKS): datastore.getDatastoreForConnection(HibernatePluginContexts.BOOKS).autoTimestampEventListener
        ]

        then: 'the factory gives it to the listener of every data source, the listener bean has it, and a setting under the alias names no bean'
        listeners.findAll { it.value.timestampProvider.is(provider) }.keySet() == reached as Set

        where:
        beanName                                     || reached
        'hibernateAutoTimestampEventListenerFactory' || [ConnectionSource.DEFAULT, HibernatePluginContexts.BOOKS]
        'hibernateAutoTimestampEventListener'        || [ConnectionSource.DEFAULT]
        'autoTimestampEventListener'                 || []
    }

    void 'onChange is a no-op'() {
        given:
        HibernateGrailsPlugin plugin = new HibernateGrailsPlugin()

        when:
        plugin.onChange([:])

        then:
        noExceptionThrown()
    }

    private static Config configOf(ConfigurableApplicationContext context) {
        context.getBean(GrailsApplication.APPLICATION_ID, GrailsApplication).config
    }

    /** The data source the {@code dataSourceConnectionSourceFactory} bean created for the data source of the name. */
    private static DataSource createdDataSource(ConfigurableApplicationContext context, String dataSourceName) {
        context.getBean('dataSourceConnectionSourceFactory', DataSourceConnectionSourceFactory).create(dataSourceName, context.environment).source
    }

    private static HibernateGrailsPlugin hibernatePlugin(ConfigurableApplicationContext context) {
        (HibernateGrailsPlugin) context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).getGrailsPlugin('hibernate').instance
    }
}

class PluginSpecApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [PluginSpecBook]
    }
}

class BooksTransactionManagerApplication extends PluginSpecApplication {

    static final PlatformTransactionManager TRANSACTION_MANAGER =
            new DataSourceTransactionManager(new DriverManagerDataSource('jdbc:h2:mem:booksTransactionManagerApplication'))

    @Bean('transactionManager_books')
    PlatformTransactionManager booksTransactionManager() {
        TRANSACTION_MANAGER
    }
}

@ImportAutoConfiguration(CoreAutoConfiguration)
class CoreAutoConfigurationApplication extends PluginSpecApplication {
}

class ProvidedHibernateProxyHandler extends HibernateProxyHandler {
}

class PluginSpecTimestampProvider extends DefaultTimestampProvider {
}

/** Registers, from its doWithSpring, a bean under the name the configuration gives, of the type of the Hibernate bean. */
class ProvidingGrailsPlugin extends Plugin {

    static final String NAME_PROPERTY = 'providing.name'

    private static final Map<String, Class> TYPES = [
            proxyHandler                 : DefaultProxyHandler,
            hibernateProxyHandler        : ProvidedHibernateProxyHandler,
            grailsDatastoreEventPublisher: DefaultApplicationEventPublisher
    ]

    def version = '1.0'
    def loadBefore = ['hibernate']

    @Override
    Closure doWithSpring() {
        String name = config.getProperty(NAME_PROPERTY)
        Class type = TYPES[name]
        return { ->
            "$name"(type)
        }
    }
}

@Entity
class PluginSpecBook {
    String title
}
