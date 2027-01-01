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

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.core.env.MapPropertySource

import grails.plugins.ConditionalOnGrailsPlugin
import grails.plugins.GrailsPluginManager

import spock.lang.Specification

/**
 * The auto-configuration that registers the beans of the Neo4j plugin: Spring Boot finds it, and it is read only while
 * the plugin is loaded and after the configuration classes of the application.
 */
class Neo4jDatastoreAutoConfigurationSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        Neo4jPluginContexts.close(context)
    }

    void 'Spring Boot imports the auto-configuration in an application that has the plugin on its class path'() {
        expect:
        ImportCandidates.load(AutoConfiguration, getClass().classLoader).candidates.contains(Neo4jDatastoreAutoConfiguration.name)
    }

    void 'an application that excludes the plugin has none of its beans'() {
        when:
        context = Neo4jPluginContexts.start([Neo4jGrailsPlugin], Neo4jAutoConfigurationApplication,
                Neo4jPluginContexts.embeddedSettings() + ['grails.plugin.excludes': 'neo4j'], false)

        then: 'the plugin is not loaded'
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == []

        and: 'its auto-configuration registered nothing'
        !context.containsBean(Neo4jDatastoreAutoConfiguration.name)
        context.getBeanNamesForType(Neo4jDatastore).length == 0
        !context.containsBean('transactionManager')
        !context.containsBean('grailsDatastoreEventPublisher')
    }

    void 'a Spring Boot application that is not a Grails application does not read the auto-configuration'() {
        given:
        AnnotationConfigApplicationContext applicationContext = new AnnotationConfigApplicationContext()
        applicationContext.environment.propertySources.addFirst(new MapPropertySource('autoConfigurationSpringBoot',
                Neo4jPluginContexts.embeddedSettings()))
        applicationContext.register(Neo4jPluginAutoConfigurations)
        context = applicationContext

        when:
        applicationContext.refresh()

        then:
        !context.containsBean(Neo4jDatastoreAutoConfiguration.name)
        context.getBeanNamesForType(Neo4jDatastore).length == 0
    }

    void 'a configuration class of the application sees that the plugin is loaded, and not the beans its auto-configuration registers'() {
        when:
        context = Neo4jPluginContexts.start([Neo4jGrailsPlugin], Neo4jConditionalApplication, Neo4jPluginContexts.embeddedSettings(), false)

        then: 'the auto-configuration is read after the configuration classes of the application'
        context.containsBean('neo4jDatastore')
        !context.containsBean(Neo4jConditionalApplication.ON_DATASTORE)

        and: 'the plugin is loaded before they are read'
        context.containsBean(Neo4jConditionalApplication.ON_NEO4J_PLUGIN)
    }

    void 'a context assembled by hand from the application class registers the beans of GORM for Neo4j'() {
        when: 'the context is started without SpringApplication, the plugin lifecycle initializer not applied'
        context = Neo4jPluginContexts.startByHand([Neo4jGrailsPlugin], Neo4jAutoConfigurationApplication, Neo4jPluginContexts.embeddedSettings())

        then: 'the plugin was loaded when Spring Boot read the auto-configuration'
        ConditionEvaluationReport.get(context.beanFactory)
                .conditionAndOutcomesBySource[Neo4jDatastoreAutoConfiguration.name]*.outcome*.match == [true]

        and: 'the beans of GORM are registered'
        Neo4jDatastore datastore = context.getBean('neo4jDatastore', Neo4jDatastore)
        context.getBean('transactionManager').is(datastore.transactionManager)
    }
}

class Neo4jAutoConfigurationApplication extends Neo4jPluginSpecApplication {
}

class Neo4jConditionalApplication extends Neo4jPluginSpecApplication {

    static final String ON_DATASTORE = 'onNeo4jDatastore'
    static final String ON_NEO4J_PLUGIN = 'onNeo4jPlugin'

    @Bean(ON_DATASTORE)
    @ConditionalOnBean(name = 'neo4jDatastore')
    String onNeo4jDatastore() {
        ON_DATASTORE
    }

    @Bean(ON_NEO4J_PLUGIN)
    @ConditionalOnGrailsPlugin('neo4j')
    String onNeo4jPlugin() {
        ON_NEO4J_PLUGIN
    }
}
