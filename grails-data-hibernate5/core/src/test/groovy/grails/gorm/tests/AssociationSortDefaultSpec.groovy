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
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings

/**
 * The {@code grails.gorm.leftJoinAssociationSort} setting is on unless it is set to false, so a sort by a property of
 * an association keeps the instances whose association is null.
 */
class AssociationSortDefaultSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    void 'with the setting #description, a sort by an association #outcome the team without a club'() {
        given: 'a datastore with the setting as the table gives it'
        final config = [(Settings.SETTING_DB_CREATE): 'create-drop']
        if (setting != null) {
            config['grails.gorm.leftJoinAssociationSort'] = setting
        }
        datastore = new HibernateDatastore(config, AssociationSortDefaultClub, AssociationSortDefaultTeam)

        and: 'a team with a club and a team without one'
        AssociationSortDefaultTeam.withTransaction {
            final arsenal = new AssociationSortDefaultClub(name: 'Arsenal').save(failOnError: true)
            new AssociationSortDefaultTeam(name: 'First', club: arsenal).save(failOnError: true)
            new AssociationSortDefaultTeam(name: 'Reserves').save(failOnError: true, flush: true)
        }

        when: 'the teams are sorted by the name of their club through each query API'
        final teamNames = AssociationSortDefaultTeam.withTransaction {
            [
                    AssociationSortDefaultTeam.list(sort: 'club.name'),
                    AssociationSortDefaultTeam.where { name != null }.list(sort: 'club.name'),
                    AssociationSortDefaultTeam.createCriteria().list { order('club.name') },
                    AssociationSortDefaultTeam.findAllByNameIsNotNull(sort: 'club.name'),
            ].collect { teams -> teams*.name.sort() }
        }
        final totalCount = AssociationSortDefaultTeam.withTransaction {
            AssociationSortDefaultTeam.list(max: 10, sort: 'club.name').totalCount
        }

        then: 'every API returns the same teams, and a paged list counts the teams it returns'
        teamNames == [expected] * 4
        totalCount == expected.size()

        where:
        setting | description | outcome      || expected
        null    | 'unset'     | 'keeps'      || ['First', 'Reserves']
        true    | 'true'      | 'keeps'      || ['First', 'Reserves']
        false   | 'false'     | 'leaves out' || ['First']
    }
}

@Entity
class AssociationSortDefaultClub {

    String name
}

@Entity
class AssociationSortDefaultTeam {

    String name
    AssociationSortDefaultClub club

    static constraints = {
        club(nullable: true)
    }
}
