/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import grails.gorm.annotation.Entity
import jakarta.persistence.criteria.JoinType
import org.hibernate.FetchMode
import spock.lang.Unroll

class RequestedJoinJunctionBlockSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinJunctionBlockClub, RequestedJoinJunctionBlockTeam)
    }

    void setup() {
        final club = new RequestedJoinJunctionBlockClub(name: 'Matching').save(failOnError: true)
        new RequestedJoinJunctionBlockTeam(name: 'Linked', club: club).save(failOnError: true)
        new RequestedJoinJunctionBlockTeam(name: 'Unlinked').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    @Unroll
    void 'an explicit INNER junction block retains its restriction with earlier identical request #earlierRequest'() {
        when:
        final page = RequestedJoinJunctionBlockTeam.createCriteria().list(max: 10, fetch: [club: JoinType.LEFT]) {
            if (earlierRequest) {
                join('club', JoinType.INNER)
            }
            or {
                club(0) {
                    eq('name', 'Matching')
                }
                isNull('club')
            }
        }
        final actual = [names: page.collect { it?.name }.sort(), total: page.totalCount]

        then:
        actual == [names: ['Linked'], total: 1]

        where:
        earlierRequest << [false, true]
    }

    @Unroll
    void 'an INNER join requested inside a junction next to #replacement lists #expected'() {
        given:
        final arguments = fetchArgument == null ? [max: 10] : [max: 10, fetch: [club: fetchArgument]]

        when:
        final page = RequestedJoinJunctionBlockTeam.createCriteria().list(arguments) {
            and {
                join('club', JoinType.INNER)
            }
            if (fetchArgument == null) {
                fetchMode('club', FetchMode.SELECT)
            }
        }
        final actual = [names: page.collect { it?.name }.sort(), total: page.totalCount]

        then:
        actual == expected

        where: 'a fetch mode replaces the join, and a lazy or select fetch argument leaves it, as on 8.0.x'
        replacement                    | fetchArgument || expected
        'a lazy fetch argument'        | 'lazy'        || [names: ['Linked'], total: 1]
        'a select fetch argument'      | 'select'      || [names: ['Linked'], total: 1]
        'an explicit fetchMode SELECT' | null          || [names: ['Linked', 'Unlinked'], total: 2]
    }
}

@Entity
class RequestedJoinJunctionBlockClub {
    String name
}

@Entity
class RequestedJoinJunctionBlockTeam {
    String name
    RequestedJoinJunctionBlockClub club

    static constraints = {
        club nullable: true
    }
}
