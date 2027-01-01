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
package org.grails.orm.hibernate.connections

import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import org.springframework.core.env.PropertyResolver
import org.springframework.jdbc.datasource.DriverManagerDataSource

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.timestamp.TimestampProvider
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.AllTenantsResolver
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A datastore is given the factory of its auto-timestamp listeners, which creates one listener for it and one for the
 * datastore of each of its other connections and schema tenants.
 */
@RestoreSystemProperties
class AutoTimestampEventListenerFactorySpec extends Specification {

    private static final Date FIXED = new Date(120_000_000_000L)

    @AutoCleanup
    HibernateDatastore datastore

    void 'the factory the datastore is given creates a listener of its own for the datastore of each connection'() {
        given:
        RecordingFactory factory = new RecordingFactory()

        when:
        datastore = new HibernateDatastore(configuration('factoryConnections'), new HibernateConnectionSourceFactory(FactoryTimestampNote),
                new DefaultApplicationEventPublisher(), factory)
        HibernateDatastore secondary = datastore.getDatastoreForConnection('secondary')

        then:
        factory.datastores == [datastore, secondary]
        datastore.autoTimestampEventListener.is(factory.listeners[0])
        secondary.autoTimestampEventListener.is(factory.listeners[1])
        !datastore.autoTimestampEventListener.is(secondary.autoTimestampEventListener)
        FactoryTimestampNote.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
        FactoryTimestampNote.secondary.autoTimestampEventListener.is(secondary.autoTimestampEventListener)
    }

    void 'the factory creates the listener of a tenant with a schema of its own'() {
        given:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, '')
        RecordingFactory factory = new RecordingFactory()

        when:
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'grails.gorm.multiTenancy.mode'               : 'SCHEMA',
                'grails.gorm.multiTenancy.tenantResolverClass': FactoryTwoSchemaResolver,
                'dataSource.url'                              : 'jdbc:h2:mem:factorySchemaDB;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'                         : 'create-drop',
                'dataSource.dialect'                          : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                      : 'create'
        ]), new HibernateConnectionSourceFactory(FactoryTenantNote), new DefaultApplicationEventPublisher(), factory)

        then:
        factory.datastores == [datastore, datastore.getDatastoreForConnection('books'), datastore.getDatastoreForConnection('moreBooks')]
        factory.listeners.toSet().size() == 3
        FactoryTenantNote.withTenant('moreBooks').autoTimestampEventListener.is(factory.listeners[2])
    }

    void 'the timestamp provider of the default factory creates the timestamps of every connection'() {
        given:
        def factory = new DefaultAutoTimestampEventListenerFactory(timestampProvider: new FixedTimestampProvider())
        datastore = new HibernateDatastore(configuration('factoryProvider'), new HibernateConnectionSourceFactory(FactoryTimestampNote),
                new DefaultApplicationEventPublisher(), factory)
        FactoryTimestampNote onDefault = new FactoryTimestampNote(text: 'default')
        FactoryTimestampNote onSecondary = new FactoryTimestampNote(text: 'secondary')

        when:
        FactoryTimestampNote.withTransaction {
            onDefault.save(flush: true)
        }
        FactoryTimestampNote.secondary.withTransaction {
            onSecondary.secondary.save(flush: true)
        }

        then:
        onDefault.dateCreated == FIXED
        onDefault.lastUpdated == FIXED
        onSecondary.dateCreated == FIXED
        onSecondary.lastUpdated == FIXED
    }

    void 'a datastore given the data source of its default connection creates the listener of each connection with the factory it is given'() {
        given:
        RecordingFactory factory = new RecordingFactory()
        DriverManagerDataSource dataSource = new DriverManagerDataSource('jdbc:h2:mem:factoryGivenDataSourceDB;LOCK_TIMEOUT=10000')

        when:
        datastore = new HibernateDatastore(dataSource, configuration('factoryDataSource'), new DefaultApplicationEventPublisher(), factory,
                FactoryTimestampNote)
        HibernateDatastore secondary = datastore.getDatastoreForConnection('secondary')

        then:
        datastore.dataSource.is(dataSource)
        factory.datastores == [datastore, secondary]
        datastore.autoTimestampEventListener.is(factory.listeners[0])
        secondary.autoTimestampEventListener.is(factory.listeners[1])
    }

    void 'a datastore created without a factory creates a listener of its own for each connection'() {
        when:
        datastore = new HibernateDatastore(configuration('factoryDefault'), FactoryTimestampNote)

        then:
        datastore.autoTimestampEventListener != null
        datastore.getDatastoreForConnection('secondary').autoTimestampEventListener != null
        !datastore.autoTimestampEventListener.is(datastore.getDatastoreForConnection('secondary').autoTimestampEventListener)
    }

    void 'a factory that creates no listener stops the datastore from being created'() {
        when:
        datastore = new HibernateDatastore(configuration('factoryNone'), new HibernateConnectionSourceFactory(FactoryTimestampNote),
                new DefaultApplicationEventPublisher(), { Datastore ignored -> null } as AutoTimestampEventListenerFactory)

        then:
        NullPointerException e = thrown()
        e.message.contains('created no listener')
    }

    private static PropertyResolver configuration(String database) {
        DatastoreUtils.createPropertyResolver([
                'dataSource.url'        : "jdbc:h2:mem:${database}DB;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'   : 'create-drop',
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create',
                'dataSources.secondary' : [url: "jdbc:h2:mem:${database}SecondaryDB;LOCK_TIMEOUT=10000".toString()]
        ] as Map<String, Object>)
    }

    static class RecordingFactory implements AutoTimestampEventListenerFactory {

        final List<Datastore> datastores = []
        final List<AutoTimestampEventListener> listeners = []

        @Override
        AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
            AutoTimestampEventListener listener = new AutoTimestampEventListener(datastore)
            datastores << datastore
            listeners << listener
            listener
        }
    }

    static class FixedTimestampProvider implements TimestampProvider {

        @Override
        boolean supportsCreating(Class<?> dateTimeClass) {
            Date.isAssignableFrom(dateTimeClass)
        }

        @Override
        <T> T createTimestamp(Class<T> dateTimeClass) {
            (T) new Date(FIXED.time)
        }
    }

    static class FactoryTwoSchemaResolver extends SystemPropertyTenantResolver implements AllTenantsResolver {

        @Override
        Iterable<Serializable> resolveTenantIds() {
            ['books', 'moreBooks']
        }
    }
}

@Entity
class FactoryTimestampNote {

    String text
    Date dateCreated
    Date lastUpdated

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class FactoryTenantNote implements MultiTenant<FactoryTenantNote> {

    String text
    Date dateCreated
    Date lastUpdated
}
