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

import org.grails.orm.hibernate.support.hibernate5.SessionHolder
import org.hibernate.engine.spi.SessionImplementor
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.ConnectionHolder
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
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
    void 'a JdbcTemplate query on the data source of a SCHEMA tenant inside withNewSession leaves no connection in use'() {
        given:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'ownedschema')
        datastore = new HibernateDatastore(config('ownershipSchema') + [
                'dataSource.transactionAware': false,
                'grails.gorm.multiTenancy.mode': 'SCHEMA',
                'grails.gorm.multiTenancy.tenantResolverClass': OwnershipTenantResolver,
        ], OwnershipTenantEntry)
        def pool = unwrap(datastore.connectionSources.defaultConnectionSource.dataSource)
        def tenantDataSource = datastore.getDatastoreForConnection('ownedschema').connectionSources.defaultConnectionSource.dataSource

        int inUseBefore = pool.pool.active

        when:
        3.times {
            OwnershipTenantEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS) {
                OwnershipTenantEntry.withNewSession {
                    assert new JdbcTemplate(tenantDataSource).queryForObject('select 1', Integer) == 1
                }
            }
        }

        then:
        pool.pool.active == inUseBefore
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
