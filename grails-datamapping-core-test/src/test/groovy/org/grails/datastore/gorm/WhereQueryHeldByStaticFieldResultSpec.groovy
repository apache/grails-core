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

    private Class book(String authorMembers, String bookMembers) {
        GroovyClassLoader loader = new GroovyClassLoader()
        loader.parseClass("""
import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

@Entity
class Author {
    Integer age
    ${authorMembers}
}

@Entity
class Book {
    String title
    Integer age
    ${bookMembers}
}
""")
        Class author = loader.loadClass('Author')
        Class book = loader.loadClass('Book')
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
    void "each where on a #declaration field that holds a query keeps the earlier conditions, with #method"() {
        given:
        Class book = book('String title', """
    ${declaration} recent = Book.where { age > 1 }
    ${declaration} older = recent.where { title == 'n1' }
    ${declaration} oldest = older.${method} { age < 7 }""")

        expect:
        rows(book, book.older) == ['n1 5', 'n1 8']
        rows(book, book.oldest) == ['n1 5']

        where:
        [declaration, method] << [['static', 'static final', 'static DetachedCriteria'], ['where', 'whereLazy']].combinations()
    }
}
