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

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver
import org.springframework.transaction.PlatformTransactionManager

import grails.core.GrailsClass
import grails.mongodb.bootstrap.MongoDbDataStoreSpringInitializer
import grails.plugins.GrailsPlugin
import grails.plugins.Plugin
import grails.util.Metadata
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.datastore.gorm.plugin.support.BeanDefinitionsSupport
import org.grails.datastore.gorm.plugin.support.ConfigSupport
import org.grails.datastore.mapping.mongo.MongoDatastore

class MongodbGrailsPlugin extends Plugin {

    def license = 'Apache 2.0 License'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org/']
    def issueManagement = [system: 'Github', url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-core']
    def grailsVersion = '7.0.0-SNAPSHOT > *'
    def observe = ['services', 'domainClass']
    def loadAfter = ['domainClass', 'hibernate', 'services']
    def title = 'GORM MongoDB'
    def description = 'A plugin that integrates the MongoDB document datastore into the Grails framework, providing a GORM API onto it'
    def documentation = 'https://grails.apache.org/docs/latest/grails-data/mongodb/manual/'

    /**
     * Registers the beans {@link MongoDbDataStoreSpringInitializer} defines. Their definitions use
     * factory methods and autowiring, which a {@code BeanRegistry} cannot express, so they are
     * registered as the bean definitions the initializer describes, under every name the context does
     * not already have: a bean a plugin or the application provides under one of them is kept, and so
     * is the bean GORM for Hibernate, which loads first, registered under a name both define.
     */
    @Override
    @CompileStatic
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            ConfigSupport.prepareConfig(config, applicationContext)
            def initializer = new MongoDbDataStoreSpringInitializer((PropertyResolver) config, grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE).collect() { GrailsClass cls -> cls.clazz })

            def applicationName = Metadata.getCurrent().getApplicationName()
            if (!applicationName.contains('@')) {
                initializer.databaseName = applicationName
            }
            initializer.setSecondaryDatastore(hasHibernatePlugin())

            BeanDefinitionRegistry definitionRegistry = (BeanDefinitionRegistry) applicationContext
            BeanDefinitionsSupport.registerMissing(definitionRegistry,
                    initializer.getBeanDefinitions(definitionRegistry), grailsApplication.classLoader)
        }
    }

    @CompileStatic
    protected boolean hasHibernatePlugin() {
        manager.allPlugins.any() { GrailsPlugin plugin -> plugin.name ==~ /hibernate\d*/ }
    }

    @Override
    @CompileStatic
    void onChange(Map<String, Object> event) {

        def ctx = applicationContext
        event.application = grailsApplication
        event.ctx = applicationContext

        def mongoDatastore = ctx.getBean(MongoDatastore)
        def mongoTransactionManager = ctx.getBean('mongoTransactionManager', PlatformTransactionManager)
    }
}
