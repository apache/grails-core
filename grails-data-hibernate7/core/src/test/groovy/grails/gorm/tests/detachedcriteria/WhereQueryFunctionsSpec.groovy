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
import org.grails.datastore.mapping.query.Query
import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.grails.datastore.mapping.query.criteria.FunctionCallingCriterion
import spock.lang.Unroll

class WhereQueryFunctionsSpec extends HibernateGormDatastoreSpec {

    def setupSpec() {
        manager.registerDomainClasses(WhereQueryFunctionEntity, WhereQueryFunctionOwner, WhereQueryFunctionPet)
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

    void "a negated function over an empty list matches every row, one whose function result is null included, in a list"() {
        given:
        seedEntities()

        when:
        int all = WhereQueryFunctionEntity.count()
        def listed = WhereQueryFunctionEntity.where { !(upper(label) in []) }.list()*.name.sort()

        then: 'the row c has no label, and it is listed'
        all == 4
        listed == ['a', 'b', 'c', 'd']
    }

    void "an empty list in a function comparison matches nothing, and its negation matches every row"() {
        given:
        seedEntities()
        DetachedCriteria<WhereQueryFunctionEntity> empty = lengthIn([])
        DetachedCriteria<WhereQueryFunctionEntity> notEmpty = criteriaOf(new Query.Negation().add(new FunctionCallingCriterion('length', new Query.In('name', []))))

        expect: 'a read'
        empty.list().isEmpty()
        notEmpty.list().size() == 4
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

    void "a string function compared with a number compares text"() {
        given:
        new WhereQueryFunctionEntity(name: 'abc', amount: 1, created: date(2014, 1, 1)).save(flush: true)
        new WhereQueryFunctionEntity(name: 'abcd', amount: 1, created: date(2014, 1, 1)).save(flush: true)

        when:
        def readFraction = WhereQueryFunctionEntity.where { lower(name) == 3.5 }.list()
        def readLong = WhereQueryFunctionEntity.where { lower(name) == 3L }.list()

        then: 'a number is the text of the number, so no name matches it'
        readFraction == []
        readLong == []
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

    void "a function name that the where DSL does not support is rejected"() {
        given:
        seedEntities()
        def criterion = new FunctionCallingCriterion("upper(name) = name OR 1=1 OR upper", new Query.Equals('name', 'x'))

        when:
        criteriaOf(criterion).list()

        then:
        thrown(InvalidDataAccessResourceUsageException)
    }

    void "a pattern on the result of the numeric function #function is rejected with the #pattern criterion"() {
        given:
        seedEntities()
        String property = function == 'length' ? 'name' : 'created'
        def criterion = new FunctionCallingCriterion(function, pattern.newInstance(property, '201%') as Query.PropertyCriterion)

        when: 'a read'
        criteriaOf(criterion).list()

        then: 'the message says that the function returns a number, not a conversion failure'
        Exception read = thrown()
        read.message.contains("The function ${function} returns a number")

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

    void "a function over an rlike applies the regular expression"() {
        given:
        seedEntities()
        def criterion = new FunctionCallingCriterion('lower', new Query.RLike('name', '^a$'))

        expect:
        criteriaOf(criterion).list()*.name == ['a']
    }

    void "a string function compared with a fraction matches the text"() {
        given:
        new WhereQueryFunctionEntity(name: '3.5', amount: 1).save(flush: true)
        new WhereQueryFunctionEntity(name: 'x', amount: 2).save(flush: true)
        def criterion = new FunctionCallingCriterion('upper', new Query.Equals('name', 3.5d))

        expect:
        criteriaOf(criterion).list()*.name == ['3.5']
    }

    void "a GString operand is compared by its text"() {
        given:
        seedEntities()
        String letter = 'B'
        def text = new FunctionCallingCriterion('upper', new Query.Equals('name', "${letter}"))
        def number = new FunctionCallingCriterion('length', new Query.Equals('name', "${1}"))

        expect:
        criteriaOf(text).list()*.name == ['b']
        criteriaOf(number).list()*.name.sort() == ['a', 'b', 'c', 'd']
    }

    void "a function compared with a one-row subquery works"() {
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
    }

    void "#write with a function is rejected and writes nothing"() {
        given:
        seedEntities()

        when:
        write == 'updateAll' ? WhereQueryFunctionEntity.where { upper(name) == 'A' }.updateAll(amount: 9) :
                WhereQueryFunctionEntity.where { upper(name) == 'A' }.deleteAll()

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains('FunctionCallingCriterion')
        WhereQueryFunctionEntity.count() == 4
        WhereQueryFunctionEntity.findAllByAmount(9).isEmpty()

        where:
        write << ['updateAll', 'deleteAll']
    }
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
