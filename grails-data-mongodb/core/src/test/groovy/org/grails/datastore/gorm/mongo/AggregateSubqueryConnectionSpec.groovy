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
import grails.mongodb.MongoEntity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.bson.types.ObjectId
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoSettings
import spock.lang.Shared

/**
 * The value that a comparison with an aggregate subquery selects is read on the connection that the subquery names, also when
 * the aggregate is the sum of a property that no row of the connection has a value of: that sum is the 0 that MongoDB returns, as
 * for the same sum read directly, and with no row at all there is no sum, so the comparison selects nobody, while the sum of the
 * other connection, which does have values, is a value to compare with.
 */
class AggregateSubqueryConnectionSpec extends AutoStartedMongoSpec {

    @Shared MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        Map config = [
            (MongoSettings.SETTING_URL)        : "mongodb://${mongoHost}:${mongoPort}/aggDefaultDb" as String,
            (MongoSettings.SETTING_CONNECTIONS): [
                    first : [url: "mongodb://${mongoHost}:${mongoPort}/aggFirstDb" as String],
                    second: [url: "mongodb://${mongoHost}:${mongoPort}/aggSecondDb" as String]
            ]
        ]
        this.datastore = new MongoDatastore(config, [AggConnPerson] as Class[])
    }

    void cleanupSpec() {
        datastore.close()
    }

    // the ages of the people of the first connection, which the outer query reads, and what the second connection holds
    private static final List<Integer> OUTER_AGES = [10, 40, 60]

    private static final Map<String, Closure> SECOND_CONNECTION = [
        'ages'          : { AggConnPerson.withConnection('second') { save(new AggConnPerson(name: 'x', age: 20), [flush: true]); save(new AggConnPerson(name: 'y', age: 30), [flush: true]) } },
        'no age'        : { AggConnPerson.withConnection('second') { save(new AggConnPerson(name: 'x'), [flush: true]) } },
        'nothing at all': { },
    ]

    private static final Map<String, Closure> OPERATORS = [
        '>' : { Object criteria, Object subquery -> criteria.gt('age', subquery) },
        '>=': { Object criteria, Object subquery -> criteria.ge('age', subquery) },
        '<' : { Object criteria, Object subquery -> criteria.lt('age', subquery) },
        '<=': { Object criteria, Object subquery -> criteria.le('age', subquery) },
    ]

    private static final Map<String, Closure> TESTS = [
        '>' : { int age, int sum -> age > sum },
        '>=': { int age, int sum -> age >= sum },
        '<' : { int age, int sum -> age < sum },
        '<=': { int age, int sum -> age <= sum },
    ]

    void "an age #operator the sum of the age on #connection, #negation, selects #expected"() {
        given:
        AggConnPerson.DB.drop()
        AggConnPerson.withConnection('second') { DB.drop() }
        OUTER_AGES.eachWithIndex { int age, int i -> new AggConnPerson(name: 'p' + i, age: age).save(flush: true, failOnError: true) }
        SECOND_CONNECTION[secondData].call()
        Closure compare = OPERATORS[operator]
        DetachedCriteria total = new DetachedCriteria(AggConnPerson)
        if (connection == 'the second connection') {
            total = total.withConnection('second')
        }
        total = total.build { projections { sum('age') } }

        when:
        List<AggConnPerson> found = new DetachedCriteria(AggConnPerson).build {
            if (negated) {
                not { compare.call(delegate, total) }
            } else {
                compare.call(delegate, total)
            }
        }.list()

        then:
        found*.age.sort() == expected

        where:
        [connection, secondData, operator, negated] << [
            [['the first connection', 'nothing at all'], ['the second connection', 'ages'], ['the second connection', 'no age'],
             ['the second connection', 'nothing at all']],
            OPERATORS.keySet().toList(), [false, true]].combinations().collect { List row -> [row[0][0], row[0][1], row[1], row[2]] }
        // the sum of the first connection is 110 and the one of the second is 50 with ages, and 0 for rows with no age, as MongoDB sums them; no row at all has no sum
        expectedSum = connection == 'the first connection' ? 110 : (secondData == 'ages' ? 50 : (secondData == 'no age' ? 0 : null))
        negation = negated ? 'negated' : 'plain'
        expected = expectedSum == null ? [] : OUTER_AGES.findAll { int age -> TESTS[operator].call(age, expectedSum) != negated }
    }

    // the rows, and the subquery over them, are on the second connection, and the default one holds people with no age at all
    private static final List<Integer> SECOND_AGES = [5, 20, 30]

    void "an age #operator the sum of the age on the connection that holds the rows, #negation, with no age on the default connection, selects #expected"() {
        given:
        AggConnPerson.DB.drop()
        AggConnPerson.withConnection('second') { DB.drop() }
        new AggConnPerson(name: 'ageless').save(flush: true, failOnError: true)
        AggConnPerson.withConnection('second') {
            SECOND_AGES.eachWithIndex { int age, int i -> save(new AggConnPerson(name: 's' + i, age: age), [flush: true]) }
        }
        Closure compare = OPERATORS[operator]
        DetachedCriteria total = new DetachedCriteria(AggConnPerson).withConnection('second').build { projections { sum('age') } }

        when:
        List<AggConnPerson> found = new DetachedCriteria(AggConnPerson).withConnection('second').build {
            if (negated) {
                not { compare.call(delegate, total) }
            } else {
                compare.call(delegate, total)
            }
        }.list()

        then:
        found*.age.sort() == expected

        where:
        [operator, negated] << [OPERATORS.keySet().toList(), [false, true]].combinations()
        negation = negated ? 'negated' : 'plain'
        expected = SECOND_AGES.findAll { int age -> TESTS[operator].call(age, 55) != negated }
    }
}

@Entity
class AggConnPerson implements MongoEntity<AggConnPerson> {
    ObjectId id
    String name
    Integer age

    static mapping = {
        connections 'first', 'second'
    }

    static constraints = {
        age nullable: true
        name nullable: true
    }
}
