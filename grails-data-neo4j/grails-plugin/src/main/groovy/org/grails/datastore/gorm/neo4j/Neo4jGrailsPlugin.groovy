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

import grails.core.GrailsClass
import grails.neo4j.bootstrap.Neo4jDataStoreSpringInitializer
import grails.plugins.GrailsPlugin
import grails.plugins.Plugin
import groovy.transform.CompileStatic
import org.grails.core.artefact.DomainClassArtefactHandler
import org.grails.datastore.gorm.neo4j.converters.InstantToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LocalDateTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LocalDateToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LocalTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.LongToInstantConverter
import org.grails.datastore.gorm.neo4j.converters.LongToLocalDateConverter
import org.grails.datastore.gorm.neo4j.converters.LongToLocalDateTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToLocalTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToOffsetDateTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToOffsetTimeConverter
import org.grails.datastore.gorm.neo4j.converters.LongToZonedDateTimeConverter
import org.grails.datastore.gorm.neo4j.converters.OffsetDateTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.OffsetTimeToLongConverter
import org.grails.datastore.gorm.neo4j.converters.PeriodToStringConverter
import org.grails.datastore.gorm.neo4j.converters.StringToPeriodConverter
import org.grails.datastore.gorm.neo4j.converters.ZonedDateTimeToLongConverter
import org.grails.datastore.gorm.plugin.support.BeanDefinitionsSupport
import org.grails.datastore.gorm.plugin.support.ConfigSupport
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.core.env.Environment
import org.springframework.core.env.PropertyResolver

class Neo4jGrailsPlugin extends Plugin {

    def license = 'Apache 2.0 License'
    def organization = [ name: 'Grails', url: 'https://grails.apache.org/' ]
    def issueManagement = [ system: 'Github', url: 'https://github.com/apache/grails-core/issues' ]
    def scm = [ url: 'https://github.com/apache/grails-core' ]

    def grailsVersion = '3.3.0 > *'
    def loadAfter = ['domainClass', 'hibernate', 'services', 'converters']
    //def loadBefore = ['dataSource']
    def observe = ['services', 'domainClass']

    def author = 'Apache Grails Team'
    def authorEmail = ''
    def title = 'Neo4j GORM'
    def description = 'A plugin that integrates the Neo4j graph database into Grails, providing a GORM API onto it'

    def documentation = 'https://gorm.grails.org/latest/neo4j/manual/'

    def dependsOn = [:]
    // resources that are excluded from plugin packaging

    def pluginExcludes = [
            'grails-app/views/error.gsp'
    ]

    /**
     * Registers the beans {@link Neo4jDataStoreSpringInitializer} defines. Their definitions use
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
            def initializer = new Neo4jDataStoreSpringInitializer((PropertyResolver) config, grailsApplication.getArtefacts(DomainClassArtefactHandler.TYPE).collect() { GrailsClass cls -> cls.clazz })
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
    void doWithApplicationContext() {
        Neo4jMappingContext mappingContext = applicationContext.getBean(Neo4jMappingContext)

        mappingContext.addTypeConverter(new LongToLocalDateConverter())
        mappingContext.addTypeConverter(new LongToLocalDateTimeConverter())
        mappingContext.addTypeConverter(new LongToLocalTimeConverter())
        mappingContext.addTypeConverter(new LongToOffsetDateTimeConverter())
        mappingContext.addTypeConverter(new LongToOffsetTimeConverter())
        mappingContext.addTypeConverter(new LongToZonedDateTimeConverter())
        mappingContext.addTypeConverter(new StringToPeriodConverter())
        mappingContext.addTypeConverter(new LongToInstantConverter())

        mappingContext.addTypeConverter(new LocalDateToLongConverter())
        mappingContext.addTypeConverter(new LocalDateTimeToLongConverter())
        mappingContext.addTypeConverter(new LocalTimeToLongConverter())
        mappingContext.addTypeConverter(new OffsetDateTimeToLongConverter())
        mappingContext.addTypeConverter(new OffsetTimeToLongConverter())
        mappingContext.addTypeConverter(new ZonedDateTimeToLongConverter())
        mappingContext.addTypeConverter(new PeriodToStringConverter())
        mappingContext.addTypeConverter(new InstantToLongConverter())
    }
}
