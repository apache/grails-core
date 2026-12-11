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

import java.lang.reflect.Proxy

import grails.gorm.annotation.Entity
import org.hibernate.Hibernate

import jakarta.persistence.criteria.JoinType

/**
 * The {@code fetchSize} argument of a call that requests a join type is read as that of a call without one, which
 * hands a negative one to the driver, where H2 rejects it, and the cursor that loads a collection after each row is
 * equal to itself.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is the {@code HibernateGormDatastoreSpec} of the Hibernate 5 module, which has the
 *     configuration of the Hibernate 7 one without the {@code ByteBuddyGroovyProxyFactory} proxy factory, which does
 *     not exist for Hibernate 5, and the manager is given the default mapping {@code id generator: 'identity'} that
 *     the Hibernate 7 TCK manager configures;</li>
 * <li>the cursor reads its instance with {@code get(0)}, as the {@code get()} of a Hibernate 5
 *     {@code ScrollableResults} returns the row as an array.</li>
 * </ul>
 */
class RequestedJoinFetchSizeAndCursorSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinFetchSizeAndCursorTeam, RequestedJoinFetchSizeAndCursorClub,
                RequestedJoinFetchSizeAndCursorMember)
    }

    void setup() {
        def club = new RequestedJoinFetchSizeAndCursorClub(name: 'club').save(failOnError: true)
        new RequestedJoinFetchSizeAndCursorClub(name: 'unmatched').save(failOnError: true)
        new RequestedJoinFetchSizeAndCursorTeam(name: 'A', active: true, club: club)
                .addToMembers(name: 'a1').addToMembers(name: 'a2').save(failOnError: true)
        new RequestedJoinFetchSizeAndCursorTeam(name: 'B', active: true)
                .addToMembers(name: 'b1').save(failOnError: true, flush: true)
        session.clear()
    }

    void '#api with fetchSize #fetchSize and #description: #expected'() {
        when:
        Map arguments = [fetchSize: fetchSize] + fetch
        String outcome
        try {
            List teams = api == 'list' ? RequestedJoinFetchSizeAndCursorTeam.list(arguments) :
                    RequestedJoinFetchSizeAndCursorTeam.findAllWhere([active: true], arguments)
            outcome = teams*.name.sort().toString()
        }
        catch (Exception e) {
            outcome = e.class.simpleName
        }

        then:
        outcome == expected

        where:
        api            | fetchSize         | description             | fetch                           || expected
        'list'         | 10                | 'no fetch'              | [:]                             || '[A, B]'
        'list'         | 0                 | 'no fetch'              | [:]                             || '[A, B]'
        'list'         | -1                | 'no fetch'              | [:]                             || 'DataIntegrityViolationException'
        'list'         | Integer.MIN_VALUE | 'no fetch'              | [:]                             || 'DataIntegrityViolationException'
        'list'         | 10                | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || '[A, B]'
        'list'         | 0                 | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || '[A, B]'
        'list'         | -1                | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || 'DataIntegrityViolationException'
        'list'         | Integer.MIN_VALUE | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || 'DataIntegrityViolationException'
        'findAllWhere' | 10                | 'no fetch'              | [:]                             || '[A, B]'
        'findAllWhere' | 0                 | 'no fetch'              | [:]                             || '[A, B]'
        'findAllWhere' | -1                | 'no fetch'              | [:]                             || 'DataIntegrityViolationException'
        'findAllWhere' | Integer.MIN_VALUE | 'no fetch'              | [:]                             || 'DataIntegrityViolationException'
        'findAllWhere' | 10                | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || '[A, B]'
        'findAllWhere' | 0                 | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || '[A, B]'
        'findAllWhere' | -1                | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || 'DataIntegrityViolationException'
        'findAllWhere' | Integer.MIN_VALUE | 'a requested left join' | [fetch: [club: JoinType.LEFT]]  || 'DataIntegrityViolationException'
    }

    void 'the cursor of a query that loads a collection after each row is equal to itself'() {
        when: 'the right join makes the cursor load the members after it has read a row'
        def cursor = RequestedJoinFetchSizeAndCursorTeam.createCriteria().scroll {
            join('club', JoinType.RIGHT)
            join('members', JoinType.LEFT)
        }
        boolean wrapped = Proxy.isProxyClass(cursor.getClass())
        boolean equalToItself = cursor.equals(cursor)
        boolean foundInSet = ([cursor] as Set).contains(cursor)
        List loaded = []
        try {
            while (cursor.next()) {
                def team = cursor.get(0)
                if (team != null) {
                    loaded << [name: team.name, members: Hibernate.isInitialized(team.members)]
                }
            }
        }
        finally {
            cursor.close()
        }

        then:
        !wrapped // Hibernate 7: wrapped
        equalToItself
        foundInSet
        loaded == [[name: 'A', members: true], [name: 'A', members: true]] // Hibernate 7: [[name: 'A', members: true]]
    }
}

@Entity
class RequestedJoinFetchSizeAndCursorTeam {
    String name
    boolean active
    RequestedJoinFetchSizeAndCursorClub club
    Collection<RequestedJoinFetchSizeAndCursorMember> members
    static hasMany = [members: RequestedJoinFetchSizeAndCursorMember]
    static constraints = {
        club nullable: true
    }
}

@Entity
class RequestedJoinFetchSizeAndCursorClub {
    String name
}

@Entity
class RequestedJoinFetchSizeAndCursorMember {
    String name
    static belongsTo = [team: RequestedJoinFetchSizeAndCursorTeam]
}
