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
import grails.spring.BeanBuilder
import org.grails.datastore.gorm.events.GormApplicationEventMulticaster
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.engine.event.PostLoadEvent
import org.grails.datastore.mapping.engine.event.PreLoadEvent
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.dialect.H2Dialect
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.SimpleApplicationEventMulticaster
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.ResolvableType
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.web.context.request.WebRequest
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Created by graemerocher on 29/01/14.
 */
class HibernateDatastoreSpringInitializerSpec extends Specification{

    @AutoCleanup
    ConfigurableApplicationContext applicationContext

    void "the application context gets the multicaster that lets GORM skip load events nothing receives"() {
        when:
        applicationContext = (ConfigurableApplicationContext) new HibernateDatastoreSpringInitializer(
                ['dataSource.url': 'jdbc:h2:mem:multicaster;LOCK_TIMEOUT=10000'], Person).configure()

        then:
        applicationContext.getBean('applicationEventMulticaster') instanceof GormApplicationEventMulticaster
    }

    void "an application event multicaster the application defines is kept"() {
        given:
        def context = new GenericApplicationContext()
        context.registerBeanDefinition('applicationEventMulticaster', new RootBeanDefinition(SimpleApplicationEventMulticaster))

        when:
        new HibernateDatastoreSpringInitializer(['dataSource.url': 'jdbc:h2:mem:ownMulticaster;LOCK_TIMEOUT=10000'], Person)
                .configureForBeanDefinitionRegistry(context)
        context.refresh()
        applicationContext = context

        then:
        context.getBean('applicationEventMulticaster').getClass() == SimpleApplicationEventMulticaster
    }

    void "the multicaster a configuration class defines as #configuration.simpleName is kept when bean definitions cannot be overridden"() {
        given: "a context that reads its configuration classes only after GORM registered its bean definitions"
        def context = new AnnotationConfigApplicationContext()
        applicationContext = context
        context.allowBeanDefinitionOverriding = false
        context.register(configuration)

        when:
        new HibernateDatastoreSpringInitializer(['dataSource.url': 'jdbc:h2:mem:configurationMulticaster;LOCK_TIMEOUT=10000'], Person)
                .configureForBeanDefinitionRegistry(context)
        context.refresh()

        then:
        context.getBean('applicationEventMulticaster').getClass() == CustomMulticaster
        context.getBeansOfType(GormApplicationEventMulticaster).isEmpty()
        context.getBean('hibernateDatastore', HibernateDatastore)

        and: "it is the one the context publishes its events through"
        context.getBean('applicationEventMulticaster', CustomMulticaster).multicast

        where:
        configuration << [NamedMulticaster, AliasedMulticaster]
    }

    void "a multicaster defined in the same Spring DSL #position the GORM beans is kept"() {
        given: "bean definitions that are collected before any of them is registered, as those of the plugins are"
        def context = new GenericApplicationContext()
        applicationContext = context
        def gormBeans = new HibernateDatastoreSpringInitializer(
                ['dataSource.url': 'jdbc:h2:mem:pluginMulticaster;LOCK_TIMEOUT=10000'], Person).getBeanDefinitions(context)
        def pluginBeans = { applicationEventMulticaster(CustomMulticaster) }
        def beanBuilder = new BeanBuilder()

        when:
        (position == 'before' ? [pluginBeans, gormBeans] : [gormBeans, pluginBeans]).each { beanBuilder.beans(it) }
        beanBuilder.registerBeans(context)
        context.refresh()

        then:
        context.getBean('applicationEventMulticaster').getClass() == CustomMulticaster
        context.getBeansOfType(GormApplicationEventMulticaster).isEmpty()

        where:
        position << ['before', 'after']
    }

    void "the bean definitions can be created without a registry"() {
        given:
        def context = new GenericApplicationContext()
        applicationContext = context
        def beanBuilder = new BeanBuilder()

        when:
        beanBuilder.beans(new HibernateDatastoreSpringInitializer(
                ['dataSource.url': 'jdbc:h2:mem:noRegistry;LOCK_TIMEOUT=10000'], Person).getBeanDefinitions(null))
        beanBuilder.registerBeans(context)
        context.refresh()

        then:
        context.getBean('applicationEventMulticaster').getClass() == GormApplicationEventMulticaster
    }

    void "load events are published only while something in the application context receives them"() {
        given:
        def published = []
        def context = new GenericApplicationContext() {
            @Override
            void publishEvent(ApplicationEvent event) {
                published << event.getClass()
                super.publishEvent(event)
            }
        }
        applicationContext = context
        new HibernateDatastoreSpringInitializer(['dataSource.url': 'jdbc:h2:mem:gatedLoadEvents;LOCK_TIMEOUT=10000',
                                                 'hibernate.hbm2ddl.auto': 'create-drop'], Person)
                .configureForBeanDefinitionRegistry(context)
        context.refresh()
        Long id = Person.withTransaction { new Person(name: 'Fred').save(flush: true, failOnError: true).id }
        def loadEvents = {
            published.clear()
            assert Person.withNewSession { Person.get(id) }.name == 'Fred'
            published.findAll { it in [PreLoadEvent, PostLoadEvent] }
        }
        def received = []
        def listener = new ApplicationListener<PostLoadEvent>() {
            @Override
            void onApplicationEvent(PostLoadEvent event) {
                received << event.entityObject.name
            }
        }

        expect:
        loadEvents() == []

        when:
        context.addApplicationListener(listener)

        then:
        loadEvents() == [PostLoadEvent]
        received == ['Fred']

        when:
        context.removeApplicationListener(listener)

        then:
        loadEvents() == []
        received == ['Fred']
    }

    void "the multicaster of a context that is already running is not replaced"() {
        given:
        def context = new GenericApplicationContext()
        context.refresh()

        when:
        new HibernateDatastoreSpringInitializer(['dataSource.url': 'jdbc:h2:mem:runningMulticaster;LOCK_TIMEOUT=10000'], Person)
                .configureForBeanDefinitionRegistry(context)
        applicationContext = context

        then:
        !context.containsBeanDefinition('applicationEventMulticaster')
    }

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

    void "Test configureDataSources uses the customized default data source bean name consistently"() {
        given: "an initializer with a customized default data source bean name"
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([:], Person)
        datastoreInitializer.defaultDataSourceBeanName = 'primary'

        when: "data sources are configured from a resolver with only the default data source present"
        datastoreInitializer.configureDataSources(DatastoreUtils.createPropertyResolver(['dataSource.url': 'jdbc:h2:mem:customDefaultDsName;LOCK_TIMEOUT=10000']))

        then: "the default entry is recorded under the custom name, not the literal ConnectionSource.DEFAULT"
        datastoreInitializer.dataSources == ['primary'] as Set<String>
    }

    void "Test the Map/Collection<Class> constructor bootstraps GORM"() {
        given: "An initializer built from a Collection of persistent classes"
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(
                ['dataSource.url': 'jdbc:h2:mem:collectionCtor;LOCK_TIMEOUT=10000', 'hibernate.hbm2ddl.auto': 'create'],
                [Person] as Collection<Class>)

        when: "the application is configured"
        applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configure()

        then: "GORM is bootstrapped with the given entity"
        applicationContext.getBean(HibernateDatastore).mappingContext.getPersistentEntity(Person.name) != null
        Person.withNewSession { Person.count() == 0 }
    }

    void "Test configureForDataSource bootstraps GORM around a pre-existing DataSource"() {
        given: "a DataSource created ahead of time"
        def dataSource = new DriverManagerDataSource(HibernateDatastoreSpringInitializer.TEST_DB_URL, 'sa', '')
        dataSource.driverClassName = 'org.h2.Driver'
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(['hibernate.hbm2ddl.auto': 'create'], Person)

        when: "the initializer is configured around that DataSource"
        applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configureForDataSource(dataSource)

        then: "the pre-existing DataSource is registered and reused rather than a new one being built"
        applicationContext.getBean(HibernateDatastoreSpringInitializer.DEFAULT_DATA_SOURCE_NAME, DataSource).is(dataSource)
        Person.withNewSession { Person.count() == 0 }
    }

    void "Test configureForBeanDefinitionRegistry throws when the hibernateDatastore bean was not registered"() {
        given: "an initializer whose bean definitions never register hibernateDatastore"
        def datastoreInitializer = new HibernateDatastoreSpringInitializer([:], Person) {
            @Override
            Closure getBeanDefinitions(BeanDefinitionRegistry beanDefinitionRegistry) {
                { -> }
            }
        }
        def registry = new GenericApplicationContext()

        when:
        datastoreInitializer.configureForBeanDefinitionRegistry(registry)

        then:
        thrown(IllegalStateException)

        cleanup:
        registry.close()
    }

    void 'web applications open #expectedSessions sessions on an unused request with #settings'() {
        given: "a registry that signals it belongs to a web application"
        def config = ['dataSource.url': 'jdbc:h2:mem:osivEnabled;LOCK_TIMEOUT=10000'] + settings
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(config, Person)
        def registry = new GenericApplicationContext()
        registry.registerBeanDefinition('grailsControllerHelper', new RootBeanDefinition(Object))

        when:
        datastoreInitializer.configureForBeanDefinitionRegistry(registry)
        registry.refresh()
        applicationContext = registry

        then:
        registry.containsBean('openSessionInViewInterceptor')

        when:
        def statistics = registry.getBean('sessionFactory', SessionFactory).statistics
        statistics.statisticsEnabled = true
        statistics.clear()
        def interceptor = registry.getBean('openSessionInViewInterceptor')
        WebRequest request = Mock(WebRequest)
        interceptor.preHandle(request)
        interceptor.postHandle(request, null)
        interceptor.afterCompletion(request, null)

        then:
        statistics.sessionOpenCount == expectedSessions
        statistics.sessionCloseCount == expectedSessions
        statistics.connectCount == 0

        where:
        settings                       | expectedSessions
        [:]                            | 1
        ['hibernate.osiv.lazy': false] | 1
        ['hibernate.osiv.lazy': true]  | 0
    }

    void "Test the OSIV interceptor is not registered for a non-web application registry"() {
        given: "An initializer instance configured against a plain, non-web registry"
        def datastoreInitializer = new HibernateDatastoreSpringInitializer(['dataSource.url': 'jdbc:h2:mem:osivDisabled;LOCK_TIMEOUT=10000'], Person)

        when:
        applicationContext = (ConfigurableApplicationContext) datastoreInitializer.configure()

        then:
        !applicationContext.containsBean('openSessionInViewInterceptor')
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

    static class CustomMulticaster extends SimpleApplicationEventMulticaster {

        boolean multicast

        @Override
        void multicastEvent(ApplicationEvent event, ResolvableType eventType) {
            multicast = true
            super.multicastEvent(event, eventType)
        }
    }

    @Configuration
    static class NamedMulticaster {

        @Bean(name = 'applicationEventMulticaster')
        CustomMulticaster customMulticaster() {
            new CustomMulticaster()
        }
    }

    @Configuration
    static class AliasedMulticaster {

        @Bean(name = ['customMulticaster', 'applicationEventMulticaster'])
        CustomMulticaster customMulticaster() {
            new CustomMulticaster()
        }
    }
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
