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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * An inner join of a collection below a right join of its owner keeps the rows without an instance of the query,
 * and the count and the total agree with the list. The join type of the collection is not applied there, as on
 * 8.0.x, which the pending feature records. Each operation is observed by itself, next to the equivalent HQL.
 */
class RequestedJoinRightOwnerCollectionSpec extends HibernateGormDatastoreSpec {

    private static final String HQL_FROM =
            'from RequestedJoinRightOwnerCollectionBook b right join b.author a inner join a.tags t'

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinRightOwnerCollectionAuthor, RequestedJoinRightOwnerCollectionBook)
    }

    void setup() {
        final author = new RequestedJoinRightOwnerCollectionAuthor(name: 'Linked tagged author')
                .addToTags('linked-tag').save(failOnError: true)
        new RequestedJoinRightOwnerCollectionAuthor(name: 'Unlinked tagged author')
                .addToTags('unlinked-tag').save(failOnError: true)
        new RequestedJoinRightOwnerCollectionBook(title: 'Linked tagged book', author: author)
                .save(failOnError: true, flush: true)
        RequestedJoinRightOwnerCollectionBook.withSession { session -> session.clear() }
    }

    @Unroll
    void '#form retains the unmatched tagged author in list count and page'() {
        when:
        final actual = [hql: measureHql(), requested: measureRequested(form)]

        then: 'both authors have tags, so both joined author rows must survive'
        actual == [hql: expectedResults(), requested: expectedResults()]

        where:
        form << ['block-local', 'parent-first', 'collection-first']
    }

    @Issue('https://github.com/apache/grails-core/issues/17332')
    @PendingFeature(reason = 'the join type of the collection is not applied under a right-joined owner, as on 8.0.x')
    @Unroll
    void '#form excludes tagless authors without excluding the unmatched tagged author'() {
        given: 'tagless linked and unlinked authors are a separate negative control'
        final author = new RequestedJoinRightOwnerCollectionAuthor(name: 'Linked tagless author')
                .save(failOnError: true)
        new RequestedJoinRightOwnerCollectionAuthor(name: 'Unlinked tagless author').save(failOnError: true)
        new RequestedJoinRightOwnerCollectionBook(title: 'Linked tagless book', author: author)
                .save(failOnError: true, flush: true)
        RequestedJoinRightOwnerCollectionBook.withSession { session -> session.clear() }

        when:
        final actual = [hql: measureHql(), requested: measureRequested(form)]

        then: 'the INNER suffix excludes only the two tagless author rows'
        actual == [hql: expectedResults(), requested: expectedResults()]

        where:
        form << ['block-local', 'parent-first', 'collection-first']
    }

    private static Map measureRequested(String form) {
        final Map actual = [:]
        actual.list = observe {
            final rows = form == 'block-local' ?
                    RequestedJoinRightOwnerCollectionBook.createCriteria().list(blockCriteria()) :
                    detachedCriteria(form).list()
            summarizeRows(rows)
        }
        actual.count = observe {
            form == 'block-local' ?
                    RequestedJoinRightOwnerCollectionBook.createCriteria().count(blockCriteria()) :
                    detachedCriteria(form).count()
        }
        actual.page = observe {
            final page = form == 'block-local' ?
                    RequestedJoinRightOwnerCollectionBook.createCriteria().list([max: 10], blockCriteria()) :
                    detachedCriteria(form).list(max: 10)
            final Map rows = summarizeRows(page)
            // Preserve the page rows even when calculating its total fails.
            [rows: rows, total: observe { page.totalCount }]
        }
        actual
    }

    private static Closure blockCriteria() {
        return {
            author(2) {
                join('tags', JoinType.INNER)
            }
        }
    }

    private static DetachedCriteria<RequestedJoinRightOwnerCollectionBook> detachedCriteria(String form) {
        final query = new DetachedCriteria<RequestedJoinRightOwnerCollectionBook>(RequestedJoinRightOwnerCollectionBook)
        if (form == 'parent-first') {
            query.join('author', JoinType.RIGHT)
            query.join('author.tags', JoinType.INNER)
        }
        else if (form == 'collection-first') {
            query.join('author.tags', JoinType.INNER)
            query.join('author', JoinType.RIGHT)
        }
        else {
            throw new IllegalArgumentException("Unknown query form: ${form}")
        }
        query
    }

    private static Map measureHql() {
        final Map actual = [:]
        actual.list = observe {
            summarizeRows(RequestedJoinRightOwnerCollectionBook.executeQuery('select b ' + HQL_FROM))
        }
        actual.count = observe {
            RequestedJoinRightOwnerCollectionBook.executeQuery('select count(*) ' + HQL_FROM).first()
        }
        actual.page = observe {
            final rows = RequestedJoinRightOwnerCollectionBook.executeQuery('select b ' + HQL_FROM, [:], [max: 10])
            // HQL returns a List, so its total is obtained by a separate public count query.
            [rows: summarizeRows(rows), total: observe {
                RequestedJoinRightOwnerCollectionBook.executeQuery('select count(*) ' + HQL_FROM).first()
            }]
        }
        actual
    }

    private static Map summarizeRows(Collection rows) {
        [size: rows.size(), titles: rows.findAll { it != null }.collect { it.title }.sort(),
         nulls: rows.count { it == null }]
    }

    private static Map expectedResults() {
        final Map rows = [size: 2, titles: ['Linked tagged book'], nulls: 1]
        [list: rows, count: 2L, page: [rows: rows, total: 2L]]
    }

    private static Object observe(Closure operation) {
        try {
            RequestedJoinRightOwnerCollectionBook.withSession { session -> session.clear() }
            return operation.call()
        }
        catch (Exception failure) {
            return [error: failure.class.name, message: failure.message]
        }
    }
}

@Entity
class RequestedJoinRightOwnerCollectionAuthor {
    String name
    Set<String> tags

    static hasMany = [tags: String]
}

@Entity
class RequestedJoinRightOwnerCollectionBook {
    String title
    RequestedJoinRightOwnerCollectionAuthor author
}
