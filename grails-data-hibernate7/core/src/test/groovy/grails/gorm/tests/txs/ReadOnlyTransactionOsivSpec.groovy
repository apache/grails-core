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
package grails.gorm.tests.txs

import java.sql.Connection
import javax.sql.DataSource
import org.hibernate.FlushMode
import org.hibernate.HibernateException
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.Transaction
import org.hibernate.cfg.AvailableSettings
import org.hibernate.stat.Statistics
import org.springframework.jdbc.datasource.ConnectionHolder
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.support.DefaultTransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import grails.gorm.dirty.checking.DirtyCheck
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.GrailsHibernateTransactionManager
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.support.hibernate7.HibernateTransactionManager
import org.grails.orm.hibernate.support.hibernate7.SessionFactoryUtils
import org.grails.orm.hibernate.support.hibernate7.SessionHolder

/**
 * Verifies that {@link ReadOnly} / {@code @Transactional(readOnly = true)} propagates Hibernate's
 * {@code defaultReadOnly} mode under Open Session in View (OSIV), restores the pre-bound session
 * state after commit or rollback, skips dirty-checking activation for read-only entities, and
 * defaults {@code hibernate.query.in_clause_parameter_padding} to {@code true}.
 */
class ReadOnlyTransactionOsivSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(OsivReadOnlyItem, OsivDynamicItem, OsivDynamicCategory)

    @Shared
    OsivReadOnlyItemService service = new OsivReadOnlyItemService(datastore)

    void setup() {
        OsivReadOnlyItem.withNewTransaction {
            OsivDynamicItem.executeUpdate('delete from OsivDynamicItem')
            OsivDynamicCategory.executeUpdate('delete from OsivDynamicCategory')
            OsivReadOnlyItem.executeUpdate('delete from OsivReadOnlyItem')
            (1..7).each { int idx ->
                new OsivReadOnlyItem(
                        name: "item-$idx",
                        detail: new OsivReadOnlyDetail(summary: "summary-$idx")
                ).save(failOnError: true, flush: true)
            }
        }
    }

    private <T> T withOsivSession(boolean defaultReadOnly = false, FlushMode flushMode = FlushMode.COMMIT, Closure<T> action) {
        datastore.withNewSession { Session osivSession ->
            osivSession.setHibernateFlushMode(flushMode)
            osivSession.setDefaultReadOnly(defaultReadOnly)
            action.call(osivSession)
        }
    }

    void "read-only transaction under OSIV loads entities read-only, skips dirty tracking, and restores session state"() {
        given:
        Long firstId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        Long secondId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-2').id }

        when: "running a @ReadOnly service method with a pre-bound OSIV session"
        Map observed = withOsivSession { Session osivSession ->
            Map inside = service.inspectReadOnlyLoad(firstId)
            boolean afterDefaultReadOnly = osivSession.isDefaultReadOnly()
            FlushMode afterFlushMode = osivSession.getHibernateFlushMode()

            // Subsequent @Transactional write in the SAME OSIV session must work cleanly
            osivSession.clear()
            boolean insideWriteDefaultReadOnly = service.updateItemName(secondId, 'updated-item-2')
            boolean afterWriteDefaultReadOnly = osivSession.isDefaultReadOnly()

            [
                    inside: inside,
                    afterDefaultReadOnly: afterDefaultReadOnly,
                    afterFlushMode: afterFlushMode,
                    insideWriteDefaultReadOnly: insideWriteDefaultReadOnly,
                    afterWriteDefaultReadOnly: afterWriteDefaultReadOnly
            ]
        }

        then: "inside @ReadOnly the session was defaultReadOnly with MANUAL flush mode and entities were read-only without dirty tracking"
        observed.inside.defaultReadOnly == true
        observed.inside.flushMode == FlushMode.MANUAL
        observed.inside.listAllReadOnly == true
        observed.inside.getReadOnly == true
        observed.inside.findByReadOnly == true
        observed.inside.whereReadOnly == true
        observed.inside.criteriaReadOnly == true
        observed.inside.hqlReadOnly == true
        observed.inside.isDirtyAfterLoad == false
        observed.inside.dirtyPropertyNamesAfterMutation == []
        observed.inside.originalValueAfterMutation == null
        observed.inside.embeddedDirtyPropertyNamesAfterMutation == []

        and: "after @ReadOnly completed the OSIV session defaultReadOnly and flush mode were restored"
        observed.afterDefaultReadOnly == false
        observed.afterFlushMode == FlushMode.COMMIT

        and: "a subsequent read-write @Transactional in the same OSIV session persisted its changes"
        observed.insideWriteDefaultReadOnly == false
        observed.afterWriteDefaultReadOnly == false
        OsivReadOnlyItem.withNewTransaction {
            OsivReadOnlyItem.get(firstId).name == 'item-1' &&
                    OsivReadOnlyItem.get(secondId).name == 'updated-item-2'
        }
    }

    void "exception and rollback inside @ReadOnly under OSIV still restores defaultReadOnly and flush mode"() {
        given:
        Long itemId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }

        when:
        Map state = withOsivSession { Session osivSession ->
            boolean threw = false
            try {
                service.failInsideReadOnly(itemId)
            } catch (IllegalStateException expected) {
                threw = (expected.message == 'boom-readonly')
            }
            boolean afterRollbackReadOnly = osivSession.isDefaultReadOnly()
            FlushMode afterRollbackFlushMode = osivSession.getHibernateFlushMode()

            // Verify a follow-up write transaction on the same OSIV session succeeds
            service.updateItemName(itemId, 'after-rollback-write')
            [
                    threw: threw,
                    afterRollbackReadOnly: afterRollbackReadOnly,
                    afterRollbackFlushMode: afterRollbackFlushMode
            ]
        }

        then:
        state.threw == true
        state.afterRollbackReadOnly == false
        state.afterRollbackFlushMode == FlushMode.COMMIT
        OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.get(itemId).name } == 'after-rollback-write'
    }

    void "nested and REQUIRES_NEW transactions preserve defaultReadOnly boundaries under OSIV"() {
        given:
        Long itemId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        Long item2Id = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-2').id }

        when: "outer read-write joins inner @ReadOnly (REQUIRED), and outer @ReadOnly calls inner REQUIRES_NEW write"
        Map result = withOsivSession { Session osivSession ->
            Map rwOuter = service.outerWriteCallingInnerReadOnlyRequired(itemId, 'rw-outer-updated')
            Map roOuter = service.outerReadOnlyCallingInnerRequiresNewWrite(item2Id, 'requires-new-updated')
            [
                    rwOuter: rwOuter,
                    roOuter: roOuter,
                    finalDefaultReadOnly: osivSession.isDefaultReadOnly()
            ]
        }

        then: "inner @ReadOnly joining outer read-write does not flip outer session to read-only"
        result.rwOuter.outerDefaultReadOnly == false
        result.rwOuter.innerDefaultReadOnly == false

        and: "outer @ReadOnly stays read-only while inner REQUIRES_NEW opens a writable session"
        result.roOuter.outerBeforeInner == true
        result.roOuter.innerRequiresNewDefaultReadOnly == false
        result.roOuter.outerAfterInner == true

        and: "OSIV session is restored to writable and both writes persisted"
        result.finalDefaultReadOnly == false
        OsivReadOnlyItem.withNewTransaction {
            OsivReadOnlyItem.get(itemId).name == 'rw-outer-updated' &&
                    OsivReadOnlyItem.get(item2Id).name == 'requires-new-updated'
        }
    }

    void "read-write transaction on a read-only OSIV session temporarily enables writes and restores defaultReadOnly true"() {
        given:
        Long itemId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }

        when:
        Map result = withOsivSession(true, FlushMode.MANUAL) { Session osivSession ->
            boolean insideReadOnly = service.readOnlyDefaultReadOnlyFlag()
            boolean afterReadOnly = osivSession.isDefaultReadOnly()
            boolean insideWrite = service.updateItemName(itemId, 'written-from-readonly-osiv')
            boolean afterWrite = osivSession.isDefaultReadOnly()
            [
                    insideReadOnly: insideReadOnly,
                    afterReadOnly: afterReadOnly,
                    insideWrite: insideWrite,
                    afterWrite: afterWrite
            ]
        }

        then:
        result.insideReadOnly == true
        result.afterReadOnly == true
        result.insideWrite == false
        result.afterWrite == true
        OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.get(itemId).name } == 'written-from-readonly-osiv'
    }

    void "Domain.read(id), readOnly queries, and OSIV @ReadOnly entities handle promotion and save with or without validation"() {
        given:
        Long id1 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        Long id2 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-2').id }
        Long id3 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-3').id }
        Long id4 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-4').id }
        Long id5 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-5').id }
        Statistics stats = datastore.sessionFactory.statistics
        stats.statisticsEnabled = true
        stats.clear()

        when: "1) Domain.read(id) -> setReadOnly(false) -> flush() without mutation emits zero UPDATEs and keeps version unchanged"
        Map unchangedCheck = OsivReadOnlyItem.withNewTransaction {
            Session s = datastore.sessionFactory.currentSession
            OsivReadOnlyItem item = OsivReadOnlyItem.read(id1)
            boolean readOnly = s.isReadOnly(item)
            long initialVersion = item.version
            stats.clear()
            s.setReadOnly(item, false)
            s.flush()
            [
                    readOnly: readOnly,
                    initialVersion: initialVersion,
                    versionAfterFlush: item.version,
                    updateCount: stats.entityUpdateCount
            ]
        }

        and: "2) Domain.read(id) -> setReadOnly(false) -> mutate -> flush() persists the change"
        Map promoteThenMutateCheck = OsivReadOnlyItem.withNewTransaction {
            Session s = datastore.sessionFactory.currentSession
            OsivReadOnlyItem item = OsivReadOnlyItem.read(id2)
            boolean readOnly = s.isReadOnly(item)
            boolean dirtyBefore = item.isDirty()
            stats.clear()
            s.setReadOnly(item, false)
            item.name = 'promoted-then-mutated'
            item.detail.summary = 'promoted-summary'
            s.flush()
            [
                    readOnly: readOnly,
                    dirtyBefore: dirtyBefore,
                    updateCount: stats.entityUpdateCount
            ]
        }

        and: "3) query with readOnly: true -> setReadOnly(false) -> mutate -> flush() persists the change"
        Map queryCheck = OsivReadOnlyItem.withNewTransaction {
            Session s = datastore.sessionFactory.currentSession
            OsivReadOnlyItem item = OsivReadOnlyItem.executeQuery(
                    'from OsivReadOnlyItem i where i.id = :id', [id: id3], [readOnly: true]
            )[0] as OsivReadOnlyItem
            boolean readOnly = s.isReadOnly(item)
            stats.clear()
            s.setReadOnly(item, false)
            item.name = 'query-readonly-then-flushed'
            s.flush()
            [readOnly: readOnly, updateCount: stats.entityUpdateCount]
        }

        and: "4) OSIV @ReadOnly -> mutate in subsequent writable @Transactional -> save(flush: true) persists"
        long saveValidateTrueUpdates = withOsivSession {
            OsivReadOnlyItem item = service.readItemById(id4)
            stats.clear()
            service.mutateAndSaveExistingInstance(item, 'osiv-readonly-then-saved', 'summary-saved-validated')
            stats.entityUpdateCount
        }

        and: "5) OSIV @ReadOnly -> mutate in subsequent writable @Transactional -> save(validate: false, flush: true) persists"
        long saveValidateFalseUpdates = withOsivSession {
            OsivReadOnlyItem item = service.readItemById(id5)
            stats.clear()
            service.mutateAndSaveWithoutValidation(item, 'osiv-readonly-saved-no-validate', 'summary-saved-no-validate')
            stats.entityUpdateCount
        }

        then: "unchanged read-only promotion triggers zero UPDATEs and keeps version unchanged"
        unchangedCheck.readOnly == true
        unchangedCheck.updateCount == 0L
        unchangedCheck.versionAfterFlush == unchangedCheck.initialVersion

        and: "promoted-then-mutated and readOnly-query-then-promoted each execute one UPDATE"
        promoteThenMutateCheck.readOnly == true
        promoteThenMutateCheck.dirtyBefore == false
        promoteThenMutateCheck.updateCount == 1L
        queryCheck.readOnly == true
        queryCheck.updateCount == 1L

        and: "both save(flush: true) and save(validate: false, flush: true) under OSIV execute one UPDATE"
        saveValidateTrueUpdates == 1L
        saveValidateFalseUpdates == 1L

        and: "fresh-session reload confirms all persisted values and unchanged version for item-1"
        OsivReadOnlyItem.withNewTransaction {
            OsivReadOnlyItem r1 = OsivReadOnlyItem.get(id1)
            OsivReadOnlyItem r2 = OsivReadOnlyItem.get(id2)
            OsivReadOnlyItem r3 = OsivReadOnlyItem.get(id3)
            OsivReadOnlyItem r4 = OsivReadOnlyItem.get(id4)
            OsivReadOnlyItem r5 = OsivReadOnlyItem.get(id5)
            r1.name == 'item-1' &&
                    r1.version == unchangedCheck.initialVersion &&
                    r2.name == 'promoted-then-mutated' &&
                    r2.detail.summary == 'promoted-summary' &&
                    r3.name == 'query-readonly-then-flushed' &&
                    r4.name == 'osiv-readonly-then-saved' &&
                    r4.detail.summary == 'summary-saved-validated' &&
                    r5.name == 'osiv-readonly-saved-no-validate' &&
                    r5.detail.summary == 'summary-saved-no-validate'
        }

        cleanup:
        stats.statisticsEnabled = false
    }

    void "failure during prepareSessionForTransaction in doBegin restores defaultReadOnly, flushMode, and transaction state on OSIV session"() {
        given:
        Long itemId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        DefaultTransactionDefinition readOnlyDef = new DefaultTransactionDefinition()
        readOnlyDef.setReadOnly(true)

        GrailsHibernateTransactionManager failingTxManager = new FailingPrepareSessionTransactionManager(
                datastore.sessionFactory,
                datastore.dataSource,
                applySuperFirst
        )

        when: "starting a read-only transaction under OSIV fails inside prepareSessionForTransaction"
        Map observed = withOsivSession(false, FlushMode.COMMIT) { Session osivSession ->
            Throwable caught = null
            try {
                new TransactionTemplate(failingTxManager, readOnlyDef).execute {
                    OsivReadOnlyItem.get(itemId)
                }
            } catch (Throwable expected) {
                caught = expected
            }

            boolean restoredDefaultReadOnly = osivSession.isDefaultReadOnly()
            FlushMode restoredFlushMode = osivSession.getHibernateFlushMode()
            boolean txStillActive = osivSession.getTransaction().isActive()

            // A subsequent writable transaction on the same OSIV session must succeed cleanly
            service.updateItemName(itemId, "recovered-after-begin-failure-${applySuperFirst}")
            [
                    caught: caught,
                    restoredDefaultReadOnly: restoredDefaultReadOnly,
                    restoredFlushMode: restoredFlushMode,
                    txStillActive: txStillActive
            ]
        }

        then:
        observed.caught instanceof CannotCreateTransactionException
        observed.caught.cause instanceof HibernateException
        observed.caught.cause.message == 'simulated prepareSessionForTransaction failure'
        observed.restoredDefaultReadOnly == false
        observed.restoredFlushMode == FlushMode.COMMIT
        observed.txStillActive == false
        OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.get(itemId).name } == "recovered-after-begin-failure-${applySuperFirst}"

        where:
        applySuperFirst << [false, true]
    }

    void "failure during writable prepareSessionForTransaction restores pre-bound flushMode and defaultReadOnly"() {
        given:
        Long itemId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        DefaultTransactionDefinition writableDef = new DefaultTransactionDefinition()
        writableDef.setReadOnly(false)

        GrailsHibernateTransactionManager failingTxManager = new FailingPrepareSessionTransactionManager(
                datastore.sessionFactory,
                datastore.dataSource,
                true,
                FlushMode.COMMIT
        )

        when: "starting a writable transaction with defaultFlushMode=COMMIT fails after changing an AUTO OSIV session"
        Map observed = withOsivSession(true, FlushMode.AUTO) { Session osivSession ->
            Throwable caught = null
            try {
                new TransactionTemplate(failingTxManager, writableDef).execute {
                    OsivReadOnlyItem.get(itemId)
                }
            } catch (Throwable expected) {
                caught = expected
            }

            [
                    caught: caught,
                    restoredDefaultReadOnly: osivSession.isDefaultReadOnly(),
                    restoredFlushMode: osivSession.getHibernateFlushMode(),
                    txStillActive: osivSession.getTransaction().isActive()
            ]
        }

        then:
        observed.caught instanceof CannotCreateTransactionException
        observed.caught.cause instanceof HibernateException
        observed.restoredDefaultReadOnly == true
        observed.restoredFlushMode == FlushMode.AUTO
        observed.txStillActive == false
    }

    void "failure in doBegin after Hibernate transaction begins rolls back transaction, preserves pre-existing ConnectionHolder, and restores OSIV session"() {
        given:
        Long itemId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        DefaultTransactionDefinition readOnlyDef = new DefaultTransactionDefinition()
        readOnlyDef.setReadOnly(true)
        DataSource txDataSource = ((HibernateTransactionManager) datastore.transactionManager).getDataSource()
        assert txDataSource != null
        Connection rawConn = txDataSource.getConnection()
        ConnectionHolder preExistingHolder = new ConnectionHolder(rawConn)
        preExistingHolder.setSynchronizedWithTransaction(true)
        Session osivSession = datastore.sessionFactory.openSession()
        osivSession.setHibernateFlushMode(FlushMode.COMMIT)
        osivSession.setDefaultReadOnly(false)
        FailingSetTransactionSessionHolder failingHolder = new FailingSetTransactionSessionHolder(osivSession)
        TransactionSynchronizationManager.bindResource(datastore.sessionFactory, failingHolder)
        TransactionSynchronizationManager.bindResource(txDataSource, preExistingHolder)

        when: "doBegin throws from SessionHolder.setTransaction after hibTxStarted is true and before connectionHolderBound is true"
        Throwable caught = null
        boolean txActiveAfterFailure
        boolean holderHasTxAfterFailure
        boolean preExistingPreserved
        boolean restoredDefaultReadOnly
        FlushMode restoredFlushMode
        try {
            try {
                try {
                    new TransactionTemplate(datastore.transactionManager, readOnlyDef).execute {
                        OsivReadOnlyItem.get(itemId)
                    }
                } catch (Throwable expected) {
                    caught = expected
                }
                txActiveAfterFailure = osivSession.getTransaction().isActive()
                holderHasTxAfterFailure = (failingHolder.getTransaction() != null)
                preExistingPreserved = TransactionSynchronizationManager.getResource(txDataSource).is(preExistingHolder)
                restoredDefaultReadOnly = osivSession.isDefaultReadOnly()
                restoredFlushMode = osivSession.getHibernateFlushMode()
            } finally {
                if (TransactionSynchronizationManager.hasResource(txDataSource)) {
                    TransactionSynchronizationManager.unbindResource(txDataSource)
                }
            }

            // A subsequent writable transaction on the same OSIV session must succeed cleanly
            service.updateItemName(itemId, 'recovered-after-post-begin-conflict')
        } finally {
            if (TransactionSynchronizationManager.hasResource(datastore.sessionFactory)) {
                TransactionSynchronizationManager.unbindResource(datastore.sessionFactory)
            }
            SessionFactoryUtils.closeSession(osivSession)
            if (!rawConn.isClosed()) {
                rawConn.close()
            }
        }

        then:
        caught instanceof CannotCreateTransactionException
        caught.cause instanceof HibernateException
        caught.cause.message == 'simulated setTransaction failure after tx begin'
        failingHolder.txWasActiveBeforeThrow == true
        txActiveAfterFailure == false
        holderHasTxAfterFailure == false
        preExistingPreserved == true
        restoredDefaultReadOnly == false
        restoredFlushMode == FlushMode.COMMIT
        OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.get(itemId).name } == 'recovered-after-post-begin-conflict'
    }

    void "failure in doBegin after Hibernate transaction begins and owned ConnectionHolder is bound rolls back, unbinds owned ConnectionHolder, and recovers OSIV session"() {
        given:
        Long itemId = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        DefaultTransactionDefinition readOnlyDef = new DefaultTransactionDefinition()
        readOnlyDef.setReadOnly(true)
        DataSource txDataSource = ((HibernateTransactionManager) datastore.transactionManager).getDataSource()
        assert txDataSource != null
        Session osivSession = datastore.sessionFactory.openSession()
        osivSession.setHibernateFlushMode(FlushMode.COMMIT)
        osivSession.setDefaultReadOnly(false)
        FailingSynchronizationSessionHolder failingHolder = new FailingSynchronizationSessionHolder(osivSession, txDataSource)
        TransactionSynchronizationManager.bindResource(datastore.sessionFactory, failingHolder)

        when: "doBegin throws after hibTxStarted and connectionHolderBound are both true"
        Throwable caught = null
        boolean txActiveAfterFailure
        boolean holderHasTxAfterFailure
        boolean dataSourceUnboundAfterFailure
        boolean restoredDefaultReadOnly
        FlushMode restoredFlushMode
        try {
            try {
                new TransactionTemplate(datastore.transactionManager, readOnlyDef).execute {
                    OsivReadOnlyItem.get(itemId)
                }
            } catch (Throwable expected) {
                caught = expected
            }
            txActiveAfterFailure = osivSession.getTransaction().isActive()
            holderHasTxAfterFailure = (failingHolder.getTransaction() != null)
            dataSourceUnboundAfterFailure = (TransactionSynchronizationManager.getResource(txDataSource) == null)
            restoredDefaultReadOnly = osivSession.isDefaultReadOnly()
            restoredFlushMode = osivSession.getHibernateFlushMode()

            // A subsequent writable transaction on the same OSIV session must succeed cleanly
            service.updateItemName(itemId, 'recovered-after-owned-holder-cleanup')
        } finally {
            if (TransactionSynchronizationManager.hasResource(datastore.sessionFactory)) {
                TransactionSynchronizationManager.unbindResource(datastore.sessionFactory)
            }
            SessionFactoryUtils.closeSession(osivSession)
        }

        then:
        caught instanceof CannotCreateTransactionException
        caught.cause instanceof HibernateException
        caught.cause.message == 'simulated post-bind synchronization failure'
        failingHolder.txWasActiveBeforeThrow == true
        failingHolder.conHolderWasBoundBeforeThrow == true
        txActiveAfterFailure == false
        holderHasTxAfterFailure == false
        dataSourceUnboundAfterFailure == true
        restoredDefaultReadOnly == false
        restoredFlushMode == FlushMode.COMMIT
        OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.get(itemId).name } == 'recovered-after-owned-holder-cleanup'
    }

    void "dynamicUpdate entity loaded read-only under OSIV preserves pre-promotion changes across save(flush: false) and subsequent setters"() {
        given:
        Map ids = OsivDynamicItem.withNewTransaction {
            OsivDynamicCategory cat1 = new OsivDynamicCategory(label: 'cat-1').save(failOnError: true, flush: true)
            OsivDynamicCategory cat2 = new OsivDynamicCategory(label: 'cat-2').save(failOnError: true, flush: true)
            OsivDynamicItem item1 = new OsivDynamicItem(
                    title: 'orig-title-1',
                    author: 'orig-author-1',
                    detail: new OsivReadOnlyDetail(summary: 'orig-summary-1'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            OsivDynamicItem item2 = new OsivDynamicItem(
                    title: 'orig-title-2',
                    author: 'orig-author-2',
                    detail: new OsivReadOnlyDetail(summary: 'orig-summary-2'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            OsivDynamicItem item3 = new OsivDynamicItem(
                    title: 'orig-title-3',
                    author: 'orig-author-3',
                    detail: new OsivReadOnlyDetail(summary: 'orig-summary-3'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            OsivDynamicItem item4 = new OsivDynamicItem(
                    title: 'orig-title-4',
                    author: 'orig-author-4',
                    detail: new OsivReadOnlyDetail(summary: 'orig-summary-4'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            OsivDynamicItem item5 = new OsivDynamicItem(
                    title: 'orig-title-5',
                    author: 'orig-author-5',
                    detail: new OsivReadOnlyDetail(summary: 'orig-summary-5'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            [cat1: cat1.id, cat2: cat2.id, item1: item1.id, item2: item2.id, item3: item3.id, item4: item4.id, item5: item5.id]
        }
        Statistics stats = datastore.sessionFactory.statistics
        stats.statisticsEnabled = true
        stats.clear()

        when: "1) change title -> save(flush: false) -> change author -> commit"
        List<String> dirtyNamesAfterSecondSetter = withOsivSession {
            OsivDynamicItem item = service.readDynamicItemById(ids.item1)
            service.mutateTitleSaveDeferredThenMutateAuthor(item, 'new-title-1', 'new-author-1')
        }

        and: "2) change embedded detail -> save(flush: false) -> change author -> commit"
        withOsivSession {
            OsivDynamicItem item = service.readDynamicItemById(ids.item2)
            service.mutateDetailSaveDeferredThenMutateAuthor(item, 'new-summary-2', 'new-author-2')
        }

        and: "3) change title -> save(flush: false) -> change embedded detail -> commit"
        withOsivSession {
            OsivDynamicItem item = service.readDynamicItemById(ids.item3)
            service.mutateTitleSaveDeferredThenMutateDetail(item, 'new-title-3', 'new-summary-3')
        }

        and: "4) change ManyToOne category -> save(flush: false) -> change author -> commit on read-only loaded item"
        withOsivSession {
            OsivDynamicItem item = service.readDynamicItemById(ids.item4)
            service.mutateCategorySaveDeferredThenMutateAuthor(item, ids.cat2 as Long, 'new-author-4')
        }

        and: "5) unchanged read-only loaded dynamicUpdate item saved with save(flush: true) emits zero UPDATEs"
        Map unchangedResult = withOsivSession {
            OsivDynamicItem item = service.readDynamicItemById(ids.item5)
            long initialVersion = item.version
            stats.clear()
            service.saveDynamicItemUnchanged(item)
            [
                    initialVersion: initialVersion,
                    unchangedUpdates: stats.entityUpdateCount,
                    versionAfterUnchanged: item.version
            ]
        }

        then:
        dirtyNamesAfterSecondSetter.containsAll(['title', 'author'])
        unchangedResult.unchangedUpdates == 0L
        unchangedResult.versionAfterUnchanged == unchangedResult.initialVersion

        and: "fresh-session reload confirms all pre-promotion and post-save changes persisted"
        OsivDynamicItem.withNewTransaction {
            OsivDynamicItem r1 = OsivDynamicItem.get(ids.item1)
            OsivDynamicItem r2 = OsivDynamicItem.get(ids.item2)
            OsivDynamicItem r3 = OsivDynamicItem.get(ids.item3)
            OsivDynamicItem r4 = OsivDynamicItem.get(ids.item4)
            OsivDynamicItem r5 = OsivDynamicItem.get(ids.item5)
            r1.title == 'new-title-1' &&
                    r1.author == 'new-author-1' &&
                    r2.detail.summary == 'new-summary-2' &&
                    r2.author == 'new-author-2' &&
                    r3.title == 'new-title-3' &&
                    r3.detail.summary == 'new-summary-3' &&
                    r4.category.id == ids.cat2 &&
                    r4.author == 'new-author-4' &&
                    r5.title == 'orig-title-5' &&
                    r5.version == unchangedResult.initialVersion
        }

        cleanup:
        stats.statisticsEnabled = false
    }

    void "hibernate.hibernateDirtyChecking true with version false persists explicit save and deferred save(flush: false) after OSIV read-only load"() {
        given:
        HibernateDatastore nativeDatastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver([
                        'dataSource.url': 'jdbc:h2:mem:osivNativeDirtyCheckingTest;DB_CLOSE_DELAY=-1',
                        'dataSource.dbCreate': 'create-drop',
                        'hibernate.hibernateDirtyChecking': 'true'
                ]),
                OsivNativeVersionlessItem,
                OsivNativeCategory
        )
        DefaultTransactionDefinition readOnlyDef = new DefaultTransactionDefinition()
        readOnlyDef.setReadOnly(true)
        DefaultTransactionDefinition writeDef = new DefaultTransactionDefinition()
        writeDef.setReadOnly(false)
        Statistics nativeStats = nativeDatastore.sessionFactory.statistics
        nativeStats.statisticsEnabled = true

        Map ids = new TransactionTemplate(nativeDatastore.transactionManager, writeDef).execute {
            OsivNativeCategory cat1 = new OsivNativeCategory(label: 'native-cat-1').save(failOnError: true, flush: true)
            OsivNativeCategory cat2 = new OsivNativeCategory(label: 'native-cat-2').save(failOnError: true, flush: true)
            OsivNativeVersionlessItem i1 = new OsivNativeVersionlessItem(
                    name: 'native-1',
                    author: 'author-1',
                    detail: new OsivReadOnlyDetail(summary: 'native-summary-1'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            OsivNativeVersionlessItem i2 = new OsivNativeVersionlessItem(
                    name: 'native-2',
                    author: 'author-2',
                    detail: new OsivReadOnlyDetail(summary: 'native-summary-2'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            OsivNativeVersionlessItem i3 = new OsivNativeVersionlessItem(
                    name: 'native-3',
                    author: 'author-3',
                    detail: new OsivReadOnlyDetail(summary: 'native-summary-3'),
                    category: cat1
            ).save(failOnError: true, flush: true)
            [cat1: cat1.id, cat2: cat2.id, i1: i1.id, i2: i2.id, i3: i3.id]
        }

        when: "1) versionless entity loaded read-only under OSIV, mutated, and saved with save(validate: false, flush: true)"
        long validateFalseUpdates = nativeDatastore.withNewSession { Session osivSession ->
            osivSession.setHibernateFlushMode(FlushMode.COMMIT)
            osivSession.setDefaultReadOnly(false)
            OsivNativeVersionlessItem item = new TransactionTemplate(nativeDatastore.transactionManager, readOnlyDef).execute {
                OsivNativeVersionlessItem loaded = OsivNativeVersionlessItem.get(ids.i1)
                assert osivSession.isReadOnly(loaded)
                loaded
            }
            nativeStats.clear()
            new TransactionTemplate(nativeDatastore.transactionManager, writeDef).execute {
                item.name = 'native-1-updated'
                item.detail.summary = 'native-summary-1-updated'
                item.category = OsivNativeCategory.get(ids.cat2)
                item.save(validate: false, flush: true)
            }
            nativeStats.entityUpdateCount
        }

        and: "2) versionless + dynamicUpdate entity loaded read-only under OSIV, mutated, save(flush: false), then another field mutated before commit"
        long deferredUpdates = nativeDatastore.withNewSession { Session osivSession ->
            osivSession.setHibernateFlushMode(FlushMode.COMMIT)
            osivSession.setDefaultReadOnly(false)
            OsivNativeVersionlessItem item = new TransactionTemplate(nativeDatastore.transactionManager, readOnlyDef).execute {
                OsivNativeVersionlessItem loaded = OsivNativeVersionlessItem.get(ids.i2)
                assert osivSession.isReadOnly(loaded)
                loaded
            }
            nativeStats.clear()
            new TransactionTemplate(nativeDatastore.transactionManager, writeDef).execute {
                item.name = 'native-2-updated'
                item.save(validate: false, flush: false)
                item.author = 'author-2-updated'
            }
            nativeStats.entityUpdateCount
        }

        and: "3) unchanged versionless entity loaded read-only under OSIV and saved with save(validate: false, flush: true) emits zero UPDATEs"
        long unchangedUpdates = nativeDatastore.withNewSession { Session osivSession ->
            osivSession.setHibernateFlushMode(FlushMode.COMMIT)
            osivSession.setDefaultReadOnly(false)
            OsivNativeVersionlessItem item = new TransactionTemplate(nativeDatastore.transactionManager, readOnlyDef).execute {
                OsivNativeVersionlessItem.get(ids.i3)
            }
            nativeStats.clear()
            new TransactionTemplate(nativeDatastore.transactionManager, writeDef).execute {
                item.save(validate: false, flush: true)
            }
            nativeStats.entityUpdateCount
        }

        then:
        validateFalseUpdates == 1L
        deferredUpdates == 1L
        unchangedUpdates == 0L

        and: "fresh-session reload confirms all versionless updates persisted"
        new TransactionTemplate(nativeDatastore.transactionManager, writeDef).execute {
            OsivNativeVersionlessItem r1 = OsivNativeVersionlessItem.get(ids.i1)
            OsivNativeVersionlessItem r2 = OsivNativeVersionlessItem.get(ids.i2)
            OsivNativeVersionlessItem r3 = OsivNativeVersionlessItem.get(ids.i3)
            r1.name == 'native-1-updated' &&
                    r1.detail.summary == 'native-summary-1-updated' &&
                    r1.category.id == ids.cat2 &&
                    r2.name == 'native-2-updated' &&
                    r2.author == 'author-2-updated' &&
                    r3.name == 'native-3' &&
                    r3.author == 'author-3'
        }

        cleanup:
        nativeStats.statisticsEnabled = false
        nativeDatastore?.close()
    }

    void "hibernate.query.in_clause_parameter_padding defaults to true on SessionFactory and can be overridden to false"() {
        given:
        Object defaultProperty = datastore.sessionFactory.properties[AvailableSettings.IN_CLAUSE_PARAMETER_PADDING]
        List<Long> allIds = OsivReadOnlyItem.withNewTransaction {
            OsivReadOnlyItem.list(sort: 'id')*.id
        }
        Statistics defaultStats = datastore.sessionFactory.statistics
        defaultStats.statisticsEnabled = true
        defaultStats.clear()

        when: "querying with varying IN-clause sizes (1, 2, 3, 5, 7) and checking query plan cache reuse across sizes 3 and 4"
        List<Integer> counts = OsivReadOnlyItem.withNewTransaction {
            [1, 2, 3, 5, 7].collect { int n ->
                List<Long> subset = allIds.take(n)
                int criteriaCount = OsivReadOnlyItem.createCriteria().list {
                    'in'('id', subset)
                }.size()
                int getAllCount = OsivReadOnlyItem.getAll(subset).size()
                assert criteriaCount == n
                assert getAllCount == n
                criteriaCount
            }
        }
        defaultStats.clear()
        OsivReadOnlyItem.withNewTransaction {
            assert OsivReadOnlyItem.executeQuery('from OsivReadOnlyItem where id in (:ids)', [ids: allIds.take(3)]).size() == 3
            assert OsivReadOnlyItem.executeQuery('from OsivReadOnlyItem where id in (:ids)', [ids: allIds.take(4)]).size() == 4
        }
        long paddedPlanHits = defaultStats.queryPlanCacheHitCount

        and: "creating a datastore that explicitly disables in_clause_parameter_padding"
        HibernateDatastore disabledDatastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver([
                        'dataSource.url': 'jdbc:h2:mem:inPaddingDisabledTest;DB_CLOSE_DELAY=-1',
                        'dataSource.dbCreate': 'create-drop',
                        'hibernate.query.in_clause_parameter_padding': 'false'
                ]),
                OsivReadOnlyItem
        )
        Object disabledProperty = disabledDatastore.sessionFactory.properties[AvailableSettings.IN_CLAUSE_PARAMETER_PADDING]

        then:
        defaultProperty.toString() == 'true'
        paddedPlanHits >= 1L
        counts == [1, 2, 3, 5, 7]
        disabledProperty.toString() == 'false'

        cleanup:
        defaultStats.statisticsEnabled = false
        disabledDatastore?.close()
    }
}

class OsivReadOnlyItemService {

    final HibernateDatastore datastore

    OsivReadOnlyItemService(HibernateDatastore datastore) {
        this.datastore = datastore
    }

    @ReadOnly
    Map inspectReadOnlyLoad(Long id) {
        Session session = datastore.sessionFactory.currentSession
        List<OsivReadOnlyItem> allItems = OsivReadOnlyItem.list()
        boolean listAllReadOnly = !allItems.empty && allItems.every { session.isReadOnly(it) }

        session.clear()
        OsivReadOnlyItem byGet = OsivReadOnlyItem.get(id)
        boolean getReadOnly = session.isReadOnly(byGet)
        boolean isDirtyAfterLoad = byGet.isDirty()
        byGet.name = 'mutated-inside-readonly'
        byGet.detail.summary = 'mutated-summary'
        List<String> dirtyPropertyNamesAfterMutation = byGet.listDirtyPropertyNames()
        Object originalValueAfterMutation = byGet.getOriginalValue('name')
        List<String> embeddedDirtyPropertyNamesAfterMutation = byGet.detail.listDirtyPropertyNames()

        session.clear()
        OsivReadOnlyItem byFind = OsivReadOnlyItem.findByName('item-1')
        boolean findByReadOnly = session.isReadOnly(byFind)

        session.clear()
        List<OsivReadOnlyItem> byWhere = OsivReadOnlyItem.where { name == 'item-1' }.list()
        boolean whereReadOnly = !byWhere.empty && byWhere.every { session.isReadOnly(it) }

        session.clear()
        List<OsivReadOnlyItem> byCriteria = OsivReadOnlyItem.createCriteria().list { eq('name', 'item-1') }
        boolean criteriaReadOnly = !byCriteria.empty && byCriteria.every { session.isReadOnly(it) }

        session.clear()
        List<OsivReadOnlyItem> byHql = OsivReadOnlyItem.executeQuery('from OsivReadOnlyItem where name = :n', [n: 'item-1'])
        boolean hqlReadOnly = !byHql.empty && byHql.every { session.isReadOnly(it) }

        [
                defaultReadOnly: session.isDefaultReadOnly(),
                flushMode: session.getHibernateFlushMode(),
                listAllReadOnly: listAllReadOnly,
                getReadOnly: getReadOnly,
                findByReadOnly: findByReadOnly,
                whereReadOnly: whereReadOnly,
                criteriaReadOnly: criteriaReadOnly,
                hqlReadOnly: hqlReadOnly,
                isDirtyAfterLoad: isDirtyAfterLoad,
                dirtyPropertyNamesAfterMutation: dirtyPropertyNamesAfterMutation,
                originalValueAfterMutation: originalValueAfterMutation,
                embeddedDirtyPropertyNamesAfterMutation: embeddedDirtyPropertyNamesAfterMutation
        ]
    }

    @ReadOnly
    boolean readOnlyDefaultReadOnlyFlag() {
        datastore.sessionFactory.currentSession.isDefaultReadOnly()
    }

    @ReadOnly
    OsivReadOnlyItem readItemById(Long id) {
        OsivReadOnlyItem.get(id)
    }

    @ReadOnly
    OsivDynamicItem readDynamicItemById(Long id) {
        OsivDynamicItem.get(id)
    }

    @Transactional
    List<String> mutateTitleSaveDeferredThenMutateAuthor(OsivDynamicItem item, String newTitle, String newAuthor) {
        item.title = newTitle
        item.save(flush: false, failOnError: true)
        item.author = newAuthor
        new ArrayList<String>(item.listDirtyPropertyNames())
    }

    @Transactional
    void mutateDetailSaveDeferredThenMutateAuthor(OsivDynamicItem item, String newSummary, String newAuthor) {
        item.detail.summary = newSummary
        item.save(flush: false, failOnError: true)
        item.author = newAuthor
    }

    @Transactional
    void mutateTitleSaveDeferredThenMutateDetail(OsivDynamicItem item, String newTitle, String newSummary) {
        item.title = newTitle
        item.save(flush: false, failOnError: true)
        item.detail.summary = newSummary
    }

    @Transactional
    void mutateCategorySaveDeferredThenMutateAuthor(OsivDynamicItem item, Long newCategoryId, String newAuthor) {
        item.category = OsivDynamicCategory.get(newCategoryId)
        item.save(flush: false, failOnError: true)
        item.author = newAuthor
    }

    @Transactional
    void saveDynamicItemUnchanged(OsivDynamicItem item) {
        item.save(flush: true, failOnError: true)
    }

    @ReadOnly
    void failInsideReadOnly(Long id) {
        Session session = datastore.sessionFactory.currentSession
        assert session.isDefaultReadOnly()
        OsivReadOnlyItem.get(id)
        throw new IllegalStateException('boom-readonly')
    }

    @Transactional
    boolean updateItemName(Long id, String newName) {
        Session session = datastore.sessionFactory.currentSession
        boolean defaultReadOnly = session.isDefaultReadOnly()
        OsivReadOnlyItem item = OsivReadOnlyItem.get(id)
        item.name = newName
        item.save(failOnError: true)
        defaultReadOnly
    }

    @Transactional
    void mutateAndSaveExistingInstance(OsivReadOnlyItem item, String newName, String newSummary = null) {
        item.name = newName
        if (newSummary != null) {
            item.detail.summary = newSummary
        }
        item.save(flush: true, failOnError: true)
    }

    @Transactional
    void mutateAndSaveWithoutValidation(OsivReadOnlyItem item, String newName, String newSummary = null) {
        item.name = newName
        if (newSummary != null) {
            item.detail.summary = newSummary
        }
        item.save(validate: false, flush: true)
    }

    @Transactional
    Map outerWriteCallingInnerReadOnlyRequired(Long id, String newName) {
        Session session = datastore.sessionFactory.currentSession
        boolean outerDefaultReadOnly = session.isDefaultReadOnly()
        boolean innerDefaultReadOnly = readOnlyDefaultReadOnlyFlag()
        OsivReadOnlyItem item = OsivReadOnlyItem.get(id)
        item.name = newName
        item.save(failOnError: true)
        [outerDefaultReadOnly: outerDefaultReadOnly, innerDefaultReadOnly: innerDefaultReadOnly]
    }

    @ReadOnly
    Map outerReadOnlyCallingInnerRequiresNewWrite(Long id, String newName) {
        Session session = datastore.sessionFactory.currentSession
        boolean outerBeforeInner = session.isDefaultReadOnly()
        boolean innerRequiresNewDefaultReadOnly = updateItemInRequiresNew(id, newName)
        boolean outerAfterInner = session.isDefaultReadOnly()
        [
                outerBeforeInner: outerBeforeInner,
                innerRequiresNewDefaultReadOnly: innerRequiresNewDefaultReadOnly,
                outerAfterInner: outerAfterInner
        ]
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    boolean updateItemInRequiresNew(Long id, String newName) {
        Session session = datastore.sessionFactory.currentSession
        boolean defaultReadOnly = session.isDefaultReadOnly()
        OsivReadOnlyItem item = OsivReadOnlyItem.get(id)
        item.name = newName
        item.save(failOnError: true)
        defaultReadOnly
    }
}

@Entity
class OsivReadOnlyItem implements HibernateEntity<OsivReadOnlyItem> {
    String name
    OsivReadOnlyDetail detail

    static embedded = ['detail']

    static constraints = {
        detail nullable: true
    }
}

@DirtyCheck
class OsivReadOnlyDetail {
    String summary

    static constraints = {
        summary nullable: true
    }
}

@Entity
class OsivDynamicCategory implements HibernateEntity<OsivDynamicCategory> {
    String label
}

@Entity
class OsivDynamicItem implements HibernateEntity<OsivDynamicItem> {
    String title
    String author
    OsivReadOnlyDetail detail
    OsivDynamicCategory category

    static embedded = ['detail']

    static mapping = {
        dynamicUpdate true
    }

    static constraints = {
        author nullable: true
        detail nullable: true
        category nullable: true
    }
}

@Entity
class OsivNativeCategory implements HibernateEntity<OsivNativeCategory> {
    String label

    static mapping = {
        version false
    }
}

@Entity
class OsivNativeVersionlessItem implements HibernateEntity<OsivNativeVersionlessItem> {
    String name
    String author
    OsivReadOnlyDetail detail
    OsivNativeCategory category

    static embedded = ['detail']

    static mapping = {
        version false
        dynamicUpdate true
    }

    static constraints = {
        author nullable: true
        detail nullable: true
        category nullable: true
    }
}

class FailingSetTransactionSessionHolder extends SessionHolder {

    private boolean failedOnce = false
    boolean txWasActiveBeforeThrow = false

    FailingSetTransactionSessionHolder(Session session) {
        super(session)
    }

    @Override
    void setTransaction(Transaction transaction) {
        super.setTransaction(transaction)
        if (transaction != null && !failedOnce) {
            failedOnce = true
            txWasActiveBeforeThrow = transaction.isActive()
            throw new HibernateException('simulated setTransaction failure after tx begin')
        }
    }
}

class FailingSynchronizationSessionHolder extends SessionHolder {

    private final DataSource dataSource
    private boolean failedOnce = false
    boolean txWasActiveBeforeThrow = false
    boolean conHolderWasBoundBeforeThrow = false

    FailingSynchronizationSessionHolder(Session session, DataSource dataSource) {
        super(session)
        this.dataSource = dataSource
    }

    @Override
    void setSynchronizedWithTransaction(boolean synchronizedWithTransaction) {
        if (synchronizedWithTransaction && !failedOnce) {
            failedOnce = true
            txWasActiveBeforeThrow = (getTransaction() != null && getTransaction().isActive())
            conHolderWasBoundBeforeThrow = (TransactionSynchronizationManager.getResource(dataSource) != null)
            throw new HibernateException('simulated post-bind synchronization failure')
        }
        super.setSynchronizedWithTransaction(synchronizedWithTransaction)
    }
}

class FailingPrepareSessionTransactionManager extends GrailsHibernateTransactionManager {

    private final boolean applySuperFirst

    FailingPrepareSessionTransactionManager(
            SessionFactory sessionFactory,
            DataSource dataSource,
            boolean applySuperFirst,
            FlushMode defaultFlushMode = FlushMode.AUTO
    ) {
        super(sessionFactory, dataSource, defaultFlushMode)
        this.applySuperFirst = applySuperFirst
    }

    @Override
    protected void prepareSessionForTransaction(Session session, SessionHolder sessionHolder, TransactionDefinition definition) {
        if (applySuperFirst) {
            super.prepareSessionForTransaction(session, sessionHolder, definition)
        }
        throw new HibernateException('simulated prepareSessionForTransaction failure')
    }
}
