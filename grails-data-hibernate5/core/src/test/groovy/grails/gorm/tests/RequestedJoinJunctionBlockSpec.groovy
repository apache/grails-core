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
import org.hibernate.Hibernate
import spock.lang.Unroll

/**
 * A join type requested for an association inside a junction, next to a block, a fetch argument or a fetch mode of
 * the same association.
 *
 * <p>The features of the Hibernate 7 specification with the values that Hibernate 5 returns; a row whose value
 * differs from Hibernate 7 gives the Hibernate 7 value in a comment. With Hibernate 5, the INNER block of the club
 * inside {@code or}, next to a LEFT fetch argument, and the INNER join of the club inside {@code and}, next to a lazy
 * or a select fetch argument, list and count both teams. A block of the coaches without the junction, and a typed
 * block after it, page through the rows of the coaches and of the members that the sort joins, as the default block
 * after the junction does: s1 at each offset, with the coaches not loaded, and a total of 5.
 */
class RequestedJoinJunctionBlockSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinJunctionBlockClub, RequestedJoinJunctionBlockTeam, RequestedJoinJunctionBlockSquad,
                RequestedJoinJunctionBlockCoach, RequestedJoinJunctionBlockMember)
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
        actual == [names: ['Linked', 'Unlinked'], total: 2] // Hibernate 7: [names: ['Linked'], total: 1]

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
        'a lazy fetch argument'        | 'lazy'        || [names: ['Linked', 'Unlinked'], total: 2] // Hibernate 7: [names: ['Linked'], total: 1]
        'a select fetch argument'      | 'select'      || [names: ['Linked', 'Unlinked'], total: 2] // Hibernate 7: [names: ['Linked'], total: 1]
        'an explicit fetchMode SELECT' | null          || [names: ['Linked', 'Unlinked'], total: 2]
    }

    /**
     * A block of the coaches after {@code join('coaches', JoinType.INNER)} inside {@code and} joins the coaches without
     * fetching them, and the pages go through the rows of the coaches and of the members that the sort joins, which
     * the total counts, as with Hibernate 5. Without the junction, or with a typed block, the block fetches the
     * coaches and the pages go through the squads. 8.0.x paged a default block after the junction as the block
     * without it:
     * <table>
     * <tr><th>offset</th><th>8.0.x</th><th>here and with Hibernate 5</th></tr>
     * <tr><td>0</td><td>[s1], coaches loaded, total 2</td><td>[s1], coaches not loaded, total 5</td></tr>
     * <tr><td>1</td><td>[s4], coaches loaded, total 2</td><td>[s1], coaches not loaded, total 5</td></tr>
     * <tr><td>2</td><td>[], total 2</td><td>[s1], coaches not loaded, total 5</td></tr>
     * </table>
     */
    @Unroll
    void '#scenario at offset #offset lists #expectedNames of #expectedTotal with coachesLoaded=#coachesLoaded'() {
        given: 'a squad with two coaches and two members, and one with one of each'
        new RequestedJoinJunctionBlockSquad(name: 's1')
                .addToCoaches(name: 'c1')
                .addToCoaches(name: 'c2')
                .addToMembers(name: 'm1')
                .addToMembers(name: 'm2')
                .save(failOnError: true)
        new RequestedJoinJunctionBlockSquad(name: 's4')
                .addToCoaches(name: 'c4')
                .addToMembers(name: 'm4')
                .save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        final page = RequestedJoinJunctionBlockSquad.createCriteria().list(max: 1, offset: offset, sort: 'members.name') {
            if (scenario != 'no junction') {
                and {
                    join('coaches', JoinType.INNER)
                }
            }
            if (scenario == 'junction then typed block') {
                coaches(0) {
                    like('name', '%')
                }
            }
            else {
                coaches {
                    like('name', '%')
                }
            }
        }
        // observed before the collections are read and before the total is counted
        final List names = page.collect { it.name }
        final List coachesInitialized = page.collect { Hibernate.isInitialized(it.coaches) }
        final List membersInitialized = page.collect { Hibernate.isInitialized(it.members) }

        then:
        [names: names, coachesInitialized: coachesInitialized, membersInitialized: membersInitialized, total: page.totalCount] ==
                [names: expectedNames, coachesInitialized: expectedNames.collect { coachesLoaded },
                 membersInitialized: expectedNames.collect { false }, total: expectedTotal]

        where:
        scenario                      | offset || expectedNames | coachesLoaded | expectedTotal
        'junction then default block' | 0      || ['s1']        | false         | 5
        'junction then default block' | 1      || ['s1']        | false         | 5
        'junction then default block' | 2      || ['s1']        | false         | 5
        'no junction'                 | 0      || ['s1']        | false         | 5 // Hibernate 7: ['s1'] | true | 2
        'no junction'                 | 1      || ['s1']        | false         | 5 // Hibernate 7: ['s4'] | true | 2
        'no junction'                 | 2      || ['s1']        | false         | 5 // Hibernate 7: [] | true | 2
        'junction then typed block'   | 0      || ['s1']        | false         | 5 // Hibernate 7: ['s1'] | true | 2
        'junction then typed block'   | 1      || ['s1']        | false         | 5 // Hibernate 7: ['s4'] | true | 2
        'junction then typed block'   | 2      || ['s1']        | false         | 5 // Hibernate 7: [] | true | 2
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

@Entity
class RequestedJoinJunctionBlockSquad {
    String name
    Collection<RequestedJoinJunctionBlockCoach> coaches
    Collection<RequestedJoinJunctionBlockMember> members

    static hasMany = [coaches: RequestedJoinJunctionBlockCoach, members: RequestedJoinJunctionBlockMember]
}

@Entity
class RequestedJoinJunctionBlockCoach {
    String name

    static belongsTo = [squad: RequestedJoinJunctionBlockSquad]
}

@Entity
class RequestedJoinJunctionBlockMember {
    String name

    static belongsTo = [squad: RequestedJoinJunctionBlockSquad]
}
