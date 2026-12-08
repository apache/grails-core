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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

/**
 * An association block that names a join type inside {@code and}, {@code or} or {@code not} of a criteria query, next
 * to another block of the same association. Every block of an association uses one join. A block that names no join
 * type requires the association, so a later block inside a junction does not replace its join with a join type of
 * its own: the first block of the association decides the join, as with Hibernate 5. On 8.0.0 the join type of a
 * block inside a junction was ignored, so the earlier block required the association there as well.
 *
 * <p>The rows hold the same queries as the Hibernate 5 specification of this name; a row whose value differs from
 * Hibernate 5 gives the Hibernate 5 value in a comment. Outside a junction, a block that names a join type replaces
 * the join of an earlier block, where the first block decides with Hibernate 5.
 *
 * <p>A criterion on a dotted property through the association, such as {@code isNull('club.name')}, requires the
 * association as well, before or after the junction, so the join type of a block inside a junction is not applied
 * next to one, as on 8.0.0, unless the query requests a join type for the association. Hibernate 5 does not resolve
 * such a property in a criteria query, other than the identifier of the association.
 *
 * <p>A join type in the {@code fetch} argument does not replace the join of a block that names a join type, inside a
 * junction or not, also when an earlier block of the association decides the join. With Hibernate 5 it replaces the
 * join of every block.
 *
 * <p>The data: the club Arsenal with the team First and its player Bukayo, the club Chelsea with the team Second and
 * its player Cole, whose parent is First, the team Unattached without a club, sponsored by Chelsea, and its player Loose, and the player Free without a team.
 */
class CriteriaJunctionBlockJoinTypeSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(CriteriaJunctionBlockJoinTypeClub, CriteriaJunctionBlockJoinTypeTeam, CriteriaJunctionBlockJoinTypePlayer)
    }

    void setup() {
        CriteriaJunctionBlockJoinTypeClub arsenal = new CriteriaJunctionBlockJoinTypeClub(name: 'Arsenal').save(failOnError: true)
        CriteriaJunctionBlockJoinTypeClub chelsea = new CriteriaJunctionBlockJoinTypeClub(name: 'Chelsea').save(failOnError: true)
        CriteriaJunctionBlockJoinTypeTeam first = new CriteriaJunctionBlockJoinTypeTeam(name: 'First', club: arsenal).save(failOnError: true)
        CriteriaJunctionBlockJoinTypeTeam second = new CriteriaJunctionBlockJoinTypeTeam(name: 'Second', club: chelsea, parent: first).save(failOnError: true)
        CriteriaJunctionBlockJoinTypeTeam unattached = new CriteriaJunctionBlockJoinTypeTeam(name: 'Unattached', sponsor: chelsea).save(failOnError: true)
        new CriteriaJunctionBlockJoinTypePlayer(name: 'Bukayo', team: first).save(failOnError: true)
        new CriteriaJunctionBlockJoinTypePlayer(name: 'Cole', team: second).save(failOnError: true)
        new CriteriaJunctionBlockJoinTypePlayer(name: 'Loose', team: unattached).save(failOnError: true)
        new CriteriaJunctionBlockJoinTypePlayer(name: 'Free').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    /**
     * The names that a query lists, sorted, the number that it counts, or the name of the exception that it throws.
     */
    private static Object resultOf(Closure<?> query) {
        try {
            Object value = query.call()
            return value instanceof Number ? value : (value as List)*.name.sort()
        } catch (Exception e) {
            return e.class.simpleName
        }
    }

    @Unroll
    void '#description: #expected'() {
        expect:
        resultOf(query) == expected

        where:
        description | expected | query
        'default block, then or with left block'                                                            | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club { isNull('name') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'or with left block, then default block'                                                            | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; club { isNull('name') } } }
        'dotted isNull, then or with left block'                                                            | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { isNull('club.name'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } // Hibernate 5: QueryException
        'or with left block, then dotted isNull'                                                            | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; isNull('club.name') } } // Hibernate 5: QueryException
        'or with left block alone'                                                                          | ['First', 'Unattached']  | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'default block, then or with default block'                                                         | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club { isNull('name') }; or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'default block alone'                                                                               | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club { isNull('name') } } }
        'default block matching, then or with left block'                                                   | ['First']                | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club { like('name', '%') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'or with left block, then default block matching'                                                   | ['First']                | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; club { like('name', '%') } } }
        'default block and left block in one or'                                                            | ['Second']               | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club { eq('name', 'Chelsea') }; club(1) { isNull('name') } } } }
        'left block and default block in one or'                                                            | ['Second', 'Unattached'] | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { isNull('name') }; club { eq('name', 'Chelsea') } } } }
        'default block in or, then or with left block'                                                      | ['Second']               | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club { eq('name', 'Chelsea') }; eq('name', 'nobody') }; or { club(1) { isNull('name') }; eq('name', 'Second') } } }
        'default block, then and with left block'                                                           | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club { isNull('name') }; and { club(1) { isNull('name') } } } }
        'and with left block, then default block'                                                           | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { and { club(1) { isNull('name') } }; club { isNull('name') } } }
        'and with left block alone'                                                                         | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { and { club(1) { isNull('name') } } } }
        'default block, then not with left block'                                                           | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club { isNull('name') }; not { club(1) { eq('name', 'Arsenal') } } } }
        'not with left block alone'                                                                         | ['Second']               | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { not { club(1) { eq('name', 'Arsenal') } } } }
        'default block, then left block'                                                                    | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club { isNull('name') }; club(1) { isNull('name') } } } // Hibernate 5: []
        'left block, then default block'                                                                    | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club(1) { isNull('name') }; club { isNull('name') } } }
        'left block alone'                                                                                  | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club(1) { isNull('name') } } }
        'join left, then default block'                                                                     | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { join('club', JoinType.LEFT); club { isNull('name') } } }
        'join left, default block, or with inner block'                                                     | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { join('club', JoinType.LEFT); club { isNull('name') }; or { club(0) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'left block, then or with inner block'                                                              | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { club(1) { isNull('name') }; or { club(0) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'or with inner block, then left block'                                                              | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(0) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; club(1) { isNull('name') } } } // Hibernate 5: []
        'nested default blocks, then or with nested left block'                                             | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { club { isNull('name') } }; or { team { club(1) { eq('name', 'Arsenal') } }; eq('name', 'Loose') } } }
        'or with nested left block, then nested default blocks'                                             | ['Loose']                | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { or { team { club(1) { eq('name', 'Arsenal') } }; eq('name', 'Loose') }; team { club { isNull('name') } } } }
        'or with nested left block alone'                                                                   | ['Bukayo', 'Loose']      | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { or { team { club(1) { eq('name', 'Arsenal') } }; eq('name', 'Loose') } } }
        'default block with or with left block inside'                                                      | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { club { isNull('name') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } }
        'block with or with left block inside alone'                                                        | ['Bukayo', 'Loose']      | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } }
        'the count of default block, then or with left block'                                               | 0                        | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().count { club { isNull('name') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'the count of or with left block alone'                                                             | 2                        | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().count { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'a detached criteria with default block, then or with left block'                                   | []                       | { new DetachedCriteria(CriteriaJunctionBlockJoinTypeTeam).build { club { isNull('name') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }.list() }
        'a detached criteria with or with left block alone'                                                 | ['First']                | { new DetachedCriteria(CriteriaJunctionBlockJoinTypeTeam).build { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }.list() }
        'a left join in the fetch argument, with inner block'                                               | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list(fetch: [club: JoinType.LEFT]) { club(0) { isNull('name') } } } // Hibernate 5: [Unattached]
        'a left join in the fetch argument, with or with inner block'                                       | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list(fetch: [club: JoinType.LEFT]) { or { club(0) { isNull('name') }; eq('name', 'Unattached') } } } // Hibernate 5: [Unattached]
        'a left join in the fetch argument, with default block, then or with inner block'                   | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list(fetch: [club: JoinType.LEFT]) { club { isNull('name') }; or { club(0) { isNull('name') }; eq('name', 'Unattached') } } } // Hibernate 5: [Unattached]
        'a left join in the fetch argument, with default block, then or with left block'                    | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list(fetch: [club: JoinType.LEFT]) { club { isNull('name') }; or { club(1) { isNull('name') }; eq('name', 'Unattached') } } } // Hibernate 5: [Unattached]
        'a left join in the fetch argument, with default block alone'                                       | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list(fetch: [club: JoinType.LEFT]) { club { isNull('name') } } }
        'a left join in the fetch argument, with or with inner block, then default block'                   | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list(fetch: [club: JoinType.LEFT]) { or { club(0) { isNull('name') }; eq('name', 'Unattached') }; club { isNull('name') } } } // Hibernate 5: [Unattached]
        'nested dotted isNull, then block with or with left block inside'                                   | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { isNull('team.club.name'); team { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } } // Hibernate 5: QueryException
        'block with or with left block inside, then nested dotted isNull'                                   | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }; isNull('team.club.name') } } // Hibernate 5: QueryException
        'nested dotted isNull, then or with nested left block'                                              | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { isNull('team.club.name'); or { team { club(1) { eq('name', 'Arsenal') } }; eq('name', 'Loose') } } } // Hibernate 5: QueryException
        'or with nested left block, then nested dotted isNull'                                              | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { or { team { club(1) { eq('name', 'Arsenal') } }; eq('name', 'Loose') }; isNull('team.club.name') } } // Hibernate 5: QueryException
        'or with default block, join left, dotted isNull'                                                   | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; join('club', JoinType.LEFT); isNull('club.name') } } // Hibernate 5: QueryException
        'or with left block, and with join left, dotted isNull'                                             | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { isNull('name') } }; and { join('club', JoinType.LEFT) }; isNull('club.name') } } // Hibernate 5: QueryException
        'or with left block and join left, dotted isNull'                                                   | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { isNull('name') }; join('club', JoinType.LEFT) }; isNull('club.name') } } // Hibernate 5: QueryException
        'block with or with self-referencing block inside, then dotted isNull'                              | ['Bukayo', 'Loose']      | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { or { parent { isNull('name') } }; isNull('parent.name') } } } // Hibernate 5: QueryException
        'block with dotted isNull, then or with self-referencing block inside'                              | ['Bukayo', 'Loose']      | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { isNull('parent.name'); or { parent { isNull('name') } } } } } // Hibernate 5: QueryException
        'or with self-referencing block, then dotted isNull'                                                | ['First', 'Unattached']  | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { parent { isNull('name') } }; isNull('parent.name') } } // Hibernate 5: QueryException
        'block with or with left self-referencing block inside, then dotted isNull'                         | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { or { parent(1) { isNull('name') } }; isNull('parent.name') } } } // Hibernate 5: QueryException
        'alias of another association named as the association, or with left block, criterion on the alias' | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { createAlias('sponsor', 'club', 0); or { club(1) { isNull('name') } }; eq('club.name', 'Chelsea') } }
        'or with left block, criterion on an alias of another association named as the association'         | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { isNull('name') } }; createAlias('sponsor', 'club', 0); eq('club.name', 'Chelsea') } }
        'nested dotted isNull alone'                                                                        | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { isNull('team.club.name') } } // Hibernate 5: QueryException
        'dotted isNull in the or with the left block'                                                       | ['First']                | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; isNull('club.name'); eq('name', 'Unattached') } } } // Hibernate 5: QueryException
        'dotted eq, then or with left block'                                                                | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { eq('club.name', 'Chelsea'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } // Hibernate 5: QueryException
        'dotted like in another or, then or with left block'                                                | ['First']                | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { like('club.name', 'A%'); eq('name', 'Second') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } // Hibernate 5: QueryException
        'or with left block, join left, dotted isNull'                                                      | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; join('club', JoinType.LEFT); isNull('club.name') } } // Hibernate 5: QueryException
        'join left, dotted isNull, or with left block'                                                      | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { join('club', JoinType.LEFT); isNull('club.name'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } // Hibernate 5: QueryException
        'dotted isNull, then left block'                                                                    | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { isNull('club.name'); club(1) { isNull('name') } } } // Hibernate 5: QueryException
        'isNull of the association, then or with left block'                                                | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { isNull('club'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'or with left block, then isNull of the association'                                                | ['Unattached']           | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; isNull('club') } }
        'dotted id eq, then or with left block'                                                             | ['First']                | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { isNotNull('club.id'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }
        'dotted isNull in block, with or with left block'                                                   | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { isNull('club.name'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } } // Hibernate 5: QueryException
        'or with left block in block, then dotted isNull'                                                   | []                       | { CriteriaJunctionBlockJoinTypePlayer.createCriteria().list { team { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; isNull('club.name') } } } // Hibernate 5: QueryException
        'the count of dotted isNull, then or with left block'                                               | 0                        | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().count { isNull('club.name'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } // Hibernate 5: QueryException
        'dotted isNull alone'                                                                               | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { isNull('club.name') } } // Hibernate 5: QueryException
        'order by dotted, or with left block'                                                               | ['First', 'Unattached']  | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; order('club.name') } }
        'dotted isNull, then or with inner block'                                                           | []                       | { CriteriaJunctionBlockJoinTypeTeam.createCriteria().list { isNull('club.name'); or { club(0) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } } // Hibernate 5: QueryException
        'a detached criteria with dotted isNull, then or with left block'                                   | []                       | { new DetachedCriteria(CriteriaJunctionBlockJoinTypeTeam).build { isNull('club.name'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }.list() } // Hibernate 5: QueryException
    }
}

@Entity
class CriteriaJunctionBlockJoinTypeClub {
    String name
}

@Entity
class CriteriaJunctionBlockJoinTypeTeam {
    String name
    CriteriaJunctionBlockJoinTypeClub club
    CriteriaJunctionBlockJoinTypeClub sponsor
    CriteriaJunctionBlockJoinTypeTeam parent

    static constraints = {
        club nullable: true
        sponsor nullable: true
        parent nullable: true
    }
}

@Entity
class CriteriaJunctionBlockJoinTypePlayer {
    String name
    CriteriaJunctionBlockJoinTypeTeam team

    static constraints = {
        team nullable: true
    }
}
