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
package grails.orm.bootstrap

import javax.sql.DataSource

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.GrailsHibernateTransactionManager
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.dialect.H2Dialect
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.ResourceTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Created by graemerocher on 29/01/14.
 */
class HibernateDatastoreSpringInitializerSpec extends Specification{

    @AutoCleanup
    ConfigurableApplicationContext applicationContext

    void "Test configure multiple data sources"() {
        given:"An initializer instance"
        Map config = [
                'dataSource.url':"jdbc:h2:mem:people;LOCK_TIMEOUT=10000",
                'dataSource.dialect': H2Dialect.name,
                'dataSource.formatSql': 'true',
                'hibernate.flush.mode': 'COMMIT',
                'hibernate.hbm2ddl.auto': 'create',
                'dataSources.books.url':"jdbc:h2:mem:books;LOCK_TIMEOUT=10000",
                'dataSources.moreBooks.url':"jdbc:h2:mem:moreBooks;LOCK_TIMEOUT=10000"
        ]
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(config, Person, Book, Author)

        when:"the application is configured"
        applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configure()

        then:"Each session factory has the correct number of persistent entities"
        applicationContext.getBeansOfType(PlatformTransactionManager).size() == 3
        applicationContext.getBean("sessionFactory", SessionFactory).metamodel.entities.size() == 2
        applicationContext.getBean("sessionFactory", SessionFactory).metamodel.entity(Person.name)
        applicationContext.getBean("sessionFactory", SessionFactory).metamodel.entity(Author.name)
        applicationContext.getBean("sessionFactory_books", SessionFactory).metamodel.entities.size() == 2
        applicationContext.getBean("sessionFactory_books", SessionFactory).metamodel.entity(Book.name)
        applicationContext.getBean("sessionFactory_books", SessionFactory).metamodel.entity(Author.name)
        applicationContext.getBean("sessionFactory_moreBooks", SessionFactory).metamodel.entities.size() == 2
        applicationContext.getBean("sessionFactory_moreBooks", SessionFactory).metamodel.entity(Book.name)
        applicationContext.getBean("sessionFactory_moreBooks", SessionFactory).metamodel.entity(Author.name)

        and:"Each domain has the correct data source(s)"
        def hibernateDatastore = applicationContext.getBean(HibernateDatastore)
        Person.withNewSession { Person.count() == 0 }
        hibernateDatastore.withNewSession { Session s ->
            assert s.doReturningWork { it.getMetaData().getURL() } == "jdbc:h2:mem:people"
            return true
        }
        hibernateDatastore.withNewSession("books") { Session s ->
            assert s.doReturningWork { it.getMetaData().getURL() } == "jdbc:h2:mem:books"
            return true
        }
        hibernateDatastore.withNewSession("moreBooks") { Session s ->
            assert s.doReturningWork { it.getMetaData().getURL() } == "jdbc:h2:mem:moreBooks"
            return true
        }
        hibernateDatastore.withNewSession { Session s ->
            assert s.doReturningWork { it.getMetaData().getURL() } == "jdbc:h2:mem:people"
            return true
        }
        hibernateDatastore.withNewSession("books") { Session s ->
            assert s.doReturningWork { it.getMetaData().getURL() } == "jdbc:h2:mem:books"
            return true
        }
        Author.moreBooks.withNewSession { Session s ->
            assert s.doReturningWork { it.getMetaData().getURL() } == "jdbc:h2:mem:moreBooks"
            return true
        }
    }

    @Unroll
    void "the default connection source is the first of the data sources when #configured"() {
        when: 'an initializer is created'
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(config, Person)

        then: 'the default connection source comes first, followed by the additional data sources in configuration order'
        datastoreInitializer.dataSources instanceof LinkedHashSet
        datastoreInitializer.dataSources as List == expected

        where:
        configured                        | config                                                 || expected
        'nothing is configured'           | [:]                                                    || [ConnectionSource.DEFAULT]
        'only dataSource is configured'   | ['dataSource.url': 'jdbc:h2:mem:orderDefault']         || [ConnectionSource.DEFAULT]
        'only dataSources are configured' | ['dataSources.books.url': 'jdbc:h2:mem:books',
                                             'dataSources.moreBooks.url': 'jdbc:h2:mem:moreBooks'] || [ConnectionSource.DEFAULT, 'books', 'moreBooks']
        'both are configured'             | ['dataSources.books.url': 'jdbc:h2:mem:books',
                                             'dataSource.url': 'jdbc:h2:mem:orderDefault',
                                             'dataSources.moreBooks.url': 'jdbc:h2:mem:moreBooks'] || [ConnectionSource.DEFAULT, 'books', 'moreBooks']
    }

    void "the default data source is registered as the dataSource bean when no dataSource is configured"() {
        given: 'an initializer without dataSource configuration'
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([:], Person)

        when: 'the application is configured'
        applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configure()
        def hibernateDatastore = applicationContext.getBean(HibernateDatastore)

        then: 'the data source GORM uses is available by name and by type'
        applicationContext.getBeansOfType(DataSource).keySet() == ['dataSource'] as Set
        applicationContext.getBean('dataSource', DataSource).is(hibernateDatastore.dataSource)
        applicationContext.getBean('dataSource', DataSource).connection.withCloseable { it.metaData.URL } ==
                'jdbc:h2:mem:grailsDB'
    }

    void "the default data source is registered as the dataSource bean when only additional data sources are configured"() {
        given: 'an initializer configuring only an additional data source'
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([
                'dataSources.books.url': 'jdbc:h2:mem:defaultDataSourceBeanBooks;LOCK_TIMEOUT=10000'
        ], Person)

        when: 'the application is configured'
        applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configure()

        then: 'both the default and the additional data source are beans'
        applicationContext.getBeansOfType(DataSource).keySet() == ['dataSource', 'dataSource_books'] as Set
        applicationContext.getBean('dataSource', DataSource).connection.withCloseable { it.metaData.URL } ==
                'jdbc:h2:mem:grailsDB'
        applicationContext.getBean('dataSource_books', DataSource).connection.withCloseable { it.metaData.URL } ==
                'jdbc:h2:mem:defaultDataSourceBeanBooks'
    }

    void "the data source passed to configureForDataSource remains the dataSource bean"() {
        given: 'a data source and an initializer without dataSource configuration'
        def dataSource = new DriverManagerDataSource('jdbc:h2:mem:configureForDataSource;LOCK_TIMEOUT=10000')
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([:], Person)

        when: 'the application is configured for that data source'
        applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configureForDataSource(dataSource)

        then: 'the dataSource bean is the given data source'
        applicationContext.getBean('dataSource', DataSource).is(dataSource)
    }

    void "an eager consumer registered before HibernateDatastoreSpringInitializer can inject qualified subtypes"() {
        given: 'a context with an eager consumer registered before the datastore definitions'
        Map config = [
                'dataSource.url': 'jdbc:h2:mem:eagerSubtypeDefault;LOCK_TIMEOUT=10000',
                'dataSources.books.url': 'jdbc:h2:mem:eagerSubtypeBooks;LOCK_TIMEOUT=10000'
        ]
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(config, Person, Book, Author)
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = (ConfigurableEnvironment) datastoreInitializer.configuration
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('eagerSubtypeConsumer', new RootBeanDefinition(EagerQualifiedSubtypeConsumer))
        datastoreInitializer.configureForBeanDefinitionRegistry(context)

        when: 'the context is refreshed'
        context.refresh()
        applicationContext = context
        EagerQualifiedSubtypeConsumer consumer = context.getBean('eagerSubtypeConsumer', EagerQualifiedSubtypeConsumer)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then: 'qualified subtype injection resolves the Hibernate 7 factories and proxied default data source'
        consumer.resourceTransactionManager.is(datastore.getDatastoreForConnection('books').transactionManager)
        consumer.grailsTransactionManager.is(datastore.getDatastoreForConnection('books').transactionManager)
        consumer.sessionFactoryImplementor.is(datastore.getDatastoreForConnection('books').sessionFactory)
        consumer.defaultDataSource.is(context.getBean('dataSource', DataSource))
    }

    void "flattened dataSources.dataSource settings agree between Hibernate and optional proxy consumers"() {
        given: 'a StandardEnvironment with flattened dataSources.dataSource.transactionAware=false'
        def environment = new org.springframework.core.env.StandardEnvironment()
        environment.propertySources.addFirst(new org.springframework.core.env.MapPropertySource('application.yml', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:flattenedInitializerDefault;LOCK_TIMEOUT=10000',
                'dataSources.dataSource.transactionAware': false,
                'dataSources.books.url': 'jdbc:h2:mem:flattenedInitializerBooks;LOCK_TIMEOUT=10000'
        ]))
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(environment, Person, Book, Author)
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('optionalProxyConsumer', new RootBeanDefinition(OptionalDefaultProxyConsumer))
        datastoreInitializer.configureForBeanDefinitionRegistry(context)

        when: 'the context is refreshed'
        context.refresh()
        applicationContext = context
        OptionalDefaultProxyConsumer consumer = context.getBean('optionalProxyConsumer', OptionalDefaultProxyConsumer)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then: 'the optional TransactionAwareDataSourceProxy remains null and the cached lazy proxy is injected'
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(datastore.dataSource)
        consumer.lazyDataSource.is(context.getBean('dataSource', DataSource))
        consumer.lazyDataSource.connection.withCloseable { it.metaData.URL } == 'jdbc:h2:mem:flattenedInitializerDefault'
    }

    void "partial qualified environment overrides preserve dataSource.url through HibernateDatastoreSpringInitializer"() {
        given: 'a StandardEnvironment with dataSource.url and a single qualified transactionAware override'
        def environment = new org.springframework.core.env.StandardEnvironment()
        environment.propertySources.addFirst(new org.springframework.core.env.MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:initializerPreservedMain;LOCK_TIMEOUT=10000',
                'dataSource.transactionAware': true
        ]))
        environment.propertySources.addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource('testEnv', [
                'DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false'
        ]))
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(environment, Person)
        GenericApplicationContext context = new GenericApplicationContext()
        context.environment = environment
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('optionalProxyConsumer', new RootBeanDefinition(OptionalDefaultProxyConsumer))
        datastoreInitializer.configureForBeanDefinitionRegistry(context)

        when: 'the context is refreshed'
        context.refresh()
        applicationContext = context
        OptionalDefaultProxyConsumer consumer = context.getBean('optionalProxyConsumer', OptionalDefaultProxyConsumer)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then: 'the configured main destination is preserved and the lazy proxy is injected'
        consumer.transactionAwareDataSource == null
        consumer.lazyDataSource != null
        consumer.lazyDataSource.is(datastore.dataSource)
        consumer.lazyDataSource.connection.withCloseable { it.metaData.URL } == 'jdbc:h2:mem:initializerPreservedMain'
    }
}

class OptionalDefaultProxyConsumer {

    @Autowired(required = false)
    @Qualifier('dataSource')
    TransactionAwareDataSourceProxy transactionAwareDataSource

    @Autowired(required = false)
    @Qualifier('dataSource')
    LazyConnectionDataSourceProxy lazyDataSource
}

class EagerQualifiedSubtypeConsumer {

    @Autowired
    @Qualifier('transactionManager_books')
    ResourceTransactionManager resourceTransactionManager

    @Autowired
    @Qualifier('transactionManager_books')
    GrailsHibernateTransactionManager grailsTransactionManager

    @Autowired
    @Qualifier('sessionFactory_books')
    SessionFactoryImplementor sessionFactoryImplementor

    @Autowired
    @Qualifier('dataSource')
    TransactionAwareDataSourceProxy defaultDataSource
}
@Entity
class Person {
    Long id
    Long version
    String name

    static constraints = {
        name blank:false
    }
}

@Entity
class Book {
    Long id
    Long version
    String name

    static mapping = {
        datasources( ['books', 'moreBooks'] )
    }
    static constraints = {
        name blank:false
    }
}

@Entity
class Author {
    Long id
    Long version
    String name

    static mapping = {
        datasource 'ALL'
    }
    static constraints = {
        name blank:false
    }
}
