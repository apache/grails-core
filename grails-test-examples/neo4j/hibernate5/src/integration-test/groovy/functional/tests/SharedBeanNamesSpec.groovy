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
package functional.tests

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.transaction.PlatformTransactionManager

import grails.persistence.support.PersistenceContextInterceptor
import grails.plugins.GrailsPluginManager
import grails.testing.mixin.integration.Integration
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins which datastore owns each bean name that more than one GORM datastore registers, as it was measured in this
 * application on a released version: with GORM for Hibernate loaded its beans keep {@code transactionManager},
 * {@code grailsDatastoreEventPublisher} and {@code grailsDomainClassMappingContext}, and GORM for MongoDB or GORM for
 * Neo4j takes {@code transactionManager} only where GORM for Hibernate is not loaded. A row that differs from the
 * released version says why.
 */
@Integration
class SharedBeanNamesSpec extends Specification {

    @Autowired
    ConfigurableApplicationContext applicationContext

    @Shared
    Map<String, Object> observations

    @Unroll
    void '#key is #expected'() {
        expect:
        observed()[key] == expected

        where:
        key                                       || expected
        'plugins'                                 || ['hibernate', 'neo4j']
        'transactionManager.aliasOf'              || '-'
        'transactionManager.owner'                || 'hibernate'
        'primaryTransactionManager.owner'         || 'hibernate'
        'transactionManagers'                     || ['neo4jTransactionManager', 'transactionManager']
        'grailsDomainClassMappingContext.aliasOf' || '-'
        'grailsDomainClassMappingContext.owner'   || 'hibernate'
        'grailsDatastoreEventPublisher.count'     || 1
        'grailsDatastoreEventPublisher.class'     || 'ConfigurableApplicationContextEventPublisher'
        // the Hibernate 5 datastore publishes through a publisher of its own, as it always has
        'grailsDatastoreEventPublisher.heldBy'    || ['neo4j']
        'persistenceContextInterceptors'          || ['persistenceInterceptor']
        'persistenceInterceptor.class'            || 'AggregatePersistenceContextInterceptor'
        'proxyHandler.class'                      || 'ProxyHandlerAdapter'
        'neo4jDriver.exists'                      || true
        // the listener of GORM for Hibernate is registered as hibernateAutoTimestampEventListener, which the name still names
        'autoTimestampEventListener.aliasOf'      || 'hibernateAutoTimestampEventListener'
        'openSessionInViewInterceptors'           || ['neo4jOpenSessionInViewInterceptor', 'openSessionInViewInterceptor']
    }

    private Map<String, Object> observed() {
        if (observations == null) {
            observations = observe()
        }
        observations
    }

    private Map<String, Object> observe() {
        DefaultListableBeanFactory factory = (DefaultListableBeanFactory) applicationContext.beanFactory
        Map<String, Object> datastores = [:]
        ['hibernate', 'mongo', 'neo4j'].each { String prefix ->
            if (applicationContext.containsBean("${prefix}Datastore")) {
                datastores[prefix] = applicationContext.getBean("${prefix}Datastore")
            }
        }
        Map<String, Object> observed = [:]
        observed.plugins = applicationContext.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name
                .findAll { it ==~ /hibernate\d*|mongodb|neo4j/ }
        observed['transactionManager.aliasOf'] = aliasOf(factory, 'transactionManager')
        observed['transactionManager.owner'] = ownerOf(datastores, applicationContext.getBean('transactionManager'), 'transactionManager')
        observed['primaryTransactionManager.owner'] = ownerOf(datastores, applicationContext.getBean(PlatformTransactionManager), 'transactionManager')
        observed.transactionManagers = applicationContext.getBeanNamesForType(PlatformTransactionManager).sort()
        observed['grailsDomainClassMappingContext.aliasOf'] = aliasOf(factory, 'grailsDomainClassMappingContext')
        observed['grailsDomainClassMappingContext.owner'] = ownerOf(datastores, applicationContext.getBean('grailsDomainClassMappingContext'), 'mappingContext')
        observed['grailsDatastoreEventPublisher.count'] = applicationContext.getBeanNamesForType(ConfigurableApplicationEventPublisher).length
        Object publisher = applicationContext.getBean('grailsDatastoreEventPublisher')
        observed['grailsDatastoreEventPublisher.class'] = publisher.getClass().simpleName
        observed['grailsDatastoreEventPublisher.heldBy'] = datastores.findAll { String key, Object datastore ->
            datastore.applicationEventPublisher.is(publisher)
        }.keySet().sort()
        observed.persistenceContextInterceptors = applicationContext.getBeanNamesForType(PersistenceContextInterceptor).sort()
        observed['persistenceInterceptor.class'] = applicationContext.containsBean('persistenceInterceptor') ?
                applicationContext.getBean('persistenceInterceptor').getClass().simpleName : '-'
        observed['proxyHandler.class'] = applicationContext.getBean('proxyHandler').getClass().simpleName
        observed['neo4jDriver.exists'] = applicationContext.containsBean('neo4jDriver')
        observed['autoTimestampEventListener.aliasOf'] = applicationContext.containsBean('autoTimestampEventListener') ?
                aliasOf(factory, 'autoTimestampEventListener') : '-'
        observed.openSessionInViewInterceptors = ['openSessionInViewInterceptor', 'neo4jOpenSessionInViewInterceptor'].findAll {
            applicationContext.containsBean(it)
        }.sort()
        observed
    }

    private static String aliasOf(DefaultListableBeanFactory factory, String name) {
        factory.isAlias(name) ? factory.canonicalName(name) : '-'
    }

    private static String ownerOf(Map<String, Object> datastores, Object bean, String property) {
        datastores.find { String key, Object datastore -> datastore."$property".is(bean) }?.key ?: "other:${bean.getClass().simpleName}".toString()
    }
}
