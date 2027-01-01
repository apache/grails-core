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
import org.hibernate.SessionFactory
import org.springframework.beans.factory.FactoryBean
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

    def "looking up beans by type does not create the datastore to learn what the registered beans are"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        boolean created = false
        registry.registerBeanDefinition('hibernateDatastore', new RootBeanDefinition(Object, {
            created = true
            new Object()
        }))
        new HibernateDatastoreConnectionSourcesRegistrar([Settings.SETTING_DATASOURCE, 'readOnly'])
                .postProcessBeanDefinitionRegistry(registry)

        when: 'a type is looked up that none of them has, as it is while the datastore is being created'
        String[] names = registry.getBeanNamesForType(CharSequence)

        then:
        names.length == 0
        !created

        and: 'their own types are known as well, including without eager initialisation'
        registry.getBeanNamesForType(DataSource) as Set == ['dataSource', 'dataSource_readOnly'] as Set
        registry.getBeanNamesForType(SessionFactory) as List == ['sessionFactory_readOnly']
        registry.getBeanNamesForType(PlatformTransactionManager) as List == ['transactionManager_readOnly']
        registry.getBeanNamesForType(PlatformTransactionManager, true, false) as List == ['transactionManager_readOnly']
        registry.getBeanDefinition('dataSource').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
        registry.getBeanDefinition('dataSource_readOnly').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == DataSource
        registry.getBeanDefinition('sessionFactory_readOnly').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == SessionFactory
        registry.getBeanDefinition('transactionManager_readOnly').getAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE) == PlatformTransactionManager
        !created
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
}
