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
package org.grails.datastore.gorm.neo4j

import grails.config.Config
import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.config.PropertySourcesConfig
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.neo4j.config.Settings
import org.grails.datastore.mapping.core.Datastore
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.support.GenericApplicationContext
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * Drives {@link Neo4jGrailsPlugin#beanRegistrar()} through the adapter Spring applies a
 * {@link BeanRegistrar} with, against a context that does not allow a bean to be defined twice, so a
 * name the plugin registered twice, or over a bean registered before it, fails the registration.
 */
class Neo4jGrailsPluginSpec extends Specification {

    GrailsApplication grailsApplication = Stub(GrailsApplication) {
        getConfig() >> Stub(Config)
        getArtefacts(_) >> ([] as GrailsClass[])
        getClassLoader() >> getClass().classLoader
    }

    @AutoCleanup
    GenericApplicationContext applicationContext = new GenericApplicationContext()

    Neo4jGrailsPlugin plugin = new Neo4jGrailsPlugin(
            grailsApplication: grailsApplication,
            applicationContext: applicationContext
    )

    void setup() {
        applicationContext.allowBeanDefinitionOverriding = false
    }

    void "beanRegistrar registers the Neo4j datastore beans once"() {
        given:
        withPlugins()

        when:
        register()

        then:
        ['neo4jDatastore', 'neo4jMappingContext', 'neo4jTransactionManager', 'neo4jDriver', 'neo4jConnectionSourceFactory',
         'neo4jAutoTimestampEventListener', 'neo4jAutoTimestampEventListenerFactory', 'neo4jPersistenceInterceptor', 'neo4jPersistenceContextInterceptorAggregator',
         'grailsDatastoreEventPublisher'].every { applicationContext.containsBeanDefinition(it) }
        applicationContext.getBeanDefinition('neo4jDatastore').beanClassName == Neo4jDatastore.name
        applicationContext.getBeanDefinition('grailsDatastoreEventPublisher').beanClassName == ConfigurableApplicationContextEventPublisher.name

        and: 'the datastore is given the factory of its auto-timestamp listeners'
        applicationContext.getBeanDefinition('neo4jDatastore').constructorArgumentValues.genericArgumentValues*.value
                .any { it instanceof RuntimeBeanReference && it.beanName == 'neo4jAutoTimestampEventListenerFactory' }
        applicationContext.getBeanDefinition('neo4jAutoTimestampEventListenerFactory').beanClassName == DefaultAutoTimestampEventListenerFactory.name
        applicationContext.getBeanDefinition('neo4jAutoTimestampEventListener').factoryBeanName == 'neo4jDatastore'

        and: 'the factory-method beans keep their factory method'
        applicationContext.getBeanDefinition('neo4jTransactionManager').factoryBeanName == 'neo4jDatastore'
        applicationContext.getBeanDefinition('neo4jTransactionManager').factoryMethodName == 'getTransactionManager'
        applicationContext.getBeanDefinition('neo4jDriver').factoryMethodName == 'getBoltDriver'

        and: 'the connection source factory keeps its autowiring'
        ((AbstractBeanDefinition) applicationContext.getBeanDefinition('neo4jConnectionSourceFactory')).autowireMode ==
                AutowireCapableBeanFactory.AUTOWIRE_BY_NAME

        and: 'the default names are aliases of the Neo4j beans'
        applicationContext.getAliases('neo4jMappingContext') as List == ['grailsDomainClassMappingContext']
        applicationContext.getAliases('neo4jTransactionManager') as List == ['transactionManager']
    }

    void "with GORM for Hibernate the beans it registered first are kept and none of them is aliased"() {
        given: 'the beans GORM for Hibernate, which loads first, registers under the names they share'
        withPlugins('hibernate')
        def hibernateBeans = ['transactionManager', 'grailsDatastoreEventPublisher', 'grailsDomainClassMappingContext']
        Map<String, RootBeanDefinition> registered = hibernateBeans.collectEntries { [(it): new RootBeanDefinition(Object)] }
        registered.each { String name, RootBeanDefinition definition -> applicationContext.registerBeanDefinition(name, definition) }

        when:
        register()

        then: 'each name is still the bean registered first'
        hibernateBeans.every { applicationContext.getBeanDefinition(it).is(registered[it]) }
        hibernateBeans.every { !applicationContext.isAlias(it) }

        and: 'the Neo4j beans are registered all the same'
        applicationContext.containsBeanDefinition('neo4jDatastore')
        applicationContext.getAliases('neo4jTransactionManager').length == 0
        applicationContext.getAliases('neo4jMappingContext').length == 0
    }

    void "a #beanName bean registered before the plugin's, as a doWithSpring bean is, is kept"() {
        given:
        withPlugins()
        def provided = new RootBeanDefinition(Object)
        applicationContext.registerBeanDefinition(beanName, provided)

        when:
        register()

        then:
        applicationContext.getBeanDefinition(beanName).is(provided)
        !applicationContext.isAlias(beanName)

        where:
        beanName << ['neo4jDatastore', 'neo4jTransactionManager', 'grailsDatastoreEventPublisher', 'grailsDomainClassMappingContext']
    }

    void "a transactionManager alias another datastore registered first is kept, with overriding #overridingState"() {
        given: 'GORM for MongoDB, without GORM for Hibernate, registered first and aliased its transaction manager'
        applicationContext.allowBeanDefinitionOverriding = overriding
        withPlugins()
        applicationContext.registerBeanDefinition('mongoTransactionManager', new RootBeanDefinition(Object))
        applicationContext.registerAlias('mongoTransactionManager', 'transactionManager')

        when:
        register()

        then: 'the alias still names the first datastore\'s transaction manager'
        applicationContext.getAliases('mongoTransactionManager') as List == ['transactionManager']
        applicationContext.getAliases('neo4jTransactionManager').length == 0

        and: 'the Neo4j transaction manager is registered all the same'
        applicationContext.getBeanDefinition('neo4jTransactionManager').factoryBeanName == 'neo4jDatastore'

        where:
        overriding << [true, false]
        overridingState = overriding ? 'allowed' : 'not allowed'
    }

    void "the beans the plugin registers start an embedded Neo4j datastore"() {
        given: 'an application with a domain class and an embedded database'
        def application = new DefaultGrailsApplication([Neo4jPluginSpecBook] as Class[], getClass().classLoader)
        application.initialise()
        application.config = new PropertySourcesConfig([(Settings.SETTING_NEO4J_TYPE): Settings.DATABASE_TYPE_EMBEDDED] as Map<String, Object>)
        plugin.grailsApplication = application
        withPlugins()

        when:
        register()
        applicationContext.refresh()

        then:
        applicationContext.getBean('grailsDomainClassMappingContext').is(applicationContext.getBean(Neo4jMappingContext))
        applicationContext.getBean('transactionManager', PlatformTransactionManager).is(applicationContext.getBean(Neo4jDatastore).transactionManager)
        Neo4jPluginSpecBook.withNewSession { Neo4jPluginSpecBook.count() } == 0
    }

    void "a factory registered before the plugin creates the listener of the datastore, which starts without circular references"() {
        given: 'an application with a domain class and an embedded database, whose context does not allow circular references'
        applicationContext.allowCircularReferences = false
        def application = new DefaultGrailsApplication([Neo4jPluginSpecBook] as Class[], getClass().classLoader)
        application.initialise()
        application.config = new PropertySourcesConfig([(Settings.SETTING_NEO4J_TYPE): Settings.DATABASE_TYPE_EMBEDDED] as Map<String, Object>)
        plugin.grailsApplication = application
        withPlugins()

        and: 'the factory of the application, registered as a doWithSpring bean is'
        applicationContext.registerBeanDefinition('neo4jAutoTimestampEventListenerFactory', new RootBeanDefinition(RecordingNeo4jListenerFactory))

        when:
        register()
        applicationContext.refresh()
        Neo4jDatastore datastore = applicationContext.getBean(Neo4jDatastore)

        then:
        applicationContext.getBean('neo4jAutoTimestampEventListenerFactory', RecordingNeo4jListenerFactory).datastores == [datastore]
        applicationContext.getBean('neo4jAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        Neo4jPluginSpecBook.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
    }

    private void withPlugins(String... names) {
        plugin.pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> (names.collect { String name -> Stub(GrailsPlugin) { getName() >> name } } as GrailsPlugin[])
        }
    }

    private void register() {
        BeanRegistrar registrar = plugin.beanRegistrar()
        new BeanRegistryAdapter(applicationContext, applicationContext.beanFactory, applicationContext.environment, registrar.getClass())
                .register(registrar)
    }
}

class RecordingNeo4jListenerFactory implements AutoTimestampEventListenerFactory {

    final List<Datastore> datastores = []

    @Override
    AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
        datastores << datastore
        new AutoTimestampEventListener(datastore)
    }
}

@Entity
class Neo4jPluginSpecBook {
    String title
}
