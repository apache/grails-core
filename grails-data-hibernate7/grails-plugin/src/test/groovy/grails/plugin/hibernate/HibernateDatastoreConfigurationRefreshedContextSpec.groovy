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

import java.util.concurrent.atomic.AtomicInteger

import org.hibernate.SessionFactory
import org.hibernate.dialect.H2Dialect

import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.type.AnnotationMetadata
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.web.context.support.GenericWebApplicationContext

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration
import org.grails.plugin.hibernate.HibernateDatastoreSetup

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

/**
 * {@link HibernateDatastoreConfiguration} read into a context that has already been started, as a unit test that
 * brings up GORM for Hibernate in the context another test support started would read it: registered with a
 * {@link HibernateDatastoreSetup} singleton, and read by a configuration class post-processor of its own.
 *
 * <p>Only the new configuration is read, the configuration classes the context read when it started are not read
 * again, its conditions see the beans the context already has, and nothing is defined twice, so it works in a context
 * that does not allow a bean definition to be replaced.</p>
 */
class HibernateDatastoreConfigurationRefreshedContextSpec extends Specification {

    @AutoCleanup
    GenericApplicationContext context

    void cleanup() {
        HibernatePluginContexts.reset()
    }

    @Unroll
    void 'read into a started #kind context that does not allow overriding, the configuration adds the datastore beans it does not have'() {
        given: 'a started context whose configuration class declares a transactionManager and imports a registrar that counts its runs'
        context = web ? new GenericWebApplicationContext() : new GenericApplicationContext()
        context.allowBeanDefinitionOverriding = false
        new AnnotatedBeanDefinitionReader(context).register(StartedContextConfiguration)
        context.refresh()
        def existingTransactionManager = context.getBean('transactionManager')
        int runsBefore = CountingRegistrar.RUNS.get()

        when: 'the configuration is read into it with a setup'
        context.beanFactory.registerSingleton(HibernateDatastoreSetup.BEAN_NAME, new HibernateDatastoreSetup(
                DatastoreUtils.createPropertyResolver([
                        'dataSource.url'        : "jdbc:h2:mem:refreshed${kind};LOCK_TIMEOUT=10000".toString(),
                        'dataSource.dialect'    : H2Dialect.name,
                        'hibernate.hbm2ddl.auto': 'create-drop',
                        'dataSources.books.url' : "jdbc:h2:mem:refreshed${kind}Books;LOCK_TIMEOUT=10000".toString()
                ]), [RefreshedBook]))
        readConfiguration(context)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then: 'the configuration classes read when the context started are not read again'
        CountingRegistrar.RUNS.get() == runsBefore

        and: 'the transactionManager the context had is kept, and the rest is the datastore\'s'
        context.getBean('transactionManager').is(existingTransactionManager)
        !context.getBean('transactionManager').is(datastore.transactionManager)
        context.getBean('sessionFactory', SessionFactory).is(datastore.sessionFactory)
        context.getBean('sessionFactory_books', SessionFactory).is(datastore.getDatastoreForConnection('books').sessionFactory)
        context.getBean('transactionManager_books', PlatformTransactionManager).is(datastore.getDatastoreForConnection('books').transactionManager)
        datastore.mappingContext.getPersistentEntity(RefreshedBook.name) != null

        and: 'the setup registered for the datastore is the one it is built from'
        !context.containsBeanDefinition(HibernateDatastoreSetup.BEAN_NAME)

        and: 'the open-session-in-view interceptor is registered in a web application context only'
        context.containsBean('openSessionInViewInterceptor') == web

        where:
        kind    | web
        'plain' | false
        'web'   | true
    }

    private static void readConfiguration(GenericApplicationContext context) {
        context.registerBean(HibernateDatastoreConfiguration)
        ConfigurationClassPostProcessor postProcessor = new ConfigurationClassPostProcessor()
        postProcessor.environment = context.environment
        postProcessor.resourceLoader = context
        postProcessor.beanClassLoader = HibernateDatastoreConfigurationRefreshedContextSpec.classLoader
        postProcessor.postProcessBeanDefinitionRegistry((DefaultListableBeanFactory) context.beanFactory)
    }
}

@Configuration(proxyBeanMethods = false)
@Import(CountingRegistrar)
class StartedContextConfiguration {

    @Bean
    PlatformTransactionManager transactionManager() {
        new RouteTransactionManager('the started context')
    }
}

class CountingRegistrar implements ImportBeanDefinitionRegistrar {

    static final AtomicInteger RUNS = new AtomicInteger()

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        RUNS.incrementAndGet()
    }
}

@Entity
class RefreshedBook {

    String title
}
