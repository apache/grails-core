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
package org.grails.plugin.hibernate

import javax.sql.DataSource

import groovy.transform.CompileStatic

import org.hibernate.SessionFactory

import org.springframework.beans.factory.BeanClassLoaderAware
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.EnvironmentAware
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver
import org.springframework.core.env.PropertySource
import org.springframework.core.type.AnnotationMetadata
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.util.ClassUtils

import org.grails.datastore.gorm.plugin.support.DatastoreBeanDefinitions
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.connections.ConnectionSource

/**
 * Registers the beans of {@link HibernateDatastoreConfiguration} whose names are computed: the data source bean of
 * each additional data source, its session factory and its transaction manager, and one bean per data service. It
 * also has {@code autoTimestampEventListener}, the name the listener of the default data source had before, name the
 * {@code hibernateAutoTimestampEventListener} bean.
 *
 * <p>The data source bean of an additional data source is the data source the {@code dataSourceConnectionSourceFactory}
 * bean creates for it, as the {@code HibernateDatastoreConnectionSourcesRegistrar} post-processor defines it. A data
 * source configured under {@code dataSources} as {@code dataSource} is the default one, and has no bean of its own.</p>
 *
 * <p>Each is registered only when the registry has no bean definition, singleton or alias under its name, the same
 * test a {@code @ConditionalOnMissingBean(name = ...)} of the local bean factory makes, so a bean another plugin or
 * the application registered under the name by any route that runs before the configuration is read is the one the
 * context keeps. The alias is registered under the same rule, once the configuration has registered the bean it
 * names; a bean method cannot give its bean an alias only where the name is free.</p>
 *
 * <p>The {@code dataSource} bean of the default data source is not registered here: the
 * {@code HibernateDatastoreConnectionSourcesRegistrar} post-processor registers it after the configuration classes
 * are read, so Spring Boot's JDBC auto-configurations do not see it while they decide on a data source of their
 * own.</p>
 *
 * <p>The names of the data sources are read from the {@link HibernateDatastoreSetup} singleton, when one is
 * registered; otherwise from the configuration of the {@code grailsApplication} singleton; otherwise from the
 * environment.</p>
 */
@CompileStatic
class HibernateDatastoreBeanDefinitionRegistrar implements ImportBeanDefinitionRegistrar, EnvironmentAware, BeanClassLoaderAware {

    static final String HIBERNATE_DATASTORE = 'hibernateDatastore'

    /** The listener of the default data source, which the configuration registers. */
    static final String AUTO_TIMESTAMP_EVENT_LISTENER = 'hibernateAutoTimestampEventListener'

    /** The name the listener of the default data source had before, an alias of {@link #AUTO_TIMESTAMP_EVENT_LISTENER}. */
    static final String AUTO_TIMESTAMP_EVENT_LISTENER_ALIAS = 'autoTimestampEventListener'

    private static final String GRAILS_APPLICATION_CLASS_NAME = 'grails.core.GrailsApplication'
    private static final String GRAILS_APPLICATION_BEAN_NAME = 'grailsApplication'

    private Environment environment
    private ClassLoader classLoader = HibernateDatastoreBeanDefinitionRegistrar.classLoader

    @Override
    void setEnvironment(Environment environment) {
        this.environment = environment
    }

    @Override
    void setBeanClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        Collection<String> dataSourceNames = dataSourceNames(registry)
        for (String dataSourceName in dataSourceNames) {
            if (dataSourceName == ConnectionSource.DEFAULT || dataSourceName == Settings.SETTING_DATASOURCE) {
                continue
            }
            DatastoreBeanDefinitions.registerIfMissing(registry, "${Settings.SETTING_DATASOURCE}_${dataSourceName}".toString(), DatastoreBeanDefinitions.instanceOf(DataSource,
                    "#{dataSourceConnectionSourceFactory.create('${dataSourceName}', environment).source}".toString()))
        }
        for (String dataSourceName in dataSourceNames) {
            if (dataSourceName == ConnectionSource.DEFAULT || dataSourceName == Settings.SETTING_DATASOURCE) {
                continue
            }
            DatastoreBeanDefinitions.registerIfMissing(registry, "sessionFactory_${dataSourceName}".toString(), DatastoreBeanDefinitions.instanceOf(SessionFactory,
                    "#{${HIBERNATE_DATASTORE}.getDatastoreForConnection('${dataSourceName}').sessionFactory}".toString()))
            DatastoreBeanDefinitions.registerIfMissing(registry, "transactionManager_${dataSourceName}".toString(), DatastoreBeanDefinitions.instanceOf(PlatformTransactionManager,
                    "#{${HIBERNATE_DATASTORE}.getDatastoreForConnection('${dataSourceName}').transactionManager}".toString()))
        }
        DatastoreBeanDefinitions.dataServices(classLoader, null).each { String serviceName, Class<?> serviceClass ->
            DatastoreBeanDefinitions.registerIfMissing(registry, serviceName, DatastoreBeanDefinitions.dataService(HIBERNATE_DATASTORE, serviceClass))
        }
        DatastoreBeanDefinitions.registerAliasIfMissing(registry, AUTO_TIMESTAMP_EVENT_LISTENER, AUTO_TIMESTAMP_EVENT_LISTENER_ALIAS)
    }

    /**
     * The names of the data sources, the default connection source first: those of the setup registered for the
     * datastore, else of the configuration of the Grails application, else of the environment.
     */
    protected Collection<String> dataSourceNames(BeanDefinitionRegistry registry) {
        Object setup = singleton(registry, HibernateDatastoreSetup.BEAN_NAME)
        if (setup instanceof HibernateDatastoreSetup) {
            return ((HibernateDatastoreSetup) setup).dataSourceNames
        }
        Object grailsApplication = singleton(registry, GRAILS_APPLICATION_BEAN_NAME)
        if (grailsApplication != null && ClassUtils.isPresent(GRAILS_APPLICATION_CLASS_NAME, classLoader)) {
            PropertyResolver config = GrailsApplicationConfiguration.of(grailsApplication)
            if (config != null) {
                return HibernateDatastoreSetup.dataSourceNames(config)
            }
        }
        Set<String> names = new LinkedHashSet<String>([ConnectionSource.DEFAULT])
        names.addAll(environmentDataSourceNames())
        names
    }

    /**
     * The names of the data sources the environment defines: those under {@code dataSources}, in the order of the
     * property sources, whether a property source holds them as properties of their own or as a map.
     */
    private Set<String> environmentDataSourceNames() {
        Set<String> names = new LinkedHashSet<String>()
        if (!(environment instanceof ConfigurableEnvironment)) {
            return names
        }
        String prefix = "${Settings.SETTING_DATASOURCES}.".toString()
        for (PropertySource<?> propertySource : ((ConfigurableEnvironment) environment).propertySources) {
            if (!(propertySource instanceof EnumerablePropertySource)) {
                continue
            }
            for (String name : ((EnumerablePropertySource<?>) propertySource).propertyNames) {
                if (name.startsWith(prefix)) {
                    names.addAll(HibernateDatastoreSetup.dataSourceNames([(name.substring(prefix.length())): (Object) null]))
                }
                else if (name == Settings.SETTING_DATASOURCES && propertySource.getProperty(name) instanceof Map) {
                    names.addAll(HibernateDatastoreSetup.dataSourceNames((Map<String, Object>) propertySource.getProperty(name)))
                }
            }
        }
        names
    }

    private static Object singleton(BeanDefinitionRegistry registry, String name) {
        registry instanceof SingletonBeanRegistry ? ((SingletonBeanRegistry) registry).getSingleton(name) : null
    }

    /** Reads the configuration of a Grails application; loaded only where Grails is on the class path. */
    private static class GrailsApplicationConfiguration {

        static PropertyResolver of(Object grailsApplication) {
            grailsApplication instanceof grails.core.GrailsApplication ? ((grails.core.GrailsApplication) grailsApplication).config : null
        }
    }
}
