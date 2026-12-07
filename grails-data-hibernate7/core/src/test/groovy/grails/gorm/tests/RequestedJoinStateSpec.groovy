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
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.FetchMode
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * The join types that a criteria query has when several requests name the same association: a block inside a block
 * with a join type after a join type requested for its path, a right join that a fetch mode replaced next to a fetch
 * of a collection of the associated instance, three aliases of an association with a right join in the middle, and a
 * builder that is used again after a query without a closure.
 */
class RequestedJoinStateSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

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
        'list'    | ['Linked publisher', 'Unlinked publisher']
        'page'    | [titles: ['Linked publisher', 'Unlinked publisher'], total: 2]
        'count'   | 2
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
        final page = RequestedJoinStateTeam.createCriteria().list(max: 10, fetch: [members: 'join']) {
            createAlias('club', 'first', 1)
            createAlias('club', 'middle', 2)
            createAlias('club', 'last', 1)
        }
        final actual = [
                names: page.collect { it?.name }.sort(),
                total: page.totalCount
        ]

        then:
        actual == [names: [null, null, 'Linked team'], total: 3]
    }

    @Unroll
    void 'a builder reused after no-argument #terminal applies fetch arguments like a fresh builder'() {
        given:
        final club = new RequestedJoinStateClub(name: 'Linked club').save(failOnError: true)
        new RequestedJoinStateTeam(name: 'Linked team', club: club).save(failOnError: true)
        new RequestedJoinStateTeam(name: 'Unlinked team').save(failOnError: true, flush: true)
        manager.session.clear()
        final reused = RequestedJoinStateTeam.createCriteria()
        reused.createAlias('club', 'old', 0)

        when:
        final firstResult = reused."$terminal"()
        final firstNames = terminal == 'list' ? firstResult.collect { it?.name } : [firstResult?.name]
        manager.session.clear()
        final freshPage = RequestedJoinStateTeam.createCriteria().list(max: 10, fetch: [club: JoinType.INNER]) {
            join('club')
        }
        final fresh = [names: freshPage.collect { it?.name }.sort(), total: freshPage.totalCount]
        manager.session.clear()
        final reusedPage = reused.list(max: 10, fetch: [club: JoinType.INNER]) {
            join('club')
        }
        final actual = [names: reusedPage.collect { it?.name }.sort(), total: reusedPage.totalCount]

        then:
        firstNames == ['Linked team']
        fresh == [names: ['Linked team'], total: 1]
        actual == fresh

        where:
        terminal << ['list', 'singleResult']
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
