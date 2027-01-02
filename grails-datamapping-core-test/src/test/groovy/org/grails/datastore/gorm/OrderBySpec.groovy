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
package org.grails.datastore.gorm

import grails.gorm.DetachedCriteria

import org.apache.grails.data.testing.tck.domains.Book
import org.apache.grails.data.testing.tck.domains.ChildEntity
import org.apache.grails.data.testing.tck.domains.TestEntity
import org.apache.grails.data.simple.core.GrailsDataCoreTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/**
 * @author Daniel Wiell
 */
class OrderBySpec extends GrailsDataTckSpec<GrailsDataCoreTckManager> {
    def setup() {
        def age = 40
        ["Bob", "Fred", "Barney", "Frank", "Joe", "Ernie"].each {
            new TestEntity(name: it, age: age++, child: new ChildEntity(name: "$it Child")).save()
        }
    }

    def 'Test order by property name with dynamic finder returning first result'() {
        when:
        def result = TestEntity.findByAgeGreaterThanEquals(40, [sort: "age", order: 'desc'])

        then:
        45 == result.age
    }

    def 'Test order by property name with dynamic finder using max'() {
        when:
        def results = TestEntity.findAllByAgeGreaterThanEquals(40, [sort: "age", order: 'desc', max: 1])

        then:
        45 == results[0].age
    }

    def 'Test dynamic finder with max zero returns no results'() {
        given:
        ["ann", "bob", "cat"].each {
            new TestEntity(name: it, age: 30, child: new ChildEntity(name: "$it Child")).save()
        }

        expect:
        TestEntity.findAllByAge(30, [sort: "name", offset: 1, max: 0]).empty
    }

    def 'Test max zero preserves count projection results'() {
        expect:
        new DetachedCriteria<>(TestEntity).count(max: 0) == 6
        TestEntity.countByAgeGreaterThanEquals(40, [max: 0]) == 6
    }

    def 'Test max zero preserves the scalar #aggregate projection'() {
        when:
        def result = TestEntity.createCriteria().get {
            maxResults(0)
            projections { "$aggregate"('age') }
        }

        then:
        result == expected

        where:
        aggregate       | expected
        'sum'           | 255
        'max'           | 45
        'min'           | 40
        'avg'           | 42.5
        'countDistinct' | 6
    }

    def 'Test max zero hides an existing match from single-entity finders'() {
        expect:
        TestEntity.findByName('Bob', [max: 0]) == null
        TestEntity.createCriteria().get { eq('name', 'Bob'); maxResults(0) } == null
        TestEntity.where { name == 'Bob' }.find(max: 0) == null

        when:
        def created = TestEntity.findOrCreateByName('Bob', [max: 0])

        then:
        created.name == 'Bob'
        created.id == null
    }

    def 'Test max zero returns no projected count rows'() {
        expect:
        new DetachedCriteria<>(TestEntity).projections { count() }.list(max: 0).empty
    }

    def 'Test max zero preserves an aggregate tuple for get but not list'() {
        given:
        def query = {
            maxResults(0)
            projections {
                min('age')
                max('age')
            }
        }

        expect:
        TestEntity.createCriteria().get(query) == [40, 45]
        TestEntity.createCriteria().list(query) == []
    }

    def 'Test max zero makes findOrSaveBy persist another match'() {
        given:
        def original = new Book(author: 'A', title: 'T').save(flush: true)

        when:
        def saved = Book.findOrSaveByAuthorAndTitle('A', 'T', [max: 0])
        manager.session.flush()

        then:
        saved.id != original.id
        Book.withNewSession { Book.countByAuthorAndTitle('A', 'T') } == 2
    }

    def 'Test max zero leaves matching rows unchanged in bulk writes'() {
        when:
        def updated = TestEntity.where { age < 43 }.max(0).updateAll(age: 46)
        def deleted = TestEntity.where { age == 45 }.max(0).deleteAll()
        manager.session.flush()

        then:
        updated == 0
        deleted == 0
        TestEntity.withNewSession { TestEntity.list(sort: 'age')*.age } == [40, 41, 42, 43, 44, 45]
    }

    def 'Test order by with list() method using max'() {
        when:
        def results = TestEntity.list(sort: "age", order: 'desc', max: 1)

        then:
        45 == results[0].age
    }

    def 'Test order by with criteria using maxResults'() {
        when:
        def results = TestEntity.withCriteria {
            order 'age', 'desc'
            maxResults 1
        }

        then:
        45 == results[0].age
    }

    def 'Test multi-field sort ascending with a Map passed to list()'() {
        given: 'additional people sharing an age so the secondary sort field is observable'
        new TestEntity(name: "Amy", age: 40, child: new ChildEntity(name: "Amy Child")).save()
        new TestEntity(name: "Zoe", age: 40, child: new ChildEntity(name: "Zoe Child")).save()

        when: 'sorting by age ascending and then name ascending'
        def results = TestEntity.list(sort: [age: 'asc', name: 'asc'])

        then: 'entries with the same age are ordered by name ascending'
        results*.name == ["Amy", "Bob", "Zoe", "Fred", "Barney", "Frank", "Joe", "Ernie"]
    }

    def 'Test multi-field sort with mixed directions in a Map passed to list()'() {
        given: 'additional people sharing an age so the secondary sort field is observable'
        new TestEntity(name: "Amy", age: 40, child: new ChildEntity(name: "Amy Child")).save()
        new TestEntity(name: "Zoe", age: 40, child: new ChildEntity(name: "Zoe Child")).save()

        when: 'sorting by age ascending and then name descending'
        def results = TestEntity.list(sort: [age: 'asc', name: 'desc'])

        then: 'entries with the same age are ordered by name descending'
        results*.name == ["Zoe", "Bob", "Amy", "Fred", "Barney", "Frank", "Joe", "Ernie"]
    }

    def 'Test multi-field sort with a Map passed to a dynamic finder'() {
        given: 'additional people sharing an age so the secondary sort field is observable'
        new TestEntity(name: "Amy", age: 40, child: new ChildEntity(name: "Amy Child")).save()
        new TestEntity(name: "Zoe", age: 40, child: new ChildEntity(name: "Zoe Child")).save()

        when: 'sorting by age ascending and then name descending via a dynamic finder'
        def results = TestEntity.findAllByAgeGreaterThanEquals(40, [sort: [age: 'asc', name: 'desc']])

        then: 'the multi-field Map sort is applied to the dynamic finder results'
        results*.name == ["Zoe", "Bob", "Amy", "Fred", "Barney", "Frank", "Joe", "Ernie"]
    }
}
