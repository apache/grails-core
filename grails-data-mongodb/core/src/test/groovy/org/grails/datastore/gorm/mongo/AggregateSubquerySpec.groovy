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
package org.grails.datastore.gorm.mongo

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.springframework.dao.InvalidDataAccessResourceUsageException

class AggregateSubquerySpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([AggSubPerson, AggSubCity, AggSubOwner, AggSubPet, AggSubHolder, AggSubPlace])
    }

    private void seed() {
        [['Homer', 45], ['Marge', 40], ['Bart', 10], ['Lisa', 8], ['Barney', 47]].each {
            new AggSubPerson(firstName: it[0], age: it[1]).save(flush: true, failOnError: true)
        }
        manager.session.clear()
    }

    void "age greater than the average age"() {
        given:
        seed()

        when:
        List<AggSubPerson> found = AggSubPerson.where { age > avg(age) }.list(sort: 'firstName')

        then:
        found*.firstName == ['Barney', 'Homer', 'Marge']
    }

    void "age at least the average age and combined with another criterion"() {
        given:
        seed()

        when:
        List<AggSubPerson> found = AggSubPerson.where { age >= avg(age) && firstName != 'Marge' }.list(sort: 'firstName')

        then:
        found*.firstName == ['Barney', 'Homer']
    }

    void "age below the average age"() {
        given:
        seed()

        when:
        List<AggSubPerson> found = AggSubPerson.where { age < avg(age) }.list(sort: 'firstName')

        then:
        found*.firstName == ['Bart', 'Lisa']
    }

    void "a comparison against a subquery inside an or"() {
        given:
        seed()

        when:
        List<AggSubPerson> found = AggSubPerson.where { age > avg(age) || firstName == 'Lisa' }.list(sort: 'firstName')

        then:
        found*.firstName == ['Barney', 'Homer', 'Lisa', 'Marge']
    }

    void "age at most the average age"() {
        given:
        seed()

        when:
        List<AggSubPerson> found = AggSubPerson.where { age <= avg(age) }.list(sort: 'firstName')

        then:
        found*.firstName == ['Bart', 'Lisa']
    }

    void "the subquery can carry its own criteria"() {
        given:
        seed()

        when:
        List<AggSubPerson> found = AggSubPerson.where {
            age > avg(age).of { firstName in ['Bart', 'Lisa'] }
        }.list(sort: 'firstName')

        then: 'the average of Bart (10) and Lisa (8) is 9'
        found*.firstName == ['Barney', 'Bart', 'Homer', 'Marge']
    }

    void "comparisons with the maximum, minimum and sum"() {
        given:
        seed()

        when:
        List<AggSubPerson> equalToMax = AggSubPerson.where { age == max(age) }.list()
        List<AggSubPerson> equalToMin = AggSubPerson.where { age == min(age) }.list()
        List<AggSubPerson> notMax = AggSubPerson.where { age != max(age) }.list(sort: 'firstName')
        List<AggSubPerson> aboveMax = AggSubPerson.where { age > max(age) }.list()
        List<AggSubPerson> belowSum = AggSubPerson.where { age < sum(age) }.list()

        then:
        equalToMax*.firstName == ['Barney']
        equalToMin*.firstName == ['Lisa']
        notMax*.firstName == ['Bart', 'Homer', 'Lisa', 'Marge']
        aboveMax.isEmpty()
        belowSum.size() == 5
    }

    void "a negated comparison against a subquery"() {
        given:
        seed()

        when:
        List<AggSubPerson> found = AggSubPerson.where { !(age > avg(age)) }.list(sort: 'firstName')

        then:
        found*.firstName == ['Bart', 'Lisa']
    }

    void "the subquery runs again each time the query runs"() {
        given:
        seed()
        def query = AggSubPerson.where { age > avg(age) }

        when:
        List<AggSubPerson> before = query.list(sort: 'firstName')
        new AggSubPerson(firstName: 'Old', age: 200).save(flush: true, failOnError: true)
        manager.session.clear()
        List<AggSubPerson> after = query.list(sort: 'firstName')

        then:
        before*.firstName == ['Barney', 'Homer', 'Marge']
        after*.firstName == ['Old']
    }

    void "in and not in against a subquery take every row it returns"() {
        given:
        seed()
        def over40 = AggSubPerson.where { age > 40 }.property('firstName')

        when:
        List<AggSubPerson> inList = new DetachedCriteria(AggSubPerson).build { inList('firstName', over40) }.list(sort: 'firstName')
        List<AggSubPerson> notIn = new DetachedCriteria(AggSubPerson).build { notIn('firstName', over40) }.list(sort: 'firstName')

        then:
        inList*.firstName == ['Barney', 'Homer']
        notIn*.firstName == ['Bart', 'Lisa', 'Marge']
    }

    void "a single result with a subquery in an in uses the values the subquery returns"() {
        given:
        seed()
        def over46 = AggSubPerson.where { age > 46 }.property('firstName')

        when:
        AggSubPerson found = new DetachedCriteria(AggSubPerson).build { inList('firstName', over46) }.get()
        AggSubPerson none = new DetachedCriteria(AggSubPerson).build { inList('firstName', AggSubPerson.where { age > 100 }.property('firstName')) }.get()

        then:
        found.firstName == 'Barney'
        none == null
    }

    void "a comparison against a subquery that returns no row matches no row"() {
        given:
        seed()
        new AggSubPerson(firstName: 'Nobody').save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        List<AggSubPerson> greater = AggSubPerson.where { age > avg(age).of { firstName == 'Absent' } }.list()
        List<AggSubPerson> equal = AggSubPerson.where { age == max(age).of { firstName == 'Absent' } }.list()
        List<AggSubPerson> notEqual = AggSubPerson.where { age != max(age).of { firstName == 'Absent' } }.list()

        then: 'not the rows whose age is null, which an equality with null would have matched'
        greater.isEmpty()
        equal.isEmpty()
        notEqual.isEmpty()
    }

    void "a negated comparison against a subquery that returns no row matches no row, as in SQL"() {
        given:
        seed()
        new AggSubPerson(firstName: 'Nobody').save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        List<AggSubPerson> negated = AggSubPerson.where { !(age > avg(age).of { firstName == 'Absent' }) }.list()
        List<AggSubPerson> notBlock = AggSubPerson.createCriteria().list {
            not { gt('age', AggSubPerson.where { firstName == 'Absent' }.property('age')) }
        }
        List<AggSubPerson> twice = AggSubPerson.createCriteria().list {
            not { not { gt('age', AggSubPerson.where { firstName == 'Absent' }.property('age')) } }
        }
        List<AggSubPerson> inNegatedOr = AggSubPerson.where { !(age > avg(age).of { firstName == 'Absent' } || firstName == 'Bart') }.list()
        List<AggSubPerson> inNegatedAnd = AggSubPerson.where { !(age > avg(age).of { firstName == 'Absent' } && firstName == 'Bart') }.list(sort: 'firstName')

        then: 'the comparison is unknown, so its negation is unknown too, and the rows follow SQL three-valued logic'
        negated.isEmpty()
        notBlock.isEmpty()
        twice.isEmpty()
        inNegatedOr.isEmpty()
        inNegatedAnd*.firstName == ['Barney', 'Homer', 'Lisa', 'Marge', 'Nobody']
    }

    void "a comparison against a subquery that returns one null matches no row, as with no row"() {
        given:
        seed()
        new AggSubPerson(firstName: 'Nobody').save(flush: true, failOnError: true)
        manager.session.clear()

        when: 'the age of the person whose age is not set is one null'
        List<AggSubPerson> greater = AggSubPerson.createCriteria().list {
            gt('age', AggSubPerson.where { firstName == 'Nobody' }.property('age'))
        }
        List<AggSubPerson> equal = AggSubPerson.createCriteria().list {
            eq('age', AggSubPerson.where { firstName == 'Nobody' }.property('age'))
        }
        List<AggSubPerson> notEqual = AggSubPerson.createCriteria().list {
            ne('age', AggSubPerson.where { firstName == 'Nobody' }.property('age'))
        }
        List<AggSubPerson> negated = AggSubPerson.createCriteria().list {
            not { gt('age', AggSubPerson.where { firstName == 'Nobody' }.property('age')) }
        }

        then: 'not the rows whose age is missing, which a null test would have matched'
        greater.isEmpty()
        equal.isEmpty()
        notEqual.isEmpty()
        negated.isEmpty()
    }

    void "a subquery inside an association block is run"() {
        given:
        new AggSubCity(name: 'Paris').save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Amelie', address: new AggSubAddress(city: 'Paris')).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Bob', address: new AggSubAddress(city: 'Rome')).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Nina').save(flush: true, failOnError: true)
        manager.session.clear()
        def names = AggSubCity.where { name == 'Paris' }.property('name')

        when:
        List<AggSubPerson> found = new DetachedCriteria(AggSubPerson).build { address { inList('city', names) } }.list()
        List<AggSubPerson> excluded = new DetachedCriteria(AggSubPerson).build { address { notIn('city', names) } }.list()

        then:
        found*.firstName == ['Amelie']
        excluded*.firstName == ['Bob']
    }

    void "a comparison against a subquery that returns several rows is rejected"() {
        given:
        seed()
        def everyAge = AggSubPerson.where { age > 0 }.property('age')

        when:
        new DetachedCriteria(AggSubPerson).build { gt('age', everyAge) }.list()

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains("property 'age'")
        e.message.contains('5 rows')
    }

    void "exists is rejected by name rather than ignored"() {
        given:
        seed()
        def over40 = AggSubPerson.where { age > 40 }.property('age')

        when:
        new DetachedCriteria(AggSubPerson).build { exists(over40) }.list()

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains('Exists subquery form is not supported by MongoQuery')
    }

    void "a count subquery is rejected by name, since the count of no row is 0 where the other aggregates are null"() {
        given:
        seed()

        when:
        AggSubPerson.where { age > count(age).of { firstName == 'nobody' } }.list()

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains('count subquery form is not supported by MongoQuery')
    }

    void "a subquery that selects two values per row is rejected for a comparison and for a membership"() {
        given:
        seed()
        def two = new DetachedCriteria(AggSubPerson).build { projections { avg('age'); max('age') } }

        when:
        new DetachedCriteria(AggSubPerson).build { gt('age', two) }.list()

        then:
        InvalidDataAccessResourceUsageException compared = thrown()
        compared.message.contains('2 values per row')

        when:
        new DetachedCriteria(AggSubPerson).build { inList('age', two) }.list()

        then:
        InvalidDataAccessResourceUsageException member = thrown()
        member.message.contains('2 values per row')
    }

    void "not in a null aggregate matches no row, as in SQL, in a read, an updateAll and a deleteAll"() {
        given: 'two people with an age and one without, and an aggregate of no age at all'
        new AggSubPerson(firstName: 'Homer', age: 10).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Bart', age: 20).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Unknown').save(flush: true, failOnError: true)
        manager.session.clear()
        def nullAverage = { -> AggSubPerson.where { firstName == 'Unknown' }.avg('age') }

        when:
        List<AggSubPerson> found = new DetachedCriteria(AggSubPerson).build { gt('age', 0); notIn('age', nullAverage()) }.list()
        int updated = new DetachedCriteria(AggSubPerson).build { gt('age', 0); notIn('age', nullAverage()) }.updateAll(firstName: 'Changed')
        int deleted = new DetachedCriteria(AggSubPerson).build { gt('age', 0); notIn('age', nullAverage()) }.deleteAll()
        manager.session.clear()

        then: 'NOT IN (NULL) is unknown for every row'
        found.isEmpty()
        updated == 0
        deleted == 0
        AggSubPerson.count() == 3
    }

    void "an embedded value selected by a subquery is compared as that embedded value"() {
        given:
        new AggSubHolder(name: 'Source', place: new AggSubPlace(postCode: '10000')).save(flush: true, failOnError: true)
        new AggSubHolder(name: 'Missing').save(flush: true, failOnError: true)
        manager.session.clear()
        def selected = { -> new DetachedCriteria(AggSubHolder).build { eq('name', 'Source') }.property('place') }

        when:
        List<AggSubHolder> found = new DetachedCriteria(AggSubHolder).build { eq('place', selected()) }.list()
        int updated = new DetachedCriteria(AggSubHolder).build { eq('place', selected()) }.updateAll(name: 'Changed')
        int deleted = new DetachedCriteria(AggSubHolder).build { eq('place', new DetachedCriteria(AggSubHolder).build { eq('name', 'Changed') }.property('place')) }.deleteAll()
        manager.session.clear()

        then: 'the holder with the place, not the one without'
        found*.name == ['Source']
        updated == 1
        deleted == 1
        AggSubHolder.findByName('Missing') != null
        AggSubHolder.findByName('Changed') == null
    }

    void "membership of an embedded value in a subquery is refused, in a read, an updateAll and a deleteAll, and changes no row"() {
        given:
        new AggSubHolder(name: 'Source', place: new AggSubPlace(postCode: '10000')).save(flush: true, failOnError: true)
        new AggSubHolder(name: 'Missing').save(flush: true, failOnError: true)
        manager.session.clear()
        def selected = { -> new DetachedCriteria(AggSubHolder).build { eq('name', 'Source') }.property('place') }
        Closure inPlace = { -> new DetachedCriteria(AggSubHolder).build { inList('place', selected()) } }
        Closure notInPlace = { -> new DetachedCriteria(AggSubHolder).build { notIn('place', selected()) } }

        when:
        operation.call(operator == 'in' ? inPlace() : notInPlace())

        then: 'the form is refused with a message that names the property'
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains("'place'")

        and: 'no holder was changed or removed'
        AggSubHolder.count() == 2
        AggSubHolder.findByName('Source') != null
        AggSubHolder.findByName('Missing') != null

        where:
        operator | operation
        'in'     | { it.list() }
        'in'     | { it.updateAll(name: 'Changed') }
        'in'     | { it.deleteAll() }
        'notIn'  | { it.list() }
        'notIn'  | { it.updateAll(name: 'Changed') }
        'notIn'  | { it.deleteAll() }
    }

    void "a comparison of an embedded value with a subquery other than == is refused, in a read, an updateAll and a deleteAll, and changes no row"() {
        given:
        new AggSubHolder(name: 'Source', place: new AggSubPlace(postCode: '10000')).save(flush: true, failOnError: true)
        new AggSubHolder(name: 'Missing').save(flush: true, failOnError: true)
        manager.session.clear()
        def selected = { -> new DetachedCriteria(AggSubHolder).build { eq('name', 'Source') }.property('place') }

        when:
        operation.call(new DetachedCriteria(AggSubHolder).build { ne('place', selected()) })

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains("'place'")
        AggSubHolder.count() == 2

        where:
        operation << [{ it.list() }, { it.updateAll(name: 'Changed') }, { it.deleteAll() }]
    }

    void "a groupProperty subquery is rejected by name, as it would select no value and a notIn would match every row"() {
        given:
        seed()
        def grouped = new DetachedCriteria(AggSubPerson).build { projections { groupProperty('age') } }
        int before = AggSubPerson.count()

        when:
        operation.call(new DetachedCriteria(AggSubPerson).build { notIn('age', grouped) })

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains('groupProperty subquery form is not supported by MongoQuery')
        AggSubPerson.count() == before

        where:
        operation << [{ it.list() }, { it.updateAll(firstName: 'Changed') }, { it.deleteAll() }]
    }

    void "a membership in a subquery leaves out the row without a value, as SQL does, also inside a negation"() {
        given: 'two people with an age and one without, and a subquery that selects the age of the younger one'
        new AggSubPerson(firstName: 'Homer', age: 10).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Bart', age: 20).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Unknown').save(flush: true, failOnError: true)
        manager.session.clear()
        def young = { -> new DetachedCriteria(AggSubPerson).build { lt('age', 15) }.property('age') }

        expect: 'in selects the person with that age'
        new DetachedCriteria(AggSubPerson).build { inList('age', young()) }.list()*.firstName == ['Homer']

        and: 'not in selects only the people with another age, not the one without an age'
        new DetachedCriteria(AggSubPerson).build { notIn('age', young()) }.list()*.firstName == ['Bart']

        and: 'a negation of in is the same as not in, and a negation of not in the same as in'
        new DetachedCriteria(AggSubPerson).build { not { inList('age', young()) } }.list()*.firstName == ['Bart']
        new DetachedCriteria(AggSubPerson).build { not { notIn('age', young()) } }.list()*.firstName == ['Homer']

        and: 'an or keeps the people that the other side selects, whatever the membership says of the others'
        new DetachedCriteria(AggSubPerson).build { or { notIn('age', young()); eq('firstName', 'Unknown') } }.list()*.firstName.sort() == ['Bart', 'Unknown']
    }

    void "a membership in a subquery that selects no value is false for every row, so its negation keeps the row without a value"() {
        given: 'two people with an age and one without, and a subquery that selects no row'
        new AggSubPerson(firstName: 'Homer', age: 10).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Bart', age: 20).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Unknown').save(flush: true, failOnError: true)
        manager.session.clear()
        def none = { -> new DetachedCriteria(AggSubPerson).build { gt('age', 100) }.property('age') }

        expect: 'in selects no row'
        new DetachedCriteria(AggSubPerson).build { inList('age', none()) }.list().isEmpty()

        and: 'not in selects every row, also the one without an age, as in SQL'
        new DetachedCriteria(AggSubPerson).build { notIn('age', none()) }.list()*.firstName.sort() == ['Bart', 'Homer', 'Unknown']
        new DetachedCriteria(AggSubPerson).build { not { inList('age', none()) } }.list()*.firstName.sort() == ['Bart', 'Homer', 'Unknown']
        new DetachedCriteria(AggSubPerson).build { not { notIn('age', none()) } }.list().isEmpty()
    }

    void "not in a subquery changes and removes only the rows with another value, not the one without a value"() {
        given:
        new AggSubPerson(firstName: 'Homer', age: 10).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Bart', age: 20).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Unknown').save(flush: true, failOnError: true)
        manager.session.clear()
        def young = { -> new DetachedCriteria(AggSubPerson).build { lt('age', 15) }.property('age') }

        when:
        int updated = new DetachedCriteria(AggSubPerson).build { notIn('age', young()) }.updateAll(firstName: 'Changed')
        manager.session.clear()
        Integer changedAge = AggSubPerson.findByFirstName('Changed')?.age
        boolean unknownUntouched = AggSubPerson.findByFirstName('Unknown') != null
        int deleted = new DetachedCriteria(AggSubPerson).build { notIn('age', young()) }.deleteAll()
        manager.session.clear()

        then: 'only Bart, whose age is another one, was changed, and then removed, and the person without an age is still there'
        updated == 1
        changedAge == 20
        unknownUntouched
        deleted == 1
        AggSubPerson.count() == 2
        AggSubPerson.findByFirstName('Homer') != null
        AggSubPerson.findByFirstName('Unknown') != null
    }

    void "an association compared with a subquery that returns an association is compared as that association"() {
        given: 'two pets share one owner, and a third has another'
        AggSubOwner homer = new AggSubOwner(name: 'Homer').save(flush: true, failOnError: true)
        AggSubOwner bart = new AggSubOwner(name: 'Bart').save(flush: true, failOnError: true)
        new AggSubPet(name: 'Rex', owner: homer).save(flush: true, failOnError: true)
        new AggSubPet(name: 'Santa', owner: homer).save(flush: true, failOnError: true)
        new AggSubPet(name: 'Fido', owner: bart).save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        List<AggSubPet> found = AggSubPet.where {
            owner == AggSubPet.where { name == 'Rex' }.property('owner')
        }.list(sort: 'name')

        then: 'the pets of the owner of Rex'
        found*.name == ['Rex', 'Santa']
    }

    void "a negated list of values from a subquery with a null in it matches no row, as in SQL"() {
        given:
        new AggSubPerson(firstName: 'Homer', age: 45).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Bart', age: 10).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Maggie').save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        List<AggSubPerson> negated = AggSubPerson.createCriteria().list {
            not { inList('age', AggSubPerson.where { firstName in ['Homer', 'Maggie'] }.property('age')) }
        }
        List<AggSubPerson> twice = AggSubPerson.createCriteria().list(sort: 'firstName') {
            not { not { inList('age', AggSubPerson.where { firstName in ['Homer', 'Maggie'] }.property('age')) } }
        }

        then: 'a null is unknown, so the negation is unknown for the rows that are not in the list, and so is its negation'
        negated.isEmpty()
        twice*.firstName == ['Homer']
    }

    void "a list of values from a subquery with a null in it matches the values that are not null"() {
        given:
        new AggSubPerson(firstName: 'Homer', age: 45).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Bart', age: 10).save(flush: true, failOnError: true)
        new AggSubPerson(firstName: 'Maggie').save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        List<AggSubPerson> found = AggSubPerson.where {
            age in AggSubPerson.where { firstName in ['Homer', 'Maggie'] }.property('age')
        }.list(sort: 'firstName')

        then: 'the age of Maggie is null, which no person has'
        found*.firstName == ['Homer']
    }

    void "deleteAll of a where query with a != against a subquery deletes the rows the read finds"() {
        given:
        seed()

        when: 'every age but the highest, as the list of the same query reads'
        long deleted = AggSubPerson.where { age != max(age) }.deleteAll()

        then: 'the rows that match are deleted and the highest age stays, and the count says what was deleted'
        deleted == 4
        AggSubPerson.list()*.firstName == ['Barney']
    }

    void "updateAll of a where query with a comparison against a subquery updates the rows the read finds"() {
        given:
        seed()

        when:
        long above = AggSubPerson.where { age > avg(age) }.updateAll(age: 99)
        List<AggSubPerson> updated = AggSubPerson.where { age == 99 }.list(sort: 'firstName')

        then: 'the ages above the average of 30 are the three that changed'
        above == 3
        updated*.firstName == ['Barney', 'Homer', 'Marge']
    }

    void "updateAll of a where query with an equality against the maximum updates the rows that have it"() {
        given:
        seed()

        when:
        long changed = AggSubPerson.where { age == max(age) }.updateAll(age: 99)
        List<AggSubPerson> updated = AggSubPerson.where { age == 99 }.list()

        then:
        changed == 1
        updated*.firstName == ['Barney']
    }

    private static final Map<String, Closure> SUBQUERIES = [
        'the maximum'          : { projections { max('age') } },
        'the minimum'          : { projections { min('age') } },
        'the average'          : { projections { avg('age') } },
        'the sum'              : { projections { sum('age') } },
        'the sum of no value'  : { eq('firstName', 'ageless'); projections { sum('age') } },
        'the sum limited to rows with no age' : { isNull('age'); projections { sum('age') } },
        'the sum limited to age equal to null' : { eq('age', null); projections { sum('age') } },
        'the sum limited to the row with no age or none at all' : { or { isNull('age'); eq('firstName', 'nobody') }; projections { sum('age') } },
        'the sum limited to the first row by age' : { order('age'); projections { sum('age') } },
        'the sum limited to the first two rows by age' : { order('age'); projections { sum('age') } },
        'the sum limited to the last row by age' : { order('age', 'desc'); projections { sum('age') } },
        'the sum limited to the person with no age by name in a list' : { inList('firstName', ['ageless']); projections { sum('age') } },
    ]

    private static final Map<String, Number> SUBQUERY_VALUES = [
        'the maximum': 30, 'the minimum': 0, 'the average': 15, 'the sum': 60, 'the sum of no value': 0,
        'the sum limited to rows with no age': 0, 'the sum limited to age equal to null': 0,
        'the sum limited to the row with no age or none at all': 0, 'the sum limited to the first row by age': 0,
        'the sum limited to the person with no age by name in a list': 0,
        'the sum limited to the first two rows by age': 0, 'the sum limited to the last row by age': 30,
    ]

    /** the rows a subquery keeps by its limit, taken in the order it gives: the person with no age comes first */
    private static final Map<String, Integer> SUBQUERY_LIMITS = [
        'the sum limited to the first row by age': 1, 'the sum limited to the first two rows by age': 2, 'the sum limited to the last row by age': 1,
    ]

    private static final Map<String, Closure> OPERATORS = [
        eq: { a, v -> a == v }, ne: { a, v -> a != v }, gt: { a, v -> a > v }, ge: { a, v -> a >= v },
        lt: { a, v -> a < v }, le: { a, v -> a <= v },
    ]

    /** five people: three with ages, one whose age is zero, and one with no age at all */
    private void seedTable() {
        [['a10', 10], ['b20', 20], ['c30', 30], ['zero', 0], ['ageless', null]].each {
            new AggSubPerson(firstName: it[0], age: it[1]).save(flush: true, failOnError: true)
        }
        manager.session.clear()
    }

    void "a comparison against #subquery with #operator, #negation, is #form as SQL compares: the person with no age is never selected, and a sum of no value is the 0 that MongoDB returns"() {
        given:
        seedTable()
        Number value = SUBQUERY_VALUES[subquery]
        Map<String, Integer> ages = ['a10': 10, 'b20': 20, 'c30': 30, 'zero': 0, 'ageless': null]
        // three-valued: a comparison with no age or with no value is unknown, and so is its negation
        Set<String> expected = ages.findAll { name, age ->
            age != null && value != null && (negation == 'plain' ? OPERATORS[operator].call(age, value) : !OPERATORS[operator].call(age, value))
        }.keySet()
        DetachedCriteria<AggSubPerson> sub = new DetachedCriteria<AggSubPerson>(AggSubPerson).build(SUBQUERIES[subquery])
        if (SUBQUERY_LIMITS[subquery] != null) {
            sub = sub.max(SUBQUERY_LIMITS[subquery])
        }
        String op = operator
        DetachedCriteria<AggSubPerson> query = new DetachedCriteria<AggSubPerson>(AggSubPerson).build(negation == 'plain' ?
                { "$op"('age', sub) } : { not { "$op"('age', sub) } })

        when:
        def outcome
        if (form == 'listed') {
            outcome = query.list()*.firstName as Set
        } else if (form == 'updated') {
            long updated = query.updateAll(firstName: 'changed')
            manager.session.clear()
            outcome = [count: updated, names: AggSubPerson.findAllByFirstName('changed').size()]
        } else {
            long deleted = query.deleteAll()
            manager.session.clear()
            outcome = [count: deleted, left: AggSubPerson.list()*.firstName as Set]
        }

        then:
        if (form == 'listed') {
            assert outcome == expected
        } else if (form == 'updated') {
            assert outcome == [count: expected.size() as long, names: expected.size()]
        } else {
            assert outcome == [count: expected.size() as long, left: (ages.keySet() - expected) as Set]
        }

        where:
        [subquery, operator, negation, form] << [SUBQUERIES.keySet().toList(), OPERATORS.keySet().toList(), ['plain', 'negated'], ['listed', 'updated', 'deleted']].combinations()
    }
}

@Entity
class AggSubPerson {
    String firstName
    Integer age
    AggSubAddress address

    static embedded = ['address']

    static constraints = {
        age nullable: true
        address nullable: true
    }
}

class AggSubAddress {
    String city
}

@Entity
class AggSubCity {
    String name
}

@Entity
class AggSubOwner {
    String name
}

@Entity
class AggSubPet {
    String name
    AggSubOwner owner
}

@Entity
class AggSubPlace {
    String postCode
}

@Entity
class AggSubHolder {
    String name
    AggSubPlace place

    static embedded = ['place']

    static constraints = {
        place nullable: true
    }
}
