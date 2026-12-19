/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests.services

import jakarta.persistence.criteria.JoinType
import org.hibernate.Hibernate

import grails.gorm.annotation.Entity
import grails.gorm.services.Join
import grails.gorm.services.Service
import grails.gorm.tests.HibernateGormDatastoreSpec

class JoinedFinderOptionsSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(OptionsFinderBook, OptionsFinderAuthor, OptionsFinderPublisher)
    }

    void 'annotation joins preserve explicit caller joins without mutating either map'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(OptionsFinderBookService)
        Map fetch = Collections.unmodifiableMap([publisher: JoinType.INNER])
        Map options = Collections.unmodifiableMap([fetch: fetch, max: 1])

        when:
        def books = service.findAllByTitle('Emma', options)

        then:
        books*.title == ['Emma']
        Hibernate.isInitialized(books[0].author)
        Hibernate.isInitialized(books[0].publisher)
        options == [fetch: [publisher: JoinType.INNER], max: 1]
        fetch == [publisher: JoinType.INNER]

        when:
        sessionFactory.currentSession.clear()
        books = service.findAllByTitle('Emma', null)

        then:
        books*.title == ['Emma']
        Hibernate.isInitialized(books[0].author)
    }

    void 'default annotation on #serviceType.simpleName preserves caller join type #callerJoinType'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(failOnError: true)
        new OptionsFinderBook(title: 'Anonymous', publisher: publisher).save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(serviceType)
        Map fetchEntries = [publisher: JoinType.INNER]
        if (callerJoinType != null) {
            fetchEntries.author = callerJoinType
        }
        Map fetch = Collections.unmodifiableMap(fetchEntries)
        Map options = Collections.unmodifiableMap([fetch: fetch, sort: 'title'])

        when:
        def books = service.listByTitleLike('%', options)

        then:
        books*.title == expectedTitles
        Hibernate.isInitialized(books.find { it.title == 'Emma' }.author)
        Hibernate.isInitialized(books[0].publisher)

        when:
        sessionFactory.currentSession.clear()
        def anonymous = service.findByTitle('Anonymous', options)

        then:
        (anonymous != null) == expectedTitles.contains('Anonymous')

        when:
        sessionFactory.currentSession.clear()
        def written = service.findByTitle('Emma', options)

        then:
        written?.title == 'Emma'
        Hibernate.isInitialized(written.author)
        options == [fetch: fetchEntries, sort: 'title']
        fetch == fetchEntries

        where:
        serviceType                   | callerJoinType | expectedTitles
        OptionsFinderBookService      | JoinType.INNER | ['Emma']
        ArrayOptionsFinderBookService | JoinType.INNER | ['Emma']
        OptionsFinderBookService      | JoinType.LEFT  | ['Anonymous', 'Emma']
        ArrayOptionsFinderBookService | JoinType.LEFT  | ['Anonymous', 'Emma']
        OptionsFinderBookService      | 'select'       | ['Anonymous', 'Emma']
        ArrayOptionsFinderBookService | 'select'       | ['Anonymous', 'Emma']
        OptionsFinderBookService      | null           | ['Anonymous', 'Emma']
        ArrayOptionsFinderBookService | null           | ['Anonymous', 'Emma']
    }

    void 'explicit annotation join type excludes missing authors with options #options'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(failOnError: true)
        new OptionsFinderBook(title: 'Anonymous', publisher: publisher).save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(OptionsFinderBookService)

        expect:
        service.findAllByTitleLike('%', options)*.title == ['Emma']
        service.findAllByTitleLike('%')*.title == ['Emma']
        options == originalOptions

        where:
        options                                                                                 | originalOptions
        null                                                                                    | null
        Collections.emptyMap()                                                                  | [:]
        Collections.unmodifiableMap([fetch: Collections.unmodifiableMap([author: JoinType.INNER, publisher: JoinType.INNER])]) | [fetch: [author: JoinType.INNER, publisher: JoinType.INNER]]
        [fetch: [author: JoinType.LEFT]]                                                         | [fetch: [author: JoinType.LEFT]]
    }

    void 'array-form annotation join types fetch authors and apply their filtering'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(failOnError: true)
        new OptionsFinderBook(title: 'Anonymous', publisher: publisher).save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(ArrayOptionsFinderBookService)

        when:
        def books = service.findAllByTitleLike('%')

        then:
        books*.title == ['Emma']
        Hibernate.isInitialized(books[0].author)

        when:
        sessionFactory.currentSession.clear()
        books = service.findAllByTitleLike('%', Collections.unmodifiableMap([fetch: [author: JoinType.LEFT]]))

        then:
        books*.title == ['Emma']
        Hibernate.isInitialized(books[0].author)

        when:
        sessionFactory.currentSession.clear()
        books = service.listByTitleLike('%')

        then:
        books*.title.sort() == ['Anonymous', 'Emma']
        Hibernate.isInitialized(books.find { it.title == 'Emma' }.author)
    }

    void 'joined single-result #method keeps its predicates and fetches the author'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        def book = new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(flush: true, failOnError: true)
        Long bookId = book.id
        sessionFactory.currentSession.clear()
        def service = datastore.getService(OptionsFinderBookService)

        when:
        def found = service."$method"(bookId)

        then:
        found?.id == bookId
        Hibernate.isInitialized(found.author)

        when:
        found.title = null
        found.save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()

        then:
        service."$method"(bookId) == null

        where:
        method << ['findByIdAndTitleNotIsNull', 'getByIdAndTitleNotIsNull', 'findOneByIdAndTitleNotIsNull']
    }

    void 'joined identity and non-identity finders do not use the identity-only shortcut'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        def book = new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(flush: true, failOnError: true)
        Long bookId = book.id
        sessionFactory.currentSession.clear()
        def service = datastore.getService(OptionsFinderBookService)

        when:
        def found = service.findById(bookId)

        then:
        found?.id == bookId
        Hibernate.isInitialized(found.author)

        when:
        sessionFactory.currentSession.clear()
        found = service.findByTitle('Emma')

        then:
        found?.id == bookId
        Hibernate.isInitialized(found.author)
    }

    void 'dynamically typed finder options preserve the requested page'() {
        given:
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        new OptionsFinderBook(title: 'A', publisher: publisher).save(failOnError: true)
        new OptionsFinderBook(title: 'M', publisher: publisher).save(failOnError: true)
        new OptionsFinderBook(title: 'Z', publisher: publisher).save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(DynamicOptionsFinderBookService)
        Map ascending = Collections.unmodifiableMap([max: 1, sort: 'title'])
        Map descending = Collections.unmodifiableMap([max: 1, sort: 'title', order: 'desc'])

        expect:
        service.findAllByTitleLike('%', ascending)*.title == ['A']
        service.findAllByTitleLike('%', descending)*.title == ['Z']
        ascending == [max: 1, sort: 'title']
        descending == [max: 1, sort: 'title', order: 'desc']
    }

    void '#serviceType.simpleName merges dynamic options with an explicit annotation join'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        new OptionsFinderBook(title: 'Emma', author: author).save(failOnError: true)
        new OptionsFinderBook(title: 'Anonymous').save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(serviceType)
        Map fetch = Collections.unmodifiableMap([author: JoinType.LEFT])
        Map options = Collections.unmodifiableMap([sort: 'title', fetch: fetch])

        expect:
        service.findAllByTitleLike('%', options)*.title == ['Emma']
        options == [sort: 'title', fetch: [author: JoinType.LEFT]]
        fetch == [author: JoinType.LEFT]

        when:
        sessionFactory.currentSession.clear()
        def books = service.findAllByTitleLike('%', null)

        then:
        books*.title == ['Emma']

        where:
        serviceType << [DynamicJoinedOptionsFinderBookService, ObjectJoinedOptionsFinderBookService]
    }

    void 'identity Between finders accept both bounds before joined query options'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        def first = new OptionsFinderBook(author: author, publisher: publisher).save(failOnError: true)
        def second = new OptionsFinderBook(author: author, publisher: publisher).save(failOnError: true)
        def third = new OptionsFinderBook(author: author, publisher: publisher).save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(OptionsFinderBookService)
        Map options = Collections.unmodifiableMap([max: 1, sort: 'id', order: 'desc'])

        when:
        def between = service.findAllByIdBetweenAndTitleIsNull(first.id, third.id, options)
        def notBetween = service.findAllByIdNotBetweenAndTitleIsNull(second.id, second.id, options)

        then:
        between*.id == [third.id]
        notBetween*.id == [third.id]
        Hibernate.isInitialized(between[0].author)
        Hibernate.isInitialized(notBetween[0].author)
        options == [max: 1, sort: 'id', order: 'desc']
    }

    void 'count finders do not apply annotation join filtering'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(failOnError: true)
        new OptionsFinderBook(title: 'Anonymous', publisher: publisher).save(flush: true, failOnError: true)

        expect:
        datastore.getService(OptionsFinderBookService).countByTitleLike('%') == 2
    }

    void 'non-map fetch #fetch is ignored while applying the annotation join'() {
        given:
        def author = new OptionsFinderAuthor(name: 'Jane Austen').save(failOnError: true)
        def publisher = new OptionsFinderPublisher(name: 'Publisher').save(failOnError: true)
        new OptionsFinderBook(title: 'Emma', author: author, publisher: publisher).save(flush: true, failOnError: true)
        sessionFactory.currentSession.clear()
        def service = datastore.getService(OptionsFinderBookService)
        Map options = Collections.unmodifiableMap([max: 1, fetch: fetch])

        when:
        def books = service.findAllByTitle('Emma', options)

        then:
        books*.title == ['Emma']
        Hibernate.isInitialized(books[0].author)
        options == [max: 1, fetch: fetch]

        where:
        fetch << ['join', ['author'], true, 1, null, false, [:]]
    }
}

@Entity
class OptionsFinderBook {
    String title
    OptionsFinderAuthor author
    OptionsFinderPublisher publisher

    static constraints = {
        author nullable: true
        title nullable: true
    }
}

@Entity
class OptionsFinderAuthor {
    String name
}

@Entity
class OptionsFinderPublisher {
    String name
}

@Service(OptionsFinderBook)
interface OptionsFinderBookService {

    @Join('author')
    List<OptionsFinderBook> findAllByIdBetweenAndTitleIsNull(Long lower, long upper, Map options)

    @Join('author')
    List<OptionsFinderBook> findAllByIdNotBetweenAndTitleIsNull(long lower, Long upper, Map options)

    @Join('author')
    OptionsFinderBook findByIdAndTitleNotIsNull(Long id)

    @Join('author')
    OptionsFinderBook getByIdAndTitleNotIsNull(Long id)

    @Join('author')
    OptionsFinderBook findOneByIdAndTitleNotIsNull(Long id)

    @Join('author')
    OptionsFinderBook findById(Long id)

    @Join('author')
    OptionsFinderBook findByTitle(String id)

    @Join('author')
    OptionsFinderBook findByTitle(String title, Map options)

    @Join('author')
    List<OptionsFinderBook> listByTitleLike(String title, Map options)

    @Join(value = 'author', type = JoinType.INNER)
    Long countByTitleLike(String title)

    @Join('author')
    List<OptionsFinderBook> findAllByTitle(String title, Map options)

    @Join(value = 'author', type = JoinType.INNER)
    List<OptionsFinderBook> findAllByTitleLike(String title, Map options)

    @Join(value = 'author', type = JoinType.INNER)
    List<OptionsFinderBook> findAllByTitleLike(String title)
}

@Service(OptionsFinderBook)
interface DynamicOptionsFinderBookService {

    List<OptionsFinderBook> findAllByTitleLike(String title, def options)
}

@Service(OptionsFinderBook)
interface DynamicJoinedOptionsFinderBookService {

    @Join(value = 'author', type = JoinType.INNER)
    List<OptionsFinderBook> findAllByTitleLike(String title, def options)
}

@Service(OptionsFinderBook)
interface ObjectJoinedOptionsFinderBookService {

    @Join(value = 'author', type = JoinType.INNER)
    List<OptionsFinderBook> findAllByTitleLike(String title, Object options)
}

@Service(OptionsFinderBook)
interface ArrayOptionsFinderBookService {

    @Join(value = 'author', type = [JoinType.INNER])
    List<OptionsFinderBook> findAllByTitleLike(String title)

    @Join(value = 'author', type = [JoinType.INNER])
    List<OptionsFinderBook> findAllByTitleLike(String title, Map options)

    @Join(value = 'author', type = [])
    List<OptionsFinderBook> listByTitleLike(String title)

    @Join(value = 'author', type = [])
    List<OptionsFinderBook> listByTitleLike(String title, Map options)

    @Join(value = 'author', type = [])
    OptionsFinderBook findByTitle(String title, Map options)
}