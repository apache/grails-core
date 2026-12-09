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
 * A sort by a property of an association keeps the instances whose association is null. The
 * {@code grails.gorm.leftJoinAssociationSort} setting, which could keep them out before Grails 9, no longer exists: a
 * value configured for it changes nothing, and the datastore logs nothing about it.
 */
class AssociationSortDefaultSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    void 'with the removed setting #description, a sort by an association keeps the team without a club'() {
        given: 'a configuration with the removed setting as the table gives it'
        val config = [(Settings.SETTING_DB_CREATE): 'create-drop']
        if (setting != null) {
            config['grails.gorm.leftJoinAssociationSort'] = setting
        }
        val previousErrorStream = System.err
        val output = new ByteArrayOutputStream()
        val errorStream = new PrintStream(output, true, 'UTF-8')

        when: 'the datastore starts'
        System.setErr(errorStream)
        try {
            datastore = new HibernateDatastore(config, AssociationSortDefaultClub, AssociationSortDefaultTeam)
        }
        finally {
            System.setErr(previousErrorStream)
            errorStream.close()
        }

        and: 'a team with a club and a team without one are sorted by the name of their club through each query API'
        AssociationSortDefaultTeam.withTransaction {
            val arsenal = new AssociationSortDefaultClub(name: 'Arsenal').save(failOnError: true)
            new AssociationSortDefaultTeam(name: 'First', club: arsenal).save(failOnError: true)
            new AssociationSortDefaultTeam(name: 'Reserves').save(failOnError: true, flush: true)
        }
        val teamNames = AssociationSortDefaultTeam.withTransaction {
            [
                    AssociationSortDefaultTeam.list(sort: 'club.name'),
                    AssociationSortDefaultTeam.where { name != null }.list(sort: 'club.name'),
                    AssociationSortDefaultTeam.createCriteria().list { order('club.name') },
                    AssociationSortDefaultTeam.findAllByNameIsNotNull(sort: 'club.name'),
            ].collect { teams -> teams*.name.sort() }
        }
        val totalCount = AssociationSortDefaultTeam.withTransaction {
            AssociationSortDefaultTeam.list(max: 10, sort: 'club.name').totalCount
        }

        then: 'every API returns both teams, and a paged list counts them'
        teamNames == [['First', 'Reserves']] * 4
        totalCount == 2

        and: 'the datastore logs nothing about the setting'
        !output.toString('UTF-8').contains('leftJoinAssociationSort')

        where:
        setting | description
        null    | 'unset'
        true    | 'true'
        false   | 'false'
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
