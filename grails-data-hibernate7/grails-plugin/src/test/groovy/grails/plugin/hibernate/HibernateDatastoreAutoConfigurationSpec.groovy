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

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource

import grails.plugins.GrailsPluginManager
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration
import org.grails.plugin.hibernate.support.GrailsOpenSessionInViewInterceptor

import spock.lang.Specification
import spock.lang.Unroll

/**
 * The auto-configuration that registers the beans of the Hibernate plugin: Spring Boot finds it, it is read only while
 * the plugin is loaded, and the open-session-in-view interceptor it registers opens its sessions as the configuration
 * says.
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

    @Unroll
    void 'with hibernate.osiv.lazy #lazy the open-session-in-view interceptor opens sessions lazily: #expected'() {
        given:
        Map<String, Object> settings = HibernatePluginContexts.dataSourceSettings("autoConfigurationOsiv${lazy}", false)
        if (lazy != null) {
            settings.put('hibernate.osiv.lazy', lazy)
        }

        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], AutoConfigurationApplication, settings, false, true)

        then:
        context.getBean('openSessionInViewInterceptor', GrailsOpenSessionInViewInterceptor).@lazy == expected

        where:
        lazy  || expected
        null  || false
        false || false
        true  || true
    }
}

class AutoConfigurationApplication extends PluginSpecApplication {
}
