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

import java.sql.DriverManager

import org.hibernate.Session
import org.hibernate.Transaction
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.support.hibernate5.SessionHolder

@Issue('https://github.com/apache/grails-core/issues/16571')
class WithNewSessionSupportsTransactionSpec extends Specification {

    private static final String URL = 'jdbc:h2:mem:supportsTransactionDB;LOCK_TIMEOUT=10000'
    private static final String USER = 'example'
    private static final String PASSWORD = 'example-password'

    HibernateDatastore datastore
    Session requestSession
    Transaction nativeTransaction

    void cleanup() {
        try {
            if (nativeTransaction?.active) {
                nativeTransaction.rollback()
            }
        }
        finally {
            if (datastore != null) {
                TransactionSynchronizationManager.unbindResourceIfPossible(datastore.sessionFactory)
            }
            requestSession?.close()
            datastore?.close()
        }
    }

    @Unroll
    void 'SUPPORTS #completion preserves the request session transaction with lazy=#lazy'() {
        given: 'an idle request session whose connections are independent of Spring transaction holders'
        openDatastore(lazy, false)
        SessionHolder original = (SessionHolder) TransactionSynchronizationManager.getResource(datastore.sessionFactory)

        when: 'the request session starts and flushes its own transaction inside withNewSession'
        SupportsTransactionEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS, readOnly: true) {
            SupportsTransactionEntry.withNewSession {
                nativeTransaction = requestSession.beginTransaction()
                requestSession.persist(new SupportsTransactionEntry(name: 'retained'))
                requestSession.flush()
            }
            assert TransactionSynchronizationManager.getResource(datastore.sessionFactory).is(original)
            if (suspend) {
                runJdbcTransaction()
                // Commit before SUPPORTS completes, so this case tests its suspension callback independently.
                nativeTransaction.commit()
            }
        }
        if (!suspend) {
            nativeTransaction.commit()
        }

        then: 'a separate connection sees the committed row, not an uncommitted row left in the pool'
        DriverManager.getConnection(URL, USER, PASSWORD).withCloseable { connection ->
            connection.createStatement().withCloseable { statement ->
                statement.executeQuery('select count(*) from supports_transaction_entry').withCloseable { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
        } == 1

        where:
        completion   | suspend | lazy
        'completion' | false   | true
        'completion' | false   | false
        'suspension' | true    | true
        'suspension' | true    | false
    }

    @Unroll
    void 'a transaction that the request session begins after withNewSession keeps its rows when SUPPORTS is suspended, with lazy=#lazy transactionAware=#transactionAware'() {
        given:
        openDatastore(lazy, transactionAware)

        when: 'the write is native, so that no Spring synchronization is registered for the request session'
        SupportsTransactionEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS, readOnly: true) {
            SupportsTransactionEntry.withNewSession { }
            nativeTransaction = requestSession.beginTransaction()
            requestSession.createNativeQuery("insert into supports_transaction_entry (version, name) values (0, 'retained')").executeUpdate()
            runJdbcTransaction()
            nativeTransaction.commit()
        }

        then:
        DriverManager.getConnection(URL, USER, PASSWORD).withCloseable { connection ->
            connection.createStatement().withCloseable { statement ->
                statement.executeQuery('select count(*) from supports_transaction_entry').withCloseable { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
        } == 1

        where:
        lazy  | transactionAware
        true  | true
        false | true
        true  | false
        false | false
    }

    @Unroll
    void 'a commit of a transaction begun inside withNewSession by a disconnected request session does not succeed without its row, with lazy=#lazy readOnly=#readOnly'() {
        given:
        openDatastore(lazy, true)
        requestSession.disconnect()
        Throwable failure = null

        when:
        SupportsTransactionEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS, readOnly: readOnly) {
            SupportsTransactionEntry.withNewSession {
                nativeTransaction = requestSession.beginTransaction()
                requestSession.persist(new SupportsTransactionEntry(name: 'retained'))
                requestSession.flush()
            }
        }
        try {
            nativeTransaction.commit()
        }
        catch (Exception e) {
            failure = e
        }
        int stored = DriverManager.getConnection(URL, USER, PASSWORD).withCloseable { connection ->
            connection.createStatement().withCloseable { statement ->
                statement.executeQuery('select count(*) from supports_transaction_entry').withCloseable { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
        }

        then:
        stored == 1 || failure != null

        where:
        lazy  | readOnly
        true  | true
        true  | false
        false | true
        false | false
    }

    @Unroll
    void 'the request session drops a borrowed connection on SUPPORTS #completion'() {
        given:
        openDatastore(true, true)

        when: 'the request session borrows a connection after withNewSession has restored the SUPPORTS synchronization'
        SupportsTransactionEntry.withTransaction(propagationBehavior: TransactionDefinition.PROPAGATION_SUPPORTS, readOnly: true) {
            SupportsTransactionEntry.withNewSession { }
            assert requestSession.createQuery('from SupportsTransactionEntry', SupportsTransactionEntry).list().empty
            if (suspend) {
                runJdbcTransaction()
                assert requestSession.createQuery('from SupportsTransactionEntry', SupportsTransactionEntry).list().empty
            }
        }

        then: 'the request session can query after Spring releases the borrowed connection'
        requestSession.createQuery('from SupportsTransactionEntry', SupportsTransactionEntry).list().empty

        where:
        completion   | suspend
        'completion' | false
        'suspension' | true
    }

    private void openDatastore(boolean lazy, boolean transactionAware) {
        datastore = new HibernateDatastore([
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'dataSource.url': URL,
            'dataSource.username': USER,
            'dataSource.password': PASSWORD,
            'dataSource.lazy': lazy,
            'dataSource.transactionAware': transactionAware,
            'dataSource.pooled': true,
            'dataSource.properties.maxActive': '2',
            'dataSource.properties.maxWait': '1000'
        ], SupportsTransactionEntry)
        requestSession = datastore.sessionFactory.openSession()
        TransactionSynchronizationManager.bindResource(datastore.sessionFactory, new SessionHolder(requestSession))
    }

    private void runJdbcTransaction() {
        // A separate data source suspends SUPPORTS without reusing a pooled connection with an uncommitted write.
        def dataSource = new DriverManagerDataSource(URL, USER, PASSWORD)
        new TransactionTemplate(new DataSourceTransactionManager(dataSource)).execute {
            assert new JdbcTemplate(dataSource).queryForObject('select count(*) from supports_transaction_entry', Integer) == 0
        }
    }
}

@Entity
class SupportsTransactionEntry {
    String name
}
