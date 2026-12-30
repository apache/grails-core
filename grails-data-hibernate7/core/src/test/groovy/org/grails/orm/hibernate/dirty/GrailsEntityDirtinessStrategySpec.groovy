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

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types

import grails.gorm.annotation.Entity
import grails.gorm.dirty.checking.DirtyCheck
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.hibernate.CustomEntityDirtinessStrategy
import org.hibernate.Session
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.persister.entity.EntityPersister
import org.hibernate.type.BasicType
import org.hibernate.type.descriptor.WrapperOptions
import org.hibernate.usertype.UserType

class GrailsEntityDirtinessStrategySpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(DSBook, DSEmbeddedEntity, DSOwner, DSRemapped)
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

    def "resetDirty resets the embedded objects of an entity that has them"() {
        given:
        def strategy = new GrailsEntityDirtinessStrategy()
        def nativeSession = sessionFactory.getCurrentSession()
        def persister = sessionFactory.mappingMetamodel.getEntityDescriptor(DSBook)
        def book = new DSBook(title: 'B1', embeddedProp: new DSEmbeddedEntity(name: 'E1'))
        assert book.embeddedProp.hasChanged()

        when:
        strategy.resetDirty(book, persister, nativeSession)

        then:
        !book.hasChanged()
        !book.embeddedProp.hasChanged()
    }

    def "resetDirty tracks changes of an entity without embedded objects"() {
        given:
        def strategy = new GrailsEntityDirtinessStrategy()
        def nativeSession = sessionFactory.getCurrentSession()
        def persister = sessionFactory.mappingMetamodel.getEntityDescriptor(DSEmbeddedEntity)
        def entity = new DSEmbeddedEntity(name: 'E1')
        assert entity.hasChanged()

        when:
        strategy.resetDirty(entity, persister, nativeSession)

        then:
        !entity.hasChanged()
    }

    def "a loaded entity and its embedded object start without changes"() {
        given:
        def id = new DSBook(title: 'B1', embeddedProp: new DSEmbeddedEntity(name: 'E1')).save(flush: true).id
        sessionFactory.currentSession.clear()

        when:
        def book = DSBook.get(id)

        then:
        !book.hasChanged()
        !book.embeddedProp.hasChanged()

        when:
        book.embeddedProp.name = 'E2'

        then:
        book.embeddedProp.hasChanged('name')

        when:
        sessionFactory.currentSession.flush()
        sessionFactory.currentSession.clear()

        then: 'the change to the embedded object alone is written'
        DSBook.get(id).embeddedProp.name == 'E2'
    }

    def "resetDirty resets embedded objects each time, also when the embedded class is an entity without any"() {
        given: 'one strategy, as used by a session factory'
        def strategy = new GrailsEntityDirtinessStrategy()
        def nativeSession = sessionFactory.getCurrentSession()
        def persister = sessionFactory.mappingMetamodel.getEntityDescriptor(DSBook)
        def book = new DSBook(title: 'B1', embeddedProp: new DSEmbeddedEntity(name: 'E1'))
        strategy.resetDirty(book, persister, nativeSession)

        when:
        book.embeddedProp.name = 'E2'

        then:
        book.embeddedProp.hasChanged()

        when:
        strategy.resetDirty(book, persister, nativeSession)

        then:
        !book.embeddedProp.hasChanged()
    }

    def "resetDirty resets the embedded objects of an entity that is mapped again with them"() {
        given: 'a strategy that has seen the entity without embedded objects'
        def strategy = new GrailsEntityDirtinessStrategy()
        def session = sessionFactory.currentSession
        def persister = sessionFactory.mappingMetamodel.getEntityDescriptor(DSRemapped)
        def entity = new DSRemapped(name: 'R1', address: new DSAddress(street: 'Old Street'))
        strategy.resetDirty(entity, persister, session)
        assert mappingContext.getPersistentEntity(DSRemapped.name).embedded.isEmpty()
        assert entity.address.hasChanged()

        when:
        DSRemapped.embedded = ['address']
        mappingContext.addPersistentEntity(DSRemapped, true)
        strategy.resetDirty(entity, persister, session)

        then:
        mappingContext.getPersistentEntity(DSRemapped.name).embedded*.name == ['address']
        !entity.address.hasChanged()

        cleanup:
        DSRemapped.embedded = []
    }

    def "an embedded object stored in one column by a user type is only written when it changes"() {
        given: 'an owner whose embedded address Hibernate maps as a basic type'
        def session = sessionFactory.currentSession
        def persister = sessionFactory.mappingMetamodel.getEntityDescriptor(DSOwner)
        assert persister.getPropertyType('address') instanceof BasicType
        def id = new DSOwner(name: 'O1', address: new DSAddress(street: 'Old Street', city: 'Springfield')).save(flush: true, failOnError: true).id
        session.clear()

        when: 'the owner is loaded'
        def owner = DSOwner.get(id)
        def loadedVersion = owner.version

        then: 'it starts without changes'
        owner.address.street == 'Old Street'
        !owner.hasChanged()
        !owner.address.hasChanged()

        when: 'only the embedded object is changed'
        owner.address.street = 'New Street'

        then:
        owner.address.hasChanged('street')

        when:
        session.flush()

        then: 'the change is written once and the embedded object is clean again'
        owner.version == loadedVersion + 1
        !owner.address.hasChanged()

        when: 'the session is flushed again without a change'
        session.flush()

        then: 'nothing is written'
        owner.version == loadedVersion + 1
        !owner.address.hasChanged()

        when:
        session.clear()
        owner = DSOwner.get(id)

        then:
        owner.version == loadedVersion + 1
        owner.address.street == 'New Street'
        owner.address.city == 'Springfield'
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

@Entity
class DSOwner implements HibernateEntity<DSOwner> {
    Long id
    Long version
    String name
    DSAddress address
    static embedded = ['address']
    static mapping = {
        address type: DSAddressUserType
    }
}

@Entity
class DSRemapped implements HibernateEntity<DSRemapped> {
    Long id
    Long version
    String name
    DSAddress address
    static embedded = []
    static mapping = {
        address type: DSAddressUserType
    }
}

@DirtyCheck
class DSAddress {
    String street
    String city
}

/**
 * Stores an address in a single VARCHAR column
 */
class DSAddressUserType implements UserType<DSAddress> {

    @Override
    int getSqlType() {
        Types.VARCHAR
    }

    @Override
    Class<DSAddress> returnedClass() {
        DSAddress
    }

    @Override
    DSAddress nullSafeGet(ResultSet rs, int position, WrapperOptions options) throws SQLException {
        String value = rs.getString(position)
        if (value == null) return null
        String[] parts = value.split('\\|')
        new DSAddress(street: parts[0], city: parts[1])
    }

    @Override
    void nullSafeSet(PreparedStatement st, DSAddress value, int index, WrapperOptions options) throws SQLException {
        if (value == null) {
            st.setNull(index, Types.VARCHAR)
        } else {
            st.setString(index, "${value.street}|${value.city}".toString())
        }
    }

    @Override
    DSAddress deepCopy(DSAddress value) {
        value == null ? null : new DSAddress(street: value.street, city: value.city)
    }

    @Override
    boolean isMutable() {
        true
    }
}
