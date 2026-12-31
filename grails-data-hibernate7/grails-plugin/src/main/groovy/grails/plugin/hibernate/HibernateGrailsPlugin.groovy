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

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver

import grails.config.Config
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.orm.bootstrap.HibernateDatastoreSpringInitializer
import grails.plugins.Plugin
import grails.util.Environment as GrailsEnvironment
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.datastore.gorm.plugin.support.BeanDefinitionsSupport
import org.grails.datastore.gorm.plugin.support.ConfigSupport

/**
 * Plugin that integrates Hibernate into a Grails application
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@CompileStatic
class HibernateGrailsPlugin extends Plugin {

    public static final String DEFAULT_DATA_SOURCE_NAME = HibernateDatastoreSpringInitializer.DEFAULT_DATA_SOURCE_NAME

    def grailsVersion = '8.0.0-SNAPSHOT > *'

    def author = 'Grails Core Team'
    def title = 'Hibernate 7 for Grails'
    def description = 'Provides integration between Grails and Hibernate 7 through GORM'
    def documentation = 'https://grails.apache.org/docs/latest/grails-data/'

    def observe = ['domainClass']
    def loadAfter = ['controllers', 'domainClass']
    def watchedResources = ['file:./grails-app/conf/hibernate/**.xml']
    def pluginExcludes = ['src/templates/**']

    def license = 'APACHE'
    def organization = [name: 'Grails', url: 'https://grails.apache.org']
    def issueManagement = [system: 'Github', url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']

    Set<String> dataSourceNames

    /**
     * Registers the beans {@link HibernateDatastoreSpringInitializer} defines. Their definitions use
     * factory methods, autowiring and expressions, which a {@code BeanRegistry} cannot express, so they
     * are registered as the bean definitions the initializer describes, under every name the context
     * does not already have: a bean a plugin or the application provides under one of them is kept.
     */
    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            ConfigurableApplicationContext applicationContext = applicationContext

            GrailsApplication grailsApplication = grailsApplication
            Config config = grailsApplication.config
            ConfigSupport.prepareConfig(config, applicationContext)

            def domainClasses = grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE)
                                                 .collect() { GrailsClass cls -> cls.clazz }

            def springInitializer = new HibernateDatastoreSpringInitializer((PropertyResolver) config, domainClasses)
            springInitializer.enableReload = GrailsEnvironment.isDevelopmentMode()
            dataSourceNames = springInitializer.dataSources
            BeanDefinitionRegistry definitionRegistry = (BeanDefinitionRegistry) applicationContext
            BeanDefinitionsSupport.registerMissing(definitionRegistry,
                    springInitializer.getBeanDefinitions(definitionRegistry), grailsApplication.classLoader)
        }
    }

    @Override
    void onChange(Map<String, Object> event) {
        // No plugin-level onChange handling is currently implemented here.
    }

}
