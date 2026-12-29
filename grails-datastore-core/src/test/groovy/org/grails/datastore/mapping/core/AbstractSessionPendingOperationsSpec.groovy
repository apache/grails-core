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

import spock.lang.Specification

import org.grails.datastore.mapping.core.impl.PendingDelete
import org.grails.datastore.mapping.core.impl.PendingInsert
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
        session.requestedCaches == []
    }

    void 'a subclass can clean up every protected collection before the first lookup'() {
        when:
        session.releaseProtectedState()

        then:
        noExceptionThrown()
        !session.hasPendingOperations()
        session.requestedCaches == []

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
        session.requestedCaches == [kind]
        session.hasPendingOperations()
        session.isPendingAlready('saved')

        when:
        session.flush()
        session.flush()

        then:
        1 * operation.run()
        !session.hasPendingOperations()
        !session.isPendingAlready('saved')
        session.requestedCaches == [kind]

        where:
        operationType | method             | kind
        PendingInsert | 'addPendingInsert' | 'insert'
        PendingUpdate | 'addPendingUpdate' | 'update'
        PendingDelete | 'addPendingDelete' | 'delete'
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
        final List<String> requestedCaches = []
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
        Map getPendingInserts() {
            requestedCaches.add('insert')
            super.getPendingInserts()
        }

        @Override
        Map getPendingUpdates() {
            requestedCaches.add('update')
            super.getPendingUpdates()
        }

        @Override
        Map getPendingDeletes() {
            requestedCaches.add('delete')
            super.getPendingDeletes()
        }

        @Override
        protected Persister createPersister(Class type, MappingContext context) { persister }

        @Override
        protected Transaction beginTransactionInternal() { throw new UnsupportedOperationException() }

        @Override
        Object getNativeInterface() { null }
    }
}
