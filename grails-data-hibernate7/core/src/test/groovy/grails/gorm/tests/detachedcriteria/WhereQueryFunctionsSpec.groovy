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
package grails.gorm.tests.detachedcriteria

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec
import jakarta.persistence.criteria.JoinType
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.query.Query
import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.grails.datastore.mapping.query.criteria.FunctionCallingCriterion
import spock.lang.Unroll

class WhereQueryFunctionsSpec extends HibernateGormDatastoreSpec {

    def setupSpec() {
        manager.registerDomainClasses(WhereQueryFunctionEntity, WhereQueryFunctionOwner, WhereQueryFunctionPet,
                WhereQueryTaggedEntity)
    }

    private void seedEntities() {
        new WhereQueryFunctionEntity(name: 'a', label: 'Alpha', amount: 1, created: date(2011, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'b', label: 'Beta', amount: 2, created: date(2012, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'c', label: null, amount: 3, created: date(2013, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'd', label: 'Delta', amount: null, created: null).save(flush: true)
    }

    private static DetachedCriteria<WhereQueryFunctionEntity> criteriaOf(Query.Criterion criterion) {
        DetachedCriteria<WhereQueryFunctionEntity> criteria = new DetachedCriteria<>(WhereQueryFunctionEntity)
        criteria.add(criterion)
        criteria
    }

    private static DetachedCriteria<WhereQueryFunctionEntity> lengthIn(List values) {
        criteriaOf(new FunctionCallingCriterion('length', new Query.In('name', values)))
    }

    private static Date date(int year, int month, int day) {
        new GregorianCalendar(year, month - 1, day).time
    }

    void "the documented case-insensitive and upper/lower functions execute"() {
        given:
        seedEntities()

        when:
        def upperMatches = WhereQueryFunctionEntity.where { upper(name) == 'A' }.list()*.name
        def lowerMatches = WhereQueryFunctionEntity.where { lower(name) == 'a' }.list()*.name
        def upperLike = WhereQueryFunctionEntity.where { upper(name) ==~ 'A%' }.list()*.name
        def upperIn = WhereQueryFunctionEntity.where { upper(name) in ['A', 'B'] }.list()*.name.sort()

        then:
        upperMatches == ['a']
        lowerMatches == ['a']
        upperLike == ['a']
        upperIn == ['a', 'b']
    }

    void "the documented date functions execute"() {
        given:
        seedEntities()

        when:
        def bornIn2011 = WhereQueryFunctionEntity.where { year(created) == 2011 }.list()*.name
        def bornAfter2011 = WhereQueryFunctionEntity.where { year(created) > 2011 }.list()*.name.sort()
        def bornFrom2012 = WhereQueryFunctionEntity.where { year(created) >= 2012 }.list()*.name.sort()
        def bornBefore2013 = WhereQueryFunctionEntity.where { year(created) < 2013 }.list()*.name.sort()
        def bornUpTo2012 = WhereQueryFunctionEntity.where { year(created) <= 2012 }.list()*.name.sort()

        then:
        bornIn2011 == ['a']
        bornAfter2011 == ['b', 'c']
        bornFrom2012 == ['b', 'c']
        bornBefore2013 == ['a', 'b']
        bornUpTo2012 == ['a', 'b']
    }

    void "the documented string functions execute"() {
        given:
        seedEntities()

        when:
        def trimmed = WhereQueryFunctionEntity.where { trim(name) == 'a' }.list()*.name
        def oneCharacter = WhereQueryFunctionEntity.where { length(name) == 1 }.list()*.name.sort()
        def ilikeLabel = WhereQueryFunctionEntity.where { upper(label) =~ 'alp%' }.list()*.name
        def convertedIntCriteria = new DetachedCriteria<>(WhereQueryFunctionEntity)
        convertedIntCriteria.add(new FunctionCallingCriterion('year', new Query.Equals('created', '2011')))
        def convertedInt = convertedIntCriteria.list()*.name

        then:
        trimmed == ['a']
        oneCharacter == ['a', 'b', 'c', 'd']
        ilikeLabel == ['a']
        convertedInt == ['a']
    }

    void "function comparisons handle null operands, and a function that is not equal to a value leaves out null rows, as SQL does"() {
        given:
        seedEntities()

        when:
        def nullLabel = WhereQueryFunctionEntity.where { upper(label) == null }.list()*.name
        def nonNullLabel = WhereQueryFunctionEntity.where { upper(label) != null }.list()*.name.sort()
        def notAlpha = WhereQueryFunctionEntity.where { upper(label) != 'ALPHA' }.list()*.name.sort()

        then:
        nullLabel == ['c']
        nonNullLabel == ['a', 'b', 'd']
        notAlpha == ['b', 'd']
    }

    void "function IN criterion supports projected DetachedCriteria subquery"() {
        given:
        seedEntities()
        DetachedCriteria<WhereQueryFunctionEntity> sub = new DetachedCriteria<>(WhereQueryFunctionEntity).build {
            projections {
                property('name')
            }
            le('amount', 2)
        }
        DetachedCriteria<WhereQueryFunctionEntity> query = new DetachedCriteria<>(WhereQueryFunctionEntity)
        query.add(new FunctionCallingCriterion('lower', new Query.In('name', sub)))

        when:
        def matches = query.list()*.name.sort()

        then:
        matches == ['a', 'b']
    }

    void "a function over in drops the null values, matches nothing for a list of nulls or an empty list, and compares a numeric function with the converted values"() {
        given:
        seedEntities()

        when:
        def mixedNullString = WhereQueryFunctionEntity.where { upper(name) in ['A', null, 'C'] }.list()*.name.sort()
        def allNullString = WhereQueryFunctionEntity.where { upper(name) in [null] }.list()
        def emptyString = WhereQueryFunctionEntity.where { upper(name) in [] }.list()
        def mixedNullNumeric = WhereQueryFunctionEntity.where { year(created) in ['2011', null, 2013] }.list()*.name.sort()
        def allNullNumeric = WhereQueryFunctionEntity.where { year(created) in [null] }.list()
        def emptyNumeric = WhereQueryFunctionEntity.where { year(created) in [] }.list()

        then:
        mixedNullString == ['a', 'c']
        allNullString.isEmpty()
        emptyString.isEmpty()
        mixedNullNumeric == ['a', 'c']
        allNullNumeric.isEmpty()
        emptyNumeric.isEmpty()
    }

    void "a negated function over an empty list matches every row, one whose function result is null included, in a list and in a write"() {
        given:
        seedEntities()

        when:
        int all = WhereQueryFunctionEntity.count()
        def listed = WhereQueryFunctionEntity.where { !(upper(label) in []) }.list()*.name.sort()
        int written = WhereQueryFunctionEntity.where { !(upper(label) in []) }.updateAll(amount: 9)

        then: 'the row c has no label, and it is a row of both'
        all == 4
        listed == ['a', 'b', 'c', 'd']
        written == all
    }

    void "bulk updateAll writes the rows that a function over in and over ilike matches"() {
        given:
        seedEntities()

        when:
        int updatedIn = WhereQueryFunctionEntity.where { upper(name) in ['A', 'B'] }.updateAll(amount: 10)
        int updatedIlike = WhereQueryFunctionEntity.where { upper(label) =~ 'del%' }.updateAll(amount: 20)
        session.clear()

        then:
        updatedIn == 2
        updatedIlike == 1
        WhereQueryFunctionEntity.findByName('a').amount == 10
        WhereQueryFunctionEntity.findByName('b').amount == 10
        WhereQueryFunctionEntity.findByName('d').amount == 20
    }

    void "deleteAll with a function deletes the rows the function matches"() {
        given:
        seedEntities()

        when:
        int deleted = WhereQueryFunctionEntity.where { upper(name) == 'A' }.deleteAll()
        session.clear()

        then:
        deleted == 1
        WhereQueryFunctionEntity.list()*.name.sort() == ['b', 'c', 'd']
    }

    void "an empty list in a function comparison matches nothing, and its negation matches every row, in a read and in a bulk statement"() {
        given:
        seedEntities()
        DetachedCriteria<WhereQueryFunctionEntity> empty = lengthIn([])
        DetachedCriteria<WhereQueryFunctionEntity> notEmpty = criteriaOf(new Query.Negation().add(new FunctionCallingCriterion('length', new Query.In('name', []))))

        expect: 'a read'
        empty.list().isEmpty()
        notEmpty.list().size() == 4

        and: 'a bulk write changes nothing for the list and every row for its negation'
        empty.updateAll(label: 'x') == 0
        empty.deleteAll() == 0
        WhereQueryFunctionEntity.count() == 4
        notEmpty.updateAll(label: 'all') == 4
    }

    void "a function in over a subquery works in a bulk statement"() {
        given:
        seedEntities()
        DetachedCriteria<WhereQueryFunctionEntity> sub = new DetachedCriteria<>(WhereQueryFunctionEntity).build {
            projections { property('name') }
            le('amount', 2)
        }

        when:
        int updated = criteriaOf(new FunctionCallingCriterion('lower', new Query.In('name', sub))).updateAll(amount: 50)
        int deleted = criteriaOf(new FunctionCallingCriterion('upper', new Query.In('name', sub))).deleteAll()
        session.clear()

        then: 'the subquery is evaluated by the database, and the rows it selected are the ones written'
        updated == 2
        deleted == 0
        WhereQueryFunctionEntity.findByName('a').amount == 50
        WhereQueryFunctionEntity.findByName('b').amount == 50
        WhereQueryFunctionEntity.findByName('c').amount == 3
    }

    void "a criterion after a subquery in a bulk statement gets its own parameter"() {
        given:
        seedEntities()
        DetachedCriteria<WhereQueryFunctionEntity> sub = new DetachedCriteria<>(WhereQueryFunctionEntity).build {
            projections { property('name') }
            le('amount', 2)
        }

        when: 'inList then a restriction'
        int inListUpdated = new DetachedCriteria<>(WhereQueryFunctionEntity).build { inList('name', sub); eq('amount', 1) }.updateAll(label: 'in')
        session.clear()

        then:
        inListUpdated == 1
        WhereQueryFunctionEntity.findAllByLabel('in')*.name == ['a']

        when: 'notIn then a restriction'
        int notInUpdated = new DetachedCriteria<>(WhereQueryFunctionEntity).build { notIn('name', sub); eq('amount', 3) }.updateAll(label: 'notin')
        session.clear()

        then:
        notInUpdated == 1
        WhereQueryFunctionEntity.findAllByLabel('notin')*.name == ['c']

        when: 'inList then a not-equal restriction'
        int neUpdated = new DetachedCriteria<>(WhereQueryFunctionEntity).build { inList('name', sub); ne('amount', 1) }.updateAll(label: 'ne')
        session.clear()

        then:
        neUpdated == 1
        WhereQueryFunctionEntity.findAllByLabel('ne')*.name == ['b']
    }

    void "an ordered comparison of a function with a one-row subquery runs: #criterion.simpleName"() {
        given:
        seedEntities()
        new WhereQueryFunctionEntity(name: 'g', label: 'Gamma', amount: 5, created: date(2014, 1, 1)).save(flush: true)
        DetachedCriteria<WhereQueryFunctionEntity> largestAmount = new DetachedCriteria<>(WhereQueryFunctionEntity).build {
            projections { max('amount') }
        }

        when: 'the largest amount is 5, and the label lengths are 5, 4, 5 and 5'
        def names = criteriaOf(new FunctionCallingCriterion('length', criterion.newInstance('label', largestAmount))).list()*.name.sort()

        then: 'the row without a label is not compared, as in SQL'
        names == expected

        where:
        criterion                 || expected
        Query.GreaterThan         || []
        Query.GreaterThanEquals   || ['a', 'd', 'g']
        Query.LessThan            || ['b']
        Query.LessThanEquals      || ['a', 'b', 'd', 'g']
    }

    void "a fractional number compared with a function keeps its precision"() {
        given:
        new WhereQueryFunctionEntity(name: 'abc', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcd', amount: 1, created: date(2014, 1, 1)).save(flush: true)

        when:
        def above = WhereQueryFunctionEntity.where { length(name) > 3.5 }.list()*.name
        def atLeast = WhereQueryFunctionEntity.where { length(name) >= 3.5 }.list()*.name
        def below = WhereQueryFunctionEntity.where { length(name) < 3.5 }.list()*.name.sort()
        def whole = WhereQueryFunctionEntity.where { length(name) == 3.0 }.list()*.name
        def yearAbove = WhereQueryFunctionEntity.where { year(created) > 2013.5 }.list()*.name.sort()

        then:
        above == ['abcd']
        atLeast == ['abcd']
        below == ['abc']
        whole == ['abc']
        yearAbove == ['abc', 'abcd']
    }

    void "a number a hair past a whole number is not the whole number"() {
        given:
        new WhereQueryFunctionEntity(name: 'abc', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcd', amount: 1, created: date(2014, 1, 1)).save(flush: true)

        when:
        def equal = WhereQueryFunctionEntity.where { length(name) == 3.0000000000000000001 }.list()*.name
        def notEqual = WhereQueryFunctionEntity.where { length(name) != 3.0000000000000000001 }.list()*.name.sort()
        def atLeast = WhereQueryFunctionEntity.where { length(name) >= 3.0000000000000000001 }.list()*.name
        def atMost = WhereQueryFunctionEntity.where { length(name) <= 3.0000000000000000001 }.list()*.name

        then:
        equal == []
        notEqual == ['abc', 'abcd']
        atLeast == ['abcd']
        atMost == ['abc']
    }

    void "an in-list of a function can hold a fraction"() {
        given:
        new WhereQueryFunctionEntity(name: 'abc', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcd', amount: 1, created: date(2014, 1, 1)).save(flush: true)

        expect: 'a fraction is never the length of a name, and the whole numbers beside it still match'
        lengthIn([3, 3.5]).list()*.name == ['abc']
        lengthIn([3.5, 4, 3.0000000000000000001]).list()*.name == ['abcd']
        lengthIn([3.5]).list() == []
    }

    void "a string function compared with a number compares text, in a read and in a bulk statement"() {
        given:
        new WhereQueryFunctionEntity(name: 'abc', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcd', amount: 1, created: date(2014, 1, 1)).save(flush: true)

        when:
        def readFraction = WhereQueryFunctionEntity.where { lower(name) == 3.5 }.list()
        def readLong = WhereQueryFunctionEntity.where { lower(name) == 3L }.list()
        int bulkFraction = WhereQueryFunctionEntity.where { lower(name) == 3.5 }.updateAll(amount: 7)
        int bulkOrdered = WhereQueryFunctionEntity.where { lower(name) > 3.5 }.updateAll(amount: 7)
        int bulkLong = WhereQueryFunctionEntity.where { upper(name) == 3L }.updateAll(amount: 7)
        int bulkIn = criteriaOf(new FunctionCallingCriterion('lower', new Query.In('name', ['abc', 3.5, 4L]))).updateAll(amount: 9)
        WhereQueryFunctionEntity.withSession { it.clear() }

        then: 'a number is the text of the number, so no name matches it'
        readFraction == []
        readLong == []
        bulkFraction == 0
        bulkOrdered == 2
        bulkLong == 0
        bulkIn == 1
        WhereQueryFunctionEntity.list().collectEntries { [it.name, it.amount] } == [abc: 9, abcd: 7]
    }

    void "a whole number passed as a Long compares with a numeric function in a bulk statement"() {
        given:
        new WhereQueryFunctionEntity(name: 'abc', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcd', amount: 1, created: date(2014, 1, 1)).save(flush: true)

        when:
        int equal = WhereQueryFunctionEntity.where { length(name) == 3L }.updateAll(amount: 2)
        int inList = criteriaOf(new FunctionCallingCriterion('length', new Query.In('name', [4L, 9L]))).updateAll(amount: 3)
        int year = WhereQueryFunctionEntity.where { year(created) == 2014L }.updateAll(amount: 4)
        WhereQueryFunctionEntity.withSession { it.clear() }

        then:
        equal == 1
        inList == 1
        year == 2
        WhereQueryFunctionEntity.list().collectEntries { [it.name, it.amount] } == [abc: 4, abcd: 4]
    }

    void "a bulk statement compares a function with a fraction as it is"() {
        given:
        new WhereQueryFunctionEntity(name: 'abc', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcd', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcde', amount: 1, created: date(2014, 1, 1)).save(flush: true)

        when:
        int above = WhereQueryFunctionEntity.where { length(name) > 3.5 }.updateAll(amount: 2)
        int equal = WhereQueryFunctionEntity.where { length(name) == 3.5 }.updateAll(amount: 3)
        int inList = lengthIn([3, 3.5]).updateAll(amount: 4)
        int deleted = WhereQueryFunctionEntity.where { length(name) < 3.5 }.deleteAll()
        WhereQueryFunctionEntity.withSession { it.clear() }

        then:
        above == 2
        equal == 0
        inList == 1
        deleted == 1
        WhereQueryFunctionEntity.list().collectEntries { [it.name, it.amount] } == [abcd: 2, abcde: 2]
    }

    void "the documented date functions execute on every part of a date"() {
        given:
        new WhereQueryFunctionEntity(name: 'x', amount: 1, created: new GregorianCalendar(2014, 4, 6, 7, 8, 9).time).save(flush: true)
        new WhereQueryFunctionEntity(name: 'y', amount: 1, created: new GregorianCalendar(2015, 5, 7, 8, 9, 10).time).save(flush: true)

        when:
        def byYear = WhereQueryFunctionEntity.where { year(created) == 2014 }.list()*.name
        def byMonth = WhereQueryFunctionEntity.where { month(created) == 5 }.list()*.name
        def byDay = WhereQueryFunctionEntity.where { day(created) == 7 }.list()*.name
        def byHour = WhereQueryFunctionEntity.where { hour(created) == 7 }.list()*.name
        def byMinute = WhereQueryFunctionEntity.where { minute(created) == 9 }.list()*.name
        def bySecond = WhereQueryFunctionEntity.where { second(created) == 9 }.list()*.name

        then:
        byYear == ['x']
        byMonth == ['x']
        byDay == ['y']
        byHour == ['x']
        byMinute == ['y']
        bySecond == ['x']
    }

    void "a function on a property of an association works, as the guide shows: year(pets.birthDate)"() {
        given:
        new WhereQueryFunctionOwner(name: 'old').addToPets(new WhereQueryFunctionPet(birthDate: date(2009, 3, 1)))
                .addToPets(new WhereQueryFunctionPet(birthDate: date(2015, 3, 1))).save(flush: true)
        new WhereQueryFunctionOwner(name: 'new').addToPets(new WhereQueryFunctionPet(birthDate: date(2015, 3, 1))).save(flush: true)

        when:
        def in2009 = WhereQueryFunctionOwner.where { year(pets.birthDate) == 2009 }.list()*.name
        def after2009 = WhereQueryFunctionOwner.where { year(pets.birthDate) > 2009 }.list()*.name.sort()
        def inMarch2015 = WhereQueryFunctionOwner.where { month(pets.birthDate) == 3 && year(pets.birthDate) == 2015 }.list()*.name.sort()

        then:
        in2009 == ['old']
        after2009 == ['new', 'old']
        inMarch2015 == ['new', 'old']
    }

    void "a function name that the where DSL does not support is rejected, and writes nothing"() {
        given:
        seedEntities()
        def criterion = new FunctionCallingCriterion("upper(name) = name OR 1=1 OR upper", new Query.Equals('name', 'x'))

        when:
        criteriaOf(criterion).updateAll(amount: 99)

        then:
        thrown(InvalidDataAccessResourceUsageException)

        when:
        criteriaOf(criterion).list()

        then:
        thrown(InvalidDataAccessResourceUsageException)

        and:
        WhereQueryFunctionEntity.findAllByAmount(99).isEmpty()
    }

    void "a pattern on the result of the numeric function #function is rejected on a read and in a bulk statement with the #pattern criterion"() {
        given:
        seedEntities()
        String property = function == 'length' ? 'name' : 'created'
        def criterion = new FunctionCallingCriterion(function, pattern.newInstance(property, '201%') as Query.PropertyCriterion)

        when: 'a read'
        criteriaOf(criterion).list()

        then: 'the message says that the function returns a number, not a conversion failure'
        Exception read = thrown()
        read.message.contains("The function ${function} returns a number")

        when: 'a bulk statement'
        criteriaOf(criterion).deleteAll()

        then:
        Exception bulk = thrown()
        bulk.message.contains("The function ${function} returns a number")
        WhereQueryFunctionEntity.count() == 4

        where:
        [function, pattern] << [['length', 'second', 'hour', 'minute', 'day', 'month', 'year'], [Query.Like, Query.ILike, Query.RLike]].combinations()
    }

    void "a pattern on the result of year in the where DSL is rejected with a message, not a conversion failure"() {
        given:
        seedEntities()

        when:
        WhereQueryFunctionEntity.where { year(created) ==~ '201%' }.list()

        then:
        Exception e = thrown()
        e.message.contains('The function year returns a number')
    }

    void "a function over an rlike matches on a read and is rejected in a bulk statement, which has no regular expression"() {
        given:
        seedEntities()
        def criterion = new FunctionCallingCriterion('lower', new Query.RLike('name', '^a$'))

        expect: 'the read applies the regular expression'
        criteriaOf(criterion).list()*.name == ['a']

        when: 'a bulk statement would have written it as LIKE and matched differently'
        criteriaOf(criterion).deleteAll()

        then:
        thrown(InvalidDataAccessResourceUsageException)
        WhereQueryFunctionEntity.count() == 4
    }

    void "a function over an equality with a one-row detached criteria deletes through a subquery"() {
        given:
        seedEntities()
        DetachedCriteria<WhereQueryFunctionEntity> oneRow = new DetachedCriteria<>(WhereQueryFunctionEntity).build {
            projections { property('name') }
            eq('amount', 1)
        }

        when:
        int deleted = criteriaOf(new FunctionCallingCriterion('lower', new Query.Equals('name', oneRow))).deleteAll()
        session.clear()

        then:
        deleted == 1
        WhereQueryFunctionEntity.list()*.name.sort() == ['b', 'c', 'd']
    }

    void "a string function compared with a fraction matches the text on a read and in a bulk statement"() {
        given:
        new WhereQueryFunctionEntity(name: '3.5', amount: 1).save(flush: true)
        new WhereQueryFunctionEntity(name: 'x', amount: 2).save(flush: true)
        def criterion = new FunctionCallingCriterion('upper', new Query.Equals('name', 3.5d))

        expect:
        criteriaOf(criterion).list()*.name == ['3.5']

        when:
        int deleted = criteriaOf(criterion).deleteAll()
        session.clear()

        then:
        deleted == 1
        WhereQueryFunctionEntity.list()*.name == ['x']
    }

    void "a GString operand is compared by its text on a read and in a bulk statement"() {
        given:
        seedEntities()
        String letter = 'B'
        def text = new FunctionCallingCriterion('upper', new Query.Equals('name', "${letter}"))
        def number = new FunctionCallingCriterion('length', new Query.Equals('name', "${1}"))

        expect:
        criteriaOf(text).list()*.name == ['b']
        criteriaOf(number).list()*.name.sort() == ['a', 'b', 'c', 'd']

        when:
        int deleted = criteriaOf(text).deleteAll()
        session.clear()

        then:
        deleted == 1
        WhereQueryFunctionEntity.list()*.name.sort() == ['a', 'c', 'd']

        when:
        int deletedByLength = criteriaOf(number).deleteAll()

        then:
        deletedByLength == 3
    }

    void "a function compared with a one-row subquery works on a read and in a bulk statement"() {
        given:
        seedEntities()
        new WhereQueryFunctionEntity(name: 'long name', amount: 9).save(flush: true)
        DetachedCriteria<WhereQueryFunctionEntity> maxAmount = new DetachedCriteria<>(WhereQueryFunctionEntity).build {
            projections { max('amount') }
        }
        DetachedCriteria<WhereQueryFunctionEntity> shortest = new DetachedCriteria<>(WhereQueryFunctionEntity).build {
            projections { property('name') }
            eq('amount', 1)
        }

        expect: 'the length of the name against the greatest amount, 9, and the amount of a row'
        criteriaOf(new FunctionCallingCriterion('length', new Query.GreaterThanEquals('name', maxAmount))).list()*.name == ['long name']
        criteriaOf(new FunctionCallingCriterion('lower', new Query.Equals('name', shortest))).list()*.name == ['a']

        when:
        int deleted = criteriaOf(new FunctionCallingCriterion('length', new Query.GreaterThanEquals('name', maxAmount))).deleteAll()
        session.clear()

        then:
        deleted == 1
        WhereQueryFunctionEntity.count() == 4
    }

    @Unroll
    void "#write writes the rows that the read returns when a function is compared with #subquery in #where"() {
        given:
        seedTaggedEntities()
        DetachedCriteria<WhereQueryTaggedEntity> criteria = build()

        when:
        List<String> listed = criteria.list()*.name.sort()
        long written = write == 'updateAll' ? criteria.updateAll(touched: true) : criteria.deleteAll()
        session.clear()
        List<String> changed = write == 'updateAll' ?
                WhereQueryTaggedEntity.findAllByTouched(true)*.name.sort() :
                (['tagged', 'untagged', 'closed'] - WhereQueryTaggedEntity.list()*.name).sort()

        then:
        listed == rows
        changed == rows
        written == rows.size()

        where:
        [shape, write] << [taggedShapes(), ['updateAll', 'deleteAll']].combinations()
        subquery = shape[0]
        where = shape[1]
        rows = shape[2]
        build = shape[3]
    }

    @Unroll
    void "#write with a function #comparison a distinct subquery writes the rows that the read returns"() {
        given:
        ['one', 'dup', 'two'].each { new WhereQueryFunctionEntity(name: it, label: 'AB').save(flush: true) }
        new WhereQueryFunctionEntity(name: 'other', label: 'CD').save(flush: true)
        session.clear()
        DetachedCriteria<WhereQueryFunctionEntity> labels = new DetachedCriteria<>(WhereQueryFunctionEntity)
                .build { 'in'('name', ['one', 'dup']) }.distinct('label')
        def criteria = criteriaOf(new FunctionCallingCriterion('upper', criterion.newInstance('label', labels)))

        when:
        List<String> listed = criteria.list()*.name.sort()
        long written = write == 'updateAll' ? criteria.updateAll(amount: 7) : criteria.deleteAll()
        session.clear()
        List<String> changed = write == 'updateAll' ?
                WhereQueryFunctionEntity.findAllByAmount(7)*.name.sort() :
                (['one', 'dup', 'two', 'other'] - WhereQueryFunctionEntity.list()*.name).sort()

        then:
        listed == ['dup', 'one', 'two']
        changed == listed
        written == 3

        where:
        [comparison, write] << [[['equal to', Query.Equals], ['in', Query.In]], ['updateAll', 'deleteAll']].combinations()
                .collect { [it[0], it[1]] }
        criterion = comparison[1]
    }


    @Unroll
    void "#write with a function beside a null comparison that the read rejects writes nothing: #shape"() {
        given:
        seedEntities()
        session.clear()
        String none = null
        DetachedCriteria<WhereQueryFunctionEntity> criteria = build(none)

        when:
        criteria.list()

        then:
        thrown(ConfigurationException)

        when:
        write == 'updateAll' ? criteria.updateAll(amount: 7) : criteria.deleteAll()

        then:
        thrown(ConfigurationException)
        session.clear()
        WhereQueryFunctionEntity.list()*.name.sort() == ['a', 'b', 'c', 'd']
        WhereQueryFunctionEntity.countByAmount(7) == 0

        where:
        [write, row] << [['updateAll', 'deleteAll'], [
                ['in a negated subquery', { String value ->
                    def labels = new DetachedCriteria<>(WhereQueryFunctionEntity).build { eq('name', value) }.property('name')
                    def negation = new Query.Negation()
                    negation.add(new FunctionCallingCriterion('lower', new Query.In('name', labels)))
                    criteriaOf(negation)
                }],
                ['beside the function, negated', { String value ->
                    def negation = new Query.Negation()
                    def both = new Query.Conjunction()
                    both.add(new FunctionCallingCriterion('upper', new Query.Equals('name', 'A')))
                    both.add(new Query.Equals('label', value))
                    negation.add(both)
                    criteriaOf(negation)
                }],
                ['between with no lower bound', { String value -> negatedSubquery(new Query.Between('amount', value, 3)) }],
                ['a null in an in list', { String value -> negatedSubquery(new Query.In('name', ['a', value])) }],
                ['a null identifier', { String value -> negatedSubquery(new Query.IdEquals(value)) }]
        ]].combinations()
        shape = row[0]
        build = row[1]
    }

    @Unroll
    void "#write with a function beside a != null writes nothing, as a query reads it as is not null: #shape"() {
        given:
        seedEntities()
        session.clear()
        String none = null
        DetachedCriteria<WhereQueryFunctionEntity> criteria = build(none)

        when:
        write == 'updateAll' ? criteria.updateAll(amount: 7) : criteria.deleteAll()

        then:
        thrown(ConfigurationException)
        session.clear()
        WhereQueryFunctionEntity.list()*.name.sort() == ['a', 'b', 'c', 'd']
        WhereQueryFunctionEntity.countByAmount(7) == 0

        where:
        [write, row] << [['updateAll', 'deleteAll'], [
                ['in a negated subquery', { String value -> negatedSubquery(new Query.NotEquals('name', value)) }],
                ['beside the function', { String value ->
                    DetachedCriteria<WhereQueryFunctionEntity> matching = criteriaOf(new FunctionCallingCriterion('upper', new Query.Equals('name', 'A')))
                    matching.add(new Query.NotEquals('label', value))
                    matching
                }]
        ]].combinations()
        shape = row[0]
        build = row[1]
    }

    private static DetachedCriteria<WhereQueryFunctionEntity> negatedSubquery(Query.Criterion restriction) {
        DetachedCriteria<WhereQueryFunctionEntity> matching = new DetachedCriteria<>(WhereQueryFunctionEntity)
        matching.add(restriction)
        def negation = new Query.Negation()
        negation.add(new FunctionCallingCriterion('lower', new Query.In('name', matching.property('name'))))
        criteriaOf(negation)
    }

    private static List<List<Object>> taggedShapes() {
        [
            ['a projected subquery with an inner join', 'the query', ['tagged'], {
                def sub = joinedLabels()
                WhereQueryTaggedEntity.where { lower(name) in sub }
            }],
            ['an unprojected subquery with an inner join', 'the query', ['tagged'], {
                def sub = joinedOpen()
                WhereQueryTaggedEntity.where { lower(name) in sub }
            }],
            ['a subquery with an inner join', 'a disjunction', ['closed', 'tagged'], {
                def sub = joinedLabels()
                WhereQueryTaggedEntity.where { lower(name) in sub || status == 'closed' }
            }],
            ['a subquery with an inner join', 'a negation', ['closed', 'untagged'], {
                def sub = joinedLabels()
                WhereQueryTaggedEntity.where { !(lower(name) in sub) }
            }],
            ['a projected subquery', 'the query', ['tagged', 'untagged'], {
                def sub = openItems().property('name')
                WhereQueryTaggedEntity.where { lower(name) in sub }
            }],
            ['a projected subquery with an inner join', 'a query that selects identifiers', ['tagged'], {
                def sub = joinedLabels()
                def joined = joinedOpen().property('id')
                WhereQueryTaggedEntity.where { lower(name) in sub && id in joined }
            }],
            ['a projected subquery', 'a query that selects identifiers', ['tagged'], {
                def sub = openItems().property('name')
                def joined = joinedOpen().property('id')
                WhereQueryTaggedEntity.where { lower(name) in sub && id in joined }
            }],
            ['an unprojected subquery', 'a query that selects identifiers', ['tagged'], {
                def sub = openItems()
                def joined = joinedOpen().property('id')
                WhereQueryTaggedEntity.where { lower(name) in sub && id in joined }
            }],
            ['an unprojected subquery with an inner join', 'a query that selects identifiers', ['tagged'], {
                def sub = joinedOpen()
                def joined = joinedOpen().property('id')
                WhereQueryTaggedEntity.where { lower(name) in sub && id in joined }
            }],
            ['an unprojected subquery', 'the query', ['tagged', 'untagged'], {
                def sub = openItems()
                WhereQueryTaggedEntity.where { lower(name) in sub }
            }]
        ]
    }

    private static DetachedCriteria<WhereQueryTaggedEntity> openItems() {
        WhereQueryTaggedEntity.where { status == 'open' }
    }

    private static DetachedCriteria<WhereQueryTaggedEntity> joinedOpen() {
        DetachedCriteria<WhereQueryTaggedEntity> criteria = openItems()
        criteria.join('tags', JoinType.INNER)
    }

    private static DetachedCriteria<WhereQueryTaggedEntity> joinedLabels() {
        joinedOpen().property('name')
    }

    private void seedTaggedEntities() {
        new WhereQueryTaggedEntity(name: 'tagged', status: 'open').addToTags('x').save(flush: true)
        new WhereQueryTaggedEntity(name: 'untagged', status: 'open').save(flush: true)
        new WhereQueryTaggedEntity(name: 'closed', status: 'closed').save(flush: true)
        session.clear()
    }
}

@Entity
class WhereQueryTaggedEntity implements HibernateEntity<WhereQueryTaggedEntity> {

    String name
    String status
    Boolean touched = false

    static hasMany = [tags: String]
}

@Entity
class WhereQueryFunctionOwner implements HibernateEntity<WhereQueryFunctionOwner> {

    String name

    static hasMany = [pets: WhereQueryFunctionPet]
}

@Entity
class WhereQueryFunctionPet implements HibernateEntity<WhereQueryFunctionPet> {

    Date birthDate
}

@Entity
class WhereQueryFunctionEntity implements HibernateEntity<WhereQueryFunctionEntity> {

    String name
    String label
    Integer amount
    Date created

    static constraints = {
        label nullable: true
        amount nullable: true
        created nullable: true
    }
}
