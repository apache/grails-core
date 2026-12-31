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
package grails.gorm.tests

import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.HibernateDatastore

/**
 * The {@code unique} constraint of an entity mapped to every connection checks the connection a connection block
 * names, as the unqualified calls inside the block do, and the default connection outside any block.
 */
@Issue('https://github.com/apache/grails-core/issues/16934')
class UniqueConstraintConnectionScopeHibernate5Spec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            'dataSource.url'      : 'jdbc:h2:mem:uniqueScopeDefault;LOCK_TIMEOUT=10000',
            'dataSource.dbCreate' : 'create-drop',
            'dataSource.dialect'  : H2Dialect.name,
            'dataSources.second'  : [url: 'jdbc:h2:mem:uniqueScopeSecond;LOCK_TIMEOUT=10000'],
            'dataSources.third'   : [url: 'jdbc:h2:mem:uniqueScopeThird;LOCK_TIMEOUT=10000']
    ]), UnqScopeEntity, UnqScopeAnimal, UnqScopeDog, UnqScopeAuthor, UnqScopeBook, UnqScopeLookup, UnqScopeChecked)

    void cleanup() {
        [UnqScopeBook, UnqScopeAuthor, UnqScopeAnimal].each { Class type ->
            type.withNewTransaction { type.executeUpdate("delete from ${type.simpleName}".toString()) }
            type.second.withNewTransaction { type.second.executeUpdate("delete from ${type.simpleName}".toString()) }
        }
        UnqScopeEntity.withNewTransaction { UnqScopeEntity.executeUpdate('delete from UnqScopeEntity') }
        UnqScopeEntity.second.withNewTransaction { UnqScopeEntity.second.executeUpdate('delete from UnqScopeEntity') }
        UnqScopeEntity.third.withNewTransaction { UnqScopeEntity.third.executeUpdate('delete from UnqScopeEntity') }
    }

    void 'a save through the default connection leaves the queries of a validator on the connection of the block'() {
        given: 'one row of the validated class on the second connection only'
        UnqScopeChecked.second.withNewTransaction {
            new UnqScopeChecked(name: 'other').second.save(validate: false, flush: true)
        }
        UnqScopeChecked.outcome = 'accepts'
        UnqScopeChecked.seenOfItself = null

        when:
        UnqScopeChecked.withNewSession {
            UnqScopeChecked.second.withNewSession {
                UnqScopeChecked.DEFAULT.save(new UnqScopeChecked(name: 'free'))
            }
        }

        then: 'the validator counted the rows of the second connection'
        UnqScopeChecked.seenOfItself == 1

        cleanup:
        UnqScopeChecked.second.withNewTransaction { UnqScopeChecked.second.executeUpdate('delete from UnqScopeChecked') }
        UnqScopeChecked.withNewTransaction { UnqScopeChecked.executeUpdate('delete from UnqScopeChecked') }
    }

    void 'a changed child is checked at the flush on the connection of the session that flushes it'() {
        given: 'a title held on the second connection only, and an author with a book on the default connection'
        UnqScopeBook.second.withNewTransaction {
            new UnqScopeBook(title: 'taken').second.save(validate: false, flush: true)
        }
        Long id = UnqScopeAuthor.withNewTransaction {
            UnqScopeAuthor author = new UnqScopeAuthor(name: 'author')
            author.addToBooks(new UnqScopeBook(title: 'first'))
            author.save(flush: true, failOnError: true).id
        }

        when: 'the author of the default connection is saved inside a block of the second'
        UnqScopeAuthor.withNewTransaction {
            UnqScopeAuthor author = UnqScopeAuthor.get(id)
            author.books.first().title = 'taken'
            UnqScopeBook.second.withNewSession {
                author.save(flush: true)
            }
        }

        then:
        UnqScopeAuthor.withNewSession { UnqScopeAuthor.get(id).books.first().title } == 'taken'
    }

    void 'a flush of the default connection inside a block of the second checks the default connection'() {
        given: 'a title held on the second connection only, and a book on the default connection'
        UnqScopeBook.second.withNewTransaction {
            new UnqScopeBook(title: 'taken').second.save(validate: false, flush: true)
        }
        Long id = UnqScopeBook.withNewTransaction { new UnqScopeBook(title: 'first').save(flush: true, failOnError: true).id }

        when: 'the session of the default connection is flushed inside a block of the second'
        UnqScopeBook.withNewSession { session ->
            UnqScopeBook.withTransaction {
                UnqScopeBook.get(id).title = 'taken'
                UnqScopeBook.second.withNewSession {
                    session.flush()
                }
            }
        }

        then:
        UnqScopeBook.withNewSession { UnqScopeBook.get(id).title } == 'taken'
    }

    void 'a flush of the default connection inside a block of the second rejects a duplicate of the default connection'() {
        given: 'two books on the default connection only'
        Long id = UnqScopeBook.withNewTransaction {
            new UnqScopeBook(title: 'taken').save(flush: true, failOnError: true)
            new UnqScopeBook(title: 'first').save(flush: true, failOnError: true).id
        }

        when:
        UnqScopeBook.withNewSession { session ->
            UnqScopeBook.withTransaction {
                UnqScopeBook.get(id).title = 'taken'
                UnqScopeBook.second.withNewSession {
                    session.flush()
                }
            }
        }

        then: 'the update is vetoed'
        UnqScopeBook.withNewSession { UnqScopeBook.get(id).title } == 'first'
    }

    void 'a duplicate that exists only on the connection of the block is rejected inside the block'() {
        given: 'a row on the second connection only'
        UnqScopeEntity.second.withNewTransaction {
            new UnqScopeEntity(name: 'taken').second.save(validate: false, flush: true)
        }

        expect: 'the block checks the second connection'
        UnqScopeEntity.second.withNewSession {
            !new UnqScopeEntity(name: 'taken').validate()
        }

        and: 'the default connection, which has no such row, accepts it'
        UnqScopeEntity.withNewSession {
            new UnqScopeEntity(name: 'taken').validate()
        }
    }

    void 'the check runs on the connection the save names, not on the block around it'() {
        given: 'a row on the second connection only'
        UnqScopeEntity.second.withNewTransaction {
            new UnqScopeEntity(name: 'taken').second.save(validate: false, flush: true)
        }

        when: 'the save names the third connection inside a block of the second, with a session open for the third'
        UnqScopeEntity book = new UnqScopeEntity(name: 'taken')
        UnqScopeEntity saved = UnqScopeEntity.third.withNewSession {
            UnqScopeEntity.second.withNewSession {
                book.third.save()
            }
        }

        then: 'the third has no such row, so the save goes through'
        book.errors.allErrors.toString() == '[]'
        saved != null
    }

    void 'a save through the API of the default connection checks the default connection, not the block around it'() {
        given: 'a row on the second connection only'
        UnqScopeEntity.second.withNewTransaction {
            new UnqScopeEntity(name: 'taken').second.save(validate: false, flush: true)
        }

        when: 'the default connection API saves it inside a block of the second, with a session open for the default'
        UnqScopeEntity book = new UnqScopeEntity(name: 'taken')
        UnqScopeEntity saved = UnqScopeEntity.withNewSession {
            UnqScopeEntity.second.withNewSession {
                UnqScopeEntity.DEFAULT.save(book)
            }
        }

        then: 'the default connection has no such row, so the save goes through'
        book.errors.allErrors.toString() == '[]'
        saved != null
    }

    void 'a save through the API of the second connection checks the second connection outside any block'() {
        given: 'a row on the second connection only'
        UnqScopeEntity.second.withNewTransaction {
            new UnqScopeEntity(name: 'taken').second.save(validate: false, flush: true)
        }

        expect: 'the second connection rejects it'
        UnqScopeEntity.withNewSession {
            UnqScopeEntity.second.withNewSession {
                UnqScopeEntity.second.save(new UnqScopeEntity(name: 'taken')) == null
            }
        }
    }

    void 'a subclass is checked on the connection of its own block, and of the block of its parent'() {
        given: 'one tag on the second connection only and one on the default connection only'
        UnqScopeAnimal.second.withNewTransaction {
            new UnqScopeDog(tag: 'onSecondTag').second.save(validate: false, flush: true)
        }
        UnqScopeAnimal.withNewTransaction {
            new UnqScopeDog(tag: 'onDefaultTag').save(validate: false, flush: true)
        }

        expect: 'the block of the subclass checks the second connection'
        UnqScopeDog.withNewSession {
            UnqScopeDog.second.withNewSession {
                !new UnqScopeDog(tag: 'onSecondTag').validate() && new UnqScopeDog(tag: 'onDefaultTag').validate()
            }
        }

        and: 'the block of the parent routes the parent only, so the subclass is checked where it is saved, on the default connection'
        UnqScopeAnimal.withNewSession {
            UnqScopeAnimal.second.withNewSession {
                new UnqScopeDog(tag: 'onSecondTag').validate() && !new UnqScopeDog(tag: 'onDefaultTag').validate()
            }
        }
    }

    void 'a cascaded instance is checked on the connection of the save that names it'() {
        given: 'a title on the second connection only'
        UnqScopeBook.second.withNewTransaction {
            new UnqScopeBook(title: 'onSecondTitle').second.save(validate: false, flush: true)
        }

        when: 'the author is validated through the API of the second connection, with a book that has the title'
        UnqScopeAuthor author = new UnqScopeAuthor(name: 'a')
        author.addToBooks(new UnqScopeBook(title: 'onSecondTitle'))
        boolean validOnSecond = UnqScopeAuthor.withNewSession {
            UnqScopeAuthor.second.withNewSession {
                UnqScopeAuthor.second.save(author) != null
            }
        }

        then: 'the book is checked on the second connection too, and refused'
        !validOnSecond
    }

    void 'a duplicate that exists only on the default connection is accepted inside the block of the second'() {
        given: 'a row on the default connection only'
        UnqScopeEntity.withNewTransaction {
            new UnqScopeEntity(name: 'taken').save(validate: false, flush: true)
        }

        expect:
        UnqScopeEntity.second.withNewSession {
            new UnqScopeEntity(name: 'taken').validate()
        }

        and: 'the default connection rejects it'
        UnqScopeEntity.withNewSession {
            !new UnqScopeEntity(name: 'taken').validate()
        }
    }

    private boolean childScopedSave(String entry, String scope, String where) {
        // the title is taken on the connections that the row names, and nowhere else
        if (where in ['only on the second connection', 'on both']) {
            UnqScopeBook.second.withNewTransaction {
                new UnqScopeBook(title: 'taken').second.save(validate: false, flush: true)
            }
        }
        if (where in ['only on the default connection', 'on both']) {
            UnqScopeBook.withNewTransaction {
                new UnqScopeBook(title: 'taken').save(validate: false, flush: true)
            }
        }
        UnqScopeAuthor author = new UnqScopeAuthor(name: 'a')
        author.addToBooks(new UnqScopeBook(title: 'taken'))
        Closure save = {
            switch (entry) {
                case 'the API of the default connection':
                    return UnqScopeAuthor.DEFAULT.save(author) != null
                case 'an unqualified instance save':
                    return author.save() != null
                default:
                    return author.validate()
            }
        }
        // the block is for the class of the child, and the author is not in it: the cascaded book is the only one it can reach
        scope == 'a session' ?
                UnqScopeAuthor.withNewSession { UnqScopeBook.second.withNewSession(save) } :
                UnqScopeAuthor.withNewTransaction { UnqScopeBook.second.withNewTransaction(save) }
    }

    void 'a custom validator that queries another class reads the connection of the block around the validation, as before'() {
        given: 'one lookup row on the second connection only'
        UnqScopeLookup.second.withNewTransaction {
            new UnqScopeLookup(code: 'one').second.save(validate: false, flush: true)
        }
        UnqScopeChecked.seen = null

        when: 'the default connection API validates inside a block of the second for the lookup class'
        UnqScopeLookup.withNewSession {
            UnqScopeLookup.second.withNewSession {
                new UnqScopeChecked(name: 'a').validate()
            }
        }

        then: 'the validator saw the second connection, which holds the row'
        UnqScopeChecked.seen == 1

        when: 'the same validation runs outside every block'
        UnqScopeChecked.seen = null
        UnqScopeLookup.withNewSession { new UnqScopeChecked(name: 'a').validate() }

        then: 'it sees the default connection, which holds none'
        UnqScopeChecked.seen == 0

        cleanup:
        UnqScopeLookup.withNewTransaction { UnqScopeLookup.executeUpdate('delete from UnqScopeLookup') }
        UnqScopeLookup.second.withNewTransaction { UnqScopeLookup.second.executeUpdate('delete from UnqScopeLookup') }
    }

    void "after #entry whose validator #outcome, the block around it still reads and checks the second connection"() {
        given: 'a lookup row and a taken name on the second connection only'
        UnqScopeLookup.second.withNewTransaction {
            new UnqScopeLookup(code: 'one').second.save(validate: false, flush: true)
        }
        UnqScopeChecked.second.withNewTransaction {
            new UnqScopeChecked(name: 'taken').second.save(validate: false, flush: true)
        }
        UnqScopeChecked.outcome = outcome

        when: 'the call runs inside a block of the second connection for both classes'
        Long lookupAfter = null
        Boolean takenAfter = null
        Throwable failure = null
        UnqScopeChecked.second.withNewSession {
            UnqScopeLookup.second.withNewSession {
                try {
                    call.call(new UnqScopeChecked(name: 'a'))
                }
                catch (IllegalStateException e) {
                    failure = e
                }
                UnqScopeChecked.outcome = 'accepts'
                lookupAfter = UnqScopeLookup.count()
                takenAfter = !new UnqScopeChecked(name: 'taken').validate()
            }
        }

        then: 'the lookup and the unique check are on the second connection again'
        (failure != null) == (outcome == 'throws')
        lookupAfter == 1
        takenAfter

        cleanup:
        UnqScopeChecked.outcome = 'accepts'
        UnqScopeChecked.withNewTransaction { UnqScopeChecked.executeUpdate('delete from UnqScopeChecked') }
        UnqScopeChecked.second.withNewTransaction { UnqScopeChecked.second.executeUpdate('delete from UnqScopeChecked') }
        UnqScopeLookup.second.withNewTransaction { UnqScopeLookup.second.executeUpdate('delete from UnqScopeLookup') }

        where:
        [entry, outcome] << [
                ['a save through the API of the default connection', 'a save that names the third connection', 'a validation'],
                ['accepts', 'rejects', 'throws']].combinations()
        call = [
                'a save through the API of the default connection': { UnqScopeChecked c -> UnqScopeChecked.DEFAULT.withNewSession { UnqScopeChecked.DEFAULT.save(c) } },
                'a save that names the third connection'          : { UnqScopeChecked c -> UnqScopeChecked.third.withNewSession { c.third.save() } },
                'a validation'                                    : { UnqScopeChecked c -> c.validate() }
        ][entry]
    }

    void "a #entry of an author with a book titled taken, #where, inside #scope of the second connection for the book, is accepted: #accepted"() {
        expect: 'a cascaded book follows the connection of the save that names the default connection, not the block for its class'
        childScopedSave(entry, scope, where) == accepted

        cleanup:
        [UnqScopeBook, UnqScopeAuthor].each { Class type ->
            type.withNewTransaction { type.executeUpdate("delete from ${type.simpleName}".toString()) }
            type.second.withNewTransaction { type.second.executeUpdate("delete from ${type.simpleName}".toString()) }
        }

        where:
        [entry, scope, where] << [
                ['the API of the default connection', 'an unqualified instance save', 'a validation'],
                ['a session', 'a transaction'],
                ['only on the second connection', 'only on the default connection', 'on both', 'on neither']].combinations()
        accepted = !(where in ['only on the default connection', 'on both'])
    }
}

@Entity
class UnqScopeEntity {

    String name

    static constraints = {
        name(unique: true)
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqScopeAnimal {

    String tag

    static constraints = {
        tag(unique: true)
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqScopeDog extends UnqScopeAnimal {

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqScopeAuthor {

    String name

    static hasMany = [books: UnqScopeBook]

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqScopeBook {

    String title

    static belongsTo = [author: UnqScopeAuthor]

    static constraints = {
        title(unique: true)
        author(nullable: true)
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqScopeLookup {

    String code

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqScopeChecked {

    static Integer seen
    static Integer seenOfItself
    static String outcome = 'accepts'

    String name

    static constraints = {
        name(unique: true, validator: { String value, UnqScopeChecked checked ->
            UnqScopeChecked.seen = UnqScopeLookup.count()
            UnqScopeChecked.seenOfItself = UnqScopeChecked.count()
            if (UnqScopeChecked.outcome == 'throws') {
                throw new IllegalStateException('the validator failed')
            }
            UnqScopeChecked.outcome == 'accepts'
        })
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
    }
}
