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
package org.grails.datastore.gorm.mongodb.boot.connections

import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import spock.lang.AutoCleanup
import spock.lang.Shared

import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfigurationPackage
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment

import grails.gorm.annotation.Entity
import grails.mongodb.MongoEntity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.gorm.mongodb.boot.autoconfigure.MongoDbGormAutoConfiguration
import org.grails.datastore.mapping.mongo.MongoDatastore

/**
 * A connection an application declares under {@code grails.mongodb.connections} is one of the datastore's in a Spring
 * Boot application, whichever way the auto-configuration gets the default connection's client, and an entity mapped to
 * it is stored in that connection's database.
 */
class MongoDbGormAutoConfigurationConnectionsSpec extends AutoStartedMongoSpec {

    static final String DEFAULT_DATABASE = 'defaultConnectionDb'

    static final String OTHER_DATABASE = 'otherConnectionDb'

    @Shared
    @AutoCleanup
    MongoClient client

    @AutoCleanup
    ConfigurableApplicationContext context

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        client = MongoClients.create(url(''))
    }

    void cleanup() {
        [DEFAULT_DATABASE, OTHER_DATABASE].each { client.getDatabase(it).drop() }
    }

    void 'a connection under grails.mongodb.connections is the datastore\'s when #description'() {
        when:
        context = new SpringApplicationBuilder(configurations as Class[])
                .web(WebApplicationType.NONE)
                .run("--${defaultUrlProperty}=${url(DEFAULT_DATABASE)}".toString(),
                        "--test.mongodb.url=${url(DEFAULT_DATABASE)}".toString(),
                        "--grails.mongodb.connections.other.url=${url(OTHER_DATABASE)}".toString())
        MongoDatastore datastore = context.getBean(MongoDatastore)

        then: 'the datastore has the connection, to the database it names'
        datastore.connectionSources.getConnectionSource('other')?.settings?.database == OTHER_DATABASE

        when: 'an entity mapped to the connection is saved'
        OtherConnectionThing.withTransaction {
            new OtherConnectionThing(name: 'other').save(flush: true, failOnError: true)
        }

        then: 'it is stored in the database of that connection, not in that of the default one'
        OtherConnectionThing.DB.name == OTHER_DATABASE
        OtherConnectionThing.count() == 1
        client.getDatabase(OTHER_DATABASE).getCollection(OtherConnectionThing.collectionName).countDocuments() == 1
        client.getDatabase(datastore.defaultDatabase).getCollection(OtherConnectionThing.collectionName).countDocuments() == 0

        where:
        description                                        | configurations                                               | defaultUrlProperty
        'Spring Boot builds the client from its settings'  | [BootConnectionsApplication]                                 | 'spring.data.mongodb.uri'
        'GORM builds the client from grails.mongodb'       | [GormOnlyConnectionsApplication]                             | 'grails.mongodb.url'
        'the application declares the client'              | [BootConnectionsApplication, ApplicationClientConfiguration] | 'spring.data.mongodb.uri'
    }

    private String url(String database) {
        "mongodb://${mongoHost}:${mongoPort}/${database}"
    }

    /**
     * Spring Boot's MongoDB support, GORM's auto-configuration and the entities of this package. The auto-configurations
     * are imported here rather than found on the classpath, so that the test does not depend on how Spring Boot finds
     * them.
     */
    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration([MongoAutoConfiguration, MongoDbGormAutoConfiguration])
    static class BootConnectionsApplication {
    }

    /**
     * GORM's auto-configuration without Spring Boot's MongoDB support.
     */
    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration(MongoDbGormAutoConfiguration)
    static class GormOnlyConnectionsApplication {
    }

    @Configuration(proxyBeanMethods = false)
    static class ApplicationClientConfiguration {

        @Bean(destroyMethod = 'close')
        MongoClient applicationMongo(Environment environment) {
            MongoClients.create(environment.getRequiredProperty('test.mongodb.url'))
        }
    }
}

@Entity
class OtherConnectionThing implements MongoEntity<OtherConnectionThing> {

    String name

    static mapping = {
        connection 'other'
    }
}
