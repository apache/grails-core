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
 * An association block that names an alias, such as {@code club('c') { ... }}, inside {@code and}, {@code or} or
 * {@code not} of a criteria query. Grails 8.0.0 accepted such a block inside a junction, and only there, and joined
 * its association with an inner join; the expected values of the queries that ran on 8.0.0 are the results of 8.0.0,
 * except after a block that names a left join, whose join an alias block of the same association then uses, as a
 * block without an alias does: 8.0.0 ignored the join type of a block inside a junction.
 *
 * The data: the club Arsenal with the team First and its player Bukayo, the club Chelsea with the team Second and its
 * player Cole, the team Unattached without a club, and the player Free without a team. Of the employees, boss manages
 * worker, and orphan has no manager, as boss has none.
 */
class CriteriaJunctionAliasBlockSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(CriteriaJunctionAliasBlockClub, CriteriaJunctionAliasBlockTeam,
                CriteriaJunctionAliasBlockPlayer, CriteriaJunctionAliasBlockEmployee)
    }

    void setup() {
        CriteriaJunctionAliasBlockClub arsenal = new CriteriaJunctionAliasBlockClub(name: 'Arsenal').save(failOnError: true)
        CriteriaJunctionAliasBlockTeam first = new CriteriaJunctionAliasBlockTeam(name: 'First', club: arsenal).save(failOnError: true)
        CriteriaJunctionAliasBlockClub chelsea = new CriteriaJunctionAliasBlockClub(name: 'Chelsea').save(failOnError: true)
        CriteriaJunctionAliasBlockTeam second = new CriteriaJunctionAliasBlockTeam(name: 'Second', club: chelsea).save(failOnError: true)
        new CriteriaJunctionAliasBlockTeam(name: 'Unattached').save(failOnError: true)
        new CriteriaJunctionAliasBlockPlayer(name: 'Bukayo', team: first).save(failOnError: true)
        new CriteriaJunctionAliasBlockPlayer(name: 'Cole', team: second).save(failOnError: true)
        new CriteriaJunctionAliasBlockPlayer(name: 'Free').save(failOnError: true)
        CriteriaJunctionAliasBlockEmployee boss = new CriteriaJunctionAliasBlockEmployee(name: 'boss').save(failOnError: true)
        new CriteriaJunctionAliasBlockEmployee(name: 'worker', manager: boss).save(failOnError: true)
        new CriteriaJunctionAliasBlockEmployee(name: 'orphan').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    @Unroll
    void 'the teams of a criteria query with #description are #expected'() {
        expect:
        CriteriaJunctionAliasBlockTeam.createCriteria().list(query)*.name.sort() == expected

        where:
        description                                       | expected
        'an alias block in or'                            | ['First']
        'an alias block in and'                           | ['First']
        'an alias block in not'                           | ['First']
        'an alias block in or that tests for null'        | []
        'an alias used after its block in or'             | ['First', 'Second']
        'an alias used after its block in and'            | ['First']
        'two alias blocks of one association in or'       | ['First', 'Second']
        'an alias block and then a plain block in or'     | ['First', 'Second']
        'a plain block and then an alias block in or'     | ['First', 'Second']
        'a plain block before or with an alias block'    | ['First', 'Second']
        'a plain block after or with an alias block'     | ['First', 'Second']
        'an alias block with a join type after the alias' | ['First']
        'a requested left join and an alias block in or'  | ['First', 'Unattached']
        'a requested inner join and an alias block in or' | ['First']
        'an alias block in and before or with a left block' | []
        'an alias block in and after or with a left block' | ['Unattached']
        'an alias block and then a left block in or'      | ['Second']
        'a left block and then an alias block in or'      | ['Second', 'Unattached']
        'a plain block before or with an alias block only' | []

        query << [
                { or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                { and { club('c') { eq('name', 'Arsenal') } } },
                { not { club('c') { eq('name', 'Chelsea') } } },
                { or { club('c') { isNull('name') }; eq('name', 'Unattached') } },
                { or { club('c') { isNotNull('name') }; eq('c.name', 'Arsenal') } },
                { and { club('c') { isNotNull('name') }; eq('c.name', 'Arsenal') } },
                { or { club('a') { eq('name', 'Arsenal') }; club('b') { eq('name', 'Chelsea') } } },
                { or { club('c') { eq('name', 'Arsenal') }; club { eq('name', 'Chelsea') } } },
                { or { club { eq('name', 'Arsenal') }; club('c') { eq('name', 'Chelsea') } } },
                { club { isNotNull('name') }; or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Second') } },
                { or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Second') }; club { isNotNull('name') } },
                { or { club('c', 1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                { join('club', JoinType.LEFT); or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                { join('club', JoinType.INNER); or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                { and { club('c') { isNull('name') } }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; and { club('c') { isNull('name') } } },
                { or { club('c') { eq('name', 'Chelsea') }; club(1) { isNull('name') } } },
                { or { club(1) { isNull('name') }; club('c') { eq('name', 'Chelsea') } } },
                { club { isNull('name') }; or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }
        ]
    }

    @Unroll
    void 'the players of a criteria query with #description are #expected'() {
        expect:
        CriteriaJunctionAliasBlockPlayer.createCriteria().list(query)*.name.sort() == expected

        where:
        description                                     | expected
        'an alias block in an alias block in or'        | ['Bukayo']
        'an alias block in a plain block in or'         | ['Bukayo']
        'an alias block in or in a plain block'         | ['Bukayo', 'Cole']
        'an alias block in or in an alias block in and' | ['Bukayo', 'Cole']

        query << [
                { or { team('t') { club('c') { eq('name', 'Arsenal') } }; eq('name', 'Free') } },
                { or { team { club('c') { eq('name', 'Arsenal') } }; eq('name', 'Free') } },
                { team { or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Second') } } },
                { and { team('t') { or { club('c') { eq('name', 'Chelsea') }; eq('name', 'First') } } } }
        ]
    }

    /**
     * An alias block of an association of the queried class itself is joined with an inner join inside a junction, as
     * on 8.0.0 and as by a detached criteria, so the junction does not match the employees without a manager. A block
     * that names no alias is joined with a left join there.
     */
    @Unroll
    void 'the employees of a #kind with #description are #expected'() {
        expect:
        (kind == 'criteria query' ? CriteriaJunctionAliasBlockEmployee.createCriteria().list(query) :
                new DetachedCriteria(CriteriaJunctionAliasBlockEmployee).build(query).list())*.name.sort() == expected

        where:
        kind                | description                                                | expected
        'criteria query'    | 'a self-referencing alias block in or that tests for null' | []
        'criteria query'    | 'a self-referencing alias block in or'                     | ['worker']
        'detached criteria' | 'a self-referencing alias block in or that tests for null' | []
        'detached criteria' | 'a self-referencing alias block in or'                     | ['worker']
        'criteria query'    | 'a self-referencing block without an alias in or'          | ['orphan', 'worker']

        query << [
                { or { manager('m') { isNull('name') }; eq('name', 'nobody') } },
                { or { manager('m') { eq('name', 'boss') }; eq('name', 'orphan') } },
                { or { manager('m') { isNull('name') }; eq('name', 'nobody') } },
                { or { manager('m') { eq('name', 'boss') }; eq('name', 'orphan') } },
                { or { manager { eq('name', 'boss') }; eq('name', 'orphan') } }
        ]
    }

    /**
     * A block that names an alias names no join type, so a join type in the fetch argument replaces its join, as it
     * replaces the join of a block that names neither, also next to such a block. A block that names a join type
     * keeps the join of the association from being replaced.
     */
    @Unroll
    void 'the teams of a criteria query with a left join in the fetch argument and #description are #expected'() {
        expect:
        CriteriaJunctionAliasBlockTeam.createCriteria().list(fetch: [club: JoinType.LEFT], query)*.name.sort() == expected

        where:
        description                                   | expected
        'an alias block in or'                        | ['Unattached']
        'an alias block in and'                       | ['Unattached']
        'a plain block, then an alias block in or'    | ['Unattached']
        'an alias block in or, then a plain block'    | ['Unattached']
        'an alias block in or, then an inner block'   | []

        query << [
                { or { club('c') { isNull('name') }; eq('name', 'Unattached') } },
                { and { club('c') { isNull('name') } } },
                { club { isNull('name') }; or { club('c') { isNull('name') }; eq('name', 'Unattached') } },
                { or { club('c') { isNull('name') }; eq('name', 'Unattached') }; club { isNull('name') } },
                { or { club('c') { isNull('name') }; eq('name', 'Unattached') }; or { club(0) { isNull('name') }; eq('name', 'Unattached') } },
        ]
    }

    void 'get and count take an alias block in or'() {
        expect:
        CriteriaJunctionAliasBlockTeam.createCriteria().get {
            or { club('c') { eq('name', 'Arsenal') } }
        }.name == 'First'
        CriteriaJunctionAliasBlockTeam.createCriteria().count {
            or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') }
        } == 1
    }

    void 'a detached criteria takes an alias block in or'() {
        expect:
        new DetachedCriteria(CriteriaJunctionAliasBlockTeam).build {
            or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') }
        }.list()*.name == ['First']
    }

    /**
     * The two queries that an alias block inside a junction did not run as on 8.0.0: the alias did not resolve inside
     * its own block, and an order in the block was ignored, as it was in every block.
     */
    void 'an alias block in or resolves its alias and applies its order'() {
        expect:
        CriteriaJunctionAliasBlockTeam.createCriteria().list {
            or { club('c') { eq('c.name', 'Arsenal') }; eq('name', 'Unattached') }
        }*.name == ['First']
        CriteriaJunctionAliasBlockTeam.createCriteria().list {
            or { club('c') { isNotNull('name'); order('name', 'desc') } }
        }*.name == ['Second', 'First']
        CriteriaJunctionAliasBlockTeam.createCriteria().list {
            or { club('c') { like('name', '%'); order('c.name', 'desc') }; eq('name', 'Unattached') }
        }*.name == ['Second', 'First']
    }

    @Unroll
    void 'a criteria query with #description is rejected'() {
        when:
        queried.createCriteria().list(query)

        then:
        thrown(MissingMethodException)

        where:
        description                                     | queried
        'an alias block outside a junction'             | CriteriaJunctionAliasBlockTeam
        'an alias block in a block outside a junction'  | CriteriaJunctionAliasBlockPlayer
        'an alias of a property that is no association' | CriteriaJunctionAliasBlockTeam

        query << [
                { club('c') { eq('name', 'Arsenal') } },
                { team { club('c') { eq('name', 'Arsenal') } } },
                { or { name('n') { eq('name', 'Arsenal') } } }
        ]
    }
}

@Entity
class CriteriaJunctionAliasBlockClub {
    String name
}

@Entity
class CriteriaJunctionAliasBlockTeam {
    String name
    CriteriaJunctionAliasBlockClub club

    static constraints = {
        club nullable: true
    }
}

@Entity
class CriteriaJunctionAliasBlockPlayer {
    String name
    CriteriaJunctionAliasBlockTeam team

    static constraints = {
        team nullable: true
    }
}

@Entity
class CriteriaJunctionAliasBlockEmployee {
    String name
    CriteriaJunctionAliasBlockEmployee manager

    static constraints = {
        manager nullable: true
    }
}
