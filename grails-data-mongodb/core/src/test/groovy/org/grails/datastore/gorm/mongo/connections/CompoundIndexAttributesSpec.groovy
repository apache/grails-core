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
package org.grails.datastore.gorm.mongo.connections

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.mongodb.DuplicateKeyException
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import grails.gorm.annotation.Entity
import org.bson.Document
import org.slf4j.LoggerFactory
import spock.lang.AutoCleanup
import spock.lang.Shared

import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.mapping.core.AbstractDatastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.mongo.MongoDatastore

/**
 * A compound index is created with the options its {@code indexAttributes} declare in every database it is built in.
 *
 * <p>Every connection of a datastore builds its indexes from the same mapping, the connections under
 * {@code grails.mongodb.connections} before the default one. Reading the options must leave the declaration as it
 * was, or only the first database to build the index gets them. A database that already holds the index with other
 * options keeps it, and the start logs the index it cannot create. A unique index over documents it refuses fails the
 * start, as it does with one connection.</p>
 *
 * <p>With a second connection, the indexes of an entity that only the default connection uses are built in the second
 * database too; that result is not asserted here.</p>
 */
class CompoundIndexAttributesSpec extends AutoStartedMongoSpec {

    static final String DEFAULT_DATABASE = 'compoundIndexDefaultDb'

    static final String SECOND_DATABASE = 'compoundIndexSecondDb'

    @Shared
    @AutoCleanup
    MongoClient client

    MongoDatastore datastore

    ListAppender<ILoggingEvent> appender

    Logger datastoreLogger

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        client = MongoClients.create("mongodb://${mongoHost}:${mongoPort}")
    }

    void setup() {
        [DEFAULT_DATABASE, SECOND_DATABASE].each { client.getDatabase(it).drop() }
        appender = new ListAppender<>()
        appender.start()
        datastoreLogger = (Logger) LoggerFactory.getLogger(AbstractDatastore)
        datastoreLogger.addAppender(appender)
    }

    void cleanup() {
        datastoreLogger.detachAppender(appender)
        datastore?.close()
        [DEFAULT_DATABASE, SECOND_DATABASE].each { client.getDatabase(it).drop() }
    }

    void 'the compound indexes of #entity.simpleName #description'() {
        given: 'the default database as the row says'
        String collection = entity.simpleName.uncapitalize()
        if (existing.contains('index')) {
            client.getDatabase(DEFAULT_DATABASE).getCollection(collection).createIndex(new Document([name: 1, age: -1]))
        }
        if (existing.contains('duplicates')) {
            client.getDatabase(DEFAULT_DATABASE).getCollection(collection)
                    .insertMany([new Document([name: 'a', age: 1]), new Document([name: 'a', age: 1])])
        }

        when: 'the datastore starts'
        Map<String, Object> configuration = ['grails.mongodb.url': url(DEFAULT_DATABASE)] as Map<String, Object>
        if (secondConnection) {
            configuration['grails.mongodb.connections'] = [second: [url: url(SECOND_DATABASE)]]
        }
        Throwable failure = null
        try {
            datastore = new MongoDatastore(configuration, entity)
        }
        catch (Throwable e) {
            failure = e
        }
        List<String> errors = appender.list.findAll {
            it.level == Level.ERROR && it.formattedMessage.startsWith("Failed to create compound index for entity [${entity.name}]")
        }*.formattedMessage

        then: 'it starts, or fails, as the row says'
        failure?.getClass() == startFailure

        and: 'MongoDB reports the indexes the row expects'
        indexes(DEFAULT_DATABASE, collection) == defaultIndexes
        secondIndexes == null || indexes(SECOND_DATABASE, collection) == secondIndexes

        and: 'the index the start cannot create is logged'
        errors.size() == (loggedError ? 1 : 0)
        errors.every { it.contains(loggedError) }

        where:
        description                                                                          | entity               | secondConnection | existing                || startFailure          | defaultIndexes                                                                    | secondIndexes                                                                     | loggedError
        'with one connection'                                                                | CompoundDefaultThing | false            | 'nothing'               || null                  | ['name_1_age_-1 (name:1, age:-1) unique']                                         | []                                                                                | null
        'beside a second connection'                                                         | CompoundDefaultThing | true             | 'nothing'               || null                  | ['name_1_age_-1 (name:1, age:-1) unique']                                         | null                                                                              | null
        'mapped to ALL, beside a second connection'                                          | CompoundAllThing     | true             | 'nothing'               || null                  | ['name_1_age_-1 (name:1, age:-1) unique']                                         | ['name_1_age_-1 (name:1, age:-1) unique']                                         | null
        'mapped to the default and the second connection'                                    | CompoundBothThing    | true             | 'nothing'               || null                  | ['name_1_age_-1 (name:1, age:-1) unique']                                         | ['name_1_age_-1 (name:1, age:-1) unique']                                         | null
        'with two compound indexes, with one connection'                                     | CompoundTwoThing     | false            | 'nothing'               || null                  | ['name_1_age_1 (name:1, age:1) unique', 'codeAndAge (code:1, age:-1) sparse']     | []                                                                                | null
        'with two compound indexes, beside a second connection'                              | CompoundTwoThing     | true             | 'nothing'               || null                  | ['name_1_age_1 (name:1, age:1) unique', 'codeAndAge (code:1, age:-1) sparse']     | null                                                                              | null
        'without indexAttributes, with one connection'                                       | CompoundPlainThing   | false            | 'nothing'               || null                  | ['name_1_age_-1 (name:1, age:-1)']                                                | []                                                                                | null
        'without indexAttributes, beside a second connection'                                | CompoundPlainThing   | true             | 'nothing'               || null                  | ['name_1_age_-1 (name:1, age:-1)']                                                | null                                                                              | null
        'with one connection, on a database that holds the index without its options'       | CompoundDefaultThing | false            | 'index'                 || null                  | ['name_1_age_-1 (name:1, age:-1)']                                                | []                                                                                | 'IndexKeySpecsConflict'
        'beside a second connection, on a database that holds the index without its options' | CompoundDefaultThing | true             | 'index'                 || null                  | ['name_1_age_-1 (name:1, age:-1)']                                                | null                                                                              | 'IndexKeySpecsConflict'
        'mapped to ALL, on a default database that holds the index without its options'     | CompoundAllThing     | true             | 'index'                 || null                  | ['name_1_age_-1 (name:1, age:-1)']                                                | ['name_1_age_-1 (name:1, age:-1) unique']                                         | 'IndexKeySpecsConflict'
        'beside a second connection, on a database with documents the index refuses'         | CompoundDefaultThing | true             | 'duplicates'            || DuplicateKeyException | []                                                                                | null                                                                              | null
        'with one connection, on a database with documents the index refuses'                | CompoundDefaultThing | false            | 'duplicates'            || DuplicateKeyException | []                                                                                | []                                                                                | null
        'beside a second connection, on a database with the index and documents it refuses'  | CompoundDefaultThing | true             | 'index and duplicates'  || null                  | ['name_1_age_-1 (name:1, age:-1)']                                                | null                                                                              | 'IndexKeySpecsConflict'
        'with one connection, on a database with the index and documents it refuses'         | CompoundDefaultThing | false            | 'index and duplicates'  || null                  | ['name_1_age_-1 (name:1, age:-1)']                                                | []                                                                                | 'IndexKeySpecsConflict'
    }

    /**
     * @return each index of the collection but that of the id, as its name, its keys and the options a row checks
     */
    private List<String> indexes(String database, String collection) {
        client.getDatabase(database).getCollection(collection).listIndexes().into([])
                .findAll { Document index -> index.getString('name') != '_id_' }
                .collect { Document index ->
                    String keys = ((Document) index.get('key')).collect { key, value -> "${key}:${value}" }.join(', ')
                    "${index.getString('name')} (${keys})" +
                            (index.getBoolean('unique', false) ? ' unique' : '') +
                            (index.getBoolean('sparse', false) ? ' sparse' : '')
                }
    }

    private String url(String database) {
        "mongodb://${mongoHost}:${mongoPort}/${database}"
    }
}

@Entity
class CompoundDefaultThing {

    String name
    Integer age

    static mapping = {
        version false
        collection 'compoundDefaultThing'
        compoundIndex name: 1, age: -1, indexAttributes: [unique: true]
    }
}

@Entity
class CompoundAllThing {

    String name
    Integer age

    static mapping = {
        version false
        collection 'compoundAllThing'
        connection ConnectionSource.ALL
        compoundIndex name: 1, age: -1, indexAttributes: [unique: true]
    }
}

@Entity
class CompoundBothThing {

    String name
    Integer age

    static mapping = {
        version false
        collection 'compoundBothThing'
        connections([ConnectionSource.DEFAULT, 'second'])
        compoundIndex name: 1, age: -1, indexAttributes: [unique: true]
    }
}

@Entity
class CompoundTwoThing {

    String name
    Integer age
    String code

    static mapping = {
        version false
        collection 'compoundTwoThing'
        compoundIndex name: 1, age: 1, indexAttributes: [unique: true]
        compoundIndex code: 1, age: -1, indexAttributes: [name: 'codeAndAge', sparse: true]
    }
}

@Entity
class CompoundPlainThing {

    String name
    Integer age

    static mapping = {
        version false
        collection 'compoundPlainThing'
        compoundIndex name: 1, age: -1
    }
}
