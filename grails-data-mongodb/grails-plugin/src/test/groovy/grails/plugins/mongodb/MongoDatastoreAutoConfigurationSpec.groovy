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
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.plugins.mongodb.MongoDatastoreAutoConfiguration

import spock.lang.Specification

/**
 * The auto-configuration that registers the beans of the MongoDB plugin: Spring Boot finds it, and it is read only while
 * the plugin is loaded and after the configuration classes of the application.
 */
class MongoDatastoreAutoConfigurationSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        MongoPluginContexts.close(context)
    }

    void 'Spring Boot imports the auto-configuration in an application that has the plugin on its class path'() {
        expect:
        ImportCandidates.load(AutoConfiguration, getClass().classLoader).candidates.contains(MongoDatastoreAutoConfiguration.name)
    }

    void 'an application that excludes the plugin has none of its beans'() {
        when:
        context = MongoPluginContexts.start([MongodbGrailsPlugin], MongoAutoConfigurationApplication,
                MongoPluginContexts.databaseSettings('autoConfiguration') + ['grails.plugin.excludes': 'mongodb'], false)

        then: 'the plugin is not loaded'
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == []

        and: 'its auto-configuration registered nothing'
        !context.containsBean(MongoDatastoreAutoConfiguration.name)
        context.getBeanNamesForType(MongoDatastore).length == 0
        !context.containsBean('transactionManager')
        !context.containsBean('grailsDatastoreEventPublisher')
    }

    void 'a Spring Boot application that is not a Grails application does not read the auto-configuration'() {
        given:
        AnnotationConfigApplicationContext applicationContext = new AnnotationConfigApplicationContext()
        applicationContext.environment.propertySources.addFirst(new MapPropertySource('autoConfigurationSpringBoot',
                MongoPluginContexts.databaseSettings('autoConfiguration')))
        applicationContext.register(MongoPluginAutoConfigurations)
        context = applicationContext

        when:
        applicationContext.refresh()

        then:
        !context.containsBean(MongoDatastoreAutoConfiguration.name)
        context.getBeanNamesForType(MongoDatastore).length == 0
    }

    void 'a configuration class of the application sees that the plugin is loaded, and not the beans its auto-configuration registers'() {
        when:
        context = MongoPluginContexts.start([MongodbGrailsPlugin], MongoConditionalApplication, MongoPluginContexts.databaseSettings('autoConfiguration'), false)

        then: 'the auto-configuration is read after the configuration classes of the application'
        context.containsBean('mongoDatastore')
        !context.containsBean(MongoConditionalApplication.ON_DATASTORE)

        and: 'the plugin is loaded before they are read'
        context.containsBean(MongoConditionalApplication.ON_MONGODB_PLUGIN)
    }

    void 'a context assembled by hand from the application class registers the beans of GORM for MongoDB'() {
        when: 'the context is started without SpringApplication, the plugin lifecycle initializer not applied'
        context = MongoPluginContexts.startByHand([MongodbGrailsPlugin], MongoAutoConfigurationApplication, MongoPluginContexts.databaseSettings('autoConfiguration'))

        then: 'the plugin was loaded when Spring Boot read the auto-configuration'
        ConditionEvaluationReport.get(context.beanFactory)
                .conditionAndOutcomesBySource[MongoDatastoreAutoConfiguration.name]*.outcome*.match == [true]

        and: 'the beans of GORM are registered'
        MongoDatastore datastore = context.getBean('mongoDatastore', MongoDatastore)
        context.getBean('transactionManager').is(datastore.transactionManager)
    }
}

class MongoAutoConfigurationApplication extends MongoPluginSpecApplication {
}

class MongoConditionalApplication extends MongoPluginSpecApplication {

    static final String ON_DATASTORE = 'onMongoDatastore'
    static final String ON_MONGODB_PLUGIN = 'onMongodbPlugin'

    @Bean(ON_DATASTORE)
    @ConditionalOnBean(name = 'mongoDatastore')
    String onMongoDatastore() {
        ON_DATASTORE
    }

    @Bean(ON_MONGODB_PLUGIN)
    @ConditionalOnGrailsPlugin('mongodb')
    String onMongodbPlugin() {
        ON_MONGODB_PLUGIN
    }
}
