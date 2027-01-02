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

package org.apache.grails.data.testing.tck.tests

import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import grails.persistence.Entity
import org.apache.grails.data.testing.tck.domains.TestEntity
import spock.lang.Issue
import spock.lang.Unroll

/**
 * Nothing may follow the operator of a dynamic finder expression. An OrderBy suffix used to be dropped, so the finder
 * ran without the sort on every datastore; it is refused now, and the documented sort and order parameters work.
 */
@Issue('https://github.com/apache/grails-core/issues/14605')
class DynamicFinderTextAfterOperatorSpec extends GrailsDataTckSpec {

    @Override
    void setupSpec() {
        manager.domainClasses.addAll([OperatorNamedItem])
    }

    @Unroll
    void "a dynamic finder with text after its operator is refused: #finder"() {
        when:
        TestEntity."$finder"(*arguments)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('sort and order arguments')

        where:
        finder                                | arguments
        'findAllByAgeGreaterThanOrderByName'  | [0]
        'findAllByAgeInListOrderByName'       | [[30]]
        'findAllByAgeInListOrderByNameDesc'   | [[30]]
        'countByNameLikeFoo'                  | ['a%']
        'findOrCreateByAgeGreaterThanOrderByName' | [0]
        'findOrSaveByAgeInListOrderByName'    | [[30]]
    }

    @Unroll
    void "a dynamic finder that ends with a joining operator is refused: #finder"() {
        given:
        new TestEntity(name: 'Ada', age: 30).save(flush: true, failOnError: true)

        when:
        TestEntity."$finder"(*arguments)

        then: 'it does not run as if the operator were not there'
        IllegalArgumentException e = thrown()
        e.message.contains('operator')

        where:
        finder                          | arguments
        'findAllByNameAndAgeInListAnd'  | ['Ada', [30]]
        'findAllByNameAndAgeAnd'        | ['Ada', 30]
        'findAllByNameOrAgeOr'          | ['Ada', 30]
        'countByNameAndAgeInListAnd'    | ['Ada', [30]]
        'findAllByNameAndAgeOr'         | ['Ada', 30]
        'findAllByNameOrAgeAnd'         | ['Ada', 30]
        'findAllByNameOrAndAge'         | ['Ada', 30]
        'countByNameAndAgeOr'           | ['Ada', 30]
    }

    @Unroll
    void "a dynamic finder that joins with one operator and has the other inside an expression is refused: #finder"() {
        when:
        TestEntity."$finder"(*arguments)

        then: 'the text between is not a property, so the finder does not search a property of that name'
        IllegalArgumentException e = thrown()
        e.message.contains('A finder takes one operator')

        where:
        finder                         | arguments
        'findAllByNameAndAgeOrName'    | ['Ada', 30]
        'findAllByNameOrAgeAndName'    | ['Ada', 30]
        'countByNameAndAgeOrName'      | ['Ada', 30]
    }

    @Unroll
    void "text after Equal, or after a property with no operator, is not refused: #finder"() {
        when:
        Exception thrown = null
        try {
            TestEntity."$finder"(*arguments)
        }
        catch (Exception e) {
            thrown = e
        }

        then: 'the text stays part of the property name, so the finder is not refused for trailing text; a datastore that does not know that property may still refuse it for that reason'
        !(thrown instanceof IllegalArgumentException && thrown.message.contains('sort and order arguments'))

        where:
        finder                         | arguments
        'findAllByNameEqualOrderByAge' | ['Ada']
        'findAllByNameOrderByAge'      | ['Ada']
        'countByNameEqualOrderByAge'   | ['Ada']
    }

    void "a final property of two characters after the other operator is detected as a mixed operator"() {
        when:
        TestEntity.findAllByNameAndAgeOrYy('Ada', 30)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('A finder takes one operator')
    }

    void "a property whose name holds an operator keeps its finders"() {
        given:
        new OperatorNamedItem(nameOrTitle: 'x', bitwiseOr: 3).save(flush: true, failOnError: true)

        expect:
        OperatorNamedItem.findAllByNameOrTitleAndNameOrTitle('x', 'x').size() == 1
        OperatorNamedItem.findAllByNameOrTitleAndBitwiseOr('x', 3).size() == 1
        OperatorNamedItem.countByBitwiseOr(3) == 1
    }

    void "the sort and order parameters sort a dynamic finder"() {
        given:
        new TestEntity(name: 'cat').save(failOnError: true)
        new TestEntity(name: 'ann').save(failOnError: true)
        new TestEntity(name: 'bob').save(flush: true, failOnError: true)

        expect:
        TestEntity.findAllByAgeInList([30], [sort: 'name'])*.name == ['ann', 'bob', 'cat']
        TestEntity.findAllByAgeInList([30], [sort: 'name', order: 'desc'])*.name == ['cat', 'bob', 'ann']
    }

    void "findOrCreateBy with a comparison that finds no match cannot create an instance"() {
        when:
        TestEntity.findOrCreateByAgeInList([99])

        then:
        thrown(MissingMethodException)
    }

    void "text after Equal is part of the property name, so it never finds the row of the property before it"() {
        given:
        new TestEntity(name: 'Ada').save(flush: true, failOnError: true)

        when:
        Object found = null
        Exception refused = null
        try {
            found = TestEntity.findByNameEqualIgnoreCasex('Ada')
        }
        catch (Exception e) {
            refused = e
        }

        then: 'Equal is the operator a finder has without writing it, so the text is read as the name of a property: a datastore that refuses an unknown field names it, one that allows it finds nothing'
        found == null
        refused == null || refused.message?.contains('nameEqualIgnoreCasex')
    }

    void "a property that ends with the joining operator cannot be the last expression of a finder joined by it"() {
        given:
        new OperatorNamedItem(nameOrTitle: 'x', bitwiseOr: 3).save(flush: true, failOnError: true)

        when:
        OperatorNamedItem.findAllByNameOrTitleOrBitwiseOr('x', 'x', 3)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('ends with the [Or] operator')

        expect: 'joined by the other operator the property is found'
        OperatorNamedItem.findAllByNameOrTitleAndBitwiseOr('x', 3).size() == 1
    }

    void "a property whose name holds an operator word is read as that operator and the text after it, so the finder is refused"() {
        given:
        new OperatorNamedItem(nameOrTitle: 'x', starLikeCount: 1).save(flush: true, failOnError: true)

        when:
        OperatorNamedItem.findAllByStarLikeCount(1)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('Unexpected text [Count] after the [Like] operator')

        expect: 'a where query or findAllWhere reaches the property'
        OperatorNamedItem.findAllWhere(starLikeCount: 1).size() == 1
        OperatorNamedItem.where { starLikeCount == 1 }.count() == 1
    }

    void "moving the sort into the arguments works for a comparison, Between and Like, and countBy ignores it"() {
        given:
        new TestEntity(name: 'Bob', age: 40).save(flush: true, failOnError: true)
        new TestEntity(name: 'Ada', age: 30).save(flush: true, failOnError: true)

        expect:
        TestEntity.findAllByAgeGreaterThan(0, [sort: 'name'])*.name == ['Ada', 'Bob']
        TestEntity.findAllByAgeBetween(20, 50, [sort: 'name', order: 'desc'])*.name == ['Bob', 'Ada']
        TestEntity.findAllByNameLike('%', [sort: 'name'])*.name == ['Ada', 'Bob']
        TestEntity.countByAgeGreaterThan(0, [sort: 'name']) == 2
    }

    void "InRange accepts query options for single and compound expressions"() {
        given:
        new TestEntity(name: 'Bob', age: 25).save(failOnError: true)
        new TestEntity(name: 'Ada', age: 30).save(failOnError: true)
        new TestEntity(name: 'Cara', age: 31).save(flush: true, failOnError: true)

        expect: 'the range has the same inclusive bounds as Between and applies sorting'
        TestEntity.findAllByAgeInRange(18..30, [sort: 'name'])*.name == ['Ada', 'Bob']
        TestEntity.findAllByAgeInRange(18..30, [sort: 'name', max: 1])*.name == ['Ada']
        TestEntity.findAllByAgeBetween(18, 30, [sort: 'name'])*.name == ['Ada', 'Bob']

        and: 'a compound finder continues to separate its trailing query options'
        TestEntity.findAllByAgeInRangeAndName(18..30, 'Bob', [sort: 'name'])*.name == ['Bob']

        when: 'a positional argument precedes the options map'
        TestEntity.findAllByAgeInRange(18..30, 99, [max: 1])

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('exactly 1 argument')
    }
}

@Entity
class OperatorNamedItem {

    String nameOrTitle
    Integer bitwiseOr
    Integer starLikeCount

    static constraints = {
        nameOrTitle nullable: true
        bitwiseOr nullable: true
        starLikeCount nullable: true
    }
}
