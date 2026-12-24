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
import java.util.regex.Matcher

import org.springframework.dao.DataIntegrityViolationException

import spock.lang.Issue
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

/**
 * An update and a delete that go by identifiers compare as their statement does: every row has a tag, so the
 * requested inner join leaves none out, a property that is not equal to a value does not match a null, also inside
 * the subquery that selects the identifiers, and a {@code null} in the values of {@code inList} matches nothing, also
 * where the criteria negate the list.
 *
 * <p>The same rows with Hibernate 5, with the values that Hibernate 5 returns; a value that differs from Hibernate 7
 * gives the Hibernate 7 value in a comment, in the label of its block or in the description of its helper. A
 * {@code deleteAll} that matches a row fails with Hibernate 5 on every route: its statement does not delete the tags
 * of the row first, so the foreign key of the tags rejects it and no row is deleted. The write is observed as the
 * count or as that failure ({@code written}), and in the features that observe the failure, the count and the rows of
 * a write ({@code observeWrite}, as the Hibernate 7 specification does), the failure names that foreign key as well.
 * The feature that the Hibernate 7 specification marks pending for issue 16815 runs as an ordinary feature here, and
 * Hibernate 5 reads the values that it expects.
 */
class RequestedJoinBulkPredicateSpec extends HibernateGormDatastoreSpec {

    /**
     * The failure of a delete of a row with a tag with Hibernate 5, whose statement does not delete the tags first.
     */
    private static final String TAGS_FOREIGN_KEY_FAILURE = 'DataIntegrityViolationException on REQUESTED_JOIN_BULK_PREDICATE_ENTRY_TAGS'

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinBulkPredicateEntry)
    }

    void setup() {
        [
                [label: 'open-row', status: 'open'],
                [label: 'held-row', status: 'held'],
                [label: 'null-row', status: null]
        ].each { values ->
            new RequestedJoinBulkPredicateEntry(values)
                    .addToTags('x')
                    .save(failOnError: true)
        }
        RequestedJoinBulkPredicateEntry.withSession { session ->
            session.flush()
            session.clear()
        }

        final rows = RequestedJoinBulkPredicateEntry.list()
        assert rows.size() == 3
        assert rows.collectEntries { [(it.label): it.status] } == [
                'open-row': 'open', 'held-row': 'held', 'null-row': null
        ]
        assert rows.every { it.id != null && (it.tags as Set) == (['x'] as Set) }
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
    }

    @Unroll
    void 'deleteAll preserves nullable ne targets with #description'() {
        given:
        final query = new DetachedCriteria(RequestedJoinBulkPredicateEntry).build {
            ne('status', 'held')
        }
        if (requestedJoin) {
            query.join('tags', JoinType.INNER)
        }

        when:
        final Object changed = written { query.deleteAll() }
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final remainingLabels = RequestedJoinBulkPredicateEntry.list(sort: 'label')*.label

        then: 'Hibernate 7: [count: 1L, remainingLabels: [held-row, null-row]]'
        [count: changed, remainingLabels: remainingLabels] == [
                count: TAGS_FOREIGN_KEY_FAILURE, remainingLabels: ['held-row', 'null-row', 'open-row']
        ]

        where:
        description          | requestedJoin
        'a requested join'   | true
        'no join (control)'  | false
    }

    @Unroll
    void 'updateAll preserves nullable ne targets with #description in its subquery'() {
        given:
        final selected = new DetachedCriteria(RequestedJoinBulkPredicateEntry).property('id')
        if (requestedJoin) {
            selected.join('tags', JoinType.INNER)
        }
        final query = new DetachedCriteria(RequestedJoinBulkPredicateEntry).build {
            ne('status', 'held')
            inList('id', selected)
        }

        when:
        final long changed = query.updateAll(label: 'changed')
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final labelsByStatus = RequestedJoinBulkPredicateEntry.list().collectEntries {
            [(it.status): it.label]
        }

        then:
        [count: changed, labelsByStatus: labelsByStatus] == [
                count: 1L,
                labelsByStatus: ['open': 'changed', 'held': 'held-row', (null): 'null-row']
        ]

        where:
        description          | requestedJoin
        'a requested join'   | true
        'no join (control)'  | false
    }

    @Unroll
    void '#operation with ne #placement the subquery of the identifiers and #description writes the rows that the statement compares'() {
        given:
        final selected = new DetachedCriteria(RequestedJoinBulkPredicateEntry).property('id')
        if (placement == 'inside') {
            selected.ne('status', 'held')
        }
        if (requestedJoin) {
            selected.join('tags', JoinType.INNER)
        }
        final query = new DetachedCriteria(RequestedJoinBulkPredicateEntry)
        if (placement == 'outside') {
            query.ne('status', 'held')
        }
        query.inList('id', selected)

        when:
        final Object changed = written { operation == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll() }
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final rowsByStatus = RequestedJoinBulkPredicateEntry.list().collectEntries {
            [(it.status): [label: it.label, tags: it.tags.toList().sort()]]
        }

        then: 'the open row is written, and the held row and the row without a status are not, but by a delete'
        [count: changed, rowsByStatus: rowsByStatus] == [count: expectedCount, rowsByStatus: expectedRows]

        where:
        operation   | placement | description          | requestedJoin || expectedCount            | expectedRows
        'updateAll' | 'inside'  | 'a requested join'   | true          || 1L                       | [open: [label: 'changed', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
        'updateAll' | 'inside'  | 'no join (control)'  | false         || 1L                       | [open: [label: 'changed', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
        'deleteAll' | 'inside'  | 'a requested join'   | true          || TAGS_FOREIGN_KEY_FAILURE | [open: [label: 'open-row', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]] // Hibernate 7: 1L, [held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
        'deleteAll' | 'inside'  | 'no join (control)'  | false         || TAGS_FOREIGN_KEY_FAILURE | [open: [label: 'open-row', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]] // Hibernate 7: 1L, [held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
        'updateAll' | 'outside' | 'a requested join'   | true          || 1L                       | [open: [label: 'changed', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
        'updateAll' | 'outside' | 'no join (control)'  | false         || 1L                       | [open: [label: 'changed', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
        'deleteAll' | 'outside' | 'a requested join'   | true          || TAGS_FOREIGN_KEY_FAILURE | [open: [label: 'open-row', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]] // Hibernate 7: 1L, [held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
        'deleteAll' | 'outside' | 'no join (control)'  | false         || TAGS_FOREIGN_KEY_FAILURE | [open: [label: 'open-row', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]] // Hibernate 7: 1L, [held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]
    }

    @Unroll
    void '#operation with inList of #values and #route writes the open row'() {
        given:
        final query = new DetachedCriteria(RequestedJoinBulkPredicateEntry).build {
            inList('status', values)
        }
        if (route == 'a requested join') {
            query.join('tags', JoinType.INNER)
        }
        else if (route == 'a requested join in a subquery') {
            final selected = new DetachedCriteria(RequestedJoinBulkPredicateEntry)
                    .property('id')
                    .join('tags', JoinType.INNER)
            query.inList('id', selected)
        }

        when:
        final Object changed = written { operation == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll() }
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final rowsByStatus = RequestedJoinBulkPredicateEntry.list().collectEntries {
            [(it.status): [label: it.label, tags: it.tags.toList().sort()]]
        }

        then: 'the list matches the open row, and a null in it does not match the row without a status, but a delete fails'
        // Hibernate 7: the deleteAll deletes the open row, [count: 1L, rowsByStatus: [held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]]
        [count: changed, rowsByStatus: rowsByStatus] == (operation == 'updateAll' ?
                [count: 1L, rowsByStatus: [open: [label: 'changed', tags: ['x']], held: [label: 'held-row', tags: ['x']], (null): [label: 'null-row', tags: ['x']]]] :
                [count: TAGS_FOREIGN_KEY_FAILURE, rowsByStatus: expectedRows('deleteAll', [])])

        where:
        operation   | route                            | values
        'updateAll' | 'no join'                        | ['open']
        'updateAll' | 'no join'                        | ['open', null]
        'updateAll' | 'a requested join'               | ['open']
        'updateAll' | 'a requested join'               | ['open', null]
        'updateAll' | 'a requested join in a subquery' | ['open']
        'updateAll' | 'a requested join in a subquery' | ['open', null]
        'deleteAll' | 'no join'                        | ['open']
        'deleteAll' | 'no join'                        | ['open', null]
        'deleteAll' | 'a requested join'               | ['open']
        'deleteAll' | 'a requested join'               | ['open', null]
        'deleteAll' | 'a requested join in a subquery' | ['open']
        'deleteAll' | 'a requested join in a subquery' | ['open', null]
    }

    /**
     * The statement of an update or a delete binds a {@code null} of the list, and the comparison with it is unknown,
     * so a negated list that holds a {@code null} matches no row: {@code not (status in ('open', null))} is not true
     * for the held row, whose comparison with the {@code null} is unknown, nor for the row without a status. The
     * update or the delete that selects the identifiers first, for the requested join or for the join of its subquery,
     * writes the same rows as the statement without a join type, and as GORM for Hibernate 5 does on each route:
     * none for a negated list with a {@code null}, the held row for {@code not inList('status', ['open'])}, and the
     * open and the held row for {@code or { inList('status', ['open', null]); eq('status', 'held') }}.
     */
    @Unroll
    void '#operation with #shape and #route writes the rows with status #written'() {
        given:
        final query = listCriteria(shape)
        applyRoute(query, route)

        when:
        final Object changed = written { operation == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll() }
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final rowsByStatus = RequestedJoinBulkPredicateEntry.list().collectEntries {
            [(it.status): [label: it.label, tags: it.tags.toList().sort()]]
        }

        then:
        [count: changed, rowsByStatus: rowsByStatus] == expectedWrite(operation, written)

        where:
        operation   | shape                              | route                            || written
        'updateAll' | 'not inList [open, null]'          | 'no join'                        || []
        'updateAll' | 'not inList [open, null]'          | 'a requested join'               || []
        'updateAll' | 'not inList [open, null]'          | 'a requested join in a subquery' || []
        'updateAll' | 'not inList [held, null]'          | 'no join'                        || []
        'updateAll' | 'not inList [held, null]'          | 'a requested join'               || []
        'updateAll' | 'not inList [held, null]'          | 'a requested join in a subquery' || []
        'updateAll' | 'not inList [null]'                | 'no join'                        || []
        'updateAll' | 'not inList [null]'                | 'a requested join'               || []
        'updateAll' | 'not inList [null]'                | 'a requested join in a subquery' || []
        'updateAll' | 'not inList [open]'                | 'no join'                        || ['held']
        'updateAll' | 'not inList [open]'                | 'a requested join'               || ['held']
        'updateAll' | 'not inList [open]'                | 'a requested join in a subquery' || ['held']
        'updateAll' | 'or { inList [open, null], held }' | 'no join'                        || ['open', 'held']
        'updateAll' | 'or { inList [open, null], held }' | 'a requested join'               || ['open', 'held']
        'updateAll' | 'or { inList [open, null], held }' | 'a requested join in a subquery' || ['open', 'held']
        'deleteAll' | 'not inList [open, null]'          | 'no join'                        || []
        'deleteAll' | 'not inList [open, null]'          | 'a requested join'               || []
        'deleteAll' | 'not inList [open, null]'          | 'a requested join in a subquery' || []
        'deleteAll' | 'not inList [held, null]'          | 'no join'                        || []
        'deleteAll' | 'not inList [held, null]'          | 'a requested join'               || []
        'deleteAll' | 'not inList [held, null]'          | 'a requested join in a subquery' || []
        'deleteAll' | 'not inList [null]'                | 'no join'                        || []
        'deleteAll' | 'not inList [null]'                | 'a requested join'               || []
        'deleteAll' | 'not inList [null]'                | 'a requested join in a subquery' || []
        'deleteAll' | 'not inList [open]'                | 'no join'                        || ['held']
        'deleteAll' | 'not inList [open]'                | 'a requested join'               || ['held']
        'deleteAll' | 'not inList [open]'                | 'a requested join in a subquery' || ['held']
        'deleteAll' | 'or { inList [open, null], held }' | 'no join'                        || ['open', 'held']
        'deleteAll' | 'or { inList [open, null], held }' | 'a requested join'               || ['open', 'held']
        'deleteAll' | 'or { inList [open, null], held }' | 'a requested join in a subquery' || ['open', 'held']
    }

    /**
     * {@code ne('status', null)} compares the status with a {@code null} that the statement of an update or a delete
     * binds, and that comparison is unknown, so it matches no row: the update or the delete that selects the
     * identifiers first, for the requested join of the tags or for the requested join of its subquery, writes no row,
     * as the statement without a join type does. GORM for Hibernate 5 on 7.0.x binds the {@code null} on every route
     * ({@code status<>?}) and writes no row in each of the twelve rows without {@code not}. With {@code not}, the
     * comparison is still unknown, so no row is written either: Hibernate 5 renders {@code not (status<>?)} with the
     * bound {@code null}.
     */
    @Unroll
    void '#operation with ne(status, null) #placement, negated=#negated and requestedJoin=#requestedJoin writes no row'() {
        given:
        final query = new DetachedCriteria(RequestedJoinBulkPredicateEntry)
        if (placement == 'at the top') {
            restrictToNotEqualToNull(query, negated)
            if (requestedJoin) {
                query.join('tags', JoinType.INNER)
            }
        }
        else {
            final selected = new DetachedCriteria(RequestedJoinBulkPredicateEntry).property('id')
            restrictToNotEqualToNull(placement == 'inside the subquery' ? selected : query, negated)
            if (requestedJoin) {
                selected.join('tags', JoinType.INNER)
            }
            query.inList('id', selected)
        }

        when:
        final Object changed = written { operation == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll() }
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final rowsByStatus = RequestedJoinBulkPredicateEntry.list().collectEntries {
            [(it.status): [label: it.label, tags: it.tags.toList().sort()]]
        }

        then: 'every row keeps its label and its tag'
        [count: changed, rowsByStatus: rowsByStatus] == [count: 0L, rowsByStatus: expectedRows(operation, [])]

        where:
        operation   | placement                    | negated | requestedJoin
        'updateAll' | 'at the top'                 | false   | false
        'updateAll' | 'at the top'                 | false   | true
        'deleteAll' | 'at the top'                 | false   | false
        'deleteAll' | 'at the top'                 | false   | true
        'updateAll' | 'outside the subquery'       | false   | false
        'updateAll' | 'outside the subquery'       | false   | true
        'deleteAll' | 'outside the subquery'       | false   | false
        'deleteAll' | 'outside the subquery'       | false   | true
        'updateAll' | 'inside the subquery'        | false   | false
        'updateAll' | 'inside the subquery'        | false   | true
        'deleteAll' | 'inside the subquery'        | false   | false
        'deleteAll' | 'inside the subquery'        | false   | true
        'updateAll' | 'at the top'                 | true    | true
        'deleteAll' | 'at the top'                 | true    | true
        'updateAll' | 'inside the subquery'        | true    | true
        'deleteAll' | 'inside the subquery'        | true    | true
    }

    /**
     * A list without a {@code null} in the values of {@code inList} reads as an update or a delete does, with and
     * without a requested join, as with GORM for Hibernate 5.
     */
    @Unroll
    void '#api with #shape, which holds no null, and #route reads #expected'() {
        expect:
        readEntries(api, shape, route) == expected

        where:
        api                   | shape               | route                            || expected
        'detached list'       | 'not inList [open]' | 'no join'                        || ['held-row']
        'detached list'       | 'not inList [open]' | 'a requested join'               || ['held-row']
        'detached list'       | 'not inList [open]' | 'a requested join in a subquery' || ['held-row']
        'detached list'       | 'inList [open]'     | 'no join'                        || ['open-row']
        'createCriteria list' | 'inList [open]'     | 'no join'                        || ['open-row']
        'detached count'      | 'inList [open]'     | 'no join'                        || 1
        'dynamic finder'      | 'inList [open]'     | 'no join'                        || ['open-row']
    }

    /**
     * A list or a count with a {@code null} in the values of {@code inList} reads as the statement of an update or a
     * delete compares, which binds the {@code null}: the comparison with it is unknown, so it matches no row, and a
     * negated list that holds a {@code null} matches no row either. These are the results of GORM for Hibernate 5;
     * Hibernate 7 rejects the {@code null} with a {@code ConfigurationException}.
     */
    @Issue('https://github.com/apache/grails-core/issues/16815')
    @Unroll
    void '#api with #shape, which holds a null, and #route reads #expected'() {
        expect:
        readEntries(api, shape, route) == expected

        where:
        api                   | shape                              | route                            || expected
        'detached list'       | 'inList [open, null]'              | 'no join'                        || ['open-row']
        'detached list'       | 'inList [open, null]'              | 'a requested join'               || ['open-row']
        'detached list'       | 'inList [open, null]'              | 'a requested join in a subquery' || ['open-row']
        'detached list'       | 'inList [null]'                    | 'no join'                        || []
        'detached list'       | 'not inList [open, null]'          | 'no join'                        || []
        'detached list'       | 'not inList [open, null]'          | 'a requested join'               || []
        'detached list'       | 'not inList [open, null]'          | 'a requested join in a subquery' || []
        'detached list'       | 'not inList [held, null]'          | 'no join'                        || []
        'detached list'       | 'not inList [held, null]'          | 'a requested join'               || []
        'detached list'       | 'not inList [held, null]'          | 'a requested join in a subquery' || []
        'detached list'       | 'not inList [null]'                | 'no join'                        || []
        'detached list'       | 'not inList [null]'                | 'a requested join'               || []
        'detached list'       | 'not inList [null]'                | 'a requested join in a subquery' || []
        'detached list'       | 'or { inList [open, null], held }' | 'no join'                        || ['held-row', 'open-row']
        'detached list'       | 'or { inList [open, null], held }' | 'a requested join'               || ['held-row', 'open-row']
        'detached list'       | 'or { inList [open, null], held }' | 'a requested join in a subquery' || ['held-row', 'open-row']
        'createCriteria list' | 'inList [open, null]'              | 'no join'                        || ['open-row']
        'createCriteria list' | 'inList [null]'                    | 'no join'                        || []
        'detached count'      | 'inList [open, null]'              | 'no join'                        || 1
        'detached count'      | 'inList [null]'                    | 'no join'                        || 0
        'dynamic finder'      | 'inList [open, null]'              | 'no join'                        || ['open-row']
        'dynamic finder'      | 'inList [null]'                    | 'no join'                        || []
        'where query'         | 'inList [open, null]'              | 'no join'                        || ['open-row']
    }

    private static DetachedCriteria<RequestedJoinBulkPredicateEntry> listCriteria(String shape) {
        final query = new DetachedCriteria(RequestedJoinBulkPredicateEntry)
        switch (shape) {
            case 'inList [open]':
                return query.build { inList('status', ['open']) }
            case 'inList [open, null]':
                return query.build { inList('status', ['open', null]) }
            case 'inList [null]':
                return query.build { inList('status', [null]) }
            case 'not inList [open]':
                return query.build { not { inList('status', ['open']) } }
            case 'not inList [open, null]':
                return query.build { not { inList('status', ['open', null]) } }
            case 'not inList [held, null]':
                return query.build { not { inList('status', ['held', null]) } }
            case 'not inList [null]':
                return query.build { not { inList('status', [null]) } }
            case 'or { inList [open, null], held }':
                return query.build {
                    or {
                        inList('status', ['open', null])
                        eq('status', 'held')
                    }
                }
            default:
                throw new IllegalArgumentException("Unknown shape: ${shape}")
        }
    }

    private static void restrictToNotEqualToNull(DetachedCriteria<RequestedJoinBulkPredicateEntry> criteria, boolean negated) {
        if (negated) {
            criteria.not { ne('status', null) }
        }
        else {
            criteria.ne('status', null)
        }
    }

    private static void applyRoute(DetachedCriteria<RequestedJoinBulkPredicateEntry> query, String route) {
        if (route == 'a requested join') {
            query.join('tags', JoinType.INNER)
        }
        else if (route == 'a requested join in a subquery') {
            query.inList('id', new DetachedCriteria(RequestedJoinBulkPredicateEntry).property('id').join('tags', JoinType.INNER))
        }
    }

    private static Object readEntries(String api, String shape, String route) {
        final query = listCriteria(shape)
        applyRoute(query, route)
        // the values of the shapes that the createCriteria and dynamic finder rows read
        final List<String> values = ['inList [open]': ['open'], 'inList [open, null]': ['open', null], 'inList [null]': [null]][shape]
        switch (api) {
            case 'detached list':
                return query.list()*.label.sort()
            case 'createCriteria list':
                return RequestedJoinBulkPredicateEntry.createCriteria().list { inList('status', values) }*.label.sort()
            case 'detached count':
                return query.count()
            case 'dynamic finder':
                return RequestedJoinBulkPredicateEntry.findAllByStatusInList(values)*.label.sort()
            case 'where query':
                return RequestedJoinBulkPredicateEntry.findAll { status in ['open', null] }*.label.sort()
            default:
                throw new IllegalArgumentException("Unknown api: ${api}")
        }
    }

    /**
     * The count and the rows of a write of the rows with the given statuses. A delete of a row fails with Hibernate 5:
     * its statement does not delete the tags of the row, which refer to it, so the foreign key of the tags rejects it
     * and no row is deleted. Hibernate 7 deletes the tags first and returns {@code [count: (long) written.size(),
     * rowsByStatus: expectedRows(operation, written)]}.
     */
    private static Map expectedWrite(String operation, List<String> written) {
        operation == 'deleteAll' && written ?
                [count: TAGS_FOREIGN_KEY_FAILURE, rowsByStatus: expectedRows(operation, [])] :
                [count: (long) written.size(), rowsByStatus: expectedRows(operation, written)]
    }

    /**
     * The number of rows that a write changes, or, when the database rejects it, the simple name of the exception and
     * the table of the foreign key that rejects it.
     */
    private static Object written(Closure<Number> write) {
        try {
            return write.call().longValue()
        }
        catch (DataIntegrityViolationException e) {
            return foreignKeyFailure(e)
        }
    }

    /**
     * The simple name of the exception and the table of the foreign key that rejects a write.
     */
    private static String foreignKeyFailure(DataIntegrityViolationException e) {
        final Matcher table = e.message =~ /PUBLIC\.(\w+) FOREIGN KEY/
        "${e.class.simpleName} on ${table.find() ? table.group(1) : e.message}".toString()
    }

    private static Map expectedRows(String operation, List<String> written) {
        final Map labels = ['open': 'open-row', 'held': 'held-row', (null): 'null-row']
        labels.findAll { status, label -> operation == 'updateAll' || !written.contains(status) }.collectEntries { status, label ->
            [(status): [label: written.contains(status) ? 'changed' : label, tags: ['x']]]
        }
    }

    void 'updateAll without a join or subquery preserves nullable ne targets'() {
        given:
        final query = new DetachedCriteria(RequestedJoinBulkPredicateEntry).build {
            ne('status', 'held')
        }

        when:
        final long changed = query.updateAll(label: 'changed')
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final labelsByStatus = RequestedJoinBulkPredicateEntry.list().collectEntries {
            [(it.status): it.label]
        }

        then:
        [count: changed, labelsByStatus: labelsByStatus] == [
                count: 1L,
                labelsByStatus: ['open': 'changed', 'held': 'held-row', (null): 'null-row']
        ]
    }

    /**
     * The call of sbglasius's review 6202157869 on the open, held and null entries of this specification:
     * {@code eq('status', null).deleteAll()} deletes nothing, with and without {@code join('tags', JoinType.INNER)},
     * as with Hibernate 7.
     */
    @Unroll
    void 'deleteAll with eq(status, null) and requestedJoin=#requestedJoin of the open, held and null entries reads #expected'() {
        given:
        Map<String, Long> ids = idsByLabel()
        DetachedCriteria<RequestedJoinBulkPredicateEntry> query = new DetachedCriteria(RequestedJoinBulkPredicateEntry).eq('status', null)
        if (requestedJoin) {
            query = query.join('tags', JoinType.INNER)
        }

        when:
        Map observed = observeWrite('deleteAll', query, ids)

        then:
        observed == expected

        where:
        requestedJoin || expected
        false         || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row']]
        true          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row']]
    }

    /**
     * The queries of codeconsole's comment r4808046481 as matrei's review 6202176135 ran them: {@code ne('status',
     * 'held')} at the top, outside an {@code inList('id', ...)} subquery or inside it, with and without
     * {@code join('tags', JoinType.INNER)}, listed, updated and deleted, on the three tagged entries and again with two
     * more entries without a tag. An update writes the open entries, and the requested inner join leaves out the
     * entries without a tag, as with Hibernate 7. A list does not match the {@code null} entries with Hibernate 5, as
     * the statement of an update compares, where Hibernate 7 matches them; a delete fails on the foreign key of the
     * tags of the open entry and deletes nothing, where Hibernate 7 deletes the open entries.
     */
    @Unroll
    void '#operation with ne(status, held) #placement, requestedJoin=#requestedJoin and #untagged entries without a tag reads #expected'() {
        given:
        addUntaggedEntries(untagged)
        Map<String, Long> ids = idsByLabel()
        DetachedCriteria<RequestedJoinBulkPredicateEntry> query = new DetachedCriteria(RequestedJoinBulkPredicateEntry)
        if (placement == 'at the top') {
            query = query.ne('status', 'held')
            if (requestedJoin) {
                query = query.join('tags', JoinType.INNER)
            }
        }
        else {
            DetachedCriteria<RequestedJoinBulkPredicateEntry> selected = new DetachedCriteria(RequestedJoinBulkPredicateEntry).property('id')
            if (placement == 'inside the subquery') {
                selected = selected.ne('status', 'held')
            }
            else {
                query = query.ne('status', 'held')
            }
            if (requestedJoin) {
                selected = selected.join('tags', JoinType.INNER)
            }
            query = query.inList('id', selected)
        }

        when:
        Map observed = operation == 'list' ? observeList(query) : observeWrite(operation, query, ids)

        then:
        observed == expected

        where:
        operation   | placement              | requestedJoin | untagged || expected
        'list'      | 'at the top'           | false         | 2        || ['failure':null, 'labels':['open-row', 'open-untagged']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'null-untagged', 'open-row', 'open-untagged']]
        'list'      | 'at the top'           | true          | 2        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'list'      | 'outside the subquery' | false         | 2        || ['failure':null, 'labels':['open-row', 'open-untagged']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'null-untagged', 'open-row', 'open-untagged']]
        'list'      | 'outside the subquery' | true          | 2        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'list'      | 'inside the subquery'  | false         | 2        || ['failure':null, 'labels':['open-row', 'open-untagged']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'null-untagged', 'open-row', 'open-untagged']]
        'list'      | 'inside the subquery'  | true          | 2        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'updateAll' | 'at the top'           | false         | 2        || ['failure':null, 'count':2, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'changed', 'null-untagged':'null-untagged']]
        'updateAll' | 'at the top'           | true          | 2        || ['failure':null, 'count':1, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'outside the subquery' | false         | 2        || ['failure':null, 'count':2, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'changed', 'null-untagged':'null-untagged']]
        'updateAll' | 'outside the subquery' | true          | 2        || ['failure':null, 'count':1, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'inside the subquery'  | false         | 2        || ['failure':null, 'count':2, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'changed', 'null-untagged':'null-untagged']]
        'updateAll' | 'inside the subquery'  | true          | 2        || ['failure':null, 'count':1, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'at the top'           | false         | 2        || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'deleted', 'null-untagged':'null-untagged']]
        'deleteAll' | 'at the top'           | true          | 2        || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':1, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'outside the subquery' | false         | 2        || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'deleted', 'null-untagged':'null-untagged']]
        'deleteAll' | 'outside the subquery' | true          | 2        || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':1, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inside the subquery'  | false         | 2        || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'deleted', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inside the subquery'  | true          | 2        || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':1, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'list'      | 'at the top'           | false         | 0        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'list'      | 'at the top'           | true          | 0        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'list'      | 'outside the subquery' | false         | 0        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'list'      | 'outside the subquery' | true          | 0        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'list'      | 'inside the subquery'  | false         | 0        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'list'      | 'inside the subquery'  | true          | 0        || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':null, 'labels':['null-row', 'open-row']]
        'updateAll' | 'at the top'           | true          | 0        || ['failure':null, 'count':1, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row']]
    }

    /**
     * Reads and writes with a {@code null} in {@code eq}, {@code ne}, {@code isNull} and {@code inList}, plain, negated
     * and in a subquery of the identifiers, with and without {@code join('tags', JoinType.INNER)}, of the three tagged
     * entries and two more without a tag, as matrei's review 6202176135 describes its 56 reads and writes. An update
     * writes as with Hibernate 7. A list compares as the statement of an update does with Hibernate 5: a comparison
     * with {@code null} matches nothing, also negated, and the {@code null} of {@code inList} matches nothing, where
     * Hibernate 7 rejects {@code eq} and {@code inList} with a {@code null} ({@code ConfigurationException}) and
     * matches {@code ne(status, null)} as {@code isNotNull}. A delete of a tagged entry fails on the foreign key of the
     * tags and deletes nothing, where Hibernate 7 deletes the entries that the update writes.
     */
    @Unroll
    void '#operation with #comparison #form and #route of the entries, two of them without a tag, reads #expected'() {
        given:
        addUntaggedEntries(2)
        Map<String, Long> ids = idsByLabel()
        DetachedCriteria<RequestedJoinBulkPredicateEntry> query = new DetachedCriteria(RequestedJoinBulkPredicateEntry)
        boolean joined = route == 'a requested join'
        if (form == 'in a subquery') {
            DetachedCriteria<RequestedJoinBulkPredicateEntry> selected = withNullComparison(
                    new DetachedCriteria(RequestedJoinBulkPredicateEntry).property('id'), comparison, false)
            if (joined) {
                selected = selected.join('tags', JoinType.INNER)
            }
            query = query.inList('id', selected)
        }
        else {
            query = withNullComparison(query, comparison, form == 'negated')
            if (joined) {
                query = query.join('tags', JoinType.INNER)
            }
        }

        when:
        Map observed = operation == 'list' ? observeList(query) : observeWrite(operation, query, ids)

        then:
        observed == expected

        where:
        operation   | comparison                 | form            | route              || expected
        'list'      | 'eq(status, null)'         | 'plain'         | 'no join'          || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'eq(status, null)'         | 'plain'         | 'a requested join' || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'eq(status, null)'         | 'negated'       | 'no join'          || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'eq(status, null)'         | 'negated'       | 'a requested join' || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'eq(status, null)'         | 'in a subquery' | 'no join'          || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'eq(status, null)'         | 'in a subquery' | 'a requested join' || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'ne(status, null)'         | 'plain'         | 'no join'          || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':null, 'labels':['held-row', 'open-row', 'open-untagged']]
        'list'      | 'ne(status, null)'         | 'plain'         | 'a requested join' || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':null, 'labels':['held-row', 'open-row']]
        'list'      | 'ne(status, null)'         | 'negated'       | 'no join'          || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':null, 'labels':['null-row', 'null-untagged']]
        'list'      | 'ne(status, null)'         | 'negated'       | 'a requested join' || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':null, 'labels':['null-row']]
        'list'      | 'ne(status, null)'         | 'in a subquery' | 'no join'          || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':null, 'labels':['held-row', 'open-row', 'open-untagged']]
        'list'      | 'ne(status, null)'         | 'in a subquery' | 'a requested join' || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':null, 'labels':['held-row', 'open-row']]
        'list'      | 'isNull(status)'           | 'plain'         | 'no join'          || ['failure':null, 'labels':['null-row', 'null-untagged']]
        'list'      | 'isNull(status)'           | 'plain'         | 'a requested join' || ['failure':null, 'labels':['null-row']]
        'list'      | 'isNull(status)'           | 'negated'       | 'no join'          || ['failure':null, 'labels':['held-row', 'open-row', 'open-untagged']]
        'list'      | 'isNull(status)'           | 'negated'       | 'a requested join' || ['failure':null, 'labels':['held-row', 'open-row']]
        'list'      | 'isNull(status)'           | 'in a subquery' | 'no join'          || ['failure':null, 'labels':['null-row', 'null-untagged']]
        'list'      | 'isNull(status)'           | 'in a subquery' | 'a requested join' || ['failure':null, 'labels':['null-row']]
        'list'      | 'inList(status, [open, null])' | 'plain'         | 'no join'          || ['failure':null, 'labels':['open-row', 'open-untagged']] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'inList(status, [open, null])' | 'plain'         | 'a requested join' || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'inList(status, [open, null])' | 'negated'       | 'no join'          || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'inList(status, [open, null])' | 'negated'       | 'a requested join' || ['failure':null, 'labels':[]] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'inList(status, [open, null])' | 'in a subquery' | 'no join'          || ['failure':null, 'labels':['open-row', 'open-untagged']] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'list'      | 'inList(status, [open, null])' | 'in a subquery' | 'a requested join' || ['failure':null, 'labels':['open-row']] // Hibernate 7: ['failure':'ConfigurationException', 'labels':null]
        'updateAll' | 'eq(status, null)'         | 'plain'         | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'eq(status, null)'         | 'plain'         | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'eq(status, null)'         | 'negated'       | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'eq(status, null)'         | 'negated'       | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'eq(status, null)'         | 'in a subquery' | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'eq(status, null)'         | 'in a subquery' | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'ne(status, null)'         | 'plain'         | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'ne(status, null)'         | 'plain'         | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'ne(status, null)'         | 'negated'       | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'ne(status, null)'         | 'negated'       | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'ne(status, null)'         | 'in a subquery' | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'ne(status, null)'         | 'in a subquery' | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'isNull(status)'           | 'plain'         | 'no join'          || ['failure':null, 'count':2, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'changed', 'open-untagged':'open-untagged', 'null-untagged':'changed']]
        'updateAll' | 'isNull(status)'           | 'plain'         | 'a requested join' || ['failure':null, 'count':1, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'changed', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'isNull(status)'           | 'negated'       | 'no join'          || ['failure':null, 'count':3, 'rows':['open-row':'changed', 'held-row':'changed', 'null-row':'null-row', 'open-untagged':'changed', 'null-untagged':'null-untagged']]
        'updateAll' | 'isNull(status)'           | 'negated'       | 'a requested join' || ['failure':null, 'count':2, 'rows':['open-row':'changed', 'held-row':'changed', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'isNull(status)'           | 'in a subquery' | 'no join'          || ['failure':null, 'count':2, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'changed', 'open-untagged':'open-untagged', 'null-untagged':'changed']]
        'updateAll' | 'isNull(status)'           | 'in a subquery' | 'a requested join' || ['failure':null, 'count':1, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'changed', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'inList(status, [open, null])' | 'plain'         | 'no join'          || ['failure':null, 'count':2, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'changed', 'null-untagged':'null-untagged']]
        'updateAll' | 'inList(status, [open, null])' | 'plain'         | 'a requested join' || ['failure':null, 'count':1, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'inList(status, [open, null])' | 'negated'       | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'inList(status, [open, null])' | 'negated'       | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'updateAll' | 'inList(status, [open, null])' | 'in a subquery' | 'no join'          || ['failure':null, 'count':2, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'changed', 'null-untagged':'null-untagged']]
        'updateAll' | 'inList(status, [open, null])' | 'in a subquery' | 'a requested join' || ['failure':null, 'count':1, 'rows':['open-row':'changed', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'eq(status, null)'         | 'plain'         | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'eq(status, null)'         | 'plain'         | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'eq(status, null)'         | 'negated'       | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'eq(status, null)'         | 'negated'       | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'eq(status, null)'         | 'in a subquery' | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'eq(status, null)'         | 'in a subquery' | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'ne(status, null)'         | 'plain'         | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'ne(status, null)'         | 'plain'         | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'ne(status, null)'         | 'negated'       | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'ne(status, null)'         | 'negated'       | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'ne(status, null)'         | 'in a subquery' | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'ne(status, null)'         | 'in a subquery' | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'isNull(status)'           | 'plain'         | 'no join'          || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'deleted', 'open-untagged':'open-untagged', 'null-untagged':'deleted']]
        'deleteAll' | 'isNull(status)'           | 'plain'         | 'a requested join' || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':1, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'deleted', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'isNull(status)'           | 'negated'       | 'no join'          || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':3, 'rows':['open-row':'deleted', 'held-row':'deleted', 'null-row':'null-row', 'open-untagged':'deleted', 'null-untagged':'null-untagged']]
        'deleteAll' | 'isNull(status)'           | 'negated'       | 'a requested join' || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'deleted', 'held-row':'deleted', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'isNull(status)'           | 'in a subquery' | 'no join'          || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'deleted', 'open-untagged':'open-untagged', 'null-untagged':'deleted']]
        'deleteAll' | 'isNull(status)'           | 'in a subquery' | 'a requested join' || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':1, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'deleted', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inList(status, [open, null])' | 'plain'         | 'no join'          || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'deleted', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inList(status, [open, null])' | 'plain'         | 'a requested join' || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':1, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inList(status, [open, null])' | 'negated'       | 'no join'          || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inList(status, [open, null])' | 'negated'       | 'a requested join' || ['failure':null, 'count':0, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inList(status, [open, null])' | 'in a subquery' | 'no join'          || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':2, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'deleted', 'null-untagged':'null-untagged']]
        'deleteAll' | 'inList(status, [open, null])' | 'in a subquery' | 'a requested join' || ['failure':TAGS_FOREIGN_KEY_FAILURE, 'count':null, 'rows':['open-row':'open-row', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']] // Hibernate 7: ['failure':null, 'count':1, 'rows':['open-row':'deleted', 'held-row':'held-row', 'null-row':'null-row', 'open-untagged':'open-untagged', 'null-untagged':'null-untagged']]
    }

    /**
     * The update of borinquenkid's review 6200827267 through the inner join of a collection of basic values: entries
     * with one, two and three tags (six rows of tags) are each updated once, so the update returns 3, with and without
     * the requested join, as with Hibernate 7.
     */
    @Unroll
    void 'updateAll with requestedJoin=#requestedJoin of entries with one, two and three tags reads #expected'() {
        given:
        RequestedJoinBulkPredicateEntry.findByLabel('held-row').addToTags('y').save(failOnError: true)
        RequestedJoinBulkPredicateEntry.findByLabel('null-row').addToTags('y').addToTags('z').save(failOnError: true, flush: true)
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        Map<String, Long> ids = idsByLabel()
        DetachedCriteria<RequestedJoinBulkPredicateEntry> query = new DetachedCriteria(RequestedJoinBulkPredicateEntry)
        if (requestedJoin) {
            query = query.join('tags', JoinType.INNER)
        }

        when:
        Map observed = observeWrite('updateAll', query, ids)
        observed.tagRows = RequestedJoinBulkPredicateEntry.list().collect { it.tags.size() }.sum()

        then:
        observed == expected

        where:
        requestedJoin || expected
        false         || ['failure':null, 'count':3, 'rows':['open-row':'changed', 'held-row':'changed', 'null-row':'changed'], 'tagRows':6]
        true          || ['failure':null, 'count':3, 'rows':['open-row':'changed', 'held-row':'changed', 'null-row':'changed'], 'tagRows':6]
    }

    private static void addUntaggedEntries(int count) {
        if (count > 0) {
            new RequestedJoinBulkPredicateEntry(label: 'open-untagged', status: 'open').save(failOnError: true)
            new RequestedJoinBulkPredicateEntry(label: 'null-untagged', status: null).save(failOnError: true, flush: true)
            RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        }
    }

    private static Map<String, Long> idsByLabel() {
        RequestedJoinBulkPredicateEntry.list().collectEntries { [(it.label): it.id] } as Map<String, Long>
    }

    private static DetachedCriteria<RequestedJoinBulkPredicateEntry> withNullComparison(
            DetachedCriteria<RequestedJoinBulkPredicateEntry> criteria, String comparison, boolean negated) {
        Closure restriction
        switch (comparison) {
            case 'eq(status, null)':
                restriction = { eq('status', null) }
                break
            case 'ne(status, null)':
                restriction = { ne('status', null) }
                break
            case 'isNull(status)':
                restriction = { isNull('status') }
                break
            case 'inList(status, [open, null])':
                restriction = { inList('status', ['open', null]) }
                break
            default:
                throw new IllegalArgumentException("Unknown comparison: ${comparison}")
        }
        negated ? criteria.not(restriction) : criteria.build(restriction)
    }

    /**
     * The failure, the count and the rows of a write, as the Hibernate 7 specification observes them, except that a
     * failure of the database names the table of the foreign key that rejects the write, as {@link #written} does.
     */
    private static Map observeWrite(String operation, DetachedCriteria<RequestedJoinBulkPredicateEntry> query, Map<String, Long> ids) {
        String failure = null
        Number count = null
        try {
            count = operation == 'updateAll' ? query.updateAll(label: 'changed') : query.deleteAll()
        }
        catch (DataIntegrityViolationException e) {
            failure = foreignKeyFailure(e)
        }
        catch (Exception e) {
            failure = e.class.simpleName
        }
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        Map rows = ids.collectEntries { String label, Long id ->
            RequestedJoinBulkPredicateEntry entry = RequestedJoinBulkPredicateEntry.get(id)
            [(label): entry == null ? 'deleted' : entry.label]
        }
        [failure: failure, count: count == null ? null : count.longValue(), rows: rows]
    }

    private static Map observeList(DetachedCriteria<RequestedJoinBulkPredicateEntry> query) {
        String failure = null
        List<String> labels = null
        try {
            labels = query.list()*.label.sort()
        }
        catch (Exception e) {
            failure = e.class.simpleName
        }
        [failure: failure, labels: labels]
    }
}

@Entity
class RequestedJoinBulkPredicateEntry {
    String label
    String status

    static hasMany = [tags: String]

    static constraints = {
        status nullable: true
    }
}
