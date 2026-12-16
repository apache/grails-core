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

import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A static {@code list} of two teams, one with a club, with {@code max} 0 or 1, sorted by the name of the team or by
 * {@code bogus.name}, which names no property, with and without a join type for the club. The rows and the total of
 * the page are read in that order.
 *
 * <p>The same rows with Hibernate 5, with the values that Hibernate 5 returns; a row whose value differs from Hibernate
 * 7 gives the Hibernate 7 value in a comment. Hibernate 5 does not reject the sort by {@code bogus.name}: the page of
 * {@code max} 1 lists the team Alpha, and the page of {@code max} 0 without a join type lists no team, each with the
 * total 2, where Hibernate 7 fails with {@code Invalid sort property}.
 */
class RequestedJoinZeroPageSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinZeroPageTeam, RequestedJoinZeroPageClub)
    }

    void setup() {
        RequestedJoinZeroPageClub club = new RequestedJoinZeroPageClub(name: 'Club').save(failOnError: true)
        new RequestedJoinZeroPageTeam(name: 'Alpha', club: club).save(failOnError: true)
        new RequestedJoinZeroPageTeam(name: 'Bravo').save(failOnError: true, flush: true)
        RequestedJoinZeroPageTeam.withSession { it.clear() }
    }

    /**
     * A page of zero rows with a join type for the club runs no query for its rows, so it lists nothing and counts
     * both teams, also with the sort {@code bogus.name}, as GORM for Hibernate 5 on 7.0.x does, which drops a sort it
     * cannot read. The other pages with that sort are rejected as on 8.0.x; GORM for Hibernate 5 lists the first team
     * at {@code max} 1, and nothing at {@code max} 0, with a total of 2, so these three rows differ from it. A sort by
     * the name of a team gives an empty page of two teams, with and without the join type, on 8.0.x and with
     * Hibernate 5.
     */
    @Unroll
    void 'a static list with max #max, sort #sort and the fetch #fetch lists #rows of #total or fails with #failure'() {
        when:
        Map observed = [:]
        try {
            def page = RequestedJoinZeroPageTeam.list(max: max, sort: sort, fetch: fetch)
            observed.rows = page*.name
            observed.total = page.totalCount
        }
        catch (IllegalArgumentException e) {
            observed.failure = e.message
        }

        then:
        observed == (failure ? [failure: failure] : [rows: rows, total: total])

        where:
        sort         | max | fetch                 || rows | total | failure
        'bogus.name' | 0   | [club: JoinType.LEFT] || []   | 2     | null
        'bogus.name' | 1   | [club: JoinType.LEFT] || ['Alpha'] | 2 | null // Hibernate 7: null | null | 'Invalid sort property'
        'bogus.name' | 0   | [:]                   || []   | 2     | null // Hibernate 7: null | null | 'Invalid sort property'
        'bogus.name' | 1   | [:]                   || ['Alpha'] | 2 | null // Hibernate 7: null | null | 'Invalid sort property'
        'name'       | 0   | [club: JoinType.LEFT] || []   | 2     | null
        'name'       | 0   | [:]                   || []   | 2     | null
    }
}

@Entity
class RequestedJoinZeroPageTeam {
    String name
    RequestedJoinZeroPageClub club

    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinZeroPageClub {
    String name
}
