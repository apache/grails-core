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
package org.grails.orm.hibernate.connections

import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import grails.gorm.transactions.Transactional
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * Created by graemerocher on 06/07/2016.
 */
class MultipleDataSourceConnectionsSpec extends Specification {
    @Shared  Map config = [
            'dataSource.url':"jdbc:h2:mem:grailsDB;LOCK_TIMEOUT=10000",
            'dataSource.dbCreate': 'create-drop',
            'dataSource.dialect': H2Dialect.name,
            'dataSource.formatSql': 'true',
            'hibernate.flush.mode': 'COMMIT',
            'hibernate.cache.queries': 'true',
            'hibernate.hbm2ddl.auto': 'create-drop',
            'dataSources.books':[url:"jdbc:h2:mem:books;LOCK_TIMEOUT=10000"],
            'dataSources.moreBooks.url':"jdbc:h2:mem:moreBooks;LOCK_TIMEOUT=10000",
            'dataSources.moreBooks.hibernate.default_schema':"schema2"
    ]

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config),Book, Author )

    void "Test map to multiple data sources"() {

        when: "The default data source is used"
        int result = Author.withTransaction {
            new Author(name: 'Fred').save(flush:true)
            Author.count()
        }



        then:"The default data source is bound"
        result ==1
        Book.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL()  }
            assert url  == "jdbc:h2:mem:books"
            return true
        }
        Book.moreBooks.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL()  }
            assert url   == "jdbc:h2:mem:moreBooks"
            return true
        }
        Author.withNewSession { Author.count() == 1 }
        Author.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL()  }
            assert url  == "jdbc:h2:mem:grailsDB"
            return true
        }
        Author.books.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL()  }
            assert url  == "jdbc:h2:mem:books"
            return true
        }
        Author.moreBooks.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL()  }
            assert url == "jdbc:h2:mem:moreBooks"
            return true
        }

        when:"A book is saved"
        Book b =  Book.withTransaction {
            new Book(name: "The Stand").save(flush:true)
            Book.first()
        }



        then:"The data was saved correctly"
        b.name == 'The Stand'
        b.dateCreated
        b.lastUpdated


        when:"A new data source is added at runtime"
        datastore.connectionSources.addConnectionSource("yetAnother", [pooled         : true,
                                                                       dbCreate       : "create-drop",
                                                                       logSql         : false,
                                                                       formatSql      : true,
                                                                       url            : "jdbc:h2:mem:yetAnotherDB;LOCK_TIMEOUT=10000"])

        then:"The other data sources have not been touched"
        Author.withTransaction { Author.count() } == 1
        Book.withTransaction { Book.count() } == 1
        Author.yetAnother.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL()  }
            assert url  == "jdbc:h2:mem:yetAnotherDB"
            return true
        }
    }

    void "an instance saved inside a named connection's own transaction is written to that connection"() {
        given:
        String name = "Saved in books ${UUID.randomUUID()}"

        when:
        Author.books.withTransaction {
            new Author(name: name).save(flush: true)
        }

        then: "it is in that connection's database, not the entity's default one"
        Author.books.withTransaction { Author.books.findByName(name) } != null
        Author.withTransaction { Author.findByName(name) } == null

        and: "the class's own calls inside that connection's session and transactions read from it"
        Author.books.withNewSession { Author.findByName(name)?.name } == name
        Author.books.withTransaction { Author.countByName(name) } == 1
        Author.books.withNewTransaction { Author.countByName(name) } == 1
    }

    void "the class's own calls inside a method annotated @Transactional with a connection use that connection"() {
        given:
        String name = "Saved through the books transaction ${UUID.randomUUID()}"
        TestService testService = datastore.getDatastoreForConnection("books").getService(TestService)

        when:
        testService.saveAuthor(name)

        then: "it is in that connection's database, not the entity's default one"
        Author.books.withTransaction { Author.books.findByName(name) } != null
        Author.withTransaction { Author.findByName(name) } == null

        and:
        testService.countAuthors(name) == 1
    }

    void "static GORM operations use first non-default datasource for multi datasource entity"() {
        given: "a unique book name"
        def uniqueName = "The Stand ${UUID.randomUUID()}"

        when: "saving a book to the books datasource"
        Book.withTransaction {
            new Book(name: uniqueName).save(flush: true)
        }

        then: "withNewSession uses books datasource"
        Book.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL() }
            assert url == "jdbc:h2:mem:books"
            return true
        }

        when: "executing a static query"
        def books = Book.withTransaction {
            Book.executeQuery("from Book where name = :name", [name: uniqueName])
        }

        then: "the books datasource is queried"
        books.size() == 1

        when: "executing criteria query"
        def criteriaResults = Book.withTransaction {
            Book.withCriteria {
                eq('name', uniqueName)
            }
        }

        then: "criteria uses the books datasource"
        criteriaResults.size() == 1

        when: "executing update"
        def updatedName = "The Stand Updated ${UUID.randomUUID()}"
        int updated = Book.withTransaction {
            Book.executeUpdate("update Book set name = :name where name = :oldName", [name: updatedName, oldName: uniqueName])
        }

        then: "update affects the books datasource"
        updated == 1
        Book.withTransaction { Book.findByName(updatedName) } != null

        when: "executing a static transaction"
        int count = Book.withTransaction {
            Book.countByName(updatedName)
        }

        then: "transaction uses the books datasource"
        count == 1
    }

    void "ALL mapped entity uses default datasource for withNewSession"() {
        when: "requesting a new session for ALL mapped entity"
        def url = Author.withNewSession { Session s ->
            s.doReturningWork { return it.metaData.getURL() }
        }

        then: "default datasource is used"
        url == "jdbc:h2:mem:grailsDB"
    }

    void "test @Transactional with connection property to non-default database"() {

        when:
        TestService testService = datastore.getDatastoreForConnection("books").getService(TestService)
        testService.doSomething()

        then:
        noExceptionThrown()
    }

    void "late registered entity is enhanced without child datastore listener failure"() {
        when: "an entity is added after child datastores have been initialized"
        datastore.mappingContext.addPersistentEntity(LateRegisteredBook)

        then: "the parent enhancer registers public GORM APIs for the mapped datasource"
        LateRegisteredBook.withNewSession { Session s ->
            def url = s.doReturningWork { return it.metaData.getURL() }
            assert url == "jdbc:h2:mem:books"
            return true
        }
    }

    void "suspending and resuming a transaction preserves the outer session and independent commit"() {
        given:
        def service = new PropagationService()
        String prefix = UUID.randomUUID().toString()

        when:
        service.requiredSession()

        then:
        thrown(IllegalTransactionStateException)

        when:
        Author.withTransaction { outer ->
            def session = Author.withSession { it }
            new Author(name: prefix + '-outer').save(flush: true, failOnError: true)
            assert service.requiredSession().is(session)
            assert !service.activeOutside()
            assert service.requiredSession().is(session)
            assert !service.saveIndependently(prefix + '-inner').is(session)
            assert service.requiredSession().is(session)
            outer.setRollbackOnly()
        }

        then:
        Author.withNewSession { Author.findAllByNameLike(prefix + '%')*.name } == [prefix + '-inner']

        cleanup:
        Author.withTransaction { Author.findByName(prefix + '-inner')?.delete(flush: true) }
    }

    static class PropagationService {

        @Transactional(propagation = Propagation.MANDATORY)
        Session requiredSession() {
            Author.withSession { it }
        }

        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        boolean activeOutside() {
            TransactionSynchronizationManager.isActualTransactionActive()
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        Session saveIndependently(String name) {
            new Author(name: name).save(flush: true, failOnError: true)
            Author.withSession { it }
        }
    }
}

@Entity
class Book {
    Long id
    Long version
    String name
    Date dateCreated
    Date lastUpdated

    static mapping = {
        datasources( ['books', 'moreBooks'] )
    }
    static constraints = {
        name blank:false
    }
}

@Entity
class Author {
    Long id
    Long version
    String name

    static mapping = {
        datasource 'ALL'
    }
    static constraints = {
        name blank:false
    }
}

@Service
@Transactional(connection = "books")
class TestService {

    def doSomething() {}

    Author saveAuthor(String name) {
        new Author(name: name).save(flush: true)
    }

    Number countAuthors(String name) {
        Author.countByName(name)
    }
}

@Entity
class LateRegisteredBook {
    Long id
    Long version
    String name

    static mapping = {
        datasource 'books'
    }
}



