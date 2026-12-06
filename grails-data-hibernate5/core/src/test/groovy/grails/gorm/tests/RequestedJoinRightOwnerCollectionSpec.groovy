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
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * An inner join of a collection below a right join of its owner keeps the rows without an instance of the query,
 * and the count and the total agree with the list. The join type of the collection is not applied there, as on
 * 8.0.x, which the pending feature records. A collection of an association of the right-joined instance restricts
 * the query to the instances for which its inner join has a row, which the rows without an instance have not. Each
 * operation is observed by itself, next to the equivalent HQL. The right join of the owner without the join of the
 * collection lists, counts and pages the same rows as the first feature with the inner join, with its data.
 *
 * <p>The same features with Hibernate 5, with the values that Hibernate 5 returns. The feature that the Hibernate 7
 * specification marks pending for issue 17332 runs as an ordinary feature here. The HQL keeps the row without a book
 * as with Hibernate 7, but the criteria query of each form does not: its list, count and page have the linked book
 * only ({@code requestedResults}), in both features, where Hibernate 7 keeps the row ({@code expectedResults}).
 */
class RequestedJoinRightOwnerCollectionSpec extends HibernateGormDatastoreSpec {

    private static final String HQL_FROM =
            'from RequestedJoinRightOwnerCollectionBook b right join b.author a inner join a.tags t'

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinRightOwnerCollectionAuthor, RequestedJoinRightOwnerCollectionBook,
                RequestedJoinRightOwnerCollectionPublisher, RequestedJoinRightOwnerCollectionWriter, RequestedJoinRightOwnerCollectionNovel)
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

        then: 'both authors have tags, so both joined author rows survive the HQL; Hibernate 5 drops the unmatched one from the criteria query, where Hibernate 7 keeps it: [hql: expectedResults(), requested: expectedResults()]'
        actual == [hql: expectedResults(), requested: requestedResults()]

        where:
        form << ['block-local', 'parent-first', 'collection-first']
    }

    @Issue('https://github.com/apache/grails-core/issues/17332')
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

        then: 'the INNER suffix excludes the two tagless author rows, and with Hibernate 5 also the unmatched tagged author row from the criteria query'
        actual == [hql: expectedResults(), requested: requestedResults()]

        where:
        form << ['block-local', 'parent-first', 'collection-first']
    }

    /**
     * The queries of the two features above without the inner join of the tags, so with the right join of the author
     * alone: the criteria query with the block {@code author(2) { }}, and the detached criteria with
     * {@code join('author', JoinType.RIGHT)}, which is the query of both other forms once the join of the tags is left
     * out. With the authors of the first feature, who both have a tag, they list, count and page what the queries with
     * the inner join of the tags do there with Hibernate 7, so that feature cannot tell there whether the inner join of
     * the tags is applied; the tagless authors of the second feature tell it, which Hibernate 5 applies and Hibernate 7
     * does not yet (issue 17332). With the tagless authors as well, the right join keeps the books of the two linked
     * authors and a {@code null} for each of the two unlinked ones, and counts the four rows, as with Hibernate 7.
     */
    @Unroll
    void '#form without the join of the tags lists, counts and pages #expected with #data'() {
        given:
        if (data == 'the tagless authors as well') {
            final author = new RequestedJoinRightOwnerCollectionAuthor(name: 'Linked tagless author')
                    .save(failOnError: true)
            new RequestedJoinRightOwnerCollectionAuthor(name: 'Unlinked tagless author').save(failOnError: true)
            new RequestedJoinRightOwnerCollectionBook(title: 'Linked tagless book', author: author)
                    .save(failOnError: true, flush: true)
            RequestedJoinRightOwnerCollectionBook.withSession { session -> session.clear() }
        }

        when:
        final actual = measureRightJoinAlone(form)

        then:
        actual == [list: expected, count: expected.size as Long, page: [rows: expected, total: expected.size]]

        where:
        form          | data                          || expected
        'block-local' | 'the tagged authors only'     || [size: 2, titles: ['Linked tagged book'], nulls: 1]
        'join-only'   | 'the tagged authors only'     || [size: 2, titles: ['Linked tagged book'], nulls: 1]
        'block-local' | 'the tagless authors as well' || [size: 4, titles: ['Linked tagged book', 'Linked tagless book'], nulls: 2]
        'join-only'   | 'the tagless authors as well' || [size: 4, titles: ['Linked tagged book', 'Linked tagless book'], nulls: 2]
    }

    private static Map measureRightJoinAlone(String form) {
        final Map actual = [:]
        actual.list = observe {
            final rows = form == 'block-local' ?
                    RequestedJoinRightOwnerCollectionBook.createCriteria().list(rightJoinBlock()) :
                    rightJoinAlone().list()
            summarizeRows(rows)
        }
        actual.count = observe {
            form == 'block-local' ?
                    RequestedJoinRightOwnerCollectionBook.createCriteria().count(rightJoinBlock()) :
                    rightJoinAlone().count()
        }
        actual.page = observe {
            final page = form == 'block-local' ?
                    RequestedJoinRightOwnerCollectionBook.createCriteria().list([max: 10], rightJoinBlock()) :
                    rightJoinAlone().list(max: 10)
            [rows: summarizeRows(page), total: observe { page.totalCount }]
        }
        actual
    }

    private static Closure rightJoinBlock() {
        return {
            author(2) { }
        }
    }

    private static DetachedCriteria<RequestedJoinRightOwnerCollectionBook> rightJoinAlone() {
        new DetachedCriteria<RequestedJoinRightOwnerCollectionBook>(RequestedJoinRightOwnerCollectionBook)
                .join('author', JoinType.RIGHT)
    }

    /**
     * The inner join of the tags of the publisher of the writer restricts the novels to those whose writer's
     * publisher has a tag, which the row of the right join without a novel has not, so the list, the count and the
     * page have the linked novel only, as with Hibernate 5. 8.0.x ignored the join type of the path and kept that
     * row in the list, and counted the novels:
     * <table>
     * <tr><th>form</th><th>8.0.x</th><th>here and with Hibernate 5</th></tr>
     * <tr><td>parent-first</td><td>list and page: the novel and a null; count and total 1</td><td>list and page: the novel; count and total 1</td></tr>
     * <tr><td>collection-first</td><td>list and page: the novel and a null; count and total 1</td><td>list and page: the novel; count and total 1</td></tr>
     * <tr><td>no-collection</td><td>list and page: the novel and a null; count and total 1</td><td>list and page: the novel and a null; count and total 2</td></tr>
     * </table>
     */
    @Unroll
    void '#form lists, counts and pages #expectedRows when the collection belongs to an association of the right-joined writer'() {
        given: 'two writers, each with a publisher that has a tag, and a novel of one of them'
        final linkedPublisher = new RequestedJoinRightOwnerCollectionPublisher(name: 'Linked publisher')
                .addToTags('linked-tag').save(failOnError: true)
        final unmatchedPublisher = new RequestedJoinRightOwnerCollectionPublisher(name: 'Unmatched publisher')
                .addToTags('unmatched-tag').save(failOnError: true)
        final linkedWriter = new RequestedJoinRightOwnerCollectionWriter(name: 'Linked writer', publisher: linkedPublisher)
                .save(failOnError: true)
        new RequestedJoinRightOwnerCollectionWriter(name: 'Unmatched writer', publisher: unmatchedPublisher)
                .save(failOnError: true)
        new RequestedJoinRightOwnerCollectionNovel(title: 'Linked novel', writer: linkedWriter)
                .save(failOnError: true, flush: true)
        RequestedJoinRightOwnerCollectionNovel.withSession { session -> session.clear() }

        when:
        final hql = measureNovelHql(form)
        final requested = measureNovels(form)

        then: 'both writers have a tag, so the HQL keeps the row of the writer without a novel'
        final Map hqlRows = [size: 2, titles: ['Linked novel'], nulls: 1]
        hql == [list: hqlRows, count: 2L, page: [rows: hqlRows, total: 2L]]

        and: 'the requested joins restrict the novels to those whose writer has a publisher with a tag'
        requested == [list: expectedRows, count: expectedRows.size as Long, page: [rows: expectedRows, total: expectedRows.size]]

        where:
        form               || expectedRows
        'parent-first'     || [size: 1, titles: ['Linked novel'], nulls: 0]
        'collection-first' || [size: 1, titles: ['Linked novel'], nulls: 0]
        'no-collection'    || [size: 2, titles: ['Linked novel'], nulls: 1]
    }

    private static DetachedCriteria<RequestedJoinRightOwnerCollectionNovel> novelCriteria(String form) {
        final query = new DetachedCriteria<RequestedJoinRightOwnerCollectionNovel>(RequestedJoinRightOwnerCollectionNovel)
        if (form == 'collection-first') {
            query.join('writer.publisher.tags', JoinType.INNER)
        }
        query.join('writer', JoinType.RIGHT)
        if (form == 'parent-first') {
            query.join('writer.publisher.tags', JoinType.INNER)
        }
        query
    }

    private static Map measureNovels(String form) {
        final Map actual = [:]
        actual.list = observe {
            summarizeRows(novelCriteria(form).list())
        }
        actual.count = observe {
            novelCriteria(form).count()
        }
        actual.page = observe {
            final page = novelCriteria(form).list(max: 10)
            [rows: summarizeRows(page), total: observe { page.totalCount }]
        }
        actual
    }

    private static Map measureNovelHql(String form) {
        String from = 'from RequestedJoinRightOwnerCollectionNovel n right join n.writer w'
        if (form != 'no-collection') {
            from += ' join w.publisher p join p.tags t'
        }
        final Map actual = [:]
        actual.list = observe {
            summarizeRows(RequestedJoinRightOwnerCollectionNovel.executeQuery('select n ' + from))
        }
        actual.count = observe {
            RequestedJoinRightOwnerCollectionNovel.executeQuery('select count(*) ' + from).first()
        }
        actual.page = observe {
            final rows = RequestedJoinRightOwnerCollectionNovel.executeQuery('select n ' + from, [:], [max: 10])
            [rows: summarizeRows(rows), total: observe {
                RequestedJoinRightOwnerCollectionNovel.executeQuery('select count(*) ' + from).first()
            }]
        }
        actual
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

    /**
     * The results of the criteria query with Hibernate 5: the row of the right join without a book is not kept, so the
     * list, the count and the page have the linked book only. Hibernate 7 returns {@link #expectedResults()}.
     */
    private static Map requestedResults() {
        final Map rows = [size: 1, titles: ['Linked tagged book'], nulls: 0]
        [list: rows, count: 1L, page: [rows: rows, total: 1L]]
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

@Entity
class RequestedJoinRightOwnerCollectionPublisher {
    String name
    Set<String> tags

    static hasMany = [tags: String]
}

@Entity
class RequestedJoinRightOwnerCollectionWriter {
    String name
    RequestedJoinRightOwnerCollectionPublisher publisher
}

@Entity
class RequestedJoinRightOwnerCollectionNovel {
    String title
    RequestedJoinRightOwnerCollectionWriter writer
}
