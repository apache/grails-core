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
package org.grails.orm.hibernate

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.DriverManager

import org.hibernate.engine.spi.SessionImplementor
import org.springframework.jdbc.CannotGetJdbcConnectionException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.ConnectionHolder
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import org.springframework.orm.hibernate5.SessionHolder
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.cfg.Settings

/**
 * {@code withNewSession} releases what it acquired itself, and leaves what was bound before it as it was.
 */
@Issue('https://github.com/apache/grails-core/issues/16571')
class WithNewSessionResourceOwnershipSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    org.hibernate.Session requestSession

    void cleanup() {
        if (datastore != null) {
            TransactionSynchronizationManager.unbindResourceIfPossible(datastore.sessionFactory)
        }
        requestSession?.close()
    }

    @RestoreSystemProperties
    @Issue('https://github.com/apache/grails-core/issues/17620')
    void 'SCHEMA withNewSession releases only its own JDBC holders with transactionAware=#transactionAware and outerQuery=#outerQuery'() {
        given:
        def tenant = openSchemaTenant('ownershipSchema', ['dataSource.transactionAware': transactionAware])
        def defaultDataSource = datastore.dataSource
        def target = transactionAware ? ((TransactionAwareDataSourceProxy) defaultDataSource).targetDataSource : defaultDataSource
        def pool = unwrap(defaultDataSource)

        int inUseBefore = pool.pool.active

        when:
        3.times {
            OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
                if (outerQuery) {
                    assert new JdbcTemplate(target).queryForObject('select 1', Integer) == 1
                }
                def outerHolder = TransactionSynchronizationManager.getResource(target)
                tenant.withNewSession {
                    assert new JdbcTemplate(tenant.dataSource).queryForObject('select 1', Integer) == 1
                }
                assert !TransactionSynchronizationManager.hasResource(tenant.dataSource)
                if (outerQuery) {
                    assert TransactionSynchronizationManager.getResource(target).is(outerHolder)
                    assert new JdbcTemplate(target).queryForObject('select 1', Integer) == 1
                }
            }
            assert !TransactionSynchronizationManager.hasResource(tenant.dataSource)
            assert !TransactionSynchronizationManager.hasResource(target)
        }

        then:
        pool.pool.active == inUseBefore

        cleanup:
        ConnectionHolder leaked = (ConnectionHolder) TransactionSynchronizationManager.unbindResourceIfPossible(target)
        leaked?.connection?.close()

        where:
        transactionAware | outerQuery
        false            | false
        true             | false
        true             | true
    }

    @RestoreSystemProperties
    void 'failed SCHEMA selection returns its target reference with outerQuery=#outerQuery'() {
        given:
        def tenant = openSchemaTenant("missingSchema${outerQuery}", ['dataSource.properties.maxActive': '1'])
        def target = datastore.dataSource.targetDataSource
        def jdbc = new JdbcTemplate(target)
        jdbc.execute('drop schema ownedschema cascade')

        when:
        OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            if (outerQuery) {
                jdbc.queryForObject('select 1', Integer)
            }
            ConnectionHolder outer = TransactionSynchronizationManager.getResource(target) as ConnectionHolder
            try {
                tenant.withNewSession {
                    new JdbcTemplate(tenant.dataSource).queryForObject('select 1', Integer)
                }
            } finally {
                assert !TransactionSynchronizationManager.hasResource(tenant.dataSource)
                assert TransactionSynchronizationManager.getResource(target) == outer
                assert !outer?.open
            }
        }

        then:
        def failure = thrown(CannotGetJdbcConnectionException)
        failure.rootCause.message.toUpperCase(Locale.ROOT).contains('OWNEDSCHEMA')
        unwrap(target).pool.active == 0
        jdbc.queryForObject('select 1', Integer) == 1

        cleanup:
        ConnectionHolder leaked = (ConnectionHolder) TransactionSynchronizationManager.unbindResourceIfPossible(target)
        leaked?.connectionHandle?.connection?.close()

        where:
        outerQuery << [false, true]
    }

    @RestoreSystemProperties
    void 'a SCHEMA request transaction can #completion after withNewSession releases its JDBC bindings (nested=#nested)'() {
        given:
        def settings = ['dataSource.properties.maxActive': '1']
        if (!nested) {
            settings['hibernate.connection.handling_mode'] = 'DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION'
        }
        def tenant = openSchemaTenant("sharedTarget${completion}${nested}", settings)
        def target = datastore.dataSource.targetDataSource
        def pool = unwrap(target)
        def jdbc = new JdbcTemplate(target)
        jdbc.execute('create table public.request_write (id integer)')
        requestSession = tenant.sessionFactory.openSession()
        requestSession.disconnect()
        TransactionSynchronizationManager.bindResource(tenant.sessionFactory, new SessionHolder(requestSession))

        when:
        OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            def write = { intermediate ->
                assert new JdbcTemplate(tenant.dataSource).queryForObject('select 1', Integer) == 1
                if (intermediate != null) {
                    assert intermediate.createNativeQuery('select 1').uniqueResult() == 1
                }
                requestSession.beginTransaction()
                requestSession.createNativeQuery('insert into public.request_write values (1)').executeUpdate()
            }
            tenant.withNewSession { session ->
                if (nested) {
                    session.disconnect()
                    tenant.withNewSession { write(session) }
                } else {
                    write(null)
                }
            }
        }
        assert pool.pool.active == 1
        assert !TransactionSynchronizationManager.hasResource(target)
        if (completion == 'commit') {
            requestSession.transaction.commit()
        } else {
            requestSession.transaction.rollback()
        }
        if (nested) {
            requestSession.close()
            requestSession = null
        }

        then:
        pool.pool.active == 0
        !TransactionSynchronizationManager.hasResource(target)
        new TransactionTemplate(new DataSourceTransactionManager(target)).execute {
            jdbc.queryForObject('select count(*) from public.request_write', Integer)
        } == expectedRows

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(tenant.sessionFactory)
        ConnectionHolder leaked = (ConnectionHolder) TransactionSynchronizationManager.unbindResourceIfPossible(target)
        leaked?.connectionHandle?.connection?.close()

        where:
        completion | nested || expectedRows
        'commit'   | false  || 1
        'rollback' | false  || 0
        'commit'   | true   || 1
        'rollback' | true   || 0
    }

    @RestoreSystemProperties
    void 'SCHEMA readers release their shared connection (nested=#nested, readers=#readerCount, requestFirst=#requestClosesFirst, independentWrite=#independentWrite)'() {
        given:
        def tenant = openSchemaTenant('independentReader', ['dataSource.properties.maxActive': independentWrite ? '2' : '1'])
        def target = datastore.dataSource.targetDataSource
        def pool = unwrap(target).pool
        def jdbc = new JdbcTemplate(target)
        jdbc.execute('create table public.request_write (id integer)')
        requestSession = tenant.openSession()
        requestSession.disconnect()
        TransactionSynchronizationManager.bindResource(tenant.sessionFactory, new SessionHolder(requestSession))
        List<org.hibernate.Session> readers = []

        when:
        OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            def borrow = {
                assert new JdbcTemplate(tenant.dataSource).queryForObject('select 1', Integer) == 1
                readerCount.times {
                    def reader = tenant.openSession()
                    readers << reader
                    assert reader.createNativeQuery('select 1').uniqueResult() == 1
                }
                requestSession.beginTransaction()
                requestSession.createNativeQuery('insert into public.request_write values (1)').executeUpdate()
            }
            tenant.withNewSession { session ->
                if (nested) {
                    session.disconnect()
                    tenant.withNewSession { borrow() }
                } else {
                    borrow()
                }
            }
        }
        if (independentWrite) {
            assert new JdbcTemplate(tenant.dataSource).update('insert into public.request_write values (2)') == 1
        }
        readers.take(requestClosesFirst ? readerCount - 1 : readerCount).each {
            it.close()
            assert pool.active == 1
        }
        requestSession.transaction.rollback()
        requestSession.close()
        requestSession = null
        if (requestClosesFirst) {
            assert pool.active == 1
            assert readers.last().createNativeQuery('select count(*) from public.request_write where id = 1').uniqueResult() == 0
            readers.last().close()
        }

        then:
        !TransactionSynchronizationManager.hasResource(target)
        pool.active == 0
        jdbc.queryForList('select id from public.request_write', Integer) == (independentWrite ? [2] : [])

        cleanup:
        readers?.findAll { it.open }?.each { it.close() }
        TransactionSynchronizationManager.unbindResourceIfPossible(tenant.sessionFactory)
        ConnectionHolder leaked = (ConnectionHolder) TransactionSynchronizationManager.unbindResourceIfPossible(target)
        leaked?.connectionHandle?.connection?.close()

        where:
        nested | readerCount | requestClosesFirst | independentWrite
        false  | 2           | false              | false
        false  | 2           | true               | false
        true   | 1           | false              | false
        true   | 2           | false              | false
        true   | 2           | true               | false
        false  | 1           | false              | true
    }

    @RestoreSystemProperties
    void 'SCHEMA withNewSession removes an empty target holder resumed after REQUIRED'() {
        given:
        def tenant = openSchemaTenant('resumedTarget', [:])
        def target = datastore.dataSource.targetDataSource

        when:
        OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            tenant.withNewSession { session ->
                assert session.createNativeQuery('select 1').uniqueResult() == 1
                new TransactionTemplate(tenant.transactionManager).execute { }
            }
        }

        then:
        !TransactionSynchronizationManager.hasResource(target)
        !TransactionSynchronizationManager.hasResource(tenant.dataSource)
        unwrap(target).pool.active == 0

        cleanup:
        ConnectionHolder leaked = (ConnectionHolder) TransactionSynchronizationManager.unbindResourceIfPossible(target)
        leaked?.connectionHandle?.connection?.close()
    }

    @RestoreSystemProperties
    void 'closing a default reader leaves the tenant request free to roll back with lazy=#lazy'() {
        given:
        def database = "defaultReader${lazy}"
        def tenant = openSchemaTenant(database, ['dataSource.properties.maxActive': '1', 'dataSource.lazy': lazy])
        def target = datastore.dataSource.targetDataSource
        def jdbc = new JdbcTemplate(target)
        jdbc.execute('create table public.request_write (id integer)')
        requestSession = tenant.openSession()
        requestSession.disconnect()
        TransactionSynchronizationManager.bindResource(tenant.sessionFactory, new SessionHolder(requestSession))
        def reader = datastore.openSession()

        when:
        OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            tenant.withNewSession {
                assert new JdbcTemplate(tenant.dataSource).queryForObject('select 1', Integer) == 1
                assert reader.createNativeQuery('select 1').uniqueResult() == 1
                requestSession.beginTransaction()
                requestSession.createNativeQuery('insert into public.request_write values (1)').executeUpdate()
            }
        }
        reader.close()
        def activeAfterClose = unwrap(target).pool.active
        requestSession.transaction.rollback()
        requestSession.close()
        requestSession = null
        def rowsAfterReuse = new TransactionTemplate(new DataSourceTransactionManager(target)).execute {
            jdbc.queryForObject('select count(*) from public.request_write', Integer)
        }

        then:
        activeAfterClose == 1
        rowsAfterReuse == 0
        DriverManager.getConnection(config(database)['dataSource.url']).withCloseable { connection ->
            connection.createStatement().withCloseable { statement ->
                statement.executeQuery('select count(*) from public.request_write').withCloseable { rows ->
                    rows.next() && rows.getInt(1) == 0
                }
            }
        }

        cleanup:
        if (reader?.open) {
            reader.close()
        }
        TransactionSynchronizationManager.unbindResourceIfPossible(tenant.sessionFactory)
        TransactionSynchronizationManager.unbindResourceIfPossible(target)

        where:
        lazy << [true, false]
    }

    @RestoreSystemProperties
    void 'reobtaining connections leaves an outer target holder available for suspension'() {
        given:
        def tenant = openSchemaTenant('reobtainTarget', ['dataSource.properties.maxActive': '1'])
        datastore.dataSource.setReobtainTransactionalConnections(true)
        def target = datastore.dataSource.targetDataSource
        def jdbc = new JdbcTemplate(target)

        expect:
        OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            assert jdbc.queryForObject('select 1', Integer) == 1
            tenant.withNewSession {
                assert new JdbcTemplate(tenant.dataSource).queryForObject('select 1', Integer) == 1
            }
            new TransactionTemplate(new DataSourceTransactionManager(target)).execute {
                jdbc.queryForObject('select 1', Integer)
            }
        } == 1

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(target)
    }

    @RestoreSystemProperties
    void 'a failed SCHEMA target checkout can be retried before a nested JDBC transaction'() {
        given:
        def tenant = openSchemaTenant('retryTarget', ['dataSource.lazy': false,
                'dataSource.properties.maxActive': '1', 'dataSource.properties.maxWait': '500'])
        def target = datastore.dataSource.targetDataSource
        def jdbc = new JdbcTemplate(target)
        def reserved = target.connection

        when:
        OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            tenant.withNewSession {
                try {
                    jdbc.queryForObject('select 1', Integer)
                    throw new AssertionError('Expected the only connection to be unavailable')
                } catch (CannotGetJdbcConnectionException expected) {
                    reserved.close()
                }
                assert jdbc.queryForObject('select 1', Integer) == 1
                new TransactionTemplate(new DataSourceTransactionManager(target)).execute {
                    assert jdbc.queryForObject('select 1', Integer) == 1
                }
            }
        }

        then:
        !TransactionSynchronizationManager.hasResource(tenant.dataSource)
        !TransactionSynchronizationManager.hasResource(target)
        unwrap(target).pool.active == 0
        jdbc.queryForObject('select 1', Integer) == 1

        cleanup:
        reserved?.close()
    }

    private HibernateDatastore openSchemaTenant(String database, Map overrides) {
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'ownedschema')
        datastore = new HibernateDatastore(config(database) + [
                'grails.gorm.multiTenancy.mode': 'SCHEMA',
                'grails.gorm.multiTenancy.tenantResolverClass': OwnershipTenantResolver,
        ] + overrides, OwnershipTenantEntry)
        datastore.getDatastoreForConnection('ownedschema')
    }

    void 'the outer session stays bound when it cannot be prepared for withNewSession'() {
        given:
        datastore = new HibernateDatastore(config('ownershipPrepare'), OwnershipEntry)
        requestSession = datastore.sessionFactory.openSession()
        SessionHolder holder = new SessionHolder(refusingJdbcAccess(requestSession))
        ConnectionHolder connectionHolder = new ConnectionHolder(unwrap(datastore.connectionSources.defaultConnectionSource.dataSource).connection)
        TransactionSynchronization synchronization = new TransactionSynchronization() { }
        TransactionSynchronizationManager.bindResource(datastore.sessionFactory, holder)
        def dataSource = datastore.connectionSources.defaultConnectionSource.dataSource
        def boundDataSource = dataSource instanceof org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy ?
                dataSource.targetDataSource : dataSource
        TransactionSynchronizationManager.bindResource(boundDataSource, connectionHolder)
        TransactionSynchronizationManager.initSynchronization()
        TransactionSynchronizationManager.registerSynchronization(synchronization)

        when:
        OwnershipEntry.withNewSession { }

        then:
        thrown(IllegalStateException)
        TransactionSynchronizationManager.getResource(datastore.sessionFactory).is(holder)
        TransactionSynchronizationManager.getResource(boundDataSource).is(connectionHolder)
        TransactionSynchronizationManager.synchronizations == [synchronization]

        cleanup:
        TransactionSynchronizationManager.clearSynchronization()
        TransactionSynchronizationManager.unbindResourceIfPossible(boundDataSource)
        connectionHolder.connection.close()
    }

    void 'repeated withNewSession calls in one SUPPORTS scope do not add a synchronization each time'() {
        given:
        datastore = new HibernateDatastore(config('ownershipRepeat') + ['dataSource.lazy': true], OwnershipEntry)
        requestSession = datastore.sessionFactory.openSession()
        TransactionSynchronizationManager.bindResource(datastore.sessionFactory, new SessionHolder(requestSession))
        List<Integer> registered = []

        when:
        OwnershipEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
            5.times {
                OwnershipEntry.withNewSession { }
                registered << TransactionSynchronizationManager.synchronizations.size()
            }
        }

        then:
        registered.unique(false).size() == 1
    }

    private static Map<String, Object> config(String database) {
        [
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url': "jdbc:h2:mem:${database};LOCK_TIMEOUT=10000".toString(),
                'dataSource.pooled': true,
                'dataSource.properties.maxActive': '4',
                'dataSource.properties.maxWait': '1000',
        ]
    }

    private static unwrap(javax.sql.DataSource dataSource) {
        while (dataSource instanceof DelegatingDataSource) {
            dataSource = dataSource.targetDataSource
        }
        dataSource
    }

    private static SessionImplementor refusingJdbcAccess(org.hibernate.Session session) {
        (SessionImplementor) Proxy.newProxyInstance(SessionImplementor.classLoader, [SessionImplementor] as Class[], { Object proxy, Method method, Object[] args ->
            if (method.name == 'getJdbcCoordinator') {
                throw new IllegalStateException('no JDBC access')
            }
            if (method.name == 'equals') {
                return proxy.is(args[0])
            }
            if (method.name == 'hashCode') {
                return System.identityHashCode(proxy)
            }
            method.invoke(session, args)
        } as InvocationHandler)
    }
}

class OwnershipTenantResolver extends SystemPropertyTenantResolver implements org.grails.datastore.mapping.multitenancy.AllTenantsResolver {

    @Override
    Iterable<Serializable> resolveTenantIds() {
        ['ownedschema']
    }
}

@Entity
class OwnershipTenantEntry implements MultiTenant<OwnershipTenantEntry> {
    Long id
    String tenantId
    String name
}

@Entity
class OwnershipEntry {
    String name
}
