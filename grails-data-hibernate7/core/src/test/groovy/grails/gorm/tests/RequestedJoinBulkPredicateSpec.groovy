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

import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

/**
 * An update and a delete that go by identifiers compare as their statement does: every row has a tag, so the
 * requested inner join leaves none out, and a property that is not equal to a value does not match a null.
 */
class RequestedJoinBulkPredicateSpec extends HibernateGormDatastoreSpec {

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
        final long changed = query.deleteAll()
        RequestedJoinBulkPredicateEntry.withSession { it.clear() }
        final remainingLabels = RequestedJoinBulkPredicateEntry.list(sort: 'label')*.label

        then:
        [count: changed, remainingLabels: remainingLabels] == [
                count: 1L, remainingLabels: ['held-row', 'null-row']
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
