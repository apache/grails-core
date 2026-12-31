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

import grails.gorm.annotation.Entity
import grails.gorm.transactions.Rollback
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

/**
 * Created by graemerocher on 17/02/2017.
 */
class UniqueWithMultipleDataSourcesSpec extends Specification {

    @Shared
    Map config = [
            'dataSource.url'        : "jdbc:h2:mem:grailsDB;LOCK_TIMEOUT=10000",
            'dataSource.dbCreate'   : 'update',
            'dataSource.dialect'    : H2Dialect.name,
            'dataSource.formatSql'  : 'true',
            'hibernate.flush.mode'  : 'COMMIT',
            'hibernate.cache.queries': 'true',
            'hibernate.cache'       : ['use_second_level_cache': true, 'region.factory_class': 'org.hibernate.cache.ehcache.EhCacheRegionFactory'],
            'hibernate.hbm2ddl.auto': 'create',
            'dataSources.second'    : [url: "jdbc:h2:mem:second;LOCK_TIMEOUT=10000"],
            'dataSources.third'     : [url: "jdbc:h2:mem:third;LOCK_TIMEOUT=10000"],
    ]

    @Shared
    @AutoCleanup
    HibernateDatastore hibernateDatastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), Abc, UnqAnimal, UnqDog, UnqAuthor, UnqBook, UnqLookup, UnqChecked)
    @Shared
    PlatformTransactionManager transactionManager = hibernateDatastore.transactionManager

    @Rollback
    @Issue('https://github.com/apache/grails-core/issues/10481')
    void "a value that is unique on its own connection does not conflict with the same value on another"() {
        when: 'the value is saved on the default connection, and the same value on the second'
        Abc abc = new Abc(temp: "testing")
        abc.save(flush: true)

        Abc abc1 = new Abc(temp: "testing")
        Abc.second.withNewTransaction {
            abc1.second.save(flush: true)
        }

        then: 'the unique check of the second save looks at the second connection only'
        !abc1.hasErrors()
    }

    @Issue('https://github.com/apache/grails-core/issues/16934')
    void "a save that names its connection on the instance checks that connection"() {
        given: 'a value on the second connection only and another on the default connection only'
        Abc.second.withNewTransaction {
            new Abc(temp: 'named-only-second').second.save(validate: false, flush: true)
        }
        Abc.withNewTransaction {
            new Abc(temp: 'named-only-default').save(validate: false, flush: true)
        }

        when: 'each is saved through the second connection, with a session open for every connection'
        Abc onSecond = new Abc(temp: 'named-only-second')
        Abc onDefault = new Abc(temp: 'named-only-default')
        List saved = Abc.withNewSession {
            Abc.second.withNewSession {
                [onSecond.second.save(), onDefault.second.save()]
            }
        }

        then: 'the value of the second connection is refused and the one of the default connection is saved'
        saved[0] == null
        onSecond.hasErrors()
        saved[1] != null
        !onDefault.hasErrors()

        cleanup:
        [Abc, Abc.second].each { api ->
            api.withNewTransaction { api.executeUpdate('delete from Abc') }
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/16934')
    void "a save that names the third connection inside a block of the second checks the third"() {
        given: 'a value on the second connection only'
        Abc.second.withNewTransaction {
            new Abc(temp: 'named-block-second').second.save(validate: false, flush: true)
        }

        when: 'it is saved through the third connection inside a block of the second'
        Abc abc = new Abc(temp: 'named-block-second')
        Abc saved = Abc.withNewSession {
            Abc.third.withNewSession {
                Abc.second.withNewSession {
                    abc.third.save()
                }
            }
        }

        then: 'the third has no such value, so the save goes through'
        abc.errors.allErrors.toString() == '[]'
        saved != null

        cleanup:
        [Abc.second, Abc.third].each { api ->
            api.withNewTransaction { api.executeUpdate('delete from Abc') }
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/16934')
    void "a subclass is checked on the connection of its own block, and of the block of its parent"() {
        given: 'one tag on the second connection only and one on the default connection only'
        UnqAnimal.second.withNewTransaction {
            new UnqDog(tag: 'onSecondTag').second.save(validate: false, flush: true)
        }
        UnqAnimal.withNewTransaction {
            new UnqDog(tag: 'onDefaultTag').save(validate: false, flush: true)
        }

        expect: 'the block of the subclass checks the second connection'
        UnqDog.withNewSession {
            UnqDog.second.withNewSession {
                !new UnqDog(tag: 'onSecondTag').validate() && new UnqDog(tag: 'onDefaultTag').validate()
            }
        }

        and: 'the block of the parent routes the parent only, so the subclass is checked on the default connection'
        UnqAnimal.withNewSession {
            UnqAnimal.second.withNewSession {
                new UnqDog(tag: 'onSecondTag').validate() && !new UnqDog(tag: 'onDefaultTag').validate()
            }
        }

        cleanup:
        [UnqAnimal, UnqAnimal.second].each { api ->
            api.withNewTransaction { api.executeUpdate('delete from UnqAnimal') }
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/16934')
    void "a cascaded instance is checked on the connection of the save that names it"() {
        given: 'a title on the second connection only'
        UnqBook.second.withNewTransaction {
            new UnqBook(title: 'onSecondTitle').second.save(validate: false, flush: true)
        }

        when: 'the author is saved through the second connection with a book that has the title'
        UnqAuthor author = new UnqAuthor(name: 'a')
        author.addToBooks(new UnqBook(title: 'onSecondTitle'))
        Object saved = UnqAuthor.withNewSession {
            UnqAuthor.second.withNewSession {
                author.second.save()
            }
        }

        then: 'the book is checked on the second connection too, and refused'
        saved == null

        cleanup:
        UnqBook.withNewTransaction { UnqBook.executeUpdate('delete from UnqBook') }
        UnqBook.second.withNewTransaction { UnqBook.second.executeUpdate('delete from UnqBook') }
        UnqAuthor.withNewTransaction { UnqAuthor.executeUpdate('delete from UnqAuthor') }
        UnqAuthor.second.withNewTransaction { UnqAuthor.second.executeUpdate('delete from UnqAuthor') }
    }

    @Issue('https://github.com/apache/grails-core/issues/16934')
    void "a custom validator that queries another class reads the connection of the block around the validation, as before"() {
        given: 'one lookup row on the second connection only'
        UnqLookup.second.withNewTransaction {
            new UnqLookup(code: 'one').second.save(validate: false, flush: true)
        }
        UnqChecked.seen = null

        when: 'the default connection API validates inside a block of the second for the lookup class'
        UnqLookup.withNewSession {
            UnqLookup.second.withNewSession {
                new UnqChecked(name: 'a').validate()
            }
        }

        then: 'the validator saw the second connection, which holds the row'
        UnqChecked.seen == 1

        when: 'the same validation runs outside every block'
        UnqChecked.seen = null
        UnqLookup.withNewSession { new UnqChecked(name: 'a').validate() }

        then: 'it sees the default connection, which holds none'
        UnqChecked.seen == 0

        cleanup:
        UnqLookup.withNewTransaction { UnqLookup.executeUpdate('delete from UnqLookup') }
        UnqLookup.second.withNewTransaction { UnqLookup.second.executeUpdate('delete from UnqLookup') }
    }

    @Issue('https://github.com/apache/grails-core/issues/16934')
    void "a save through the API of the default connection checks the default connection, not the block around it"() {
        given: 'a value that exists on the second connection only'
        Abc.second.withNewTransaction {
            new Abc(temp: 'scoped-only-second').second.save(validate: false, flush: true)
        }

        when: 'the default connection API saves it inside a block of the second'
        Abc abc = new Abc(temp: 'scoped-only-second')
        Abc saved = Abc.withNewSession {
            Abc.second.withNewSession {
                Abc.DEFAULT.save(abc)
            }
        }

        then: 'the default connection has no such row, so the save goes through'
        abc.errors.allErrors.toString() == '[]'
        saved != null

        cleanup:
        Abc.second.withNewTransaction { Abc.second.executeUpdate('delete from Abc where temp = :t', [t: 'scoped-only-second']) }
        Abc.withNewTransaction { Abc.executeUpdate('delete from Abc where temp = :t', [t: 'scoped-only-second']) }
    }

    private boolean childScopedSave(String entry, String scope, String where) {
        // the title is taken on the connections that the row names, and nowhere else
        if (where in ['only on the second connection', 'on both']) {
            UnqBook.second.withNewTransaction {
                new UnqBook(title: 'taken').second.save(validate: false, flush: true)
            }
        }
        if (where in ['only on the default connection', 'on both']) {
            UnqBook.withNewTransaction {
                new UnqBook(title: 'taken').save(validate: false, flush: true)
            }
        }
        UnqAuthor author = new UnqAuthor(name: 'a')
        author.addToBooks(new UnqBook(title: 'taken'))
        Closure save = {
            switch (entry) {
                case 'the API of the default connection':
                    return UnqAuthor.DEFAULT.save(author) != null
                case 'an unqualified instance save':
                    return author.save() != null
                default:
                    return author.validate()
            }
        }
        // the block is for the class of the child, and the author is not in it: the cascaded book is the only one it can reach
        scope == 'a session' ?
                UnqAuthor.withNewSession { UnqBook.second.withNewSession(save) } :
                UnqAuthor.withNewTransaction { UnqBook.second.withNewTransaction(save) }
    }

    void "after #entry whose validator #outcome, the block around it still reads and checks the second connection"() {
        given: 'a lookup row and a taken name on the second connection only'
        UnqLookup.second.withNewTransaction {
            new UnqLookup(code: 'one').second.save(validate: false, flush: true)
        }
        UnqChecked.second.withNewTransaction {
            new UnqChecked(name: 'taken').second.save(validate: false, flush: true)
        }
        UnqChecked.outcome = outcome

        when: 'the call runs inside a block of the second connection for both classes'
        Long lookupAfter = null
        Boolean takenAfter = null
        Throwable failure = null
        UnqChecked.second.withNewSession {
            UnqLookup.second.withNewSession {
                try {
                    call.call(new UnqChecked(name: 'a'))
                }
                catch (IllegalStateException e) {
                    failure = e
                }
                UnqChecked.outcome = 'accepts'
                lookupAfter = UnqLookup.count()
                takenAfter = !new UnqChecked(name: 'taken').validate()
            }
        }

        then: 'the lookup and the unique check are on the second connection again'
        (failure != null) == (outcome == 'throws')
        lookupAfter == 1
        takenAfter

        cleanup:
        UnqChecked.outcome = 'accepts'
        UnqChecked.withNewTransaction { UnqChecked.executeUpdate('delete from UnqChecked') }
        UnqChecked.second.withNewTransaction { UnqChecked.second.executeUpdate('delete from UnqChecked') }
        UnqLookup.second.withNewTransaction { UnqLookup.second.executeUpdate('delete from UnqLookup') }

        where:
        [entry, outcome] << [
                ['a save through the API of the default connection', 'a save that names the third connection', 'a validation'],
                ['accepts', 'rejects', 'throws']].combinations()
        call = [
                'a save through the API of the default connection': { UnqChecked c -> UnqChecked.DEFAULT.withNewSession { UnqChecked.DEFAULT.save(c) } },
                'a save that names the third connection'          : { UnqChecked c -> UnqChecked.third.withNewSession { c.third.save() } },
                'a validation'                                    : { UnqChecked c -> c.validate() }
        ][entry]
    }

    void "a #entry of an author with a book titled taken, #where, inside #scope of the second connection for the book, is accepted: #accepted"() {
        expect: 'a cascaded book follows the connection of the save that names the default connection, not the block for its class'
        childScopedSave(entry, scope, where) == accepted

        cleanup:
        [UnqBook, UnqAuthor].each { Class type ->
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
class Abc {

    String temp

    static constraints = {
        temp unique: true
    }

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqAnimal {

    String tag

    static constraints = {
        tag unique: true
    }

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqDog extends UnqAnimal {

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqAuthor {

    String name

    static hasMany = [books: UnqBook]

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqBook {

    String title

    static belongsTo = [author: UnqAuthor]

    static constraints = {
        title unique: true
        author nullable: true
    }

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqLookup {

    String code

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}

@Entity
class UnqChecked {

    static Integer seen
    static String outcome = 'accepts'

    String name

    static constraints = {
        name(unique: true, validator: { String value, UnqChecked checked ->
            UnqChecked.seen = UnqLookup.count()
            if (UnqChecked.outcome == 'throws') {
                throw new IllegalStateException('the validator failed')
            }
            UnqChecked.outcome == 'accepts'
        })
    }

    static mapping = {
        datasource(ConnectionSource.ALL)
    }
}
