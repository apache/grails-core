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
    List<OptionsFinderBook> findAllByTitle(String title, Map options)

    @Join(value = 'author', type = JoinType.INNER)
    List<OptionsFinderBook> findAllByTitleLike(String title, Map options)

    @Join(value = 'author', type = JoinType.INNER)
    List<OptionsFinderBook> findAllByTitleLike(String title)
}