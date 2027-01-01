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

import org.hibernate.FlushMode
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import grails.gorm.dirty.checking.DirtyCheck
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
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
    HibernateDatastore datastore = new HibernateDatastore(OsivReadOnlyItem)

    @Shared
    OsivReadOnlyItemService service = new OsivReadOnlyItemService(datastore)

    void setup() {
        OsivReadOnlyItem.withNewTransaction {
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
        SessionFactory sf = datastore.sessionFactory
        Session osivSession = sf.openSession()
        osivSession.setHibernateFlushMode(flushMode)
        osivSession.setDefaultReadOnly(defaultReadOnly)
        SessionHolder holder = new SessionHolder(osivSession)
        TransactionSynchronizationManager.bindResource(sf, holder)
        try {
            return action.call(osivSession)
        } finally {
            TransactionSynchronizationManager.unbindResourceIfPossible(sf)
            if (osivSession.isOpen()) {
                osivSession.close()
            }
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

    void "Domain.read(id) and readOnly queries skip dirty tracking, and explicit setReadOnly(false) plus save or flush still persists"() {
        given:
        Long id1 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-1').id }
        Long id2 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-2').id }
        Long id3 = OsivReadOnlyItem.withNewTransaction { OsivReadOnlyItem.findByName('item-3').id }

        when: "loading via Domain.read(id), mutating, then calling session.setReadOnly(entity, false) and save(flush: true)"
        Map readCheck = OsivReadOnlyItem.withNewTransaction {
            Session s = datastore.sessionFactory.currentSession
            OsivReadOnlyItem item = OsivReadOnlyItem.read(id1)
            boolean readOnly = s.isReadOnly(item)
            boolean dirtyBefore = item.isDirty()
            item.name = 'read-then-saved'
            item.detail.summary = 'summary-saved'
            List<String> trackedAfterMutate = item.listDirtyPropertyNames()
            s.setReadOnly(item, false)
            item.save(flush: true, failOnError: true)
            [readOnly: readOnly, dirtyBefore: dirtyBefore, trackedAfterMutate: trackedAfterMutate]
        }

        and: "loading via query with readOnly: true, mutating, calling setReadOnly(false) and flushing directly"
        Map queryCheck = OsivReadOnlyItem.withNewTransaction {
            Session s = datastore.sessionFactory.currentSession
            OsivReadOnlyItem item = OsivReadOnlyItem.executeQuery(
                    'from OsivReadOnlyItem i where i.id = :id', [id: id2], [readOnly: true]
            )[0] as OsivReadOnlyItem
            boolean readOnly = s.isReadOnly(item)
            item.name = 'query-readonly-then-flushed'
            List<String> trackedAfterMutate = item.listDirtyPropertyNames()
            s.setReadOnly(item, false)
            s.flush()
            [readOnly: readOnly, trackedAfterMutate: trackedAfterMutate]
        }

        and: "loading via @ReadOnly in OSIV session and saving in a subsequent @Transactional in the SAME OSIV session"
        withOsivSession {
            OsivReadOnlyItem item = service.readItemById(id3)
            service.mutateAndSaveExistingInstance(item, 'osiv-readonly-then-saved')
        }

        then: "dirty tracking activation was skipped on read-only loads"
        readCheck.readOnly == true
        readCheck.dirtyBefore == false
        readCheck.trackedAfterMutate == []
        queryCheck.readOnly == true
        queryCheck.trackedAfterMutate == []

        and: "all three explicit writes persisted to the database"
        OsivReadOnlyItem.withNewTransaction {
            OsivReadOnlyItem r1 = OsivReadOnlyItem.get(id1)
            OsivReadOnlyItem r2 = OsivReadOnlyItem.get(id2)
            OsivReadOnlyItem r3 = OsivReadOnlyItem.get(id3)
            r1.name == 'read-then-saved' &&
                    r1.detail.summary == 'summary-saved' &&
                    r2.name == 'query-readonly-then-flushed' &&
                    r3.name == 'osiv-readonly-then-saved'
        }
    }

    void "hibernate.query.in_clause_parameter_padding defaults to true on SessionFactory and can be overridden to false"() {
        given:
        SessionFactoryImplementor defaultSfi = datastore.sessionFactory.unwrap(SessionFactoryImplementor)
        List<Long> allIds = OsivReadOnlyItem.withNewTransaction {
            OsivReadOnlyItem.list(sort: 'id')*.id
        }

        when: "querying with varying IN-clause sizes (1, 2, 3, 5, 7)"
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

        and: "creating a datastore that explicitly disables in_clause_parameter_padding"
        HibernateDatastore disabledDatastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver([
                        'dataSource.url': 'jdbc:h2:mem:inPaddingDisabledTest;DB_CLOSE_DELAY=-1',
                        'dataSource.dbCreate': 'create-drop',
                        'hibernate.query.in_clause_parameter_padding': 'false'
                ]),
                OsivReadOnlyItem
        )
        boolean disabledFlag = disabledDatastore.sessionFactory
                .unwrap(SessionFactoryImplementor)
                .sessionFactoryOptions
                .inClauseParameterPaddingEnabled()

        then:
        defaultSfi.sessionFactoryOptions.inClauseParameterPaddingEnabled() == true
        counts == [1, 2, 3, 5, 7]
        disabledFlag == false

        cleanup:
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
    void mutateAndSaveExistingInstance(OsivReadOnlyItem item, String newName) {
        item.name = newName
        item.save(flush: true, failOnError: true)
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
