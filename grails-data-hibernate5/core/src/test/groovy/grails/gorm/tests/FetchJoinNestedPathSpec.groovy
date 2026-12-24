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

import jakarta.persistence.criteria.JoinType

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A nested {@code fetch} path through an association mapped with {@code fetch: 'join'} uses one join for it, not one
 * for the mapping and one for the path. The rows are the same either way, so the SQL is read.
 */
@Issue('https://github.com/apache/grails-core/issues/14343')
class FetchJoinNestedPathSpec extends Specification {

    @Shared QueryLockSpec.SqlCapture sqlCapture = new QueryLockSpec.SqlCapture()

    @Shared @AutoCleanup HibernateDatastore hibernateDatastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver(
                    (Settings.SETTING_DB_CREATE): 'create-drop',
                    'hibernate.session_factory.statement_inspector': sqlCapture
            ),
            FnFlight, FnLocation, FnCountry
    )

    void setupSpec() {
        FnFlight.withTransaction {
            (1..3).each {
                new FnFlight(number: "F$it", destination: new FnLocation(city: "c$it").save()).save()
            }
        }
    }

    @Unroll
    void "a nested fetch path shares the join of the mapped association: #args"() {
        given:
        sqlCapture.clear()

        when:
        List<FnFlight> flights = FnFlight.withTransaction { FnFlight.list(args) }
        String select = sqlCapture.statements.find { it.contains('fn_flight') && !it.contains('count(') }

        then: 'the location table is joined as often as without the mapping'
        flights.size() == expected
        select.findAll(/(?i)join\s+fn_location\b/).size() == joins

        where:
        args                                             || expected | joins
        [fetch: ['destination.country': 'join']]         || 3        | 1
        [fetch: ['destination.country': JoinType.INNER]] || 0        | 2
        [fetch: ['destination.country': 'join'], max: 2] || 2        | 1
    }
}

@Entity
class FnCountry {
    String name
}

@Entity
class FnLocation {
    String city
    FnCountry country

    static constraints = {
        country nullable: true
    }
}

@Entity
class FnFlight {
    String number
    FnLocation destination

    static constraints = {
        destination nullable: true
    }

    static mapping = {
        destination fetch: 'join'
    }
}
