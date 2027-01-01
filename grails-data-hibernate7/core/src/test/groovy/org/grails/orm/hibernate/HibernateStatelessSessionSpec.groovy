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

import java.sql.Connection
import java.util.concurrent.atomic.AtomicInteger

import javax.sql.DataSource

import groovy.transform.CompileStatic

import org.hibernate.CacheMode
import org.hibernate.Session
import org.hibernate.StatelessSession
import org.hibernate.Transaction
import org.hibernate.dialect.H2Dialect
import org.hibernate.exception.DataException
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.DefaultTransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.AutoCleanup
import spock.lang.Specification

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.mapping.core.DatastoreUtils

/**
 * Integration tests verifying real Hibernate 7 {@link StatelessSession} support via
 * {@code Domain.withStatelessSession}, {@code HibernateDatastore.withStatelessSession},
 * static compilation ({@code @CompileStatic}), transaction isolation, exception safety,
 * and stateless event semantics.
 */
class HibernateStatelessSessionSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    void setup() {
        String dbName = "h7_stateless_${UUID.randomUUID().toString().replace('-', '')}"
        Map<String, Object> config = [
                'dataSource.url'                        : "jdbc:h2:mem:${dbName};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'                   : 'create-drop',
                'dataSource.dialect'                    : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                : 'create-drop',
                'hibernate.jdbc.batch_size'             : 50,
                'hibernate.cache.use_second_level_cache': false,
                'hibernate.cache.use_query_cache'       : false
        ] as Map<String, Object>
        datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessArticle,
                StatelessAuditEntry
        )
    }

    void 'withStatelessSession passes a real Hibernate StatelessSession and supports bulk CRUD operations'() {
        when: 'inserting, reading, updating, upserting, and deleting via StatelessSession'
        Map<String, Object> outcome = StatelessArticle.withStatelessSession { StatelessSession ss ->
            assert ss instanceof StatelessSession
            assert !(ss instanceof HibernateSession)
            assert !(ss instanceof Session)

            ss.setCacheMode(CacheMode.IGNORE)
            ss.setJdbcBatchSize(25)

            Transaction tx = ss.beginTransaction()
            StatelessArticle single = new StatelessArticle(code: 'ART-0', title: 'Single Insert', views: 10L)
            Object insertedId = ss.insert(single)

            List<StatelessArticle> batch = (1..5).collect { int i ->
                new StatelessArticle(code: "ART-${i}", title: "Batch ${i}", views: i * 10L)
            }
            ss.insertMultiple(batch)
            tx.commit()

            StatelessArticle loaded = ss.get(StatelessArticle, insertedId)
            List<StatelessArticle> all = ss.createSelectionQuery(
                    'from StatelessArticle order by code', StatelessArticle
            ).list()

            Transaction updateTx = ss.beginTransaction()
            loaded.title = 'Single Updated'
            ss.update(loaded)

            batch.each { StatelessArticle a -> a.views = a.views + 1L }
            ss.updateMultiple(batch)

            StatelessArticle upserted = ss.get(StatelessArticle, batch[4].id)
            upserted.title = 'Upserted Title'
            ss.upsert(upserted)
            updateTx.commit()

            Transaction deleteTx = ss.beginTransaction()
            ss.delete(batch[0])
            ss.deleteMultiple(batch[1..2])
            int mutated = ss.createMutationQuery('update StatelessArticle set views = 500 where code = :code')
                    .setParameter('code', 'ART-0')
                    .executeUpdate()
            deleteTx.commit()

            List<StatelessArticle> remaining = ss.createSelectionQuery(
                    'from StatelessArticle order by code', StatelessArticle
            ).list()

            [
                    cacheMode     : ss.getCacheMode(),
                    jdbcBatchSize : ss.getJdbcBatchSize(),
                    insertedId    : insertedId,
                    initialCount  : all.size(),
                    mutated       : mutated,
                    remainingCodes: remaining*.code,
                    singleViews   : remaining.find { it.code == 'ART-0' }?.views,
                    singleTitle   : remaining.find { it.code == 'ART-0' }?.title,
                    batch4Views   : remaining.find { it.code == 'ART-4' }?.views,
                    batch5Title   : remaining.find { it.code == 'ART-5' }?.title
            ]
        }

        then:
        outcome.cacheMode == CacheMode.IGNORE
        outcome.jdbcBatchSize == 25
        outcome.insertedId != null
        outcome.initialCount == 6
        outcome.mutated == 1
        outcome.remainingCodes == ['ART-0', 'ART-4', 'ART-5']
        outcome.singleTitle == 'Single Updated'
        outcome.singleViews == 500L
        outcome.batch4Views == 41L
        outcome.batch5Title == 'Upserted Title'
    }

    void 'withStatelessSession works with untyped closure parameter, implicit it, and @CompileStatic inference'() {
        given:
        StatelessArticle.withStatelessSession { session ->
            Transaction tx = session.beginTransaction()
            session.insert(new StatelessArticle(code: 'CS-1', title: 'Compiled Static', views: 42L))
            tx.commit()
        }

        when:
        StatelessCompileStaticHelper helper = new StatelessCompileStaticHelper()
        List<String> titles = helper.readTitlesWithoutExplicitType()
        CacheMode implicitItMode = helper.checkImplicitIt()
        CacheMode datastoreMode = helper.configureViaDatastore(datastore)
        boolean defaultConnOpen = helper.checkNamedConnectionViaDatastore(datastore)

        then:
        titles == ['Compiled Static']
        implicitItMode == CacheMode.IGNORE
        datastoreMode == CacheMode.GET
        defaultConnOpen
    }

    void 'withStatelessSession bypasses dirty checking, GORM events, validation, and auto-timestamping'() {
        given:
        StatelessAuditEntry.eventLog.clear()

        when: 'inserting via StatelessSession'
        Long statelessId = StatelessAuditEntry.withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            StatelessAuditEntry entry = new StatelessAuditEntry(label: 'stateless-row')
            Long id = (Long) ss.insert(entry)
            tx.commit()
            id
        }

        and: 'mutating an entity loaded from StatelessSession without calling update()'
        StatelessAuditEntry.withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            StatelessAuditEntry loaded = ss.get(StatelessAuditEntry, statelessId)
            loaded.label = 'mutated-without-update'
            tx.commit()
        }

        then: 'no GORM events or auto-timestamps ran, and the un-updated mutation was not flushed'
        StatelessAuditEntry.eventLog.isEmpty()
        StatelessAuditEntry reloaded = StatelessAuditEntry.withStatelessSession { StatelessSession ss ->
            ss.get(StatelessAuditEntry, statelessId)
        }
        reloaded.label == 'stateless-row'
        reloaded.dateCreated == null
        reloaded.lastUpdated == null

        when: 'saving through a normal stateful transaction'
        StatelessAuditEntry stateful = StatelessAuditEntry.withTransaction {
            new StatelessAuditEntry(label: 'stateful-row').save(flush: true, failOnError: true)
        }

        then: 'stateful persistence still triggers GORM events and auto-timestamping'
        StatelessAuditEntry.eventLog.contains('beforeInsert')
        StatelessAuditEntry.eventLog.contains('afterInsert')
        stateful.dateCreated != null
        stateful.lastUpdated != null
    }

    void 'withStatelessSession rolls back active transaction and closes session on exception'() {
        given:
        StatelessSession captured = null

        when:
        StatelessArticle.withStatelessSession { StatelessSession ss ->
            captured = ss
            ss.beginTransaction()
            ss.insert(new StatelessArticle(code: 'ROLLBACK-1', title: 'Should Rollback', views: 1L))
            throw new IllegalStateException('simulated failure')
        }

        then:
        IllegalStateException ex = thrown()
        ex.message == 'simulated failure'
        captured != null
        !captured.isOpen()

        and: 'the uncommitted insert was rolled back'
        StatelessArticle.withNewTransaction {
            StatelessArticle.countByCode('ROLLBACK-1')
        } == 0L
    }

    void 'withStatelessSession rolls back an uncommitted active transaction left open on normal return'() {
        given:
        StatelessSession captured = null

        when:
        String result = StatelessArticle.withStatelessSession { StatelessSession ss ->
            captured = ss
            ss.beginTransaction()
            ss.insert(new StatelessArticle(code: 'UNCOM-1', title: 'Never Committed', views: 1L))
            'done'
        }

        then:
        result == 'done'
        captured != null
        !captured.isOpen()
        StatelessArticle.withNewTransaction {
            StatelessArticle.countByCode('UNCOM-1')
        } == 0L
    }

    void 'withStatelessSession handles real database constraint failure cleanly without leaking sessions'() {
        given:
        StatelessSession captured = null

        when: 'inserting a value that overflows the physical varchar(10) column'
        StatelessArticle.withStatelessSession { StatelessSession ss ->
            captured = ss
            Transaction tx = ss.beginTransaction()
            ss.insert(new StatelessArticle(code: 'OK-BEFORE', title: 'Before Error', views: 1L))
            ss.insert(new StatelessArticle(code: 'WAY-TOO-LONG-CODE-VALUE', title: 'Overflow', views: 2L))
            tx.commit()
        }

        then:
        thrown(DataException)
        captured != null
        !captured.isOpen()

        and: 'earlier insert in the failed transaction was rolled back'
        StatelessArticle.withNewTransaction {
            StatelessArticle.countByCode('OK-BEFORE')
        } == 0L
    }

    void 'withStatelessSession tolerates caller closing the stateless session manually'() {
        when:
        boolean wasOpenBeforeClose = StatelessArticle.withStatelessSession { StatelessSession ss ->
            boolean open = ss.isOpen()
            ss.close()
            open
        }

        then:
        noExceptionThrown()
        wasOpenBeforeClose
    }

    void 'withStatelessSession does not eagerly checkout a JDBC connection when no SQL executes'() {
        given: 'a datastore backed by a DataSource that counts physical getConnection() calls'
        AtomicInteger connectionCheckouts = new AtomicInteger(0)
        String dbName = "h7_lazy_conn_${UUID.randomUUID().toString().replace('-', '')}"
        DriverManagerDataSource rawDs = new DriverManagerDataSource(
                "jdbc:h2:mem:${dbName};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", 'sa', ''
        )
        rawDs.driverClassName = 'org.h2.Driver'
        DataSource countingDs = new DelegatingDataSource(rawDs) {
            @Override
            Connection getConnection() {
                connectionCheckouts.incrementAndGet()
                return super.getConnection()
            }

            @Override
            Connection getConnection(String username, String password) {
                connectionCheckouts.incrementAndGet()
                return super.getConnection(username, password)
            }
        }
        HibernateDatastore countingDatastore = new HibernateDatastore(
                countingDs,
                DatastoreUtils.createPropertyResolver([
                        'dataSource.dbCreate'   : 'create-drop',
                        'hibernate.hbm2ddl.auto': 'create-drop'
                ]),
                new DefaultApplicationEventPublisher(),
                StatelessArticle
        )

        when: 'opening a StatelessSession without executing SQL or beginning a transaction'
        connectionCheckouts.set(0)
        CacheMode mode = countingDatastore.withStatelessSession { StatelessSession ss ->
            ss.setCacheMode(CacheMode.IGNORE)
            ss.getCacheMode()
        }

        then: 'zero JDBC connections were checked out'
        mode == CacheMode.IGNORE
        connectionCheckouts.get() == 0

        cleanup:
        countingDatastore?.close()
    }

    void 'withStatelessSession inside an outer withTransaction keeps outer dirty entities intact on commit'() {
        when: 'outer transaction creates an uncommitted entity and invokes withStatelessSession in the middle'
        StatelessArticle.withTransaction {
            StatelessArticle outer = new StatelessArticle(code: 'OUTER-1', title: 'Outer Pending', views: 1L)
            outer.save(failOnError: true)

            StatelessArticle.withStatelessSession { StatelessSession ss ->
                Transaction innerTx = ss.beginTransaction()
                ss.insert(new StatelessArticle(code: 'INNER-1', title: 'Inner Stateless', views: 2L))
                innerTx.commit()
            }

            // Modify the outer managed entity after withStatelessSession returns to verify the outer
            // Hibernate Session was never disconnected or corrupted.
            outer.title = 'Outer Updated Before Commit'
        }

        then: 'both outer and inner writes are persisted cleanly'
        StatelessArticle.withNewTransaction {
            StatelessArticle outer = StatelessArticle.findByCode('OUTER-1')
            StatelessArticle inner = StatelessArticle.findByCode('INNER-1')
            outer != null && outer.title == 'Outer Updated Before Commit' &&
                    inner != null && inner.title == 'Inner Stateless'
        }
    }

    void 'inner withStatelessSession failure does not roll back or corrupt an outer withTransaction'() {
        when:
        StatelessArticle.withTransaction {
            new StatelessArticle(code: 'OUTER-SAFE', title: 'Outer Survives', views: 5L).save(failOnError: true)

            try {
                StatelessArticle.withStatelessSession { StatelessSession ss ->
                    ss.beginTransaction()
                    ss.insert(new StatelessArticle(code: 'INNER-FAIL', title: 'Inner Fails', views: 9L))
                    throw new RuntimeException('inner boom')
                }
            } catch (RuntimeException ignored) {
                // handled by caller
            }
        }

        then: 'outer committed and inner rolled back independently'
        StatelessArticle.withNewTransaction {
            StatelessArticle.countByCode('OUTER-SAFE') == 1L &&
                    StatelessArticle.countByCode('INNER-FAIL') == 0L
        }
    }

    void 'outer withTransaction rollback does not roll back an already committed inner withStatelessSession'() {
        when:
        StatelessArticle.withTransaction { status ->
            new StatelessArticle(code: 'OUTER-RB', title: 'Outer Rolled Back', views: 1L).save(flush: true, failOnError: true)

            StatelessArticle.withStatelessSession { StatelessSession ss ->
                Transaction innerTx = ss.beginTransaction()
                ss.insert(new StatelessArticle(code: 'INNER-OK', title: 'Inner Committed', views: 2L))
                innerTx.commit()
            }

            status.setRollbackOnly()
        }

        then:
        StatelessArticle.withNewTransaction {
            StatelessArticle.countByCode('OUTER-RB') == 0L &&
                    StatelessArticle.countByCode('INNER-OK') == 1L
        }
    }

    void 'withStatelessSession inside withNewSession leaves the outer session bound and usable'() {
        given:
        Long outerId = StatelessArticle.withTransaction {
            new StatelessArticle(code: 'OSIV-1', title: 'Outer Read', views: 7L).save(flush: true, failOnError: true).id
        }

        when:
        List<String> titles = StatelessArticle.withNewSession { Session outerSession ->
            StatelessArticle before = outerSession.find(StatelessArticle, outerId)
            String statelessTitle = StatelessArticle.withStatelessSession { StatelessSession ss ->
                ss.get(StatelessArticle, outerId).title
            }
            StatelessArticle after = outerSession.find(StatelessArticle, outerId)
            assert outerSession.isOpen()
            assert before.is(after)
            [before.title, statelessTitle, after.title]
        }

        then:
        titles == ['Outer Read', 'Outer Read', 'Outer Read']
    }

    void 'withStatelessSession preserves outer named readOnly custom-isolation transaction metadata and synchronizations across nested withNewTransaction'() {
        given:
        DefaultTransactionDefinition outerDef = new DefaultTransactionDefinition()
        outerDef.setName('outer-readonly-tx')
        outerDef.setReadOnly(true)
        outerDef.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ)

        List<String> outerSyncCallbacks = []
        TransactionSynchronization outerSync = new TransactionSynchronization() {
            @Override
            void afterCompletion(int status) {
                outerSyncCallbacks.add("completed:${status}".toString())
            }
        }
        Map<String, Object> insideStateless = [:]
        Map<String, Object> afterStateless = [:]

        when:
        StatelessArticle.withTransaction(outerDef) {
            TransactionSynchronizationManager.registerSynchronization(outerSync)
            assert TransactionSynchronizationManager.isActualTransactionActive()
            assert TransactionSynchronizationManager.getCurrentTransactionName() == 'outer-readonly-tx'
            assert TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            assert TransactionSynchronizationManager.getCurrentTransactionIsolationLevel() == TransactionDefinition.ISOLATION_REPEATABLE_READ

            StatelessArticle.withStatelessSession { StatelessSession ss ->
                insideStateless.actualActive = TransactionSynchronizationManager.isActualTransactionActive()
                insideStateless.txName = TransactionSynchronizationManager.getCurrentTransactionName()
                insideStateless.readOnly = TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                insideStateless.isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()
                insideStateless.syncActive = TransactionSynchronizationManager.isSynchronizationActive()

                StatelessArticle.withNewTransaction {
                    new StatelessArticle(code: 'NEST-TX', title: 'Nested New Tx', views: 3L).save(flush: true, failOnError: true)
                }
            }

            afterStateless.actualActive = TransactionSynchronizationManager.isActualTransactionActive()
            afterStateless.txName = TransactionSynchronizationManager.getCurrentTransactionName()
            afterStateless.readOnly = TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            afterStateless.isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()
            afterStateless.syncActive = TransactionSynchronizationManager.isSynchronizationActive()
            afterStateless.hasOuterSync = TransactionSynchronizationManager.getSynchronizations().contains(outerSync)
        }

        then: 'inside withStatelessSession, all 4 outer metadata fields and synchronizations were cleared'
        !insideStateless.actualActive
        insideStateless.txName == null
        !insideStateless.readOnly
        insideStateless.isolation == null
        !insideStateless.syncActive

        and: 'after withStatelessSession returned, all 4 outer metadata fields and synchronizations were intact'
        afterStateless.actualActive
        afterStateless.txName == 'outer-readonly-tx'
        afterStateless.readOnly
        afterStateless.isolation == TransactionDefinition.ISOLATION_REPEATABLE_READ
        afterStateless.syncActive
        afterStateless.hasOuterSync

        and: 'outer synchronization completed normally and nested withNewTransaction persisted its row'
        outerSyncCallbacks == ["completed:${TransactionSynchronization.STATUS_COMMITTED}".toString()]
        StatelessArticle.withNewTransaction {
            StatelessArticle.countByCode('NEST-TX')
        } == 1L
    }

    void 'openStatelessSession on HibernateDatastore returns a real AutoCloseable StatelessSession'() {
        when:
        boolean ok = false
        try (StatelessSession ss = datastore.openStatelessSession()) {
            ok = ss instanceof StatelessSession && ss.isOpen()
        }

        then:
        ok
    }
}

@CompileStatic
class StatelessCompileStaticHelper {

    List<String> readTitlesWithoutExplicitType() {
        StatelessArticle.withStatelessSession { session ->
            session.setCacheMode(CacheMode.IGNORE)
            session.setJdbcBatchSize(50)
            session.createSelectionQuery('select a.title from StatelessArticle a', String).list()
        }
    }

    CacheMode checkImplicitIt() {
        StatelessArticle.withStatelessSession {
            it.setCacheMode(CacheMode.IGNORE)
            it.getCacheMode()
        }
    }

    CacheMode configureViaDatastore(HibernateDatastore datastore) {
        datastore.withStatelessSession { session ->
            session.setCacheMode(CacheMode.GET)
            session.getCacheMode()
        }
    }

    boolean checkNamedConnectionViaDatastore(HibernateDatastore datastore) {
        datastore.withStatelessSession('default') { session ->
            session.isOpen()
        }
    }
}

@Entity
class StatelessArticle implements HibernateEntity<StatelessArticle> {
    Long id
    String code
    String title
    Long views

    static mapping = {
        code length: 10
    }
}

@Entity
class StatelessAuditEntry implements HibernateEntity<StatelessAuditEntry> {
    static final List<String> eventLog = Collections.synchronizedList(new ArrayList<String>())

    Long id
    String label
    Date dateCreated
    Date lastUpdated

    def beforeInsert() {
        eventLog.add('beforeInsert')
    }

    def afterInsert() {
        eventLog.add('afterInsert')
    }

    def beforeUpdate() {
        eventLog.add('beforeUpdate')
    }

    def afterUpdate() {
        eventLog.add('afterUpdate')
    }
}
