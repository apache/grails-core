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

import org.hibernate.Hibernate
import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * A criteria query that declares an alias of each of two bags, and then calls {@code join} without a join type for
 * both bags inside {@code and}, {@code or} or {@code not}. An alias joins its association without fetching it, so
 * those calls fetch nothing either: the query does not fetch the two bags together, and leaves both collections to be
 * loaded when they are read. The initialization is observed before anything reads the rows.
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
 *     the Hibernate 7 TCK manager configures.</li>
 * </ul>
 */
class RequestedJoinJunctionAliasSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinJunctionAliasSquad, RequestedJoinJunctionAliasMember, RequestedJoinJunctionAliasCoach)
    }

    void setup() {
        new RequestedJoinJunctionAliasSquad(name: 's1')
                .addToMembers(name: 'm1')
                .addToMembers(name: 'm2')
                .addToCoaches(name: 'c1')
                .addToCoaches(name: 'c2')
                .save(failOnError: true)
        new RequestedJoinJunctionAliasSquad(name: 's2')
                .addToMembers(name: 'm3')
                .save(failOnError: true)
        new RequestedJoinJunctionAliasSquad(name: 's3')
                .addToCoaches(name: 'c3')
                .save(failOnError: true)
        new RequestedJoinJunctionAliasSquad(name: 's4')
                .addToMembers(name: 'm4')
                .addToCoaches(name: 'c4')
                .save(failOnError: true, flush: true)
        manager.session.clear()
    }

    /**
     * The query lists the two squads that have a member and a coach, without an exception, and both bags of each
     * are not loaded, with and without the calls of {@code join} inside the junction, as on 8.0.x. GORM for
     * Hibernate 5 on 7.0.x lists the same squads, without an exception and with both bags not loaded, with and without
     * the calls of {@code join}, which do not change its query; its aliases of two collections list the first squad
     * once for each pair of a member and a coach, four times, which 8.0.x and Hibernate 7 do not, and which the calls
     * of {@code join} do not change.
     */
    @Unroll
    void 'two aliases of bags and #calls inside #junction list the squads #expected with both bags not loaded'() {
        when:
        boolean joinInJunction = calls == 'join of both bags'
        List<RequestedJoinJunctionAliasSquad> rows = RequestedJoinJunctionAliasSquad.createCriteria().list {
            createAlias('members', 'm')
            createAlias('coaches', 'c')
            "$junction" {
                if (joinInJunction) {
                    join('members')
                    join('coaches')
                }
                if (junction == 'not') {
                    eq('name', 'absent')
                }
                else {
                    like('name', 's%')
                }
            }
        }
        List<Map> loaded = rows.collect { RequestedJoinJunctionAliasSquad squad ->
            [members: Hibernate.isInitialized(squad.members), coaches: Hibernate.isInitialized(squad.coaches)]
        }

        then:
        rows*.name.sort() == expected
        loaded == [[members: false, coaches: false]] * 5 // Hibernate 7: [[members: false, coaches: false]] * 2

        where:
        junction | calls
        'and'    | 'no join'
        'and'    | 'join of both bags'
        'or'     | 'no join'
        'or'     | 'join of both bags'
        'not'    | 'no join'
        'not'    | 'join of both bags'

        expected = ['s1', 's1', 's1', 's1', 's4'] // Hibernate 7: ['s1', 's4']
    }
}

@Entity
class RequestedJoinJunctionAliasSquad {
    String name
    Collection<RequestedJoinJunctionAliasMember> members
    Collection<RequestedJoinJunctionAliasCoach> coaches

    static hasMany = [members: RequestedJoinJunctionAliasMember, coaches: RequestedJoinJunctionAliasCoach]

    static mapping = {
        members lazy: true
        coaches lazy: true
    }
}

@Entity
class RequestedJoinJunctionAliasMember {
    String name

    static belongsTo = [squad: RequestedJoinJunctionAliasSquad]
}

@Entity
class RequestedJoinJunctionAliasCoach {
    String name

    static belongsTo = [squad: RequestedJoinJunctionAliasSquad]
}
