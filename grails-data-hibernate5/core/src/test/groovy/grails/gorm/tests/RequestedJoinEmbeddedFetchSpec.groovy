/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import jakarta.persistence.criteria.JoinType

import org.hibernate.Hibernate
import spock.lang.Issue

import grails.gorm.PagedResultList
import grails.gorm.annotation.Entity

/**
 * A fetch through an embedded component next to a join type requested for another association. Each works by
 * itself; together the join type is not applied, as on 8.0.x, which the pending features record.
 *
 * <p>The same features with Hibernate 5, with the values that Hibernate 5 returns. The features that the Hibernate 7
 * specification marks pending for issue 17333 run as ordinary features here: Hibernate 5 applies the join type of the
 * publisher next to the fetch through the embedded component. Hibernate 5 does not fetch the author through the
 * embedded component with the fetch argument of a static list, by itself or next to the join type: the author of
 * each book is not initialized when the list returns, where Hibernate 7 initializes it (a comment on each such
 * assertion). The HQL fetch initializes it with Hibernate 5 as well.
 */
class RequestedJoinEmbeddedFetchSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinEmbeddedFetchBook, RequestedJoinEmbeddedFetchAuthor, RequestedJoinEmbeddedFetchPublisher)
    }

    void setup() {
        RequestedJoinEmbeddedFetchAuthor firstAuthor = new RequestedJoinEmbeddedFetchAuthor(name: 'First author').save(failOnError: true)
        RequestedJoinEmbeddedFetchAuthor secondAuthor = new RequestedJoinEmbeddedFetchAuthor(name: 'Second author').save(failOnError: true)
        RequestedJoinEmbeddedFetchPublisher publisher = new RequestedJoinEmbeddedFetchPublisher(name: 'Publisher').save(failOnError: true)

        new RequestedJoinEmbeddedFetchBook(
                title: 'A',
                publisher: publisher,
                details: new RequestedJoinEmbeddedFetchDetails(isbn: '001', author: firstAuthor)
        ).save(failOnError: true)
        new RequestedJoinEmbeddedFetchBook(
                title: 'B',
                details: new RequestedJoinEmbeddedFetchDetails(isbn: '002', author: secondAuthor)
        ).save(failOnError: true, flush: true)
        RequestedJoinEmbeddedFetchBook.withSession { it.clear() }
    }

    void 'the embedded author is lazy without a fetch'() {
        when:
        List<RequestedJoinEmbeddedFetchBook> books = RequestedJoinEmbeddedFetchBook.list(sort: 'title')

        then:
        books*.title == ['A', 'B']
        books.every { !Hibernate.isInitialized(it.details.author) }
        !Hibernate.isInitialized(books.first().publisher)
    }

    void 'plain HQL fetches the to-one association through the embedded component'() {
        when:
        List<RequestedJoinEmbeddedFetchBook> books = RequestedJoinEmbeddedFetchBook.executeQuery(
                'select b from RequestedJoinEmbeddedFetchBook b left join fetch b.details.author order by b.title'
        )

        then: 'initialization is checked before an author property is read'
        books*.title == ['A', 'B']
        books.every { Hibernate.isInitialized(it.details.author) }
        books.collect { it.details.author.name } == ['First author', 'Second author']
    }

    void 'a plain embedded string fetch in static list keeps both books and fetches their authors'() {
        when:
        List<RequestedJoinEmbeddedFetchBook> books = RequestedJoinEmbeddedFetchBook.list(sort: 'title', fetch: ['details.author': 'join'])

        then:
        books*.title == ['A', 'B']
        books.every { !Hibernate.isInitialized(it.details.author) } // Hibernate 7: every author is initialized
        books.collect { it.details.author.name } == ['First author', 'Second author']
    }

    void 'a typed root INNER fetch by itself excludes the book without a publisher'() {
        when:
        List<RequestedJoinEmbeddedFetchBook> books = RequestedJoinEmbeddedFetchBook.list(sort: 'title', fetch: [publisher: JoinType.INNER])

        then:
        verifyAll {
            books*.title == ['A']
            books.every { Hibernate.isInitialized(it.publisher) }
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/17333')
    void 'combining the embedded fetch with the root INNER fetch preserves the restriction with #mapOrder'() {
        when:
        List<RequestedJoinEmbeddedFetchBook> books = RequestedJoinEmbeddedFetchBook.list(sort: 'title', fetch: fetch)

        then: 'both fetches must be initialized before either associated name is accessed'
        verifyAll {
            books*.title == ['A']
            books.every { Hibernate.isInitialized(it.publisher) }
            books.every { !Hibernate.isInitialized(it.details.author) } // Hibernate 7: every author is initialized
        }

        and:
        books.first().publisher.name == 'Publisher'
        books.first().details.author.name == 'First author'

        where:
        mapOrder         | fetch
        'root first'     | [publisher: JoinType.INNER, 'details.author': 'join']
        'embedded first' | ['details.author': 'join', publisher: JoinType.INNER]
    }

    @Issue('https://github.com/apache/grails-core/issues/17333')
    void 'combined fetch pages and totals retain the INNER restriction with #mapOrder max #max offset #offset'() {
        when:
        List<RequestedJoinEmbeddedFetchBook> books = RequestedJoinEmbeddedFetchBook.list(
                sort: 'title', max: max, offset: offset, fetch: fetch
        )

        then:
        books instanceof PagedResultList
        verifyAll {
            books*.title == expectedTitles
            books.totalCount == 1
            books.every { Hibernate.isInitialized(it.publisher) }
            books.every { !Hibernate.isInitialized(it.details.author) } // Hibernate 7: every author is initialized
        }

        where:
        mapOrder         | fetch                                                    | max | offset || expectedTitles
        'root first'     | [publisher: JoinType.INNER, 'details.author': 'join']     | 10  | 0      || ['A']
        'embedded first' | ['details.author': 'join', publisher: JoinType.INNER]     | 10  | 0      || ['A']
        'root first'     | [publisher: JoinType.INNER, 'details.author': 'join']     | 1   | 0      || ['A']
        'embedded first' | ['details.author': 'join', publisher: JoinType.INNER]     | 1   | 0      || ['A']
        'root first'     | [publisher: JoinType.INNER, 'details.author': 'join']     | 1   | 1      || []
        'embedded first' | ['details.author': 'join', publisher: JoinType.INNER]     | 1   | 1      || []
    }
}

@Entity
class RequestedJoinEmbeddedFetchBook {
    String title
    RequestedJoinEmbeddedFetchPublisher publisher
    RequestedJoinEmbeddedFetchDetails details

    static embedded = ['details']

    static mapping = {
        publisher lazy: true
    }

    static constraints = {
        publisher nullable: true
    }
}

class RequestedJoinEmbeddedFetchDetails {
    String isbn
    RequestedJoinEmbeddedFetchAuthor author

    static mapping = {
        author lazy: true
    }
}

@Entity
class RequestedJoinEmbeddedFetchAuthor {
    String name
}

@Entity
class RequestedJoinEmbeddedFetchPublisher {
    String name
}
