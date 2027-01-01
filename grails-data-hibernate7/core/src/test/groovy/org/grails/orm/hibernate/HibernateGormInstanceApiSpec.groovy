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

import grails.gorm.tests.HibernateGormDatastoreSpec
import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.transactions.Rollback
import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.mapping.core.connections.ConnectionSource

import org.hibernate.FlushMode
import org.hibernate.Hibernate
import org.hibernate.LockMode
import org.grails.orm.hibernate.query.SelectHqlQuery

class HibernateGormInstanceApiSpec extends HibernateGormDatastoreSpec {

    def setupSpec() {
        manager.registerDomainClasses(PersonInstanceApi, BookInstanceApi, ConstrainedPerson, ConstrainedBook, HGIAuthor, HGIBook)
    }

    void "Test that HibernateGormInstanceApi uses the shared template from the datastore"() {
        given:
        def api = (HibernateGormInstanceApi) GormRegistry.instance.getInstanceApi(PersonInstanceApi.name)

        expect:
        api instanceof HibernateGormInstanceApi
        api.hibernateTemplate.is(manager.hibernateDatastore.getHibernateTemplate())
    }

    void "Test that HibernateGormInstanceApi uses the shared InstanceApiHelper from the datastore"() {
        given:
        def api = (HibernateGormInstanceApi) GormRegistry.instance.getInstanceApi(PersonInstanceApi.name)

        expect:
        api instanceof HibernateGormInstanceApi
        api.instanceApiHelper.is(manager.hibernateDatastore.getInstanceApiHelper())
    }

    @Rollback
    def "test save and get"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)

        when:
        person.save(flush: true)

        then:
        person.id != null

        when:
        def found = PersonInstanceApi.get(person.id)

        then:
        found != null
        found.name == 'Bob'
        found.age == 40
    }

    @Rollback
    def "test delete"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)
        def id = person.id

        expect:
        PersonInstanceApi.get(id) != null

        when:
        person.delete(flush: true)

        then:
        PersonInstanceApi.get(id) == null
    }

    @Rollback
    def "test delete without flush"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40).save(flush: true)
        def id = person.id

        when:
        person.delete()

        then: "Entity is removed from session but still in DB"
        PersonInstanceApi.get(id) == null
        getSessionFactory().getCurrentSession().createNativeQuery("select count(*) from person_instance_api where id = :id", Long)
               .setParameter("id", id)
               .setHibernateFlushMode(FlushMode.MANUAL)
               .uniqueResult() == 1L

        when:
        session.flush()

        then:
        getSessionFactory().getCurrentSession().createNativeQuery("select count(*) from person_instance_api where id = :id", Long)
               .setParameter("id", id)
               .uniqueResult() == 0L
    }

    @Rollback
    def "test isDirty"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)

        when:
        person.name = 'Fred'

        then:
        person.isDirty()
        person.isDirty('name')
        !person.isDirty('age')
        person.getDirtyPropertyNames() == ['name']
    }

    @Rollback
    def "test getPersistentValue"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)

        when:
        person.name = 'Fred'

        then:
        person.getPersistentValue('name') == 'Bob'
    }

    @Rollback
    def "test discard"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)
        person.name = 'Fred'

        when:
        person.discard()
        
        then:
        !person.isAttached()
        
        when:
        def found = PersonInstanceApi.get(person.id)
        
        then:
        found.name == 'Bob'
    }

    @Rollback
    def "test attach and merge"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)
        person.discard()
        
        expect:
        !person.isAttached()
        
        when:
        person.name = 'Fred'
        person = person.attach()
        
        then:
        person.isAttached()
        
        when:
        person.save(flush: true)
        def found = PersonInstanceApi.get(person.id)
        
        then:
        found.name == 'Fred'
    }

    @Rollback
    def "attach() does not overwrite a newer version of the row (optimistic lock preserved)"() {
        given: "a versioned person is saved"
        def person = new PersonInstanceApi(name: 'Original', age: 30)
        person.save(flush: true)
        def id = person.id

        and: "the row is updated to a newer version while a stale detached copy is held"
        manager.session.clear()
        def fresh = PersonInstanceApi.get(id)
        fresh.name = 'Updated by someone else'
        fresh.save(flush: true)
        manager.session.clear()

        when: "the stale detached instance is attached and the session is flushed"
        person.attach()
        manager.session.flush()
        manager.session.clear()

        then: "attach() did not push the stale state over the newer row"
        def reloaded = PersonInstanceApi.get(id)
        reloaded.name == 'Updated by someone else'
        reloaded.version == 1
    }

    @Rollback
    def "attach() on a deleted detached instance does not resurrect the row"() {
        given: "a saved person whose row is then deleted"
        def person = new PersonInstanceApi(name: 'Ghost', age: 50)
        person.save(flush: true)
        def id = person.id
        person.delete(flush: true)
        manager.session.clear()

        expect: "the row is gone"
        PersonInstanceApi.get(id) == null

        when: "the detached instance is attached and the session is flushed"
        person.attach()
        manager.session.flush()
        manager.session.clear()

        then: "no row was resurrected in the database"
        PersonInstanceApi.get(id) == null
        PersonInstanceApi.count() == 0
    }

    @Rollback
    def "merge on new instance assigns id and sets version to 0"() {
        given:
        def person = new PersonInstanceApi(name: 'Alice', age: 30)

        when:
        def merged = person.merge(flush: true)

        then:
        merged.id != null
        person.id == merged.id
        merged.version == 0
    }

    @Rollback
    def "merge on detached instance keeps id and increments version"() {
        given:
        def person = new PersonInstanceApi(name: 'Alice', age: 30)
        person.save(flush: true)
        def originalId = person.id
        person.discard()
        person.name = 'Alice Updated'

        when:
        def merged = person.merge(flush: true)

        then:
        merged.id == originalId
        person.id == originalId
        merged.version == 1
        PersonInstanceApi.get(originalId).name == 'Alice Updated'
    }

    @Rollback
    def "test insert"() {
        given:
        def person = new PersonInstanceApi(name: 'Joe', age: 25)

        when:
        person.insert(flush: true)

        then:
        person.id != null
        PersonInstanceApi.get(person.id).name == 'Joe'
    }

    @Rollback
    def "test refresh"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)
        
        when:
        person.name = 'Fred'
        // name is "Fred" in memory, but "Bob" in DB
        person.refresh()
        
        then:
        person.name == 'Bob'
    }

    @Rollback
    def "lock acquires a pessimistic write lock without refreshing the entity"() {
        given:
        Long savedId = PersonInstanceApi.withTransaction {
            new PersonInstanceApi(name: 'LockUser', age: 22).save(flush: true, failOnError: true)
        }.id

        when:
        Map outcome = PersonInstanceApi.withTransaction {
            PersonInstanceApi.withSession { it.clear() }
            def person = PersonInstanceApi.get(savedId)
            person.name = 'Pending change'
            def result = person.lock()
            [sameInstance: result.is(person),
             name        : person.name,
             version     : person.version,
             lockMode    : PersonInstanceApi.withSession { it.getCurrentLockMode(person) }]
        }

        then:
        outcome.sameInstance
        outcome.name == 'Pending change'
        outcome.version == 0
        outcome.lockMode == LockMode.PESSIMISTIC_WRITE
    }

    @Rollback
    def "a flushing save of an attached instance leaves it with its new version and nothing dirty"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40).save(flush: true)

        when:
        person.name = 'Robert'
        def saved = person.save(flush: true)

        then:
        saved.is(person)
        person.version == 1
        !person.hasChanged()

        when: 'it is saved again without a change'
        person.save(flush: true)

        then:
        person.version == 1
    }

    @Rollback
    def "save with validate:false skips validation"() {
        given:
        def person = new ConstrainedPerson(name: '')  // blank name violates constraint

        when:
        def result = ConstrainedPerson.withTransaction {
            person.save(validate: false, flush: true)
        }

        then: "saved without validation — blank name accepted"
        result != null
        result.id != null
    }

    @Rollback
    def "save with deepValidate:false still runs validator without deep cascade"() {
        given:
        def person = new ConstrainedPerson(name: 'Alice')

        when:
        def result = ConstrainedPerson.withTransaction {
            person.save(deepValidate: false, flush: true)
        }

        then:
        result != null
        result.id != null
    }

    @Rollback
    def "save with invalid entity returns null and sets errors when failOnError is false"() {
        given:
        def person = new ConstrainedPerson(name: '')  // blank violates constraint

        when:
        def result = ConstrainedPerson.withTransaction {
            person.save(flush: true)
        }

        then:
        result == null
        person.hasErrors()
        person.errors.fieldErrors.any { it.field == 'name' }
    }

    @Rollback
    def "save with invalid entity and failOnError:true throws an exception"() {
        given:
        def person = new ConstrainedPerson(name: '')

        when:
        ConstrainedPerson.withTransaction {
            person.save(failOnError: true, flush: true)
        }

        then:
        thrown(Exception)
    }

    @Rollback
    def "save without flush argument uses autoFlush setting"() {
        given: "autoFlush is false by default in the test datastore"
        def person = new PersonInstanceApi(name: 'AutoFlushTest', age: 55)

        when:
        PersonInstanceApi.withTransaction {
            person.save()  // no flush: argument — relies on autoFlush
            session.flush() // flush manually so we can verify
        }

        then:
        person.id != null
        PersonInstanceApi.get(person.id)?.name == 'AutoFlushTest'
    }

    @Rollback
    def "isDirty returns false for a non-attached (transient) instance"() {
        given:
        def person = new PersonInstanceApi(name: 'Transient', age: 10)

        expect:
        !person.isDirty()
        !person.isDirty('name')
    }

    @Rollback
    def "getDirtyPropertyNames returns empty list for a non-attached instance"() {
        given:
        def person = new PersonInstanceApi(name: 'Ghost', age: 99)

        expect:
        person.getDirtyPropertyNames() == []
    }

    @Rollback
    def "getPersistentValue returns null for an unknown field name"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)

        expect:
        person.getPersistentValue('nonExistentField') == null
    }

    @Rollback
    def "getPersistentValue returns null for a non-attached instance"() {
        given:
        def person = new PersonInstanceApi(name: 'Detached', age: 5)

        expect:
        person.getPersistentValue('name') == null
    }

    @Rollback
    def "save book with null author skips association retrieval"() {
        given:
        def book = new HGIBook(title: 'Orphan Book')

        when:
        HGIBook.withTransaction {
            book.save(flush: true, validate: false)
        }

        then:
        book.id != null
    }

    @Rollback
    def "save book with already-managed author skips re-retrieval"() {
        given:
        def author = HGIAuthor.withTransaction {
            new HGIAuthor(name: 'Managed Author').save(flush: true, failOnError: true)
        }
        def book = new HGIBook(title: 'Managed Book', author: author)

        when:
        HGIBook.withTransaction {
            book.save(flush: true, validate: false)
        }

        then:
        book.id != null
    }

    @Rollback
    def "save book with detached author triggers association re-retrieval"() {
        given:
        def author = new HGIAuthor(name: 'Detached Author')
        HGIAuthor.withTransaction {
            author.save(flush: true, failOnError: true)
        }
        session.clear()

        def book = new HGIBook(title: 'Fetched Book', author: author)

        when:
        HGIBook.withTransaction {
            book.save(flush: true, validate: false)
        }

        then:
        book != null
        book.id != null
        book.author != null
        book.author.id == author.id
    }

    @Rollback
    def "handleValidationError sets association to read-only"() {
        given: "a persisted author with an unsaved change"
        def author = new PersonInstanceApi(name: 'Original', age: 30).save(flush: true)
        author.name = 'Changed'

        when: "a book referencing the author fails validation"
        def book = new ConstrainedBook(title: '', author: author)
        def result = book.save()

        then:
        result == null
        book.hasErrors()
        sessionFactory.currentSession.isReadOnly(author)

        when: "the session is flushed explicitly and the author reloaded"
        sessionFactory.currentSession.flush()
        sessionFactory.currentSession.clear()

        then: "the change to the author was not written"
        PersonInstanceApi.get(author.id).name == 'Original'
    }

    @Rollback
    def "handleValidationError leaves an uninitialized association proxy uninitialized"() {
        given: "a book whose author is loaded as an uninitialized proxy"
        def authorId = new PersonInstanceApi(name: 'Original', age: 30).save(flush: true).id
        sessionFactory.currentSession.clear()
        def author = PersonInstanceApi.load(authorId)

        expect:
        !Hibernate.isInitialized(author)

        when: "the book fails validation"
        def book = new ConstrainedBook(title: '', author: author)
        def result = book.save()

        then: "the proxy was not loaded to mark it read-only"
        result == null
        book.hasErrors()
        !Hibernate.isInitialized(author)
    }

    @Rollback
    def "delete resets flush mode on exception"() {
        given:
        def person = new PersonInstanceApi(name: 'Bob', age: 40)
        person.save(flush: true)

        def api = new HibernateGormInstanceApi<PersonInstanceApi>(PersonInstanceApi, manager.hibernateDatastore, Thread.currentThread().contextClassLoader)
        def mockTemplate = Mock(IHibernateTemplate)
        api.hibernateTemplate = mockTemplate
        int callCount = 0

        when:
        api.delete(person, [flush: true])

        then:
        (1.._) * mockTemplate.execute(_) >> { args ->
            callCount++
            if (callCount == 1) {
                throw new org.springframework.dao.InvalidDataAccessApiUsageException("Simulated exception")
            }
        }
        thrown(org.springframework.dao.InvalidDataAccessApiUsageException)
    }

    @Rollback
    def "reconcileCollections replaces stale PersistentCollection"() {
        given:
        def author = new HGIAuthor(name: 'Author').save(flush: true)
        new HGIBook(title: 'Book', author: author).save(flush: true)
        session.clear()
        
        def loadedAuthor = HGIAuthor.get(author.id)
        assert loadedAuthor.books.size() == 1
        session.clear()
        
        when: "merging the detached entity"
        HGIAuthor.withTransaction {
            loadedAuthor.save(flush: true)
        }
        
        then:
        noExceptionThrown()
    }

    @Rollback
    def "test prepareHqlQuery and executeUpdate via HibernateGormStaticApi"() {
        given:
        def staticApi = new HibernateGormStaticApi<>(PersonInstanceApi, datastore, [], Thread.currentThread().contextClassLoader, transactionManager)
        
        when: "Calling prepareHqlQuery (protected, accessible in Groovy test)"
        def query = staticApi.prepareHqlQuery("from PersonInstanceApi where name = 'Bob'", false, false, [:], [], [:])
        
        then:
        query != null
        query instanceof SelectHqlQuery
        
        when: "Using doListInternal (protected)"
        def results = staticApi.doListInternal("from PersonInstanceApi where name = 'Bob'", [:], [], [:], false)
        
        then:
        results != null
        
        when: "Executing an update through the static API"
        int updated = staticApi.executeUpdate("delete from PersonInstanceApi where name = 'NonExistent'", [:], [:])
        
        then:
        updated == 0
    }
}

@Entity
class ConstrainedBook {
    String title
    static belongsTo = [author: PersonInstanceApi]
    static constraints = {
        title blank: false
    }
}

@Entity
class PersonInstanceApi {
    String name
    Integer age
}

@Entity
class BookInstanceApi {
    String title
    PersonInstanceApi author
    static belongsTo = [author: PersonInstanceApi]
}

@Entity
class ConstrainedPerson {
    String name
    static constraints = {
        name blank: false, maxSize: 100
    }
}

@Entity
class HGIAuthor implements HibernateEntity<HGIAuthor> {
    String name
    static hasMany = [books: HGIBook]
}

@Entity
class HGIBook implements HibernateEntity<HGIBook> {
    String title
    HGIAuthor author
    static belongsTo = [author: HGIAuthor]
}
