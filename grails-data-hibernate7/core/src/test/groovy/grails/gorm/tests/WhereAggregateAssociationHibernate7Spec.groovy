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
import spock.lang.PendingFeature
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

import org.grails.orm.hibernate.HibernateDatastore

/**
 * An aggregate in the block of an association is computed over the class of the association, as the same aggregate is
 * outside the block. The same scenario runs on Hibernate 5 in {@code WhereAggregateAssociationSpec}. It is pending on Hibernate 7,
 * which fails when the query runs for an aggregate on the right inside an association block, with or without the change (#17362).
 */
class WhereAggregateAssociationHibernate7Spec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(WaaReading, WaaCategory)

    void setup() {
        WaaReading.withNewTransaction {
            WaaReading.executeUpdate('delete from WaaReading')
            WaaCategory.executeUpdate('delete from WaaCategory')
            [1, 2, 3, 4, 10].each { Integer quantity ->
                WaaCategory category = new WaaCategory(qty: quantity).save(failOnError: true, flush: true)
                new WaaReading(qty: quantity * 100, category: category).save(failOnError: true, flush: true)
            }
        }
    }

    @PendingFeature(reason = 'Hibernate 7 fails when the query runs, with Cannot coerce DetachedCriteria to Integer, for an aggregate on the right inside an association block, with or without the change: #17362')
    void "an aggregate in the block of an association is computed over the class of the association"() {
        expect: 'the quantities of the categories are 1, 2, 3, 4 and 10, so the average is 4 and only the reading of the category 10 is above it'
        found(aboveAverageCategory()) == [1000]
        found(maximumCategory()) == [1000]
    }

    static DetachedCriteria<WaaReading> aboveAverageCategory() {
        WaaReading.where { category { qty > avg(qty) } }
    }

    static DetachedCriteria<WaaReading> maximumCategory() {
        WaaReading.where { category { qty == max(qty) } }
    }

    private static List<Integer> found(DetachedCriteria<WaaReading> query) {
        (WaaReading.withNewTransaction { query.list() } as List<WaaReading>)*.qty.sort()
    }
}

@Entity
class WaaReading {

    Integer qty
    WaaCategory category
}

@Entity
class WaaCategory {

    Integer qty
}
