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
package org.grails.datastore.mapping.core

import java.util.concurrent.Callable
import java.util.concurrent.Executors

import org.springframework.core.env.CompositePropertySource
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.PropertyResolver
import org.springframework.core.env.PropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.transaction.support.TransactionSynchronizationManager

import spock.lang.Specification

import org.grails.datastore.mapping.transactions.SessionHolder

/**
 * Created by graemerocher on 01/03/2017.
 */
class DatastoreUtilsSpec extends Specification {

    void "test prepare property source from env"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource("test", ['grails.foo':'bar']))
        env.propertySources.addFirst(new MapPropertySource("test2", ['grails.foo':'baz']))

        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env)
        expect:
        env != null
        resolver.getProperty('grails.foo', String) == 'baz'
    }

    void "test prepare property source unwraps CompositePropertySource with a non-enumerable child"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        CompositePropertySource composite = new CompositePropertySource('composite')
        composite.addPropertySource(new PropertySource<Map<String, Object>>('nonEnumerable', ['grails.secret': 'hidden']) {
            @Override
            Object getProperty(String name) {
                getSource().get(name)
            }
        })
        composite.addPropertySource(new MapPropertySource('high', ['grails.foo': 'high', 'grails.onlyHigh': 'yes']))
        composite.addPropertySource(new MapPropertySource('low', ['grails.foo': 'low', 'grails.onlyLow': 'yes']))
        env.propertySources.addFirst(composite)

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env)

        then:
        resolver.getProperty('grails.foo', String) == 'high'
        resolver.getProperty('grails.onlyHigh', String) == 'yes'
        resolver.getProperty('grails.onlyLow', String) == 'yes'
    }

    void "test prepare property source preserves higher-priority non-enumerable overrides in a CompositePropertySource"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        CompositePropertySource composite = new CompositePropertySource('composite')
        composite.addPropertySource(new PropertySource<Map<String, Object>>('preferredNonEnumerable', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:preferred',
                'dataSources.dataSource.transactionAware': false,
                'grails.foo': 'preferred'
        ]) {
            @Override
            Object getProperty(String name) {
                getSource().get(name)
            }
        })
        composite.addPropertySource(new MapPropertySource('fallbackEnumerable', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:fallback',
                'dataSources.dataSource.transactionAware': true,
                'grails.foo': 'fallback'
        ]))
        env.propertySources.addFirst(composite)

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('dataSources.dataSource.url', String) == 'jdbc:h2:mem:preferred'
        resolver.getProperty('dataSources.dataSource.transactionAware', Boolean) == false
        resolver.getProperty('grails.foo', String) == 'preferred'
    }

    void "test prepare property source preserves higher-priority SystemEnvironmentPropertySource overrides for JDBC settings"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSources.dataSource.url': 'jdbc:h2:mem:yamlQualified',
                'dataSources.dataSource.transactionAware': true,
                'dataSources.books.url': 'jdbc:h2:mem:yamlBooks'
        ]))
        env.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false',
                'DATASOURCES_BOOKS_TRANSACTIONAWARE': 'false'
        ]))

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('dataSources.dataSource.url', String) == 'jdbc:h2:mem:yamlQualified'
        resolver.getProperty('dataSources.dataSource.transactionAware', Boolean) == false
        resolver.getProperty('dataSources.books.url', String) == 'jdbc:h2:mem:yamlBooks'
        resolver.getProperty('dataSources.books.transactionAware', Boolean) == false
    }

    void "test prepare property source resolves SystemEnvironmentPropertySource override over map-valued qualified default"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('application', [
                'dataSources.dataSource': [url: 'jdbc:h2:mem:mapQualified', transactionAware: true]
        ]))
        env.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false'
        ]))

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('dataSources.dataSource.url', String) == 'jdbc:h2:mem:mapQualified'
        resolver.getProperty('dataSources.dataSource.transactionAware', Boolean) == false
    }

    void "test prepare property source discovers named data sources from nested dataSources map for non-enumerable overrides"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('nestedMap', [
                'dataSources': [books: [url: 'jdbc:h2:mem:nestedBooks', transactionAware: true]]
        ]))
        env.propertySources.addFirst(new PropertySource<Map<String, Object>>('nonEnumerableOverride', [
                'dataSources.books.transactionAware': false
        ]) {
            @Override
            Object getProperty(String name) {
                getSource().get(name)
            }
        })

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('dataSources.books.url', String) == 'jdbc:h2:mem:nestedBooks'
        resolver.getProperty('dataSources.books.transactionAware', Boolean) == false
    }

    void "test prepare property source respects requested dataSources prefix without copying unqualified dataSource keys"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('application', [
                'dataSource.url': 'jdbc:h2:mem:unqualifiedSecret',
                'dataSource.password': 'top-secret',
                'dataSources.books.url': 'jdbc:h2:mem:booksOnly'
        ]))

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSources')

        then:
        resolver.getProperty('dataSources.books.url', String) == 'jdbc:h2:mem:booksOnly'
        resolver.getProperty('dataSource.url', String) == null
        resolver.getProperty('dataSource.password', String) == null
    }

    void "test prepare property source preserves dataSource.url alongside partial qualified environment overrides"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSource.url': 'jdbc:h2:mem:preparedMain',
                'dataSource.transactionAware': false
        ]))
        env.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_DATASOURCE_PROPERTIES_MAXIMUMPOOLSIZE': '5',
                'DATASOURCES_DATASOURCE_TRANSACTIONAWARE': 'false',
                'DATASOURCES_DATASOURCE_BACKUP_URL': 'jdbc:h2:mem:backupOnly'
        ]))

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('dataSource.url', String) == 'jdbc:h2:mem:preparedMain'
        resolver.getProperty('dataSources.dataSource.url', String) == null
        resolver.getProperty('dataSources.dataSource.transactionAware', Boolean) == false
    }

    void "test prepare property source preserves higher-priority overrides for nested named dataSource settings"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('application.yml', [
                'dataSources.books.dataSource.url': 'jdbc:h2:mem:nestedBooks',
                'dataSources.books.dataSource.transactionAware': false
        ]))
        env.propertySources.addFirst(new SystemEnvironmentPropertySource('testSysEnv', [
                'DATASOURCES_BOOKS_DATASOURCE_TRANSACTIONAWARE': 'true'
        ]))

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('dataSources.books.dataSource.url', String) == 'jdbc:h2:mem:nestedBooks'
        resolver.getProperty('dataSources.books.dataSource.transactionAware', Boolean) == true
    }

    void "test prepare property source preserves escaped literal placeholders for single downstream resolution"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('application.yml', [
                'app.databaseName': 'externalDb',
                'app.escapedNested': '\\${nestedLiteral}',
                'grails.dbSuffix': 'resolved',
                'dataSource.url': 'jdbc:h2:mem:\\${literal}',
                'dataSources.books.url': 'jdbc:h2:mem:\\${booksLiteral}',
                'dataSources.external.url': 'jdbc:h2:mem:${app.databaseName}',
                'dataSources.externalEscaped.url': 'jdbc:h2:mem:${app.escapedNested}',
                'dataSources.resolved.url': 'jdbc:h2:mem:${grails.dbSuffix}',
                'dataSources.doubleEscaped': [
                        url: 'jdbc:h2:mem:\\\\${grails.dbSuffix}'
                ]
        ]))

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('app.databaseName', String) == null
        resolver.getProperty('dataSource.url', String) == 'jdbc:h2:mem:${literal}'
        resolver.getProperty('dataSource.url', String) == env.getProperty('dataSource.url', String)
        resolver.getProperty('dataSources.books.url', String) == 'jdbc:h2:mem:${booksLiteral}'
        resolver.getProperty('dataSources.books.url', String) == env.getProperty('dataSources.books.url', String)
        resolver.getProperty('dataSources.external.url', String) == 'jdbc:h2:mem:externalDb'
        resolver.getProperty('dataSources.externalEscaped.url', String) == 'jdbc:h2:mem:${nestedLiteral}'
        resolver.getProperty('dataSources.externalEscaped.url', String) == env.getProperty('dataSources.externalEscaped.url', String)
        resolver.getProperty('dataSources.resolved.url', String) == 'jdbc:h2:mem:resolved'
        resolver.getProperty('dataSources.doubleEscaped.url', String) == 'jdbc:h2:mem:\\${grails.dbSuffix}'
        resolver.getProperty('dataSources.doubleEscaped.url', String) == env.resolveRequiredPlaceholders('jdbc:h2:mem:\\\\${grails.dbSuffix}')
    }

    void "test prepare property source resolves relaxed pool property collisions in property-source order"() {
        given:
        StandardEnvironment env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('low', [
                'dataSource.properties.maximumPoolSize': 20,
                'dataSource.properties.connection-timeout': 5000,
                'dataSources.books.properties.maximumPoolSize': 30,
                'dataSources.books.properties.minimum-idle': 10
        ]))
        env.propertySources.addFirst(new MapPropertySource('high', [
                'dataSource.properties.maximum-pool-size': 2,
                'dataSource.properties.connectionTimeout': 1250,
                'dataSources.books.properties.maximum-pool-size': 4,
                'dataSources.books.properties.minimumIdle': 1
        ]))

        when:
        PropertyResolver resolver = DatastoreUtils.preparePropertyResolver(env, 'dataSource', 'hibernate', 'grails')

        then:
        resolver.getProperty('dataSource.properties.maximum-pool-size', Integer) == 2
        resolver.getProperty('dataSource.properties.maximumPoolSize', Integer) == null
        resolver.getProperty('dataSource.properties.connectionTimeout', Integer) == 1250
        resolver.getProperty('dataSource.properties.connection-timeout', Integer) == null
        resolver.getProperty('dataSources.books.properties.maximum-pool-size', Integer) == 4
        resolver.getProperty('dataSources.books.properties.maximumPoolSize', Integer) == null
        resolver.getProperty('dataSources.books.properties.minimumIdle', Integer) == 1
        resolver.getProperty('dataSources.books.properties.minimum-idle', Integer) == null
    }

    void "deferred close lifecycle is isolated on a virtual thread"() {
        given:
        Datastore datastore = Mock()
        Session session = Mock()

        when:
        def repeatedCloseMessage = Executors.newVirtualThreadPerTaskExecutor().withCloseable { executor ->
            executor.submit({
                DatastoreUtils.initDeferredClose(datastore)
                DatastoreUtils.closeSessionOrRegisterDeferredClose(session, datastore)
                DatastoreUtils.processDeferredClose(datastore)
                try {
                    DatastoreUtils.processDeferredClose(datastore)
                    null
                }
                catch (IllegalStateException e) {
                    e.message
                }
            } as Callable<String>).get()
        }

        then:
        1 * session.disconnect()
        repeatedCloseMessage.contains('Deferred close not active')
    }

    void "soft thread local map does not expose parent entries to child threads"() {
        given:
        def threadLocal = new SoftThreadLocalMap()
        threadLocal.get().put('tenant', 'parent')

        when:
        def childTenant = Executors.newVirtualThreadPerTaskExecutor().withCloseable { executor ->
            executor.submit({
                threadLocal.get().get('tenant') as String
            } as Callable<String>).get()
        }

        then:
        childTenant == null
        threadLocal.get().get('tenant') == 'parent'

        cleanup:
        threadLocal.remove()
    }

    void "bindSession fails fast when a session is already bound for the datastore"() {
        given:
        Datastore datastore = Mock()
        Session first = Mock()
        Session second = Mock()
        first.getDatastore() >> datastore
        second.getDatastore() >> datastore

        when:
        DatastoreUtils.bindSession(first)
        DatastoreUtils.bindSession(second)

        then: "the second bind is rejected rather than silently stacked, so a leaked prior bind is surfaced immediately"
        thrown(IllegalStateException)

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(datastore)
    }

    void "bindSession with a creator fails fast when a session is already bound for the datastore"() {
        given:
        Datastore datastore = Mock()
        Session first = Mock()
        Session second = Mock()
        first.getDatastore() >> datastore
        second.getDatastore() >> datastore

        when:
        DatastoreUtils.bindSession(first, new Object())
        DatastoreUtils.bindSession(second, new Object())

        then:
        thrown(IllegalStateException)

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(datastore)
    }

    void "executeWithNewSession(SessionCallback) binds a new session, runs the callback, and unbinds/closes it afterwards"() {
        given:
        Datastore datastore = Mock()
        Session newSession = Mock()
        newSession.getDatastore() >> datastore
        datastore.connect() >> newSession

        when:
        def result = DatastoreUtils.executeWithNewSession(datastore, { Session session -> session } as SessionCallback)

        then:
        result.is(newSession)
        1 * newSession.disconnect()
        !TransactionSynchronizationManager.hasResource(datastore)
    }

    void "executeWithNewSession(VoidSessionCallback) delegates to the SessionCallback overload"() {
        given:
        Datastore datastore = Mock()
        Session newSession = Mock()
        newSession.getDatastore() >> datastore
        datastore.connect() >> newSession
        Session received = null

        when:
        DatastoreUtils.executeWithNewSession(datastore, { Session session -> received = session } as VoidSessionCallback)

        then:
        received.is(newSession)
        1 * newSession.disconnect()
        !TransactionSynchronizationManager.hasResource(datastore)
    }

    void "execute survives a bound but empty SessionHolder by stacking onto it instead of rebinding"() {
        given: "a holder left bound after its only session was removed, and a datastore with resolver-backed hasCurrentSession"
        Datastore datastore = new AbstractDatastoreSpec.TestDatastore(null, null, null)
        Session stale = Mock()
        stale.getDatastore() >> datastore
        stale.isConnected() >> true
        DatastoreUtils.bindSession(stale)
        SessionHolder holder = (SessionHolder) TransactionSynchronizationManager.getResource(datastore)
        holder.removeSession(stale)

        and: "a fresh session for the callback"
        Session fresh = Mock()
        fresh.getDatastore() >> datastore
        fresh.isConnected() >> true
        datastore.sessionCreator = { fresh }

        when:
        def result = DatastoreUtils.execute(datastore, { Session session -> session } as SessionCallback)

        then: "no 'already value bound' failure, and the temporary session is cleaned up"
        result.is(fresh)
        1 * fresh.disconnect()

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(datastore)
    }

    void "executeWithNewSession cleans up correctly when connect() returns a session owned by a different datastore"() {
        given: "a parent datastore whose connect() hands out a child datastore's session, like ChildHibernateDatastore"
        Datastore parent = Mock()
        Datastore child = Mock()
        Session childSession = Mock()
        childSession.getDatastore() >> child
        parent.connect() >> childSession

        when:
        def result = DatastoreUtils.executeWithNewSession(parent, { Session session -> session } as SessionCallback)

        then: "the session is unbound from the key it was bound under, so nothing leaks"
        result.is(childSession)
        1 * childSession.disconnect()
        !TransactionSynchronizationManager.hasResource(child)
        !TransactionSynchronizationManager.hasResource(parent)
    }

    void "executeWithNewSession stacks onto an existing bound session rather than replacing it"() {
        given:
        Datastore datastore = Mock()
        Session existing = Mock()
        Session inner = Mock()
        existing.getDatastore() >> datastore
        inner.getDatastore() >> datastore
        datastore.connect() >> inner
        DatastoreUtils.bindSession(existing)

        when:
        DatastoreUtils.executeWithNewSession(datastore, { Session session -> session } as SessionCallback)
        SessionHolder holder = (SessionHolder) TransactionSynchronizationManager.getResource(datastore)

        then: "the callback's session is unbound again, leaving the pre-existing one intact"
        holder != null
        holder.containsSession(existing)
        !holder.containsSession(inner)

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(datastore)
    }

    void "bindNewSession adds the session to the existing holder instead of failing when a session is already bound"() {
        given:
        Datastore datastore = Mock()
        Session first = Mock()
        Session second = Mock()
        first.getDatastore() >> datastore
        second.getDatastore() >> datastore

        when:
        DatastoreUtils.bindSession(first)
        DatastoreUtils.bindNewSession(second)
        SessionHolder holder = (SessionHolder) TransactionSynchronizationManager.getResource(datastore)

        then:
        holder.containsSession(first)
        holder.containsSession(second)
        holder.getSession() == second

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(datastore)
    }
}
