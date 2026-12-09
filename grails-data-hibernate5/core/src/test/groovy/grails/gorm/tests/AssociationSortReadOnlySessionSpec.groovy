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

import grails.gorm.tests.entities.Club
import grails.gorm.tests.entities.Contract
import grails.gorm.tests.entities.Player
import grails.gorm.tests.entities.Team
import jakarta.persistence.criteria.JoinType
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/**
 * With {@code hibernate.osiv.readonly}, a session bound without a transaction, as in a view with OSIV, loads the
 * instances of a sorted {@code findWhere} or {@code findAllWhere}, and of a {@code list} with a join type or a nested
 * path in the {@code fetch} argument, read-only, as it loads them without a sort or a join type.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows; Hibernate 5 returns the value of every row. The only adaptation is the TCK manager of
 * Hibernate 5.
 */
class AssociationSortReadOnlySessionSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.isTransactional = false
        manager.grailsConfig.hibernate.osiv.readonly = true
        manager.registerDomainClasses(Club, Team, Player, Contract)
    }

    void setup() {
        Team.withTransaction {
            new Team(name: 'First Team', club: new Club(name: 'Arsenal').save()).save()
            new Team(name: 'First Team', club: new Club(name: 'Chelsea').save()).save()
            new Team(name: 'First Team').save()
            Team.list().each { Team team ->
                final player = new Player(name: 'First Player', team: team)
                player.contract = new Contract(salary: 1000G, player: player)
                player.save()
            }
        }
        manager.hibernateSession.clear()
    }

    void '#method with #sort in a read-only session without a transaction loads read-only teams'() {
        when:
        final List<Team> teams = query.call()

        then: 'as without a sort'
        !teams.empty
        teams.every { manager.hibernateSession.isReadOnly(it) }

        when: 'the teams are renamed and a transaction commits'
        teams.each { it.name = 'Renamed Team' }
        Team.withTransaction { }
        manager.hibernateSession.clear()

        then: 'the change is not written'
        Team.countByName('First Team') == 3

        where:
        method         | sort               | query
        'findAllWhere' | 'no sort'          | { -> Team.findAllWhere([name: 'First Team']) }
        'findAllWhere' | 'a sort by name'   | { -> Team.findAllWhere([name: 'First Team'], [sort: 'name']) }
        'findAllWhere' | 'a sort by a club' | { -> Team.findAllWhere([name: 'First Team'], [sort: 'club.name']) }
        'findWhere'    | 'no sort'          | { -> [Team.findWhere([name: 'First Team'])] }
        'findWhere'    | 'a sort by name'   | { -> [Team.findWhere([name: 'First Team'], [sort: 'name'])] }
        'findWhere'    | 'a sort by a club' | { -> [Team.findWhere([name: 'First Team'], [sort: 'club.name'])] }
    }

    void 'list with #fetch in the fetch argument #paging in a read-only session without a transaction loads read-only instances'() {
        when:
        final List instances = query.call()

        then: 'as without a join type'
        instances.size() == size
        instances.every { manager.hibernateSession.isReadOnly(it) }

        when: 'the instances are renamed and a transaction commits'
        instances.each { it.name = 'Renamed' }
        Team.withTransaction { }
        manager.hibernateSession.clear()

        then: 'the change is not written'
        Team.countByName('Renamed') == 0
        Player.countByName('Renamed') == 0

        where:
        fetch                 | paging           | query                                                               || size
        'a left join'         | 'and no page'    | { -> Team.list(fetch: [club: JoinType.LEFT]) }                      || 3
        'a left join'         | 'and a page'     | { -> Team.list(fetch: [club: JoinType.LEFT], max: 10) }             || 3
        'a left join'         | 'and a sort'     | { -> Team.list(fetch: [club: JoinType.LEFT], sort: 'name') }        || 3
        'an inner join'       | 'and no page'    | { -> Team.list(fetch: [club: JoinType.INNER]) }                     || 2
        'a nested path'       | 'and no page'    | { -> Player.list(fetch: ['team.club': 'join']) }                    || 3
        'a nested path'       | 'and a page'     | { -> Player.list(fetch: ['team.club': 'join'], max: 10) }           || 3
        'a fetch mode'        | 'and no page'    | { -> Team.list(fetch: [club: 'join']) }                             || 3
    }
}
