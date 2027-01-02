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
package org.grails.datastore.gorm

import org.grails.datastore.mapping.simple.SimpleMapDatastore

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The rows that the where queries held by static fields return, for the classes of one source file.
 */
class WhereQueryHeldByStaticFieldResultSpec extends Specification {

    @AutoCleanup
    SimpleMapDatastore datastore

    private Class book(String authorMembers, String bookMembers, String packageName = null) {
        GroovyClassLoader loader = new GroovyClassLoader()
        loader.parseClass("""
${packageName ? "package $packageName" : ''}
import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

@Entity
class Author {
    Integer age
    ${authorMembers}
}

class Cutoff {
    static int minimum = 0
}

@Entity
class Book {
    String title
    Integer age
    ${bookMembers}
}
""")
        String prefix = packageName ? "${packageName}." : ''
        Class author = loader.loadClass(prefix + 'Author')
        Class book = loader.loadClass(prefix + 'Book')
        datastore = new SimpleMapDatastore(author, book)
        book.withTransaction {
            [['n1', 1], ['n1', 5], ['n1', 8], ['n2', 9]].each { String title, int age ->
                if (author.declaredFields*.name.contains('title')) {
                    author.newInstance(title: title, age: age + 100).save(failOnError: true)
                }
                book.newInstance(title: title, age: age).save(failOnError: true)
            }
            datastore.currentSession.flush()
        }
        book
    }

    private static List<String> rows(Class book, Object query) {
        book.withTransaction { query.list().collect { "${it.title} ${it.age}".toString() }.sort() }
    }

    @Unroll
    void "a where on a #declaration field does not take the class of a field of the same name in an earlier class, #earlier"() {
        given: 'the later class builds its own query under the name that the earlier class uses'
        Class book = book("""${title}
    ${declaration} recent = Author.where { age > 1 }""", """
    ${declaration} recent = new DetachedCriteria(Book).build { gt 'age', 1 }
    ${declaration} older = recent.where { title == 'n1' }""")

        expect: 'a query on the later class; an untyped field holds the second condition only, as before'
        book.older.persistentEntity.javaClass == book
        rows(book, book.older).containsAll(['n1 5', 'n1 8'])

        where:
        [declaration, earlier] << [['static', 'static DetachedCriteria'], ['which has the property', 'which lacks the property']].combinations()
        title = earlier == 'which has the property' ? 'String title' : ''
    }

    @Unroll
    void "each where on a typed field that holds a query keeps the earlier conditions, with #method"() {
        given:
        Class book = book('String title', """
    static DetachedCriteria recent = Book.where { age > 1 }
    static DetachedCriteria older = recent.where { title == 'n1' }
    static DetachedCriteria oldest = older.${method} { age < 7 }""")

        expect:
        rows(book, book.older) == ['n1 5', 'n1 8']
        rows(book, book.oldest) == ['n1 5']

        where:
        method << ['where', 'whereLazy']
    }

    @Unroll
    void "#method on an untyped #declaration field that holds a second query runs after startup and holds its own condition"() {
        given:
        Class book = book('String title', """
    ${declaration} recent = Book.where { age > 1 }
    ${declaration} older = recent.where { title == 'n1' }
    ${declaration} oldest = older.${method} { age < 7 }""")

        expect: 'the second query holds both conditions, and the third its own, as before'
        rows(book, book.older) == ['n1 5', 'n1 8']
        rows(book, book.oldest) == ['n1 1', 'n1 5']

        where:
        [declaration, method] << [['static', 'static final'], ['where', 'whereLazy', 'find', 'findAll', 'whereAny']].combinations()
    }

    void "a lazy third query on an untyped field reads a value set after startup when it runs, not when the class starts"() {
        given:
        Class book = book('String title', """
    static recent = Book.where { age > 1 }
    static older = recent.where { title == 'n1' }
    static oldest = older.whereLazy { age > Cutoff.minimum }""")

        when: 'the value changes after the datastore has started'
        book.classLoader.loadClass('Cutoff').minimum = 7

        then:
        rows(book, book.oldest) == ['n1 8', 'n2 9']
    }

    void "a lazy third query on an untyped field can use a property of an association"() {
        given: 'a package of its own, as the properties of a class are remembered by its name'
        Class book = book('String title', """
    Author author
    static recent = Book.where { age > 1 }
    static older = recent.where { title == 'n1' }
    static oldest = older.whereLazy { author.age > 7 }""", 'lazyassociation')
        Class author = book.classLoader.loadClass('lazyassociation.Author')
        book.withTransaction {
            book.list().each {
                it.author = author.newInstance(title: it.title, age: it.age).save(failOnError: true)
                it.save(failOnError: true, flush: true)
            }
        }

        expect:
        rows(book, book.oldest) == ['n1 8', 'n2 9']
    }
}
