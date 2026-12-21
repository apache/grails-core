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
import grails.gorm.services.Service
import grails.gorm.services.Where
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.datastore.mapping.query.Restrictions

/**
 * A comparison with an aggregate of the entity in the {@code @Where} of a data service returns what the same {@code where}
 * query returns on MongoDB. The quantities are 1, 2, 3, 4 and 10, so the average is 4 and the maximum 10.
 */
class WhereServiceAggregateMongoSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses.add(WsamReading)
    }

    private static DetachedCriteria<WsamReading> aboveAverageQuery() {
        WsamReading.where { qty > avg(qty) }
    }

    private static DetachedCriteria<WsamReading> notMaximumQuery() {
        WsamReading.where { qty != max(qty) }
    }

    private WsamReadingService seed() {
        [1, 2, 3, 4, 10].each { new WsamReading(qty: it).save(flush: true, failOnError: true) }
        manager.session.clear()
        manager.session.datastore.getService(WsamReadingService)
    }

    void "a data service @Where compares with the average like the same where query"() {
        given:
        WsamReadingService service = seed()

        expect:
        service.aboveAverage()*.qty == [10]
        service.aboveAverage()*.qty == aboveAverageQuery().list()*.qty
    }

    void "a data service @Where with != the maximum returns every other instance like the same where query"() {
        given:
        WsamReadingService service = seed()

        expect:
        service.notMaximum()*.qty.sort() == [1, 2, 3, 4]
        service.notMaximum()*.qty.sort() == notMaximumQuery().list()*.qty.sort()
        service.countNotMaximum() == 4
    }

    void "a data service @Where delete with != the maximum keeps the maximum"() {
        given:
        WsamReadingService service = seed()

        when:
        service.deleteNotMaximum()

        then:
        WsamReading.list()*.qty == [10]
    }

    void "a data service @Where applies a criterion that the of block adds with add inside the aggregate, and a delete keeps the other rows"() {
        given:
        WsamReadingService service = seed()

        expect: 'the average of 1, 2, 3 and 4 is 2.5, and the average of all five would be 4'
        service.belowAverageOfAdded()*.qty.sort() == [1, 2]

        when:
        service.deleteBelowAverageOfAdded()

        then:
        WsamReading.list()*.qty.sort() == [3, 4, 10]
    }

    void "a data service @Where compares with the average of the instances that an of block keeps"() {
        given:
        WsamReadingService service = seed()

        expect: 'the average of the quantities below 10 is 2.5'
        service.aboveAverageOfBelowTen()*.qty.sort() == [3, 4, 10]
    }
}

@Entity
class WsamReading {

    Integer qty
}

@Service(WsamReading)
interface WsamReadingService {

    @Where({ qty > avg(qty) })
    List<WsamReading> aboveAverage()

    @Where({ qty != max(qty) })
    List<WsamReading> notMaximum()

    @Where({ qty != max(qty) })
    Number countNotMaximum()

    @Where({ qty != max(qty) })
    void deleteNotMaximum()

    @Where({ qty > avg(qty).of { qty < 10 } })
    List<WsamReading> aboveAverageOfBelowTen()

    @Where({ qty < avg(qty).of { add(Restrictions.lt('qty', 10)) } })
    List<WsamReading> belowAverageOfAdded()

    @Where({ qty < avg(qty).of { add(Restrictions.lt('qty', 10)) } })
    void deleteBelowAverageOfAdded()
}
