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
 * The plain dynamic form of an aggregate on the right of a comparison in a where query, with no data service. The
 * transformer names the receiver of the aggregate for every where query, so this form must keep building its subquery. It is
 * pending on Hibernate 7, which fails when the query runs for an aggregate on the right, with or without the change (#17362).
 */
class WhereAggregateDynamicHibernate7Spec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(WadItem)

    void setup() {
        WadItem.withNewTransaction {
            WadItem.executeUpdate('delete from WadItem')
            [1, 2, 3, 4, 10].each { Integer quantity ->
                new WadItem(qty: quantity).save(failOnError: true, flush: true)
            }
        }
    }

    @PendingFeature(reason = 'Hibernate 7 fails when the query runs, with Cannot coerce DetachedCriteria to Integer, for an aggregate on the right, with or without the change: #17362')
    void "a property above its average is found by the dynamic where query"() {
        expect: 'the quantities are 1, 2, 3, 4 and 10, so the average is 4 and only 10 is above it'
        found(aboveAverage()) == [10]
    }

    @PendingFeature(reason = 'Hibernate 7 fails when the query runs, with Cannot coerce DetachedCriteria to Integer, for an aggregate on the right, with or without the change: #17362')
    void "a property equal to its maximum is found by the dynamic where query"() {
        expect:
        found(maximum()) == [10]
    }

    @PendingFeature(reason = 'Hibernate 7 fails when the query runs, with Cannot coerce DetachedCriteria to Integer, for an aggregate on the right, with or without the change: #17362')
    void "a property below its average is found by the dynamic where query"() {
        expect: 'the quantities 1, 2 and 3 are below the average of 4, and 4 is not'
        found(belowAverage()) == [1, 2, 3]
    }

    static DetachedCriteria<WadItem> aboveAverage() {
        WadItem.where { qty > avg(qty) }
    }

    static DetachedCriteria<WadItem> maximum() {
        WadItem.where { qty == max(qty) }
    }

    static DetachedCriteria<WadItem> belowAverage() {
        WadItem.where { qty < avg(qty) }
    }

    private static List<Integer> found(DetachedCriteria<WadItem> query) {
        (WadItem.withNewTransaction { query.list() } as List<WadItem>)*.qty.sort()
    }
}

@Entity
class WadItem {

    Integer qty
}
