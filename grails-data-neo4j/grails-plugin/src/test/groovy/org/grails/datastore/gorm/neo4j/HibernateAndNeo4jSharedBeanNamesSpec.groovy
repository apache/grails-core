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

import org.hibernate.dialect.H2Dialect

import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.transaction.PlatformTransactionManager

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.persistence.support.PersistenceContextInterceptor
import grails.plugin.hibernate.HibernateGrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
import org.grails.datastore.gorm.services.DefaultTransactionService
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins which datastore owns each name that GORM for Hibernate 5 and GORM for Neo4j both register, in an application
 * with both, with each alone as the control. The rows are those measured in applications of the released versions,
 * where GORM for Hibernate kept {@code transactionManager}, {@code grailsDatastoreEventPublisher} and
 * {@code grailsDomainClassMappingContext}, and GORM for Neo4j took {@code transactionManager} only where no GORM for
 * Hibernate was loaded; a row that differs from them says why.
 *
 * <p>GORM for Hibernate 5 is the one the Grails BOM of this module manages. The auto-configuration of GORM for
 * Hibernate 7 has the same name, and is ordered the same way; no Grails BOM manages both GORM for Hibernate 7 and the
 * Neo4j driver and harness GORM for Neo4j needs, so no project of this build has both.</p>
 *
 * <p>The auto-configurations are imported in the order opposite to the one Spring Boot reads them in, so a row holds
 * only because Spring Boot reads the auto-configuration of GORM for Neo4j after the one of GORM for Hibernate.</p>
 */
class HibernateAndNeo4jSharedBeanNamesSpec extends Specification {

    static final String BOTH = 'hibernate,neo4j'
    static final String NEO4J = 'neo4j'
    static final String HIBERNATE = 'hibernate'

    @Shared
    Map<String, Map<String, Object>> observations = [:]

    @Unroll
    void 'with #plugins, #key is #expected'() {
        expect:
        observed(plugins)[key] == expected

        where:
        plugins   | key                                       || expected
        BOTH      | 'plugins'                                 || ['hibernate', 'neo4j']
        BOTH      | 'transactionManager.aliasOf'              || '-'
        BOTH      | 'transactionManager.owner'                || 'hibernate'
        BOTH      | 'primaryTransactionManager.owner'         || 'hibernate'
        BOTH      | 'transactionManagers'                     || ['neo4jTransactionManager', 'transactionManager']
        BOTH      | 'grailsDomainClassMappingContext.aliasOf' || '-'
        BOTH      | 'grailsDomainClassMappingContext.owner'   || 'hibernate'
        BOTH      | 'grailsDatastoreEventPublisher.count'     || 1
        // the Hibernate 5 datastore publishes through a publisher of its own, as it always has
        BOTH      | 'grailsDatastoreEventPublisher.heldBy'    || ['neo4j']
        BOTH      | 'persistenceContextInterceptors'          || ['persistenceInterceptor']
        BOTH      | 'persistenceInterceptor.class'            || 'org.grails.datastore.gorm.support.AggregatePersistenceContextInterceptor'
        BOTH      | 'proxyHandler.class'                      || 'ProxyHandlerAdapter'
        BOTH      | 'neo4jDriver.exists'                      || true
        // the listener of GORM for Hibernate is registered as hibernateAutoTimestampEventListener, which the name still names
        BOTH      | 'autoTimestampEventListener.aliasOf'      || 'hibernateAutoTimestampEventListener'
        BOTH      | 'dataServices'                            || ['defaultTransactionService': 'hibernate', 'neo4jDefaultTransactionService': 'neo4j']
        BOTH      | 'openSessionInViewInterceptors'           || ['neo4jOpenSessionInViewInterceptor', 'openSessionInViewInterceptor']

        NEO4J     | 'plugins'                                 || ['neo4j']
        NEO4J     | 'transactionManager.aliasOf'              || 'neo4jTransactionManager'
        NEO4J     | 'transactionManager.owner'                || 'neo4j'
        NEO4J     | 'primaryTransactionManager.owner'         || 'neo4j'
        NEO4J     | 'transactionManagers'                     || ['neo4jTransactionManager']
        // an alias of neo4jMappingContext, where released versions left the default mapping context under the name
        NEO4J     | 'grailsDomainClassMappingContext.aliasOf' || 'neo4jMappingContext'
        NEO4J     | 'grailsDomainClassMappingContext.owner'   || 'neo4j'
        NEO4J     | 'grailsDatastoreEventPublisher.count'     || 1
        NEO4J     | 'grailsDatastoreEventPublisher.heldBy'    || ['neo4j']
        NEO4J     | 'persistenceContextInterceptors'          || ['neo4jPersistenceInterceptor']
        NEO4J     | 'neo4jDriver.exists'                      || true
        NEO4J     | 'dataServices'                            || ['defaultTransactionService': 'neo4j']
        NEO4J     | 'openSessionInViewInterceptors'           || ['neo4jOpenSessionInViewInterceptor']

        HIBERNATE | 'plugins'                                 || ['hibernate']
        HIBERNATE | 'transactionManager.aliasOf'              || '-'
        HIBERNATE | 'transactionManager.owner'                || 'hibernate'
        HIBERNATE | 'primaryTransactionManager.owner'         || 'hibernate'
        HIBERNATE | 'transactionManagers'                     || ['transactionManager']
        HIBERNATE | 'grailsDomainClassMappingContext.owner'   || 'hibernate'
        HIBERNATE | 'grailsDatastoreEventPublisher.count'     || 1
        HIBERNATE | 'grailsDatastoreEventPublisher.heldBy'    || []
        HIBERNATE | 'persistenceContextInterceptors'          || ['persistenceInterceptor']
        HIBERNATE | 'persistenceInterceptor.class'            || 'org.grails.plugin.hibernate.support.AggregatePersistenceContextInterceptor'
        HIBERNATE | 'neo4jDriver.exists'                      || false
        HIBERNATE | 'dataServices'                            || ['defaultTransactionService': 'hibernate']
        HIBERNATE | 'openSessionInViewInterceptors'           || ['openSessionInViewInterceptor']
    }

    private Map<String, Object> observed(String plugins) {
        if (!observations.containsKey(plugins)) {
            observations.put(plugins, observe(plugins))
        }
        observations.get(plugins)
    }

    private static Map<String, Object> observe(String plugins) {
        List<Class> pluginClasses = []
        if (plugins.contains(HIBERNATE)) {
            pluginClasses << HibernateGrailsPlugin
        }
        if (plugins.contains(NEO4J)) {
            pluginClasses << Neo4jGrailsPlugin
        }
        Map<String, Object> settings = Neo4jPluginContexts.embeddedSettings() + [
                'dataSource.url'        : "jdbc:h2:mem:sharedBeanNames${plugins.hashCode().abs()};LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1".toString(),
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop'
        ]
        ConfigurableApplicationContext context = Neo4jPluginContexts.start(pluginClasses, Neo4jSharedBeanNamesApplication, settings, false, true)
        try {
            Neo4jSharedBeanNamesObservation.of(context)
        }
        finally {
            Neo4jPluginContexts.close(context)
        }
    }
}

/** Reads which datastore owns each shared name, as the probe run in the example applications of released versions read it. */
class Neo4jSharedBeanNamesObservation {

    static Map<String, Object> of(ConfigurableApplicationContext context) {
        DefaultListableBeanFactory factory = (DefaultListableBeanFactory) context.beanFactory
        Map<String, Object> datastores = [:]
        [hibernate: HibernateDatastore, neo4j: Neo4jDatastore].each { String key, Class type ->
            String[] names = context.getBeanNamesForType(type)
            if (names) {
                datastores[key] = context.getBean(names[0])
            }
        }
        Map<String, Object> observed = [:]
        observed.plugins = context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name
        observed['transactionManager.aliasOf'] = aliasOf(factory, 'transactionManager')
        observed['transactionManager.owner'] = ownerOf(datastores, context.getBean('transactionManager'), 'transactionManager')
        observed['primaryTransactionManager.owner'] = ownerOf(datastores, context.getBean(PlatformTransactionManager), 'transactionManager')
        observed.transactionManagers = context.getBeanNamesForType(PlatformTransactionManager).sort()
        observed['grailsDomainClassMappingContext.aliasOf'] = aliasOf(factory, 'grailsDomainClassMappingContext')
        observed['grailsDomainClassMappingContext.owner'] = ownerOf(datastores, context.getBean('grailsDomainClassMappingContext'), 'mappingContext')
        observed['grailsDatastoreEventPublisher.count'] = context.getBeanNamesForType(ConfigurableApplicationEventPublisher).length
        Object publisher = context.getBean('grailsDatastoreEventPublisher')
        observed['grailsDatastoreEventPublisher.heldBy'] = datastores.findAll { String key, Object datastore ->
            datastore.applicationEventPublisher.is(publisher)
        }.keySet().sort()
        observed.persistenceContextInterceptors = context.getBeanNamesForType(PersistenceContextInterceptor).sort()
        observed['persistenceInterceptor.class'] = context.containsBean('persistenceInterceptor') ? context.getBean('persistenceInterceptor').getClass().name : '-'
        observed['proxyHandler.class'] = context.containsBean('proxyHandler') ? context.getBean('proxyHandler').getClass().simpleName : '-'
        observed['neo4jDriver.exists'] = context.containsBean('neo4jDriver')
        observed['autoTimestampEventListener.aliasOf'] = context.containsBean('autoTimestampEventListener') ? aliasOf(factory, 'autoTimestampEventListener') : '-'
        observed.dataServices = ['defaultTransactionService', 'neo4jDefaultTransactionService'].findAll { context.containsBean(it) }.collectEntries { String name ->
            [(name): ownerOfService(datastores, context.getBean(name))]
        }
        observed.openSessionInViewInterceptors = ['openSessionInViewInterceptor', 'neo4jOpenSessionInViewInterceptor'].findAll { context.containsBean(it) }.sort()
        observed
    }

    private static String aliasOf(DefaultListableBeanFactory factory, String name) {
        factory.isAlias(name) ? factory.canonicalName(name) : '-'
    }

    private static String ownerOf(Map<String, Object> datastores, Object bean, String property) {
        datastores.find { String key, Object datastore -> datastore."$property".is(bean) }?.key ?: "other:${bean.getClass().simpleName}".toString()
    }

    private static String ownerOfService(Map<String, Object> datastores, Object service) {
        datastores.find { String key, Object datastore -> datastore.getService(DefaultTransactionService).is(service) }?.key ?: 'other'
    }
}

/**
 * Imports the auto-configurations of GORM for Neo4j and GORM for Hibernate, in the order opposite to the one Spring
 * Boot reads them in.
 */
@ImportAutoConfiguration([Neo4jDatastoreAutoConfiguration, HibernateDatastoreAutoConfiguration])
class Neo4jSharedBeanNamesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [Neo4jSharedBeanNamesBook]
    }
}

@Entity
class Neo4jSharedBeanNamesBook {
    String title
}
