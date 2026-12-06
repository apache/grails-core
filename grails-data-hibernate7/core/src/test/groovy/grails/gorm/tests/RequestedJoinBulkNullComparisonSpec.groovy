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
package grails.gorm.tests

import jakarta.persistence.criteria.JoinType

import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

/**
 * A comparison with {@code null} in an update or a delete, of two entries with the tag {@code x} each: the open entry,
 * with the status {@code open} and the rank 1, and the null entry, with neither. Each comparison runs without a join,
 * with the requested inner join of the tags, and with a subquery of the identifiers that requests that join.
 */
class RequestedJoinBulkNullComparisonSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinBulkNullComparisonEntry)
    }

    void setup() {
        new RequestedJoinBulkNullComparisonEntry(code: 'open', label: 'open-row', status: 'open', rank: 1)
                .addToTags('x').save(failOnError: true)
        new RequestedJoinBulkNullComparisonEntry(code: 'null', label: 'null-row', status: null, rank: null)
                .addToTags('x').save(failOnError: true)
        RequestedJoinBulkNullComparisonEntry.withSession { session ->
            session.flush()
            session.clear()
        }
    }

    /**
     * The statement of an update or a delete binds the {@code null}, and the comparison with it is unknown, so it
     * matches no entry, also under {@code not}, and the {@code or} writes the open entry only. An update or a delete
     * that selects the identifiers first, the {@code deleteAll} with the requested join and both writes with the join
     * that the subquery requests, compares as that statement does and writes the same entries as the call without a
     * join, as on 8.0.x (a592b38921c), which ignores the join type there; b7b5abfb987 rejected the {@code null} in
     * those 30 writes with a {@code ConfigurationException}. The {@code updateAll} with the requested join runs one
     * statement, and {@code like} and {@code ilike} with {@code null} match nothing on every route, as before. GORM for
     * Hibernate 5 on 7.0.x (f3e134d2445) writes the same entries in the 69 writes that it runs; it cannot run the
     * {@code deleteAll} of the {@code or} on any route, whose statement deletes the open entry before the rows of its
     * tags and fails on their foreign key.
     */
    @Unroll
    void '#operation with #comparison and #route writes #written'() {
        when:
        Map observed = write(operation, comparison, route)

        then:
        observed == [failure: null, count: (long) written.size(), rows: expectedRows(operation, written)]

        where:
        [operation, comparison, route] << [
                ['deleteAll', 'updateAll'],
                COMPARISONS,
                ROUTES
        ].combinations()
        written = comparison.startsWith('or') ? ['open'] : []
    }

    /**
     * A query that lists the entries still rejects a comparison with {@code null} with a
     * {@code ConfigurationException}, as at b7b5abfb987 and on 8.0.x: only the statement of an update or a delete binds
     * it. A {@code like} and an {@code ilike} with {@code null} list nothing, as they did there. GORM for Hibernate 5 on
     * 7.0.x binds the {@code null} in these lists as well and lists nothing, and the open entry for the {@code or}; this
     * pull request does not change the lists.
     */
    @Unroll
    void 'a list with #comparison and #route reads #expected'() {
        when:
        Map observed = list(comparison, route)

        then:
        observed == expected

        where:
        [comparison, route] << [COMPARISONS, ROUTES].combinations()
        expected = comparison.contains('like') ? [failure: null, codes: []] : [failure: 'ConfigurationException', codes: null]
    }

    private static final List<String> COMPARISONS = [
            'eq(status, null)',
            'not { eq(status, null) }',
            'gt(rank, null)',
            'ge(rank, null)',
            'lt(rank, null)',
            'le(rank, null)',
            'not { gt(rank, null) }',
            'between(rank, null, 5)',
            'idEq(null)',
            'or { eq(status, open); eq(status, null) }',
            'like(status, null)',
            'ilike(status, null)'
    ]

    private static final List<String> ROUTES = ['no join', 'a requested join', 'a requested join in a subquery']

    private static DetachedCriteria<RequestedJoinBulkNullComparisonEntry> criteria(String comparison, String route) {
        DetachedCriteria<RequestedJoinBulkNullComparisonEntry> query = new DetachedCriteria<>(RequestedJoinBulkNullComparisonEntry)
        switch (comparison) {
            case 'eq(status, null)':
                query = query.eq('status', null)
                break
            case 'not { eq(status, null) }':
                query = query.not { eq('status', null) }
                break
            case 'gt(rank, null)':
                query = query.gt('rank', null)
                break
            case 'ge(rank, null)':
                query = query.ge('rank', null)
                break
            case 'lt(rank, null)':
                query = query.lt('rank', null)
                break
            case 'le(rank, null)':
                query = query.le('rank', null)
                break
            case 'not { gt(rank, null) }':
                query = query.not { gt('rank', null) }
                break
            case 'between(rank, null, 5)':
                query = query.between('rank', null, 5)
                break
            case 'idEq(null)':
                query = query.idEq(null)
                break
            case 'or { eq(status, open); eq(status, null) }':
                query = query.or {
                    eq('status', 'open')
                    eq('status', null)
                }
                break
            case 'like(status, null)':
                query = query.like('status', null)
                break
            case 'ilike(status, null)':
                query = query.ilike('status', null)
                break
            default:
                throw new IllegalArgumentException("Unknown comparison: ${comparison}")
        }
        if (route == 'a requested join') {
            query = query.join('tags', JoinType.INNER)
        }
        else if (route == 'a requested join in a subquery') {
            query = query.inList('id', new DetachedCriteria<>(RequestedJoinBulkNullComparisonEntry).property('id')
                    .join('tags', JoinType.INNER))
        }
        query
    }

    private static Map write(String operation, String comparison, String route) {
        String failure = null
        Long count = null
        try {
            DetachedCriteria<RequestedJoinBulkNullComparisonEntry> query = criteria(comparison, route)
            count = operation == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll()
        }
        catch (Exception e) {
            failure = e.class.simpleName
        }
        RequestedJoinBulkNullComparisonEntry.withSession { it.clear() }
        Map rows = RequestedJoinBulkNullComparisonEntry.list().collectEntries { RequestedJoinBulkNullComparisonEntry entry ->
            [(entry.code): [label: entry.label, tags: entry.tags.toList().sort()]]
        }
        [failure: failure, count: count, rows: rows]
    }

    private static Map list(String comparison, String route) {
        String failure = null
        List<String> codes = null
        try {
            codes = criteria(comparison, route).list()*.code.sort()
        }
        catch (Exception e) {
            failure = e.class.simpleName
        }
        [failure: failure, codes: codes]
    }

    private static Map expectedRows(String operation, List<String> written) {
        Map labels = [open: 'open-row', 'null': 'null-row']
        labels.findAll { String code, String label -> operation == 'updateAll' || !written.contains(code) }
                .collectEntries { String code, String label ->
                    [(code): [label: written.contains(code) ? 'changed' : label, tags: ['x']]]
                }
    }
}

@Entity
class RequestedJoinBulkNullComparisonEntry {
    String code
    String label
    String status
    Integer rank

    static hasMany = [tags: String]

    static constraints = {
        status nullable: true
        rank nullable: true
    }
}
