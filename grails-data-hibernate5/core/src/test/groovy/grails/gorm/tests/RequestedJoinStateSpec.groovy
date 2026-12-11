/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.FetchMode
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * The join types that a criteria query has when several requests name the same association: a block inside a block
 * with a join type after a join type requested for its path, a right join that a fetch mode replaced next to a fetch
 * of a collection of the associated instance, three aliases of an association with a right join in the middle, and a
 * builder that is used again after a query without a closure.
 *
 * <p>The same features with Hibernate 5, with the values that Hibernate 5 returns; a value that differs from Hibernate
 * 7 gives the Hibernate 7 value in a comment. A call that fails is observed as the simple name of its exception and
 * the first line of its message, so that the feature asserts the failure. With Hibernate 5 the INNER join requested
 * for the publisher keeps its restriction next to the LEFT block, so the list, the page and the count have the book
 * with the matching publisher only. Hibernate 5 rejects the second alias of the club, which Hibernate 7 joins three
 * times. A builder of Hibernate 5 cannot declare an alias before its first query, and has no query method without
 * an argument; after the failed {@code singleResult}, it refuses the page with the fetch argument as well.
 */
class RequestedJoinStateSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(
                RequestedJoinStatePublisher,
                RequestedJoinStateAuthor,
                RequestedJoinStateBook,
                RequestedJoinStateClub,
                RequestedJoinStateTeam,
                RequestedJoinStateMember)
    }

    @Unroll
    void 'an explicit nested LEFT block overrides an earlier root INNER request for #operation'() {
        given:
        final matchingPublisher = new RequestedJoinStatePublisher(name: 'Matching').save(failOnError: true)
        final linkedAuthor = new RequestedJoinStateAuthor(name: 'Linked author', publisher: matchingPublisher).save(failOnError: true)
        final unlinkedAuthor = new RequestedJoinStateAuthor(name: 'Unlinked author').save(failOnError: true)
        new RequestedJoinStateBook(title: 'Linked publisher', author: linkedAuthor).save(failOnError: true)
        new RequestedJoinStateBook(title: 'Unlinked publisher', author: unlinkedAuthor).save(failOnError: true, flush: true)
        manager.session.clear()
        final Closure criteria = {
            join('author.publisher', JoinType.INNER)
            author(0) {
                publisher(1) {
                    or {
                        eq('name', 'Matching')
                        isNull('id')
                    }
                }
            }
        }

        when:
        def actual
        if (operation == 'count') {
            actual = RequestedJoinStateBook.createCriteria().count(criteria)
        }
        else if (operation == 'page') {
            final page = RequestedJoinStateBook.createCriteria().list([max: 10], criteria)
            actual = [titles: page.collect { it?.title }.sort(), total: page.totalCount]
        }
        else {
            final books = RequestedJoinStateBook.createCriteria().list(criteria)
            actual = books.collect { it?.title }.sort()
        }

        then:
        actual == expected

        where:
        operation | expected
        'list'    | ['Linked publisher'] // Hibernate 7: ['Linked publisher', 'Unlinked publisher']
        'page'    | [titles: ['Linked publisher'], total: 1] // Hibernate 7: [titles: ['Linked publisher', 'Unlinked publisher'], total: 2]
        'count'   | 1 // Hibernate 7: 2
    }

    @Unroll
    void 'a replaced RIGHT request does not filter a sorted nested LEFT fetch for #operation'() {
        given:
        final author = new RequestedJoinStateAuthor(name: 'Author').save(failOnError: true)
        new RequestedJoinStateBook(title: 'Linked book', author: author).save(failOnError: true)
        new RequestedJoinStateBook(title: 'Unlinked book').save(failOnError: true, flush: true)
        manager.session.clear()
        final Closure criteria = {
            join('author', JoinType.RIGHT)
            fetchMode('author', FetchMode.SELECT)
            join('author.books', JoinType.LEFT)
            order('author.books.title')
        }

        when:
        def actual
        if (operation == 'page') {
            final page = RequestedJoinStateBook.createCriteria().list([max: 10], criteria)
            actual = [titles: page.collect { it?.title }.sort(), total: page.totalCount]
        }
        else {
            final books = RequestedJoinStateBook.createCriteria().list(criteria)
            actual = books.collect { it?.title }.sort()
        }

        then:
        actual == expected

        where:
        operation | expected
        'list'    | ['Linked book', 'Unlinked book']
        'page'    | [titles: ['Linked book', 'Unlinked book'], total: 2]
    }

    void 'a middle RIGHT alias keeps both unmatched rows beside a fetched bag'() {
        given:
        final club = new RequestedJoinStateClub(name: 'Linked club').save(failOnError: true)
        new RequestedJoinStateClub(name: 'Unmatched club one').save(failOnError: true)
        new RequestedJoinStateClub(name: 'Unmatched club two').save(failOnError: true)
        new RequestedJoinStateTeam(name: 'Linked team', club: club)
                .addToMembers(name: 'Member').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final Object actual = attempt {
            final page = RequestedJoinStateTeam.createCriteria().list(max: 10, fetch: [members: 'join']) {
                createAlias('club', 'first', 1)
                createAlias('club', 'middle', 2)
                createAlias('club', 'last', 1)
            }
            [
                    names: page.collect { it?.name }.sort(),
                    total: page.totalCount
            ]
        }

        then:
        actual == 'QueryException: duplicate association path: club' // Hibernate 7: [names: [null, null, 'Linked team'], total: 3]
    }

    @Unroll
    void 'a builder reused after no-argument #terminal applies fetch arguments like a fresh builder'() {
        given:
        final club = new RequestedJoinStateClub(name: 'Linked club').save(failOnError: true)
        new RequestedJoinStateTeam(name: 'Linked team', club: club).save(failOnError: true)
        new RequestedJoinStateTeam(name: 'Unlinked team').save(failOnError: true, flush: true)
        manager.session.clear()
        final reused = RequestedJoinStateTeam.createCriteria()
        final Object declared = attempt { reused.createAlias('club', 'old', 0) }

        when:
        final Object firstNames = attempt {
            final firstResult = reused."$terminal"()
            terminal == 'list' ? firstResult.collect { it?.name } : [firstResult?.name]
        }
        manager.session.clear()
        final freshPage = RequestedJoinStateTeam.createCriteria().list(max: 10, fetch: [club: JoinType.INNER]) {
            join('club')
        }
        final fresh = [names: freshPage.collect { it?.name }.sort(), total: freshPage.totalCount]
        manager.session.clear()
        final Object actual = attempt {
            final reusedPage = reused.list(max: 10, fetch: [club: JoinType.INNER]) {
                join('club')
            }
            [names: reusedPage.collect { it?.name }.sort(), total: reusedPage.totalCount]
        }

        then:
        declared == 'NullPointerException: Cannot invoke "org.hibernate.Criteria.createAlias(String, String, org.hibernate.sql.JoinType)" because "this.criteria" is null' // Hibernate 7: declares the alias
        firstNames == firstFailure // Hibernate 7: ['Linked team']
        fresh == [names: ['Linked team'], total: 1]
        actual == (reusedFailure ?: fresh)

        where:
        terminal       || firstFailure                                                                                                                                  | reusedFailure
        'list'         || 'MethodSelectionException: Could not find which method list() to invoke from this list:'                                                              | null
        'singleResult' || 'MissingMethodException: No signature of method: singleResult for class: grails.orm.HibernateCriteriaBuilder is applicable for argument types: () values: []' | 'IllegalArgumentException: call to [list] not supported here' // Hibernate 7: the page of the fresh builder
    }

    /**
     * The value of a call, or, when it fails, the simple name of its exception and the first line of its message.
     */
    private static Object attempt(Closure call) {
        try {
            return call.call()
        }
        catch (Exception e) {
            return "${e.class.simpleName}: ${e.message.readLines()[0]}".toString()
        }
    }
}

@Entity
class RequestedJoinStatePublisher {
    String name
}

@Entity
class RequestedJoinStateAuthor {
    String name
    RequestedJoinStatePublisher publisher
    Set<RequestedJoinStateBook> books

    static hasMany = [books: RequestedJoinStateBook]
    static mappedBy = [books: 'author']

    static constraints = {
        publisher nullable: true
    }
}

@Entity
class RequestedJoinStateBook {
    String title
    RequestedJoinStateAuthor author

    static constraints = {
        author nullable: true
    }
}

@Entity
class RequestedJoinStateClub {
    String name
}

@Entity
class RequestedJoinStateTeam {
    String name
    RequestedJoinStateClub club
    Collection<RequestedJoinStateMember> members

    static hasMany = [members: RequestedJoinStateMember]

    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinStateMember {
    String name

    static belongsTo = [team: RequestedJoinStateTeam]
}
