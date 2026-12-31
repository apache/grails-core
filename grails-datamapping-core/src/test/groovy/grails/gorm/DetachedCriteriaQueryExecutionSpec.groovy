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
package grails.gorm

import spock.lang.AutoCleanup
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * Exercises {@code list}, {@code get}, {@code count} and the boolean value of a {@link DetachedCriteria} against a
 * real {@link SimpleMapDatastore}.
 */
class DetachedCriteriaQueryExecutionSpec extends Specification {

    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(DetachedCriteriaExecutionBook,
            DetachedCriteriaExecutionProduct, DetachedCriteriaExecutionProductBook)

    void setup() {
        ['Alpha', 'Beta', 'Gamma'].each {
            DetachedCriteriaExecutionBook.newInstance(title: it, genre: 'novel').save(flush: true)
        }
        DetachedCriteriaExecutionBook.newInstance(title: 'Delta', genre: 'essay').save(flush: true)
    }

    private static DetachedCriteria<DetachedCriteriaExecutionBook> books() {
        new DetachedCriteria(DetachedCriteriaExecutionBook)
    }

    void 'list returns the matching instances, also with additional criteria'() {
        given:
        final novels = books().eq('genre', 'novel')

        expect:
        novels.list().collect { it.title }.sort() == ['Alpha', 'Beta', 'Gamma']
        novels.list { eq('title', 'Beta') }*.title == ['Beta']
        novels.list(sort: 'title', order: 'desc')*.title == ['Gamma', 'Beta', 'Alpha']

        and: 'the additional criteria do not change the criteria they were added to'
        novels.list().size() == 3
    }

    void 'list with max returns a paged result list with the total count'() {
        when:
        final page = books().eq('genre', 'novel').list(max: 2, sort: 'title')

        then:
        page instanceof PagedResultList
        page*.title == ['Alpha', 'Beta']
        page.totalCount == 3
    }

    void 'the default max and offset of the criteria apply to the list'() {
        expect:
        books().sort('title').max(2).list()*.title == ['Alpha', 'Beta']
        books().sort('title').offset(2).list()*.title == ['Delta', 'Gamma']
    }

    void 'get and find return a single instance, also with additional criteria'() {
        expect:
        books().eq('title', 'Delta').get().genre == 'essay'
        books().eq('genre', 'novel').get { eq('title', 'Beta') }.title == 'Beta'
        books().find { eq('title', 'Gamma') }.title == 'Gamma'
        books().eq('title', 'Missing').get() == null
    }

    void 'count and size count the matching instances, also with additional criteria'() {
        given:
        final novels = books().eq('genre', 'novel')

        expect:
        novels.count() == 3
        novels.size() == 3
        novels.count { eq('title', 'Alpha') } == 1
        books().eq('genre', 'poetry').count() == 0
    }

    void 'the boolean value of the criteria says whether an instance matches'() {
        expect:
        books().eq('genre', 'essay').asBoolean()
        !books().eq('genre', 'poetry').asBoolean()
        books().asBoolean { eq('title', 'Alpha') }
        !books().asBoolean { eq('title', 'Missing') }
    }

    void 'a lazy query is applied once, when the criteria are first executed'() {
        given:
        int applied = 0
        final lazy = books().buildLazy {
            applied++
            eq('genre', 'novel')
        }

        expect:
        applied == 0

        when:
        final counted = lazy.count()
        final listed = lazy.list()

        then:
        counted == 3
        listed.size() == 3
        applied == 1
    }

    void 'criteria with a root alias are executed on a datastore that has no aliases'() {
        expect:
        new DetachedCriteria(DetachedCriteriaExecutionBook, 'b').eq('title', 'Alpha').list()*.title == ['Alpha']
    }

    void 'a subclass of the criteria is executed with its own lazy criteria'() {
        given:
        final criteria = new DetachedCriteriaExecutionSubclass(DetachedCriteriaExecutionBook)

        expect:
        criteria.list()*.title == ['Delta']
        criteria.count() == 1
        criteria.get().title == 'Delta'
    }

    void 'a subclass of the criteria that overrides the target class queries that class'() {
        given:
        DetachedCriteriaExecutionProduct.newInstance(title: 'Lamp').save(flush: true)
        DetachedCriteriaExecutionProductBook.newInstance(title: 'Novel').save(flush: true)
        final products = new DetachedCriteria(DetachedCriteriaExecutionProduct)
        final books = new DetachedCriteriaExecutionProductBooks(DetachedCriteriaExecutionProduct)

        expect: 'the class the criteria were constructed with has both instances'
        products.count() == 2

        and:
        books.list()*.title == ['Novel']
        books.list().every { it instanceof DetachedCriteriaExecutionProductBook }
        books.count() == 1
        books.get() instanceof DetachedCriteriaExecutionProductBook
        books.get().title == 'Novel'
        books.asBoolean()

        and: 'also with additional criteria'
        books.list { eq('title', 'Novel') }*.title == ['Novel']
        books.count { eq('title', 'Lamp') } == 0
        books.get { eq('title', 'Lamp') } == null
        !books.asBoolean { eq('title', 'Lamp') }
    }

    void 'a subclass of the criteria that overrides the default max and offset pages by them'() {
        given:
        ['A', 'B', 'C'].each {
            DetachedCriteriaExecutionProduct.newInstance(title: it).save(flush: true)
        }

        expect:
        new DetachedCriteriaExecutionPage(DetachedCriteriaExecutionProduct).list(sort: 'title')*.title == ['B']
    }

    void 'a subclass of the criteria that overrides the target class with an untyped getter queries that class'() {
        given:
        DetachedCriteriaExecutionProduct.newInstance(title: 'Lamp').save(flush: true)
        DetachedCriteriaExecutionProductBook.newInstance(title: 'Novel').save(flush: true)
        final criteria = new DetachedCriteriaExecutionUntypedProductBooks(DetachedCriteriaExecutionProduct)

        expect:
        criteria.list()*.title == ['Novel']
        criteria.count() == 1
        criteria.get().title == 'Novel'
        !criteria.asBoolean { eq('title', 'Lamp') }
    }

    void 'a subclass of the criteria that overrides the default max and offset with primitive getters pages by them'() {
        expect:
        new DetachedCriteriaExecutionPrimitivePage(DetachedCriteriaExecutionBook).list(sort: 'title')*.title == ['Beta']
    }

    void 'getters added to the meta class of a criteria instance apply to that instance only'() {
        given:
        ['A', 'B'].each {
            DetachedCriteriaExecutionProduct.newInstance(title: it).save(flush: true)
        }
        final criteria = new DetachedCriteria(DetachedCriteriaExecutionProduct)

        when:
        criteria.metaClass.getTargetClass = { -> DetachedCriteriaExecutionBook }

        then:
        criteria.getClass() == DetachedCriteria
        criteria.count() == 4
        criteria.list(sort: 'title')*.title == ['Alpha', 'Beta', 'Delta', 'Gamma']

        when:
        criteria.metaClass.getDefaultMax = { -> 1 }

        then:
        criteria.list(sort: 'title')*.title == ['Alpha']

        when:
        criteria.metaClass.getDefaultOffset = { -> 2 }

        then:
        criteria.list(sort: 'title')*.title == ['Delta']

        and: 'another instance still uses its own values'
        new DetachedCriteria(DetachedCriteriaExecutionProduct).list(sort: 'title')*.title == ['A', 'B']
    }

    void 'getters of an active category apply to the criteria'() {
        given:
        final criteria = books()

        expect:
        use(DetachedCriteriaExecutionCategory) { criteria.list(sort: 'title')*.title } == ['Alpha']

        and: 'only while the category is active'
        criteria.list().size() == 4
    }
}

@Entity
class DetachedCriteriaExecutionBook {
    String title
    String genre
}

@Entity
class DetachedCriteriaExecutionProduct {
    String title
}

@Entity
class DetachedCriteriaExecutionProductBook extends DetachedCriteriaExecutionProduct {
}

class DetachedCriteriaExecutionProductBooks extends DetachedCriteria<DetachedCriteriaExecutionProduct> {

    DetachedCriteriaExecutionProductBooks(Class<DetachedCriteriaExecutionProduct> targetClass) {
        super(targetClass)
    }

    Class getTargetClass() {
        DetachedCriteriaExecutionProductBook
    }
}

class DetachedCriteriaExecutionUntypedProductBooks extends DetachedCriteria<DetachedCriteriaExecutionProduct> {

    DetachedCriteriaExecutionUntypedProductBooks(Class<DetachedCriteriaExecutionProduct> targetClass) {
        super(targetClass)
    }

    def getTargetClass() {
        DetachedCriteriaExecutionProductBook
    }
}

class DetachedCriteriaExecutionPrimitivePage<T> extends DetachedCriteria<T> {

    DetachedCriteriaExecutionPrimitivePage(Class<T> targetClass) {
        super(targetClass)
    }

    int getDefaultMax() {
        1
    }

    int getDefaultOffset() {
        1
    }
}

class DetachedCriteriaExecutionCategory {

    static Integer getDefaultMax(DetachedCriteria self) {
        1
    }
}

class DetachedCriteriaExecutionPage<T> extends DetachedCriteria<T> {

    DetachedCriteriaExecutionPage(Class<T> targetClass) {
        super(targetClass)
    }

    Integer getDefaultMax() {
        1
    }

    Integer getDefaultOffset() {
        1
    }
}

class DetachedCriteriaExecutionSubclass<T> extends DetachedCriteria<T> {

    int applications

    DetachedCriteriaExecutionSubclass(Class<T> targetClass) {
        super(targetClass)
    }

    @Override
    protected void applyLazyCriteria() {
        if (applications++ == 0) {
            eq('genre', 'essay')
        }
    }
}
