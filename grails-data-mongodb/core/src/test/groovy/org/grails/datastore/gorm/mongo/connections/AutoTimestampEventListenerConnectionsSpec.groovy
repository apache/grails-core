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

import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Supplier

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import spock.lang.AutoCleanup

import org.springframework.context.support.GenericApplicationContext

import grails.gorm.annotation.CreatedBy
import grails.gorm.annotation.Entity
import grails.gorm.annotation.LastModifiedBy
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.timestamp.AuditorAware
import org.grails.datastore.gorm.timestamp.TimestampProvider
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.connections.MongoConnectionSourceFactory

/**
 * The listener of every connection, not only that of the default one, sets the auditor properties from the
 * application context of the datastore's event publisher, follows the auto-timestamp settings of the configuration,
 * and is the one a domain class answers with.
 */
class AutoTimestampEventListenerConnectionsSpec extends AutoStartedMongoSpec {

    private static final Date PAST = new Date(110_000_000_000L)
    private static final Date FIXED = new Date(120_000_000_000L)

    @AutoCleanup
    GenericApplicationContext context

    @AutoCleanup
    MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void cleanup() {
        datastore?.mongoClient?.listDatabaseNames()?.findAll { String name -> name.startsWith('timestampConnections') }
                ?.each { String name -> datastore.mongoClient.getDatabase(name).drop() }
    }

    void 'every connection sets the auditor properties from the application context of the publisher'() {
        given:
        context = new GenericApplicationContext()
        context.registerBean(AuditorAware, { { -> Optional.of('auditor') } as AuditorAware<String> } as Supplier<AuditorAware>)
        context.refresh()
        datastore = new MongoDatastore(configuration(), new ConfigurableApplicationContextEventPublisher(context), AuditedMongoNote)
        AuditedMongoNote onDefault = new AuditedMongoNote(text: 'default')
        AuditedMongoNote onOther = new AuditedMongoNote(text: 'other')

        when:
        onDefault.save(flush: true)
        AuditedMongoNote.other.withSession {
            AuditedMongoNote.other.save(onOther, [flush: true])
        }

        then:
        AuditedMongoNote.other.withSession { AuditedMongoNote.other.count() } == 1
        onDefault.createdBy == 'auditor'
        onOther.createdBy == 'auditor'
        onOther.lastModifiedBy == 'auditor'
        !AuditedMongoNote.other.autoTimestampEventListener.is(AuditedMongoNote.autoTimestampEventListener)
    }

    void 'every connection keeps a given timestamp when the configuration turns overwriting off'() {
        given:
        datastore = new MongoDatastore(configuration() + [(Settings.SETTING_AUTO_TIMESTAMP_INSERT_OVERWRITE): false], AuditedMongoNote)
        AuditedMongoNote onOther = new AuditedMongoNote(text: 'other', dateCreated: PAST)

        when:
        AuditedMongoNote.other.withSession {
            AuditedMongoNote.other.save(onOther, [flush: true])
        }

        then:
        AuditedMongoNote.other.withNewSession { AuditedMongoNote.other.get(onOther.id).dateCreated } == PAST
        onOther.lastUpdated != null
    }

    void 'the factory the datastore is given creates the listener of each connection, with its timestamp provider'() {
        given:
        RecordingMongoListenerFactory factory = new RecordingMongoListenerFactory(timestampProvider: new FixedMongoTimestampProvider())
        datastore = new MongoDatastore(DatastoreUtils.createPropertyResolver(configuration()), new MongoConnectionSourceFactory(),
                new DefaultApplicationEventPublisher(), factory, AuditedMongoNote)
        MongoDatastore other = (MongoDatastore) datastore.getDatastoreForConnection('other')
        AuditedMongoNote onOther = new AuditedMongoNote(text: 'other')

        when:
        AuditedMongoNote.other.withSession {
            AuditedMongoNote.other.save(onOther, [flush: true])
        }

        then:
        factory.datastores == [other, datastore]
        AuditedMongoNote.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
        AuditedMongoNote.other.autoTimestampEventListener.is(other.autoTimestampEventListener)
        !other.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
        onOther.dateCreated == FIXED
        onOther.lastUpdated == FIXED
    }

    void 'the datastore around the clients a factory builds creates the listener of each connection with the factory it is given'() {
        given:
        RecordingMongoListenerFactory factory = new RecordingMongoListenerFactory(timestampProvider: new FixedMongoTimestampProvider())
        datastore = MongoDatastore.fromClientFactory({ Consumer<MongoClientSettings.Builder> gormSettings ->
            MongoClientSettings.Builder builder = MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString("mongodb://${mongoHost}:${mongoPort}".toString()))
            gormSettings.accept(builder)
            MongoClients.create(builder.build())
        } as Function<Consumer<MongoClientSettings.Builder>, MongoClient>, DatastoreUtils.createPropertyResolver(configuration()),
                new DefaultApplicationEventPublisher(), factory, AuditedMongoNote)
        MongoDatastore other = (MongoDatastore) datastore.getDatastoreForConnection('other')
        AuditedMongoNote onDefault = new AuditedMongoNote(text: 'default')

        when:
        onDefault.save(flush: true)

        then:
        factory.datastores == [other, datastore]
        AuditedMongoNote.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
        AuditedMongoNote.other.autoTimestampEventListener.is(other.autoTimestampEventListener)
        onDefault.dateCreated == FIXED
        onDefault.lastUpdated == FIXED
    }

    private Map<String, Object> configuration() {
        [
                'grails.mongodb.url'        : "mongodb://${mongoHost}:${mongoPort}/timestampConnectionsDefault".toString(),
                'grails.mongodb.connections': [
                        other: [url: "mongodb://${mongoHost}:${mongoPort}/timestampConnectionsOther".toString()]
                ]
        ] as Map<String, Object>
    }
}

class RecordingMongoListenerFactory extends DefaultAutoTimestampEventListenerFactory {

    final List<Datastore> datastores = []

    @Override
    AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
        datastores << datastore
        super.createAutoTimestampEventListener(datastore)
    }
}

class FixedMongoTimestampProvider implements TimestampProvider {

    @Override
    boolean supportsCreating(Class<?> dateTimeClass) {
        Date.isAssignableFrom(dateTimeClass)
    }

    @Override
    <T> T createTimestamp(Class<T> dateTimeClass) {
        (T) new Date(120_000_000_000L)
    }
}

@Entity
class AuditedMongoNote {

    String text
    Date dateCreated
    Date lastUpdated

    @CreatedBy
    String createdBy

    @LastModifiedBy
    String lastModifiedBy

    static mapping = {
        connections 'default', 'other'
    }
}
