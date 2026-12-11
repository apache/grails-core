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
package org.grails.datastore.gorm.query.criteria

import java.util.concurrent.atomic.AtomicInteger

import jakarta.persistence.criteria.JoinType
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import org.grails.datastore.mapping.query.Query

/**
 * The deferred query of {@code buildLazy} runs once, on the criteria itself, the first time the criteria is read,
 * changed or derived from, whichever way that happens. The criteria is a builder with many ways in, so each one is
 * listed here: a way in that is missing from the list is one that can run the query late, or twice.
 */
class DetachedCriteriaDeferredQuerySpec extends Specification {

    private AtomicInteger runs = new AtomicInteger()

    private DetachedCriteria lazyCriteria() {
        runs = new AtomicInteger()
        // the closure resolves names on the criteria first, so it counts through a local it captures
        AtomicInteger counter = runs
        new DetachedCriteria(TestEntity).buildLazy {
            counter.incrementAndGet()
            add(new Query.Equals('name', 'A'))
            order('first')
            projectionList.property('first')
        }
    }

    @Unroll
    void 'changing the criteria with #way does not run the deferred query, which runs on the first add'() {
        given:
        def lazy = lazyCriteria()

        when:
        change.call(lazy)

        then: 'the change is made on the criteria as it is, and the deferred query is still pending'
        lazy.@lazyQuery != null
        runs.get() == 0
        lazy.@criteria.isEmpty()

        when: 'the first add runs the deferred query, once, and what it added joins what is there'
        lazy.add(new Query.Equals('id', 1L))

        then:
        lazy.@lazyQuery == null
        runs.get() == 1
        lazy.@criteria*.property == ['name', 'id']
        lazy.@orders*.property == orders

        where:
        way                      | change                              || orders
        'setAlias'               | { it.setAlias('x') }                || ['first']
        'order(String)'          | { it.order('second') }              || ['second', 'first']
        'order(String, String)'  | { it.order('second', 'desc') }      || ['second', 'first']
        'order(Order)'           | { it.order(new Query.Order('second')) } || ['second', 'first']
        'join(String)'           | { it.join('x') }                    || ['first']
        'join(String, JoinType)' | { it.join('x', JoinType.LEFT) }     || ['first']
        'select(String)'         | { it.select('x') }                  || ['first']
    }

    @Unroll
    void 'adding the projection #way does not run the deferred query, which runs on the first add'() {
        given:
        def lazy = lazyCriteria()

        when:
        change.call(lazy.projectionList)

        then:
        lazy.@lazyQuery != null
        runs.get() == 0
        lazy.@projections.size() == 1

        when:
        lazy.add(new Query.Equals('id', 1L))

        then: 'the query ran once and its projection joined the one that was there'
        lazy.@lazyQuery == null
        runs.get() == 1
        lazy.@projections.size() == 2

        where:
        way                | change
        'avg'              | { it.avg('id') }
        'max'              | { it.max('id') }
        'min'              | { it.min('id') }
        'sum'              | { it.sum('id') }
        'property'         | { it.property('second') }
        'rowCount'         | { it.rowCount() }
        'distinct'         | { it.distinct() }
        'distinct(String)' | { it.distinct('id') }
        'countDistinct'    | { it.countDistinct('id') }
        'groupProperty'    | { it.groupProperty('id') }
        'count'            | { it.count() }
        'id'               | { it.id() }
    }

    @Unroll
    void 'reading #way does not run the deferred query'() {
        given:
        def lazy = lazyCriteria()

        when:
        def value = read.call(lazy)

        then: 'a reader sees the criteria as it is before the first add, and the query is still pending'
        lazy.@lazyQuery != null
        runs.get() == 0
        check.call(value)

        where:
        way                  | read                     | check
        'getCriteria'        | { it.criteria }          | { it.isEmpty() }
        'getOrders'          | { it.orders }            | { it.isEmpty() }
        'getProjections'     | { it.projections }       | { it.isEmpty() }
        'getAlias'           | { it.alias }             | { it == null }
        'getFetchStrategies' | { it.fetchStrategies }   | { it.isEmpty() }
        'getJoinTypes'       | { it.joinTypes }         | { it.isEmpty() }
    }

    @Unroll
    void 'deriving a criteria with #way does not run the deferred query: the copy carries it and runs it on its own first add'() {
        given:
        def lazy = lazyCriteria()

        when:
        def derived = derive.call(lazy)

        then: 'the query did not run, and the derived criteria carries it'
        runs.get() == 0
        lazy.@lazyQuery != null
        derived.@lazyQuery.is(lazy.@lazyQuery)
        !derived.is(lazy)

        when: 'the first add of each runs the query on that criteria, once'
        derived.add(new Query.Equals('id', 1L))
        lazy.add(new Query.Equals('id', 1L))

        then:
        runs.get() == 2
        derived.@criteria*.property == ['name', 'id']
        lazy.@criteria*.property == ['name', 'id']

        where:
        way              | derive
        'clone'          | { it.clone() }
        'max'            | { it.max(5) }
        'offset'         | { it.offset(2) }
        'withConnection' | { it.withConnection('secondary') }
    }

    void 'materializeLazyCriteria runs the deferred query once on the criteria and returns a copy of the result'() {
        given:
        def lazy = lazyCriteria()

        when:
        def copy = lazy.materializeLazyCriteria()

        then:
        runs.get() == 1
        lazy.@lazyQuery == null
        copy.@lazyQuery == null
        !copy.is(lazy)
        copy.@criteria*.property == ['name']
        lazy.@criteria*.property == ['name']

        when: 'a translator adds to the copy'
        copy.add(new Query.Equals('id', 1L))

        then: 'the criteria it was given is not changed'
        lazy.@criteria*.property == ['name']
        lazy.materializeLazyCriteria().@criteria*.property == ['name']
        runs.get() == 1
    }

    void 'a second deferred query replaces a first one that has not run'() {
        given:
        def first = lazyCriteria()

        when:
        def second = first.buildLazy {
            add(new Query.Equals('id', 1L))
        }

        then: 'the first query never runs for the second criteria'
        runs.get() == 0
        second.materializeLazyCriteria().@criteria*.property == ['id']
        runs.get() == 0
    }

    void 'a criteria derived before the first run reads the value when it first runs, and one derived after keeps what the first run read'() {
        given:
        def wanted = [name: 'A']
        def lazy = new DetachedCriteria(TestEntity).buildLazy {
            add(new Query.Equals('name', wanted.name))
        }
        def before = lazy.max(1)

        when: 'the value changes before anything has run'
        wanted.name = 'B'
        before.add(new Query.Equals('version', 0L))

        then: 'the derived criteria ran the query when it was first used, and read the new value'
        before.@criteria*.value == ['B', 0L]

        when: 'the original runs, and the value changes again'
        lazy.materializeLazyCriteria()
        wanted.name = 'C'
        def after = lazy.max(2)
        after.add(new Query.Equals('version', 1L))

        then: 'a criteria derived after the first run carries what that run read'
        after.@criteria*.value == ['B', 1L]
    }

    void 'a query that reads a value that changes keeps what it read the first time'() {
        given:
        def wanted = [name: 'A']
        def lazy = new DetachedCriteria(TestEntity).buildLazy {
            add(new Query.Equals('name', wanted.name))
        }
        lazy.materializeLazyCriteria()

        when:
        wanted.name = 'B'
        def derived = lazy.max(10)
        derived.add(new Query.NotEquals('name', 'Z'))

        then:
        derived.@criteria*.value == ['A', 'Z']
        lazy.materializeLazyCriteria().@criteria*.value == ['A']
    }

    @Unroll
    void 'a deferred query that derives a criteria with #way while it runs does not run again'() {
        given:
        AtomicInteger counter = new AtomicInteger()
        def lazy = new DetachedCriteria(TestEntity).buildLazy {
            counter.incrementAndGet()
            add(new Query.Equals('name', 'A'))
            step.call(delegate)
        }

        when:
        def read = lazy.materializeLazyCriteria()

        then: 'the query ran once, and the copy it read holds what the query added and no pending query'
        noExceptionThrown()
        counter.get() == 1
        read.@criteria*.property.contains('name')
        read.@lazyQuery == null
        lazy.@lazyQuery == null

        where:
        way             | step
        'sort'          | { it.sort('name') }
        'max'           | { it.max(5) }
        'where'         | { it.where { } }
        'build'         | { it.build { } }
        'a second lazy' | { it.buildLazy { } }
    }
}
