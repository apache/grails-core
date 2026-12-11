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
package grails.gorm.tests

import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import grails.gorm.services.Where

import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * With the in-memory datastore, a comparison with an aggregate matches nothing when the queried entity has no
 * instances, in the {@code @Where} of a data service and in a {@code where} query.
 */
class WhereAggregateNoInstancesSpec extends Specification {

    @Shared @AutoCleanup SimpleMapDatastore datastore = new SimpleMapDatastore(WaniReading, WaniSubReading)

    @Shared WaniReadingService service

    void setupSpec() {
        service = datastore.getService(WaniReadingService)
    }

    void setup() {
        WaniReading.list()*.delete(flush: true)
    }

    void "a data service @Where with an average matches nothing when there are no instances"() {
        when:
        service.removeAboveAverage()

        then:
        service.aboveAverage() == []
        service.countAboveAverage() == 0
    }

    void "a where query with an average matches nothing when there are no instances"() {
        when:
        List<WaniReading> above = aboveAverageQuery().list()
        Number atMost = atMostAverageQuery().count()

        then:
        above == []
        atMost == 0
    }

    void "a comparison with an average matches nothing for a subclass without instances"() {
        given:
        new WaniReading(qty: 1).save(failOnError: true, flush: true)

        when:
        List<WaniSubReading> average = subclassAverageQuery().list()
        Number above = subclassAboveAverageQuery().count()

        then:
        average == []
        above == 0
    }

    void "a data service @Where with an average compares with the average of the instances"() {
        given:
        [1, 2, 3, 10].each { new WaniReading(qty: it).save(failOnError: true, flush: true) }

        expect:
        service.aboveAverage()*.qty == [10]
        service.countAboveAverage() == 1

        when:
        service.removeAboveAverage()

        then:
        WaniReading.list()*.qty.sort() == [1, 2, 3]
    }

    void "a data service @Where with an average runs when the body declares a local named #local"() {
        given:
        [1, 2, 3, 4, 10].each { new WaniReading(qty: it).save(failOnError: true, flush: true) }

        expect: 'the average is 4 and the local 9 is the other bound'
        call(service)*.qty == [10]

        where:
        local        | call
        '$subquery'  | { WaniReadingService s -> s.aboveAverageAndBodyLocal() }
        'threshold'  | { WaniReadingService s -> s.aboveAverageAndThreshold() }
    }

    static DetachedCriteria<WaniReading> aboveAverageQuery() {
        WaniReading.where { qty > avg(qty) }
    }

    static DetachedCriteria<WaniReading> atMostAverageQuery() {
        WaniReading.where { qty <= avg(qty) }
    }

    static DetachedCriteria<WaniSubReading> subclassAverageQuery() {
        WaniSubReading.where { qty == avg(qty) }
    }

    static DetachedCriteria<WaniSubReading> subclassAboveAverageQuery() {
        WaniSubReading.where { qty > avg(qty) }
    }
}

@Entity
class WaniReading {

    Integer qty
}

@Entity
class WaniSubReading extends WaniReading {
}

@Service(WaniReading)
interface WaniReadingService {

    @Where({ qty > avg(qty) })
    List<WaniReading> aboveAverage()

    @Where({ qty > avg(qty) })
    Number countAboveAverage()

    @Where({ qty > avg(qty) })
    void removeAboveAverage()

    @Where({
        def $subquery = 9
        qty > avg(qty) && qty > $subquery
    })
    List<WaniReading> aboveAverageAndBodyLocal()

    @Where({
        def threshold = 9
        qty > avg(qty) && qty > threshold
    })
    List<WaniReading> aboveAverageAndThreshold()
}
