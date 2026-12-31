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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import spock.lang.Specification

import org.grails.datastore.mapping.core.impl.PendingDelete
import org.grails.datastore.mapping.core.impl.PendingInsert
import org.grails.datastore.mapping.core.impl.PendingInsertAdapter
import org.grails.datastore.mapping.core.impl.PendingUpdate
import org.grails.datastore.mapping.engine.EntityPersister
import org.grails.datastore.mapping.engine.Persister
import org.grails.datastore.mapping.model.ClassMapping
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.transactions.Transaction

class AbstractSessionPendingOperationsSpec extends Specification {

    private final PersistentEntity entity = Stub(PersistentEntity) {
        getJavaClass() >> String
        getMapping() >> Stub(ClassMapping) {
            getMappedForm() >> null
        }
    }
    private final EntityPersister persister = Stub(EntityPersister) {
        getPersistentEntity() >> entity
        getObjectIdentifier(_) >> { String value -> value == 'transient' ? null : value }
    }
    private final TestSession session = new TestSession(Stub(Datastore), Stub(MappingContext), persister)

    void 'read-only flush, clear and disconnect never request a writable pending cache'() {
        expect:
        !session.hasPendingOperations()
        !session.isPendingAlready('absent')
        session.getCachedEntry(entity, 1L) == null
        session.getAttribute(entity, 'name') == null
        session.getSessionProperty('key') == null
        session.clearSessionProperty('key') == null

        when:
        session.flush()
        session.clear()
        session.disconnect()

        then:
        !session.hasPendingOperations()
        session.pendingInsertsForFlush().is(Collections.emptyMap())
        session.pendingUpdatesForFlush().is(Collections.emptyMap())
        session.pendingDeletesForFlush().is(Collections.emptyMap())
    }

    void 'a subclass can clean up every protected collection before the first lookup'() {
        when:
        session.releaseProtectedState()

        then:
        noExceptionThrown()
        !session.hasPendingOperations()
        session.pendingInsertsForFlush().is(Collections.emptyMap())
        session.pendingUpdatesForFlush().is(Collections.emptyMap())
        session.pendingDeletesForFlush().is(Collections.emptyMap())

        when: 'the session is used after the cleanup'
        session.cacheEntry(entity, 1L, 'entry')
        session.setAttribute(entity, 'name', 'value')
        session.setSessionProperty('key', 'property')

        then:
        session.getPersister(String).is(persister)
        session.getCachedEntry(entity, 1L) == 'entry'
        session.getAttribute(entity, 'name') == 'value'
        session.getSessionProperty('key') == 'property'
    }

    void 'each kind of pending operation opens only its own cache and flushes once'() {
        given:
        def operation = Mock(operationType) {
            getEntity() >> entity
            getObject() >> 'saved'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }

        when:
        session."${method}"(operation)

        then:
        session.pendingInsertsForFlush().is(Collections.emptyMap()) == (kind != 'insert')
        session.pendingUpdatesForFlush().is(Collections.emptyMap()) == (kind != 'update')
        session.pendingDeletesForFlush().is(Collections.emptyMap()) == (kind != 'delete')
        session.hasPendingOperations()
        session.isPendingAlready('saved')

        when:
        session.flush()
        session.flush()

        then:
        1 * operation.run()
        !session.hasPendingOperations()
        !session.isPendingAlready('saved')
        session.pendingInsertsForFlush().is(Collections.emptyMap()) == (kind != 'insert')
        session.pendingUpdatesForFlush().is(Collections.emptyMap()) == (kind != 'update')
        session.pendingDeletesForFlush().is(Collections.emptyMap()) == (kind != 'delete')

        where:
        operationType | method             | kind
        PendingInsert | 'addPendingInsert' | 'insert'
        PendingUpdate | 'addPendingUpdate' | 'update'
        PendingDelete | 'addPendingDelete' | 'delete'
    }

    void 'subclass with custom getPendingInserts and addPendingInsert flushes custom entries'() {
        given:
        def customSession = new CustomPendingInsertsSession(Stub(Datastore), Stub(MappingContext), persister)
        def insert = Mock(PendingInsert) {
            getEntity() >> entity
            getObject() >> 'custom'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }

        when:
        customSession.addPendingInsert(insert)

        then:
        customSession.hasPendingOperations()
        customSession.pendingInsertsForFlush().is(customSession.customInserts)
        customSession.pendingUpdatesForFlush().is(Collections.emptyMap())
        customSession.pendingDeletesForFlush().is(Collections.emptyMap())

        when:
        customSession.flush()

        then:
        1 * insert.run()
        !customSession.hasPendingOperations()
    }

    void 'subclass returning unmodifiableMap from getPending getters still accepts writes and flushes'() {
        given:
        def unmodifiableSession = new UnmodifiablePendingSession(Stub(Datastore), Stub(MappingContext), persister)
        def insert = Mock(PendingInsert) {
            getEntity() >> entity
            getObject() >> 'i'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }
        def update = Mock(PendingUpdate) {
            getEntity() >> entity
            getObject() >> 'u'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }
        def delete = Mock(PendingDelete) {
            getEntity() >> entity
            getObject() >> 'd'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }

        when:
        unmodifiableSession.addPendingInsert(insert)
        unmodifiableSession.addPendingUpdate(update)
        unmodifiableSession.addPendingDelete(delete)

        then:
        noExceptionThrown()
        unmodifiableSession.hasPendingOperations()

        when:
        unmodifiableSession.getPendingInserts().clear()

        then:
        thrown(UnsupportedOperationException)

        when:
        unmodifiableSession.flush()

        then:
        1 * insert.run()
        1 * update.run()
        1 * delete.run()
        !unmodifiableSession.hasPendingOperations()
    }

    void 'flush invokes all three flushPending hooks even when only inserts exist'() {
        given:
        def hookSession = new RecordingFlushHooksSession(Stub(Datastore), Stub(MappingContext), persister)
        def insert = Mock(PendingInsert) {
            getEntity() >> entity
            getObject() >> 'only-insert'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }
        hookSession.addPendingInsert(insert)

        when:
        hookSession.flush()

        then:
        1 * insert.run()
        hookSession.flushedHooks == ['inserts', 'updates', 'deletes']
        hookSession.updatesMapPassed.isEmpty()
        hookSession.deletesMapPassed.isEmpty()
    }

    void 'the first #kind enqueued inside an overridden flush hook runs in that flush and only once'() {
        given: 'a session with one pending operation of another kind'
        def hookSession = new EnqueuingFlushHooksSession(Stub(Datastore), Stub(MappingContext), persister)
        def trigger = Mock(triggerType) {
            getEntity() >> entity
            getObject() >> 'trigger'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }
        def audit = Mock(auditType) {
            getEntity() >> entity
            getObject() >> 'audit'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }
        hookSession.enqueueInHook[kind] = audit
        hookSession."${triggerMethod}"(trigger)

        when:
        hookSession.flush()

        then:
        1 * trigger.run()
        1 * audit.run()
        !hookSession.hasPendingOperations()

        when:
        hookSession.flush()

        then:
        0 * trigger.run()
        0 * audit.run()

        where:
        kind     | auditType     | triggerType   | triggerMethod
        'insert' | PendingInsert | PendingUpdate | 'addPendingUpdate'
        'update' | PendingUpdate | PendingInsert | 'addPendingInsert'
        'delete' | PendingDelete | PendingInsert | 'addPendingInsert'
    }

    void 'only the overridden hook is given a live map, also when the override is inherited'() {
        given:
        def hookSession = new InheritedAuditingUpdatesSession(Stub(Datastore), Stub(MappingContext), persister)
        def insert = Mock(PendingInsert) {
            getEntity() >> entity
            getObject() >> 'saved'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }
        def audit = Mock(PendingUpdate) {
            getEntity() >> entity
            getObject() >> 'audit'
            getPreOperations() >> []
            getCascadeOperations() >> []
        }
        hookSession.audit = audit

        when: 'nothing is pending'
        hookSession.flush()

        then: 'the hook does not run and no map is created'
        0 * audit.run()
        hookSession.pendingUpdatesForFlush().is(Collections.emptyMap())

        when:
        hookSession.addPendingInsert(insert)
        hookSession.flush()

        then:
        1 * insert.run()
        1 * audit.run()
        !hookSession.pendingUpdatesForFlush().is(Collections.emptyMap())
        hookSession.pendingDeletesForFlush().is(Collections.emptyMap())
    }

    void 'concurrent first pending inserts across threads never lose entries'() {
        given:
        int threads = 8
        int iterations = 25
        def pool = Executors.newFixedThreadPool(threads)
        def concurrentPersister = new PersisterStub(Stub(MappingContext), entity)

        when:
        boolean allMatched = true
        try {
            iterations.times { int round ->
                def sharedSession = new TestSession(Stub(Datastore), Stub(MappingContext), concurrentPersister)
                def executed = new AtomicInteger()
                def ready = new CountDownLatch(threads)
                def start = new CountDownLatch(1)
                List<Future<?>> futures = (0..<threads).collect { int idx ->
                    String id = "item-${round}-${idx}"
                    PendingInsert insert = new PendingInsertAdapter<String, String>(entity, id, id, null) {
                        @Override
                        Object getObject() {
                            id
                        }

                        @Override
                        void run() {
                            executed.incrementAndGet()
                        }
                    }
                    pool.submit({
                        ready.countDown()
                        start.await(5, TimeUnit.SECONDS)
                        sharedSession.addPendingInsert(insert)
                    } as Callable<Void>)
                }
                assert ready.await(5, TimeUnit.SECONDS)
                start.countDown()
                futures.each { it.get(5, TimeUnit.SECONDS) }

                assert sharedSession.pendingInsertsForFlush().get(entity).size() == threads
                (0..<threads).each { int idx ->
                    assert sharedSession.isPendingAlready("item-${round}-${idx}".toString())
                }
                sharedSession.flush()
                assert executed.get() == threads
            }
        } finally {
            pool.shutdownNow()
        }

        then:
        allMatched
    }

    void 'clear discards pending work, transient identities, attributes and entries but keeps session properties'() {
        given:
        def operation = Mock(PendingInsert) {
            getEntity() >> entity
            getObject() >> 'transient'
        }
        def afterFlush = Mock(Runnable)
        session.addPendingInsert(operation)
        session.addPostFlushOperation(afterFlush)
        session.setAttribute(entity, 'name', 'old')
        session.setAttribute(entity, 'name', null)
        session.setSessionProperty('key', 'first')
        session.cacheEntry(entity, 1L, 'entry')

        expect:
        session.isPendingAlready('transient')
        session.getAttribute(entity, 'name') == null
        session.getCachedEntry(entity, 1L, true) == 'entry'
        session.getCachedEntry(entity, 1L) == 'entry'

        when:
        session.setAttribute(entity, 'name', 'new')
        session.clear()
        session.flush()

        then:
        0 * operation.run()
        0 * afterFlush.run()
        !session.isPendingAlready('transient')
        !session.hasPendingOperations()
        session.getAttribute(entity, 'name') == null
        session.getCachedEntry(entity, 1L, true) == null
        session.getCachedEntry(entity, 1L) == null
        session.setSessionProperty('key', 'second') == 'first'
        session.clearSessionProperty('key') == 'second'
        session.getSessionProperty('key') == null
    }

    void 'the writable pending map remains bounded at 5000 distinct entities and stays live after clear'() {
        given:
        def inserts = session.pendingInserts

        when:
        5001.times { int index ->
            PersistentEntity key = [getName: { "entity${index}" }] as PersistentEntity
            inserts.put(key, [])
        }

        then:
        inserts.size() == 5000
        session.hasPendingOperations()

        when:
        session.clear()

        then:
        inserts.isEmpty()
        session.pendingInserts.is(inserts)
    }

    private static class TestSession extends AbstractSession<Object> {
        private final Persister persister

        TestSession(Datastore datastore, MappingContext context, Persister persister) {
            super(datastore, context, null)
            this.persister = persister
        }

        void releaseProtectedState() {
            persisters.clear()
            firstLevelCache.clear()
            firstLevelEntryCache.clear()
            firstLevelEntryCacheDirtyCheck.clear()
            firstLevelCollectionCache.clear()
            lockedObjects.clear()
            postFlushOperations.clear()
            attributes.clear()
            sessionPropertyMap.clear()
        }

        @Override
        protected Persister createPersister(Class type, MappingContext context) { persister }

        @Override
        protected Transaction beginTransactionInternal() { throw new UnsupportedOperationException() }

        @Override
        Object getNativeInterface() { null }
    }

    private static class CustomPendingInsertsSession extends TestSession {
        final Map<PersistentEntity, Collection<PendingInsert>> customInserts = new ConcurrentHashMap<>()

        CustomPendingInsertsSession(Datastore datastore, MappingContext context, Persister persister) {
            super(datastore, context, persister)
        }

        @Override
        void addPendingInsert(PendingInsert insert) {
            customInserts.computeIfAbsent(insert.entity, { new ConcurrentLinkedQueue<>() }).add(insert)
        }

        @Override
        Map<PersistentEntity, Collection<PendingInsert>> getPendingInserts() {
            customInserts
        }

        @Override
        protected void clearPendingOperations() {
            customInserts.clear()
            super.clearPendingOperations()
        }
    }

    private static class UnmodifiablePendingSession extends TestSession {
        UnmodifiablePendingSession(Datastore datastore, MappingContext context, Persister persister) {
            super(datastore, context, persister)
        }

        @Override
        Map<PersistentEntity, Collection<PendingInsert>> getPendingInserts() {
            Collections.unmodifiableMap(super.getPendingInserts())
        }

        @Override
        Map<PersistentEntity, Collection<PendingUpdate>> getPendingUpdates() {
            Collections.unmodifiableMap(super.getPendingUpdates())
        }

        @Override
        Map<PersistentEntity, Collection<PendingDelete>> getPendingDeletes() {
            Collections.unmodifiableMap(super.getPendingDeletes())
        }
    }

    private static class RecordingFlushHooksSession extends TestSession {
        final List<String> flushedHooks = []
        Map<PersistentEntity, Collection<PendingUpdate>> updatesMapPassed
        Map<PersistentEntity, Collection<PendingDelete>> deletesMapPassed

        RecordingFlushHooksSession(Datastore datastore, MappingContext context, Persister persister) {
            super(datastore, context, persister)
        }

        @Override
        protected void flushPendingInserts(Map<PersistentEntity, Collection<PendingInsert>> inserts) {
            flushedHooks.add('inserts')
            super.flushPendingInserts(inserts)
        }

        @Override
        protected void flushPendingUpdates(Map<PersistentEntity, Collection<PendingUpdate>> updates) {
            flushedHooks.add('updates')
            updatesMapPassed = updates
            super.flushPendingUpdates(updates)
        }

        @Override
        protected void flushPendingDeletes(Map<PersistentEntity, Collection<PendingDelete>> deletes) {
            flushedHooks.add('deletes')
            deletesMapPassed = deletes
            super.flushPendingDeletes(deletes)
        }
    }

    private static class EnqueuingFlushHooksSession extends TestSession {
        final Map<String, Object> enqueueInHook = [:]

        EnqueuingFlushHooksSession(Datastore datastore, MappingContext context, Persister persister) {
            super(datastore, context, persister)
        }

        @Override
        protected void flushPendingInserts(Map<PersistentEntity, Collection<PendingInsert>> inserts) {
            if (enqueueInHook.insert) {
                addPendingInsert((PendingInsert) enqueueInHook.remove('insert'))
            }
            super.flushPendingInserts(inserts)
        }

        @Override
        protected void flushPendingUpdates(Map<PersistentEntity, Collection<PendingUpdate>> updates) {
            if (enqueueInHook.update) {
                addPendingUpdate((PendingUpdate) enqueueInHook.remove('update'))
            }
            super.flushPendingUpdates(updates)
        }

        @Override
        protected void flushPendingDeletes(Map<PersistentEntity, Collection<PendingDelete>> deletes) {
            if (enqueueInHook.delete) {
                addPendingDelete((PendingDelete) enqueueInHook.remove('delete'))
            }
            super.flushPendingDeletes(deletes)
        }
    }

    private static class AuditingUpdatesSession extends TestSession {
        PendingUpdate audit

        AuditingUpdatesSession(Datastore datastore, MappingContext context, Persister persister) {
            super(datastore, context, persister)
        }

        @Override
        protected void flushPendingUpdates(Map<PersistentEntity, Collection<PendingUpdate>> updates) {
            addPendingUpdate(audit)
            super.flushPendingUpdates(updates)
        }
    }

    private static class InheritedAuditingUpdatesSession extends AuditingUpdatesSession {
        InheritedAuditingUpdatesSession(Datastore datastore, MappingContext context, Persister persister) {
            super(datastore, context, persister)
        }
    }

    private static class PersisterStub extends EntityPersister {
        PersisterStub(MappingContext mappingContext, PersistentEntity entity) {
            super(mappingContext, entity, null, null)
        }

        @Override
        Serializable getObjectIdentifier(Object obj) { obj instanceof Serializable ? (Serializable) obj : null }

        @Override
        void setObjectIdentifier(Object obj, Serializable id) { }

        @Override
        protected List<Object> retrieveAllEntities(PersistentEntity pe, Serializable[] keys) { [] }

        @Override
        protected List<Object> retrieveAllEntities(PersistentEntity pe, Iterable<Serializable> keys) { [] }

        @Override
        protected List<Serializable> persistEntities(PersistentEntity pe, Iterable objs) { [] }

        @Override
        protected Object retrieveEntity(PersistentEntity pe, Serializable key) { null }

        @Override
        protected Serializable persistEntity(PersistentEntity pe, Object obj) { null }

        @Override
        protected void deleteEntity(PersistentEntity pe, Object obj) { }

        @Override
        protected void deleteEntities(PersistentEntity pe, Iterable objects) { }

        @Override
        Serializable refresh(Object o) { null }

        @Override
        org.grails.datastore.mapping.query.Query createQuery() { null }
    }
}
