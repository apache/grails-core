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
 * count or as that failure ({@code written}). The feature that the Hibernate 7 specification marks pending for issue
 * 16815 runs as an ordinary feature here, and Hibernate 5 reads the values that it expects.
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
            final Matcher table = e.message =~ /PUBLIC\.(\w+) FOREIGN KEY/
            return "${e.class.simpleName} on ${table.find() ? table.group(1) : e.message}".toString()
        }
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
