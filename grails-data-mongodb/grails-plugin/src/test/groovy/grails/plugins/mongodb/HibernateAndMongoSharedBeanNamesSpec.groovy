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
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration
import org.grails.plugins.mongodb.MongoDatastoreAutoConfiguration

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins which datastore owns each name that GORM for Hibernate 5 and GORM for MongoDB both register, in an application
 * with both, with each alone as the control. The rows are those measured in applications of the released versions,
 * where GORM for Hibernate kept {@code transactionManager}, {@code grailsDatastoreEventPublisher} and
 * {@code grailsDomainClassMappingContext}, and GORM for MongoDB took {@code transactionManager} only where no GORM for
 * Hibernate was loaded; a row that differs from them says why.
 *
 * <p>GORM for Hibernate 5 is the one the Grails BOM of this module manages. The auto-configuration of GORM for
 * Hibernate 7 has the same name, and is ordered the same way; the {@code SharedBeanNamesSpec} of the example
 * application with GORM for Hibernate 7 and GORM for MongoDB, which selects the Hibernate 7 BOM, pins the rows for
 * it.</p>
 *
 * <p>The auto-configurations are imported in the order opposite to the one Spring Boot reads them in, so a row holds
 * only because Spring Boot reads the auto-configuration of GORM for MongoDB after the one of GORM for Hibernate.</p>
 */
class HibernateAndMongoSharedBeanNamesSpec extends Specification {

    static final String BOTH = 'hibernate,mongodb'
    static final String MONGO = 'mongodb'
    static final String HIBERNATE = 'hibernate'

    @Shared
    Map<String, Map<String, Object>> observations = [:]

    @Unroll
    void 'with #plugins, #key is #expected'() {
        expect:
        observed(plugins)[key] == expected

        where:
        plugins   | key                                     || expected
        BOTH      | 'plugins'                               || ['hibernate', 'mongodb']
        BOTH      | 'transactionManager.aliasOf'            || '-'
        BOTH      | 'transactionManager.owner'              || 'hibernate'
        BOTH      | 'primaryTransactionManager.owner'       || 'hibernate'
        BOTH      | 'transactionManagers'                   || ['mongoTransactionManager', 'transactionManager']
        BOTH      | 'grailsDomainClassMappingContext.aliasOf' || '-'
        BOTH      | 'grailsDomainClassMappingContext.owner' || 'hibernate'
        BOTH      | 'grailsDatastoreEventPublisher.count'   || 1
        // the Hibernate 5 datastore publishes through a publisher of its own, as it always has
        BOTH      | 'grailsDatastoreEventPublisher.heldBy'  || ['mongo']
        BOTH      | 'persistenceContextInterceptors'        || ['persistenceInterceptor']
        BOTH      | 'persistenceInterceptor.class'          || 'org.grails.datastore.gorm.support.AggregatePersistenceContextInterceptor'
        BOTH      | 'proxyHandler.class'                    || 'ProxyHandlerAdapter'
        BOTH      | 'mongo.exists'                          || true
        // the listener of GORM for Hibernate is registered as hibernateAutoTimestampEventListener, which the name still names
        BOTH      | 'autoTimestampEventListener.aliasOf'    || 'hibernateAutoTimestampEventListener'
        BOTH      | 'dataServices'                          || ['defaultTransactionService': 'hibernate', 'mongoDefaultTransactionService': 'mongo']
        BOTH      | 'openSessionInViewInterceptors'         || ['mongoOpenSessionInViewInterceptor', 'openSessionInViewInterceptor']

        MONGO     | 'plugins'                               || ['mongodb']
        MONGO     | 'transactionManager.aliasOf'            || 'mongoTransactionManager'
        MONGO     | 'transactionManager.owner'              || 'mongo'
        MONGO     | 'primaryTransactionManager.owner'       || 'mongo'
        MONGO     | 'transactionManagers'                   || ['mongoTransactionManager']
        // an alias of mongoMappingContext, where released versions left the default mapping context under the name
        MONGO     | 'grailsDomainClassMappingContext.aliasOf' || 'mongoMappingContext'
        MONGO     | 'grailsDomainClassMappingContext.owner' || 'mongo'
        MONGO     | 'grailsDatastoreEventPublisher.count'   || 1
        MONGO     | 'grailsDatastoreEventPublisher.heldBy'  || ['mongo']
        MONGO     | 'persistenceContextInterceptors'        || ['mongoPersistenceInterceptor']
        MONGO     | 'mongo.exists'                          || true
        MONGO     | 'dataServices'                          || ['defaultTransactionService': 'mongo']
        MONGO     | 'openSessionInViewInterceptors'         || ['mongoOpenSessionInViewInterceptor']

        HIBERNATE | 'plugins'                               || ['hibernate']
        HIBERNATE | 'transactionManager.aliasOf'            || '-'
        HIBERNATE | 'transactionManager.owner'              || 'hibernate'
        HIBERNATE | 'primaryTransactionManager.owner'       || 'hibernate'
        HIBERNATE | 'transactionManagers'                   || ['transactionManager']
        HIBERNATE | 'grailsDomainClassMappingContext.owner' || 'hibernate'
        HIBERNATE | 'grailsDatastoreEventPublisher.count'   || 1
        HIBERNATE | 'grailsDatastoreEventPublisher.heldBy'  || []
        HIBERNATE | 'persistenceContextInterceptors'        || ['persistenceInterceptor']
        HIBERNATE | 'persistenceInterceptor.class'          || 'org.grails.plugin.hibernate.support.AggregatePersistenceContextInterceptor'
        HIBERNATE | 'mongo.exists'                          || false
        HIBERNATE | 'dataServices'                          || ['defaultTransactionService': 'hibernate']
        HIBERNATE | 'openSessionInViewInterceptors'         || ['openSessionInViewInterceptor']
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
        if (plugins.contains(MONGO)) {
            pluginClasses << MongodbGrailsPlugin
        }
        Map<String, Object> settings = MongoPluginContexts.databaseSettings("sharedBeanNames${plugins.hashCode().abs()}") + [
                'dataSource.url'        : "jdbc:h2:mem:sharedBeanNames${plugins.hashCode().abs()};LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1".toString(),
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop'
        ]
        ConfigurableApplicationContext context = MongoPluginContexts.start(pluginClasses, SharedBeanNamesApplication, settings, false, true)
        try {
            SharedBeanNamesObservation.of(context)
        }
        finally {
            MongoPluginContexts.close(context)
        }
    }
}

/** Reads which datastore owns each shared name, as the probe run in the example applications of released versions read it. */
class SharedBeanNamesObservation {

    static Map<String, Object> of(ConfigurableApplicationContext context) {
        DefaultListableBeanFactory factory = (DefaultListableBeanFactory) context.beanFactory
        Map<String, Object> datastores = [:]
        [hibernate: HibernateDatastore, mongo: MongoDatastore].each { String key, Class type ->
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
        observed['mongo.exists'] = context.containsBean('mongo')
        observed['autoTimestampEventListener.aliasOf'] = context.containsBean('autoTimestampEventListener') ? aliasOf(factory, 'autoTimestampEventListener') : '-'
        observed.dataServices = ['defaultTransactionService', 'mongoDefaultTransactionService'].findAll { context.containsBean(it) }.collectEntries { String name ->
            [(name): ownerOfService(datastores, context.getBean(name))]
        }
        observed.openSessionInViewInterceptors = ['openSessionInViewInterceptor', 'mongoOpenSessionInViewInterceptor'].findAll { context.containsBean(it) }.sort()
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
 * Imports the auto-configurations of GORM for MongoDB and GORM for Hibernate, in the order opposite to the one Spring
 * Boot reads them in.
 */
@ImportAutoConfiguration([MongoDatastoreAutoConfiguration, HibernateDatastoreAutoConfiguration])
class SharedBeanNamesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [SharedBeanNamesBook]
    }
}

@Entity
class SharedBeanNamesBook {
    String title
}
