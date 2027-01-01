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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.support.GenericApplicationContext

import grails.config.Config
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.mapping.mongo.MongoDatastore
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * Drives {@link MongodbGrailsPlugin#beanRegistrar()} through the adapter Spring applies a
 * {@link BeanRegistrar} with, against a context that does not allow a bean to be defined twice, so a
 * name the plugin registered twice, or over a bean registered before it, fails the registration.
 */
class MongodbGrailsPluginSpec extends Specification {

    GrailsApplication grailsApplication = Stub(GrailsApplication) {
        getConfig() >> Stub(Config)
        getArtefacts(_) >> ([] as GrailsClass[])
        getClassLoader() >> getClass().classLoader
    }

    @AutoCleanup
    GenericApplicationContext applicationContext = new GenericApplicationContext()

    MongodbGrailsPlugin plugin = new MongodbGrailsPlugin(
            grailsApplication: grailsApplication,
            applicationContext: applicationContext
    )

    void setup() {
        applicationContext.allowBeanDefinitionOverriding = false
    }

    void "exposes the expected Grails plugin descriptor metadata"() {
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

    void "beanRegistrar registers the MongoDB datastore beans once"() {
        given:
        withPlugins()

        when:
        register()

        then:
        ['mongoDatastore', 'mongoMappingContext', 'mongoTransactionManager', 'mongo', 'mongoConnectionSourceFactory',
         'mongoAutoTimestampEventListener', 'mongoAutoTimestampEventListenerFactory', 'mongoPersistenceInterceptor', 'mongoPersistenceContextInterceptorAggregator',
         'grailsDatastoreEventPublisher'].every { applicationContext.containsBeanDefinition(it) }
        applicationContext.getBeanDefinition('mongoDatastore').beanClassName == MongoDatastore.name
        applicationContext.getBeanDefinition('grailsDatastoreEventPublisher').beanClassName == ConfigurableApplicationContextEventPublisher.name

        and: 'the datastore is given the factory of its auto-timestamp listeners'
        applicationContext.getBeanDefinition('mongoDatastore').constructorArgumentValues.genericArgumentValues*.value
                .any { it instanceof RuntimeBeanReference && it.beanName == 'mongoAutoTimestampEventListenerFactory' }
        applicationContext.getBeanDefinition('mongoAutoTimestampEventListenerFactory').beanClassName == DefaultAutoTimestampEventListenerFactory.name
        applicationContext.getBeanDefinition('mongoAutoTimestampEventListener').factoryBeanName == 'mongoDatastore'

        and: 'the factory-method beans keep their factory method'
        applicationContext.getBeanDefinition('mongoTransactionManager').factoryBeanName == 'mongoDatastore'
        applicationContext.getBeanDefinition('mongoTransactionManager').factoryMethodName == 'getTransactionManager'
        applicationContext.getBeanDefinition('mongo').factoryMethodName == 'getMongoClient'

        and: 'the connection source factory keeps its autowiring'
        ((AbstractBeanDefinition) applicationContext.getBeanDefinition('mongoConnectionSourceFactory')).autowireMode ==
                AutowireCapableBeanFactory.AUTOWIRE_BY_NAME
    }

    void "beanRegistrar aliases the mongo transaction manager as the default transactionManager bean"() {
        given:
        withPlugins()

        when:
        register()

        then:
        applicationContext.isAlias('transactionManager')
        applicationContext.getAliases('mongoTransactionManager').contains('transactionManager')
    }

    void "a transactionManager alias another datastore registered first is kept, with overriding #overridingState"() {
        given: 'GORM for Neo4j, without GORM for Hibernate, registered first and aliased its transaction manager'
        applicationContext.allowBeanDefinitionOverriding = overriding
        withPlugins()
        applicationContext.registerBeanDefinition('neo4jTransactionManager', new RootBeanDefinition(Object))
        applicationContext.registerAlias('neo4jTransactionManager', 'transactionManager')

        when:
        register()

        then: 'the alias still names the first datastore\'s transaction manager'
        applicationContext.getAliases('neo4jTransactionManager') as List == ['transactionManager']
        applicationContext.getAliases('mongoTransactionManager').length == 0

        and: 'the MongoDB transaction manager is registered all the same'
        applicationContext.getBeanDefinition('mongoTransactionManager').factoryBeanName == 'mongoDatastore'

        where:
        overriding << [true, false]
        overridingState = overriding ? 'allowed' : 'not allowed'
    }

    void "beanRegistrar aliases the mongo mapping context as the default grailsDomainClassMappingContext bean"() {
        given: 'no GORM for Hibernate, so MongoDB is the primary datastore'
        withPlugins()

        when:
        register()

        then:
        applicationContext.isAlias('grailsDomainClassMappingContext')
        applicationContext.getAliases('mongoMappingContext') as List == ['grailsDomainClassMappingContext']
    }

    void "with GORM for Hibernate the mongo mapping context is not aliased as the default one"() {
        given: 'GORM for Hibernate, whose mapping context is the default one, though it has not registered it yet'
        withPlugins('hibernate')

        when:
        register()

        then:
        !applicationContext.containsBean('grailsDomainClassMappingContext')
        applicationContext.getAliases('mongoMappingContext').length == 0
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

        and: 'the MongoDB beans are registered all the same'
        applicationContext.containsBeanDefinition('mongoDatastore')
        applicationContext.containsBeanDefinition('mongoTransactionManager')
        applicationContext.getAliases('mongoTransactionManager').length == 0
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
        applicationContext.containsBeanDefinition('mongoDatastore') || beanName == 'mongoDatastore'

        where:
        beanName << ['mongoDatastore', 'mongoTransactionManager', 'mongo', 'grailsDatastoreEventPublisher',
                     'grailsDomainClassMappingContext', 'mongoAutoTimestampEventListenerFactory']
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
