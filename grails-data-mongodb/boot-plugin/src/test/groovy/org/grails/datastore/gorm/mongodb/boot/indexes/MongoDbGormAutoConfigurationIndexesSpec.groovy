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
package org.grails.datastore.gorm.mongodb.boot.indexes

import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import org.bson.Document
import spock.lang.AutoCleanup
import spock.lang.Shared

import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfigurationPackage
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration

import grails.gorm.annotation.Entity
import grails.mongodb.MongoEntity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.gorm.mongodb.boot.autoconfigure.MongoDbGormAutoConfiguration
import org.grails.datastore.mapping.mongo.MongoDatastore

/**
 * With no connection but the default one, the indexes of the entities are created in the default connection's database
 * on an empty database, unique where the mapping says so, in a Spring Boot application as in a datastore built from a
 * map.
 */
class MongoDbGormAutoConfigurationIndexesSpec extends AutoStartedMongoSpec {

    static final String DEFAULT_DATABASE = 'indexesDefaultConnectionDb'

    @Shared
    @AutoCleanup
    MongoClient client

    @AutoCleanup
    ConfigurableApplicationContext context

    @AutoCleanup
    MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        client = MongoClients.create(url(''))
    }

    void setup() {
        client.getDatabase(DEFAULT_DATABASE).drop()
    }

    void cleanup() {
        client.getDatabase(DEFAULT_DATABASE).drop()
    }

    void 'the indexes of the default connection\'s entities are unique in its database when #description'() {
        when:
        if (springBoot) {
            context = new SpringApplicationBuilder(IndexesApplication)
                    .web(WebApplicationType.NONE)
                    .run("--grails.mongodb.url=${url(DEFAULT_DATABASE)}".toString())
        }
        else {
            datastore = new MongoDatastore(['grails.mongodb.url': url(DEFAULT_DATABASE)] as Map<String, Object>,
                    UniqueCompoundThing, UniquePropertyThing)
        }

        then:
        indexes(UniqueCompoundThing.simpleName.uncapitalize()) == [name_1_age_1: true]
        indexes(UniquePropertyThing.simpleName.uncapitalize()) == [name_1: true]

        where:
        description                         | springBoot
        'Spring Boot starts the datastore'  | true
        'the datastore is built from a map' | false
    }

    /**
     * @return whether each index of the collection, other than that of the id, is unique, by name
     */
    private Map<String, Boolean> indexes(String collection) {
        client.getDatabase(DEFAULT_DATABASE).getCollection(collection).listIndexes().into([])
                .findAll { Document index -> index.getString('name') != '_id_' }
                .collectEntries { Document index -> [(index.getString('name')): index.getBoolean('unique', false)] }
    }

    private String url(String database) {
        "mongodb://${mongoHost}:${mongoPort}/${database}"
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration(MongoDbGormAutoConfiguration)
    static class IndexesApplication {
    }
}

@Entity
class UniqueCompoundThing implements MongoEntity<UniqueCompoundThing> {

    String name
    Integer age

    static mapping = {
        compoundIndex name: 1, age: 1, indexAttributes: [unique: true]
    }
}

@Entity
class UniquePropertyThing implements MongoEntity<UniquePropertyThing> {

    String name

    static mapping = {
        name index: true, indexAttributes: [unique: true]
    }
}
