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

import org.hibernate.SessionFactory

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.core.env.MapPropertySource
import org.springframework.transaction.PlatformTransactionManager

import grails.plugins.ConditionalOnGrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration
import org.grails.plugin.hibernate.support.GrailsOpenSessionInViewInterceptor

import spock.lang.Specification
import spock.lang.Unroll

/**
 * The auto-configuration that registers the beans of the Hibernate plugin: Spring Boot finds it, it is read only while
 * the plugin is loaded and after the configuration classes of the application, and the open-session-in-view
 * interceptor it registers opens its sessions as the configuration says.
 */
class HibernateDatastoreAutoConfigurationSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        HibernatePluginContexts.close(context)
    }

    void 'Spring Boot imports the auto-configuration in an application that has the plugin on its class path'() {
        expect:
        ImportCandidates.load(AutoConfiguration, getClass().classLoader).candidates.contains(HibernateDatastoreAutoConfiguration.name)
    }

    void 'an application that excludes the plugin has none of its beans'() {
        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], AutoConfigurationApplication,
                HibernatePluginContexts.dataSourceSettings('autoConfigurationExcluded', true) + ['grails.plugin.excludes': 'hibernate'], false)

        then: 'the plugin is not loaded'
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == []

        and: 'neither its auto-configuration nor its beanRegistrar() registered anything'
        !context.containsBean(HibernateDatastoreAutoConfiguration.name)
        context.getBeanNamesForType(HibernateDatastore).length == 0
        !context.containsBean('transactionManager')
        !context.containsBean('dataSource')
        !context.containsBean('dataSource_books')
        !context.containsBean(HibernateGrailsPlugin.CONNECTION_SOURCES_REGISTRAR_BEAN_NAME)
    }

    void 'a Spring Boot application that is not a Grails application does not read the auto-configuration'() {
        given:
        AnnotationConfigApplicationContext applicationContext = new AnnotationConfigApplicationContext()
        applicationContext.environment.propertySources.addFirst(new MapPropertySource('autoConfigurationSpringBoot',
                HibernatePluginContexts.dataSourceSettings('autoConfigurationSpringBoot', false)))
        applicationContext.register(HibernatePluginAutoConfigurations)
        context = applicationContext

        when:
        applicationContext.refresh()

        then:
        !context.containsBean(HibernateDatastoreAutoConfiguration.name)
        context.getBeanNamesForType(HibernateDatastore).length == 0
    }

    void 'a configuration class of the application sees that the plugin is loaded, and not the beans its auto-configuration registers'() {
        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], ConditionalApplication,
                HibernatePluginContexts.dataSourceSettings('autoConfigurationConditional', false), false)

        then: 'the auto-configuration is read after the configuration classes of the application'
        context.containsBean('sessionFactory')
        !context.containsBean(ConditionalApplication.ON_SESSION_FACTORY)

        and: 'the plugin is loaded before they are read'
        context.containsBean(ConditionalApplication.ON_HIBERNATE_PLUGIN)
    }

    void 'a context assembled by hand from the application class registers the beans of GORM'() {
        when: 'the context is started without SpringApplication, the plugin lifecycle initializer not applied'
        context = HibernatePluginContexts.startByHand([HibernateGrailsPlugin], AutoConfigurationApplication,
                HibernatePluginContexts.dataSourceSettings('autoConfigurationByHand', false), false)

        then: 'the plugin was loaded when Spring Boot read the auto-configuration'
        ConditionEvaluationReport.get(context.beanFactory)
                .conditionAndOutcomesBySource[HibernateDatastoreAutoConfiguration.name]*.outcome*.match == [true]

        and: 'the beans of GORM are registered'
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)
        context.getBean('sessionFactory', SessionFactory).is(datastore.sessionFactory)
        context.getBean('transactionManager', PlatformTransactionManager).is(datastore.transactionManager)
    }

    @Unroll
    void 'with hibernate.osiv.enabled #enabled a web application has the open-session-in-view interceptor of the datastore: #expected'() {
        given:
        Map<String, Object> settings = HibernatePluginContexts.dataSourceSettings("autoConfigurationOsiv${enabled}", false)
        if (enabled != null) {
            settings.put('hibernate.osiv.enabled', enabled)
        }

        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], AutoConfigurationApplication, settings, false, true)

        then:
        context.containsBean('openSessionInViewInterceptor') == expected
        !expected || context.getBean('openSessionInViewInterceptor', GrailsOpenSessionInViewInterceptor).sessionFactory.is(
                context.getBean(HibernateDatastore).sessionFactory)

        where:
        enabled || expected
        null    || true
        true    || true
        false   || false
    }
}

class AutoConfigurationApplication extends PluginSpecApplication {
}

class ConditionalApplication extends PluginSpecApplication {

    static final String ON_SESSION_FACTORY = 'onSessionFactory'
    static final String ON_HIBERNATE_PLUGIN = 'onHibernatePlugin'

    @Bean(ON_SESSION_FACTORY)
    @ConditionalOnBean(name = 'sessionFactory')
    String onSessionFactory() {
        ON_SESSION_FACTORY
    }

    @Bean(ON_HIBERNATE_PLUGIN)
    @ConditionalOnGrailsPlugin('hibernate')
    String onHibernatePlugin() {
        ON_HIBERNATE_PLUGIN
    }
}
