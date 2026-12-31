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
package grails.gorm.tests.hibernatequery

import jakarta.persistence.criteria.JoinType

import org.hibernate.Hibernate

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.datastore.mapping.query.Query
import org.grails.orm.hibernate.query.HibernateQuery
import org.grails.orm.hibernate.query.PredicateGenerator

/**
 * Queries that request no fetch, and the queries next to them that request one only through a junction or an
 * association block.
 */
class QueryWithoutRequestedFetchSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(UnfetchedQueryAuthor, UnfetchedQueryBook)
    }

    void setup() {
        final king = new UnfetchedQueryAuthor(name: 'King').save(failOnError: true)
        final adams = new UnfetchedQueryAuthor(name: 'Adams').save(failOnError: true)
        new UnfetchedQueryBook(title: 'It', author: king).save(failOnError: true)
        new UnfetchedQueryBook(title: 'Misery', author: king).save(failOnError: true)
        new UnfetchedQueryBook(title: 'Hitchhiker', author: adams).save(failOnError: true)
        new UnfetchedQueryBook(title: 'Anonymous').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    void 'a where query, a finder and a criteria query list without fetching an association'() {
        when:
        final results = query.call()

        then:
        results*.title == ['It']
        !Hibernate.isInitialized(results[0].author)

        where:
        query << [
                { -> UnfetchedQueryBook.where { title == 'It' }.list() },
                { -> UnfetchedQueryBook.findAllByTitle('It') },
                { -> UnfetchedQueryBook.createCriteria().list { eq('title', 'It') } },
                { -> new DetachedCriteria(UnfetchedQueryBook, 'b').eq('title', 'It').list(sort: 'title') },
                { -> [UnfetchedQueryBook.where { title == 'It' }.get()] }
        ]
    }

    void 'a query without fetches counts and pages'() {
        given:
        final others = UnfetchedQueryBook.where { title != 'It' }

        expect:
        UnfetchedQueryBook.count() == 4
        UnfetchedQueryBook.countByTitle('It') == 1
        others.count() == 3

        when:
        final page = others.list(max: 2, offset: 1, sort: 'title')

        then:
        page*.title == ['Hitchhiker', 'Misery']
        page.totalCount == 3
    }

    void 'a query without fetches sorts through an association and restricts by it'() {
        given:
        final byKing = UnfetchedQueryBook.where { author.name == 'King' }

        expect:
        UnfetchedQueryBook.list(sort: 'author.name')*.title - 'Anonymous' == ['Hitchhiker', 'It', 'Misery'] ||
                UnfetchedQueryBook.list(sort: 'author.name')*.title - 'Anonymous' == ['Hitchhiker', 'Misery', 'It']
        byKing.list(sort: 'title')*.title == ['It', 'Misery']
        UnfetchedQueryBook.createCriteria().list {
            author {
                eq('name', 'Adams')
            }
        }*.title == ['Hitchhiker']
    }

    void 'a query without fetches projects, groups and selects through a subquery'() {
        given:
        final selected = UnfetchedQueryBook.where {
            id in UnfetchedQueryBook.where { title == 'It' }.property('id')
        }

        expect:
        UnfetchedQueryBook.createCriteria().list {
            projections {
                groupProperty('author')
                count()
            }
        }.collect { it[1] }.sort() == [1L, 2L]
        UnfetchedQueryBook.createCriteria().get {
            projections {
                countDistinct('title')
            }
        } == 4
        selected.list()*.title == ['It']
    }

    void 'a requested fetch still fetches the association'() {
        when:
        final results = query.call()

        then:
        results*.title == ['It']
        Hibernate.isInitialized(results[0].author)

        where:
        query << [
                { -> UnfetchedQueryBook.where { title == 'It' }.join('author').list() },
                { -> UnfetchedQueryBook.findAllByTitle('It', [fetch: [author: 'join']]) },
                { -> UnfetchedQueryBook.createCriteria().list { eq('title', 'It'); join('author') } }
        ]
    }

    void 'an association block of a criteria query fetches the join that it requests'() {
        when:
        final results = UnfetchedQueryBook.createCriteria().list {
            eq('title', 'It')
            author {
                join('books')
            }
        }

        then:
        Hibernate.isInitialized(results.first().author.books)
        results.first().author.books*.title.sort() == ['It', 'Misery']
    }

    void 'an inner join that join requests inside or leaves out the instances without the association'() {
        expect:
        UnfetchedQueryBook.createCriteria().list {
            or {
                join('author', JoinType.INNER)
                like('title', '%')
            }
            order('title')
        }*.title == ['Hitchhiker', 'It', 'Misery']
        UnfetchedQueryBook.createCriteria().count {
            or {
                join('author', JoinType.INNER)
                like('title', '%')
            }
        } == 3

        and: 'a left join keeps them'
        UnfetchedQueryBook.createCriteria().list {
            or {
                join('author', JoinType.LEFT)
                like('title', '%')
            }
        }.size() == 4
    }

    void 'a handler that removes its order from the criteria leaves the other orders of the query in place'() {
        given: 'a second book with a title that the order of the handler ties on'
        new UnfetchedQueryBook(title: 'It').save(failOnError: true, flush: true)
        def query = (HibernateQuery) manager.session.createQuery(UnfetchedQueryBook)
        def criteria = query.detachedCriteria
        PredicateGenerator.registerOrderHandler(UnfetchedQueryOnceOrder) { cq, root, cb, order, context ->
            criteria.orders.remove(order)
            cb.asc(root.get('title'))
        }

        when:
        query.order(new UnfetchedQueryOnceOrder())
        if (idDirection) {
            query.order(new Query.Order('id', idDirection))
        }
        def results = query.list()

        then:
        results*.title == ['Anonymous', 'Hitchhiker', 'It', 'It', 'Misery']
        !idDirection || (results[2].id < results[3].id) == (idDirection == Query.Order.Direction.ASC)

        cleanup:
        PredicateGenerator.clearCustomOrderHandlers()

        where:
        idDirection << [null, Query.Order.Direction.ASC, Query.Order.Direction.DESC]
    }
}

class UnfetchedQueryOnceOrder extends Query.Order {

    UnfetchedQueryOnceOrder() {
        super('title')
    }
}

@Entity
class UnfetchedQueryAuthor {
    String name

    static hasMany = [books: UnfetchedQueryBook]
}

@Entity
class UnfetchedQueryBook {
    String title
    UnfetchedQueryAuthor author

    static belongsTo = [author: UnfetchedQueryAuthor]

    static constraints = {
        author nullable: true
    }
}
