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
package org.grails.orm.hibernate.dirty

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.hibernate.CustomEntityDirtinessStrategy
import org.hibernate.Session
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.persister.entity.EntityPersister

class GrailsEntityDirtinessStrategySpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(DSBook, DSEmbeddedEntity)
    }

    def "canDirtyCheck returns true for DirtyCheckable"() {
        given:
        def strategy = new GrailsEntityDirtinessStrategy()
        def book = new DSBook()
        def nonDirty = "string"

        expect:
        strategy.canDirtyCheck(book, null, null)
        !strategy.canDirtyCheck(nonDirty, null, null)
    }

    def "isDirty returns true if not in session or has changes"() {
        given:
        def strategy = new GrailsEntityDirtinessStrategy()
        def nativeSession = sessionFactory.getCurrentSession()
        def book = new DSBook(title: "T1").save(flush: true)
        
        expect:
        !strategy.isDirty(book, null, nativeSession)
        
        when:
        book.title = "T2"
        
        then:
        strategy.isDirty(book, null, nativeSession)
        
        when:
        nativeSession.evict(book)
        
        then:
        strategy.isDirty(book, null, nativeSession)
    }

    def "findDirty handles various attribute types and statuses"() {
        given:
        def strategy = new GrailsEntityDirtinessStrategy()
        def nativeSession = sessionFactory.getCurrentSession()
        def sessionImplementor = nativeSession as SessionImplementor
        def persister = sessionImplementor.getSessionFactory().getRuntimeMetamodels().getMappingMetamodel().getEntityDescriptor(DSBook) as EntityPersister
        def context = Mock(CustomEntityDirtinessStrategy.DirtyCheckContext)
        
        def book = new DSBook(title: "B1", lastUpdated: new Date())
        // book is NOT in session yet, so status will be null
        
        when:
        strategy.findDirty(book, persister, nativeSession, context)
        
        then:
        1 * context.doDirtyChecking(_) >> { args ->
            def checker = args[0] as CustomEntityDirtinessStrategy.AttributeChecker
            def info = Mock(CustomEntityDirtinessStrategy.AttributeInformation)
            assert checker.isDirty(info) == true // null status means always dirty
        }

        when:
        book.save(flush: true)
        book.title = "B2" // make it dirty
        strategy.findDirty(book, persister, nativeSession, context)

        then:
        1 * context.doDirtyChecking(_) >> { args ->
            def checker = args[0] as CustomEntityDirtinessStrategy.AttributeChecker
            
            def infoTitle = Mock(CustomEntityDirtinessStrategy.AttributeInformation)
            infoTitle.getName() >> "title"
            assert checker.isDirty(infoTitle) == true
            
            def infoOther = Mock(CustomEntityDirtinessStrategy.AttributeInformation)
            infoOther.getName() >> "other"
            assert checker.isDirty(infoOther) == false
        }
    }

    def "findDirty handles lastUpdated property"() {
        given:
        def strategy = new GrailsEntityDirtinessStrategy()
        def nativeSession = sessionFactory.getCurrentSession()
        def sessionImplementor = nativeSession as SessionImplementor
        def persister = sessionImplementor.getSessionFactory().getRuntimeMetamodels().getMappingMetamodel().getEntityDescriptor(DSBook) as EntityPersister
        def context = Mock(CustomEntityDirtinessStrategy.DirtyCheckContext)
        
        def book = new DSBook(title: "B1").save(flush: true)
        
        when:
        book.title = "B2" // mark as changed
        strategy.findDirty(book, persister, nativeSession, context)

        then:
        1 * context.doDirtyChecking(_) >> { args ->
            def checker = args[0] as CustomEntityDirtinessStrategy.AttributeChecker
            def info = Mock(CustomEntityDirtinessStrategy.AttributeInformation)
            info.getName() >> "lastUpdated"
            assert checker.isDirty(info) == true
        }
    }

    def "resetDirty tracks changes"() {
        given:
        def strategy = new GrailsEntityDirtinessStrategy()
        def nativeSession = sessionFactory.getCurrentSession()
        def book = new DSBook(title: "B1")
        book.title = "B2"
        assert book.hasChanged()

        when:
        strategy.resetDirty(book, null, nativeSession)

        then:
        !book.hasChanged()
    }

    def "flushing a session does not activate dirty tracking on Status.READ_ONLY entities"() {
        given:
        def nativeSession = sessionFactory.getCurrentSession()
        def saved = new DSBook(title: "RO1").save(flush: true)
        nativeSession.clear()

        when:
        DSBook readOnlyBook = DSBook.read(saved.id)
        nativeSession.flush()
        boolean hasChangedAfterFlush = readOnlyBook.hasChanged()
        readOnlyBook.title = "RO2"

        then:
        nativeSession.isReadOnly(readOnlyBook)
        hasChangedAfterFlush
        readOnlyBook.listDirtyPropertyNames().isEmpty()
    }

    def "promoting an unchanged read-only entity to read-write and flushing does not execute a spurious UPDATE"() {
        given:
        def nativeSession = sessionFactory.getCurrentSession()
        def saved = new DSBook(title: "Unchanged").save(flush: true)
        Long bookId = saved.id
        nativeSession.clear()
        def stats = sessionFactory.statistics
        stats.statisticsEnabled = true
        stats.clear()

        when:
        DSBook readOnlyBook = DSBook.read(bookId)
        long initialVersion = readOnlyBook.version
        nativeSession.setReadOnly(readOnlyBook, false)
        nativeSession.flush()
        long updates = stats.entityUpdateCount
        long versionAfterFlush = readOnlyBook.version
        nativeSession.clear()
        DSBook reloaded = DSBook.get(bookId)

        then:
        updates == 0L
        versionAfterFlush == initialVersion
        reloaded.version == initialVersion
        reloaded.title == "Unchanged"

        cleanup:
        stats.statisticsEnabled = false
    }

    def "promoting a read-only entity to read-write before mutating persists the update on flush"() {
        given:
        def nativeSession = sessionFactory.getCurrentSession()
        def saved = new DSBook(title: "Before").save(flush: true)
        Long bookId = saved.id
        nativeSession.clear()
        def stats = sessionFactory.statistics
        stats.statisticsEnabled = true
        stats.clear()

        when:
        DSBook readOnlyBook = DSBook.read(bookId)
        long initialVersion = readOnlyBook.version
        nativeSession.setReadOnly(readOnlyBook, false)
        readOnlyBook.title = "After"
        nativeSession.flush()
        long updates = stats.entityUpdateCount
        nativeSession.clear()
        DSBook reloaded = DSBook.get(bookId)

        then:
        updates == 1L
        reloaded.title == "After"
        reloaded.version == initialVersion + 1L

        cleanup:
        stats.statisticsEnabled = false
    }
}

@Entity
class DSBook implements HibernateEntity<DSBook> {
    Long id
    String title
    Date lastUpdated
    DSEmbeddedEntity embeddedProp
    static embedded = ['embeddedProp']
    static constraints = {
        title nullable: true
        lastUpdated nullable: true
        embeddedProp nullable: true
    }
}

@Entity
class DSEmbeddedEntity implements HibernateEntity<DSEmbeddedEntity> {
    Long id
    String name
    static constraints = {
        name nullable: true
    }
}
