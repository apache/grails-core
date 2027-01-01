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
package org.grails.orm.hibernate.support

import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.reflect.ClassUtils
import org.hibernate.SessionFactory
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.expression.StandardBeanExpressionResolver
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.Unroll

import javax.sql.DataSource

class HibernateDatastoreConnectionSourcesRegistrarSpec extends HibernateGormDatastoreSpec {

    /**
     * What a definition says it will produce, without producing it.
     *
     * <p>These are factory beans, so the bean a definition stands for is the factory's type
     * argument rather than the factory. Naming it on the definition is what lets the type be known
     * from the definition alone -- which is what generating bean definitions as code requires, and
     * what asking the factory would have prevented, since asking it means creating it.</p>
     */
    private static Class<?> produces(def definition) {
        definition.targetType == InstanceFactoryBean ? definition.resolvableType.getGeneric(0).resolve() : null
    }

    def "test postProcessBeanDefinitionRegistry registers expected beans"() {
        given:
        def registry = new DefaultListableBeanFactory()
        def dataSourceNames = [Settings.SETTING_DATASOURCE, 'readOnly']
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar(dataSourceNames)

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then:
        // Default dataSource bean
        registry.containsBeanDefinition(Settings.SETTING_DATASOURCE)
        def defaultDs = registry.getBeanDefinition(Settings.SETTING_DATASOURCE)
        defaultDs.beanClass == InstanceFactoryBean
        produces(defaultDs) == DataSource
        defaultDs.constructorArgumentValues.genericArgumentValues[0].value == "#{dataSourceConnectionSourceFactory.create('dataSource', environment).source}"

        // Secondary dataSource bean
        registry.containsBeanDefinition("${Settings.SETTING_DATASOURCE}_readOnly")
        def readOnlyDs = registry.getBeanDefinition("${Settings.SETTING_DATASOURCE}_readOnly")
        readOnlyDs.beanClass == InstanceFactoryBean
        produces(readOnlyDs) == DataSource
        readOnlyDs.constructorArgumentValues.genericArgumentValues[0].value == "#{dataSourceConnectionSourceFactory.create('readOnly', environment).source}"

        // Secondary sessionFactory bean
        registry.containsBeanDefinition("sessionFactory_readOnly")
        def readOnlySf = registry.getBeanDefinition("sessionFactory_readOnly")
        readOnlySf.beanClass == InstanceFactoryBean
        produces(readOnlySf) == SessionFactory
        readOnlySf.constructorArgumentValues.genericArgumentValues[0].value == "#{hibernateDatastore.getDatastoreForConnection('readOnly').sessionFactory}"

        // Secondary transactionManager bean
        registry.containsBeanDefinition("transactionManager_readOnly")
        def readOnlyTm = registry.getBeanDefinition("transactionManager_readOnly")
        readOnlyTm.beanClass == InstanceFactoryBean
        produces(readOnlyTm) == PlatformTransactionManager
        readOnlyTm.constructorArgumentValues.genericArgumentValues[0].value == "#{hibernateDatastore.getDatastoreForConnection('readOnly').transactionManager}"

        // Default sessionFactory and transactionManager should NOT be registered by this registrar
        // (they are usually registered elsewhere for the default connection)
        !registry.containsBeanDefinition("sessionFactory_dataSource")
        !registry.containsBeanDefinition("transactionManager_dataSource")
    }

    void "a lookup by type learns what each bean is from its definition, without creating the factory bean to evaluate its expression"() {
        given: 'the definitions in a factory that evaluates expressions, and none of the beans the expressions name'
        def registry = new DefaultListableBeanFactory()
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        new HibernateDatastoreConnectionSourcesRegistrar([Settings.SETTING_DATASOURCE, 'readOnly']).postProcessBeanDefinitionRegistry(registry)

        expect: 'each is found by the type it produces'
        registry.getBeanNamesForType(DataSource) as Set == [Settings.SETTING_DATASOURCE, "${Settings.SETTING_DATASOURCE}_readOnly".toString()] as Set
        registry.getBeanNamesForType(SessionFactory) as List == ['sessionFactory_readOnly']
        registry.getBeanNamesForType(PlatformTransactionManager) as List == ['transactionManager_readOnly']

        and: 'no factory bean was created to ask it'
        registry.singletonCount == 0
    }

    @Unroll
    def "test postProcessBeanDefinitionRegistry keeps a #registeredAs data source bean that is already registered"() {
        given:
        def registry = new DefaultListableBeanFactory()
        def dataSource = new DriverManagerDataSource('jdbc:h2:mem:registeredDataSource')
        register(registry, dataSource)
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([ConnectionSource.DEFAULT])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then:
        registry.getBean(Settings.SETTING_DATASOURCE, DataSource).is(dataSource)

        where:
        registeredAs | register
        'definition' | { DefaultListableBeanFactory beanFactory, DataSource instance ->
            beanFactory.registerBeanDefinition(Settings.SETTING_DATASOURCE, new RootBeanDefinition(DataSource, { instance }))
        }
        'singleton'  | { DefaultListableBeanFactory beanFactory, DataSource instance ->
            beanFactory.registerSingleton(Settings.SETTING_DATASOURCE, instance)
        }
    }

    @Unroll
    void "the #beanName of an additional data source that is already registered as #registeredAs is kept"() {
        given: 'a registry that does not allow a bean to be defined twice, with the bean a plugin or the application provides'
        def registry = new DefaultListableBeanFactory()
        registry.allowBeanDefinitionOverriding = false
        def provided = new Object()
        register(registry, beanName, provided)
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([Settings.SETTING_DATASOURCE, 'readOnly'])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then: 'the name is still the provided bean'
        registry.getBean(beanName).is(provided)

        and: 'the other beans of the data source are registered all the same'
        registry.containsBeanDefinition(otherBeanName)
        registry.containsBeanDefinition("${Settings.SETTING_DATASOURCE}_readOnly")

        where:
        beanName                      | otherBeanName                 | registeredAs   | register
        'sessionFactory_readOnly'     | 'transactionManager_readOnly' | 'a definition' | DEFINITION
        'sessionFactory_readOnly'     | 'transactionManager_readOnly' | 'a singleton'  | SINGLETON
        'sessionFactory_readOnly'     | 'transactionManager_readOnly' | 'an alias'     | ALIAS
        'transactionManager_readOnly' | 'sessionFactory_readOnly'     | 'a definition' | DEFINITION
        'transactionManager_readOnly' | 'sessionFactory_readOnly'     | 'a singleton'  | SINGLETON
        'transactionManager_readOnly' | 'sessionFactory_readOnly'     | 'an alias'     | ALIAS
    }

    private static final Closure DEFINITION = { DefaultListableBeanFactory beanFactory, String name, Object instance ->
        beanFactory.registerBeanDefinition(name, new RootBeanDefinition(Object, { instance }))
    }

    private static final Closure SINGLETON = { DefaultListableBeanFactory beanFactory, String name, Object instance ->
        beanFactory.registerSingleton(name, instance)
    }

    private static final Closure ALIAS = { DefaultListableBeanFactory beanFactory, String name, Object instance ->
        beanFactory.registerBeanDefinition('providedBean', new RootBeanDefinition(Object, { instance }))
        beanFactory.registerAlias('providedBean', name)
    }

    void "inside a Grails application, which grails.util.BuildSettings marks, the registrar registers the data sources"() {
        given:
        def registry = new DefaultListableBeanFactory()
        def registrar = new HibernateDatastoreConnectionSourcesRegistrar([Settings.SETTING_DATASOURCE, 'readOnly'])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then: 'the build settings of a Grails application are on the classpath of this module'
        ClassUtils.isPresent(StandaloneGormClassLoader.BUILD_SETTINGS)

        and: 'GORM creates the data sources'
        registry.containsBeanDefinition(Settings.SETTING_DATASOURCE)
        registry.containsBeanDefinition("${Settings.SETTING_DATASOURCE}_readOnly")
        registry.containsBeanDefinition('sessionFactory_readOnly')
        registry.containsBeanDefinition('transactionManager_readOnly')
    }

    void "outside a Grails application the registrar leaves the data sources to the Spring application"() {
        given: 'GORM in a Spring application without Grails, whose classpath has no grails.util.BuildSettings'
        StandaloneGormClassLoader classLoader = new StandaloneGormClassLoader()
        def registry = classLoader.loadClass(DefaultListableBeanFactory.name).getDeclaredConstructor().newInstance()
        def registrar = classLoader.loadClass(HibernateDatastoreConnectionSourcesRegistrar.name)
                .getDeclaredConstructor(Iterable).newInstance([Settings.SETTING_DATASOURCE, 'readOnly'])

        when:
        registrar.postProcessBeanDefinitionRegistry(registry)

        then: 'the build settings are not on the classpath GORM sees'
        !classLoader.loadClass(ClassUtils.name).isPresent(StandaloneGormClassLoader.BUILD_SETTINGS)

        and: 'the data sources are the beans of the Spring application, so none is registered'
        !registry.containsBeanDefinition(Settings.SETTING_DATASOURCE)
        !registry.containsBeanDefinition("${Settings.SETTING_DATASOURCE}_readOnly")

        and: 'the session factory and transaction manager of each other connection still are'
        registry.containsBeanDefinition('sessionFactory_readOnly')
        registry.containsBeanDefinition('transactionManager_readOnly')

        cleanup:
        classLoader?.close()
    }
}
