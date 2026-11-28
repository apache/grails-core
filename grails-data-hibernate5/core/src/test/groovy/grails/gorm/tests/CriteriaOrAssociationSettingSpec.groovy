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

import org.hibernate.criterion.CriteriaSpecification
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.HibernateDatastore

/**
 * With {@code grails.gorm.leftJoinAssociationInOr}, an association block that is a branch of an {@code or} keeps the
 * instances without the association. Without it, the default, the block is an inner join and leaves them out. A
 * collection that such a block restricts holds all of its elements either way.
 */
@Issue('https://github.com/apache/grails-core/issues/16924')
class CriteriaOrAssociationSettingSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    private void start(Boolean setting) {
        Map<String, Object> config = ['dataSource.dbCreate': 'create-drop']
        if (setting != null) {
            config['grails.gorm.leftJoinAssociationInOr'] = setting
        }
        datastore = new HibernateDatastore(config, OrClub, OrTeam, OrPlayer, OrTag, OrEmployee)
    }

    private static void createTeams() {
        OrClub arsenal = new OrClub(name: 'Arsenal').save(failOnError: true)
        OrTeam squad = new OrTeam(name: 'Squad', club: new OrClub(name: 'Chelsea').save(failOnError: true))
        ['Squad A', 'Squad B', 'Squad C'].each { squad.addToPlayers(new OrPlayer(name: it)) }
        ['red', 'blue'].each { squad.addToTags(new OrTag(name: it).save(failOnError: true)) }
        squad.save(failOnError: true)
        new OrTeam(name: 'Arsenal', club: arsenal).save(failOnError: true)
        new OrTeam(name: 'Unattached').save(failOnError: true)
        new OrTeam(name: 'Empty').save(failOnError: true, flush: true)
    }

    private static final Map<String, Closure> BLOCKS = [
        'a to-one association'    : { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
        'a collection'            : { or { players { eq('name', 'Squad A') }; eq('name', 'Empty') } },
        'a collection in a table' : { or { tags { eq('name', 'red') }; eq('name', 'Empty') } },
    ]

    private static final Map<String, List<List<String>>> ROWS = [
        'a to-one association'    : [['Arsenal'], ['Arsenal', 'Unattached']],
        'a collection'            : [['Squad'], ['Empty', 'Squad']],
        'a collection in a table' : [['Squad'], ['Empty', 'Squad']],
    ]

    @Unroll
    void 'a block on #shape that is a branch of or, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                List<OrTeam> found = query.call(BLOCKS[shape])
                assert found*.name.unique().sort() == ROWS[shape][setting ? 1 : 0]
                OrTeam squad = found.find { it.name == 'Squad' }
                if (squad) {
                    assert squad.players*.name.sort() == ['Squad A', 'Squad B', 'Squad C']
                    assert squad.tags*.name.sort() == ['blue', 'red']
                }
                true
            }
        }

        where:
        [shape, api, setting] << [BLOCKS.keySet().toList(), ['a criteria query', 'a detached criteria'], [null, false, true]].combinations()
        query = api == 'a criteria query' ?
                { Closure block -> OrTeam.createCriteria().list(block) } :
                { Closure block -> new DetachedCriteria(OrTeam).build(block).list() }
    }

    @Unroll
    void 'a where query with || over #shape, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                List<OrTeam> found = shape == 'a to-one association' ?
                        OrTeam.where { club.name == 'Arsenal' || name == 'Unattached' }.list(arguments) :
                        OrTeam.where { players.name == 'Squad A' || name == 'Empty' }.list(arguments)
                assert found*.name.unique().sort() == ROWS[shape][setting ? 1 : 0]
                OrTeam squad = found.find { it.name == 'Squad' }
                if (squad) {
                    assert squad.players*.name.sort() == ['Squad A', 'Squad B', 'Squad C']
                }
                true
            }
        }

        where:
        [shape, setting, arguments] << [['a to-one association', 'a collection'], [false, true], [[:], [fetch: [players: 'join']]]].combinations()
    }

    @Unroll
    void 'a count and a paged list count the rows that the list returns, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                int expected = ROWS['a to-one association'][setting ? 1 : 0].size()
                assert OrTeam.createCriteria().count(BLOCKS['a to-one association']) == expected
                assert OrTeam.createCriteria().list(max: 10, BLOCKS['a to-one association']).totalCount == expected
                true
            }
        }

        where:
        setting << [false, true]
    }

    @Unroll
    void 'a block directly in a not requires the association, and an or inside a not does not, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert OrTeam.createCriteria().list { not { club { eq('name', 'Arsenal') }; eq('name', 'Empty') } }*.name == ['Squad']
                assert OrTeam.createCriteria().list { not { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') } } }*.name.sort() ==
                        (setting ? ['Squad', 'Unattached'] : ['Squad'])
                true
            }
        }

        where:
        setting << [false, true]
    }

    @Unroll
    void 'a block on an association of its own class in an or is left-joined as before, #shape, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrEmployee.withNewSession {
            OrEmployee.withTransaction {
                OrEmployee boss = new OrEmployee(name: 'boss').save(failOnError: true)
                new OrEmployee(name: 'worker', manager: boss).save(failOnError: true)
                new OrEmployee(name: 'orphan').save(failOnError: true, flush: true)
                assert OrEmployee.createCriteria().list(block)*.name.sort() == expected
                true
            }
        }

        where:
        [shape, setting] << [['an empty block', 'a null test', 'a restriction'], [null, false, true]].combinations()
        block = [
                'an empty block': { or { eq('name', 'orphan'); manager { } } },
                'a null test'   : { or { manager { isNull('name') }; eq('name', 'nobody') } },
                'a restriction' : { or { manager { eq('name', 'boss') }; eq('name', 'orphan') } },
        ][shape]
        expected = [
                'an empty block': ['orphan'],
                'a null test'   : ['boss', 'orphan'],
                'a restriction' : ['orphan', 'worker'],
        ][shape]
    }

    @Unroll
    void 'a collection of the own class that a block in an or restricts holds all of its elements, with the setting'() {
        given:
        start(true)

        expect:
        OrEmployee.withNewSession {
            OrEmployee.withTransaction {
                OrEmployee boss = new OrEmployee(name: 'boss').save(failOnError: true)
                ['first', 'second'].each { boss.addToReports(new OrEmployee(name: it)) }
                boss.save(failOnError: true, flush: true)
                datastore.currentSession.clear()
                List<OrEmployee> found = OrEmployee.createCriteria().list {
                    or { reports { eq('name', 'first') }; eq('name', 'nobody') }
                }
                assert found*.name.unique() == ['boss']
                assert found.first().reports*.name.sort() == ['first', 'second']
                true
            }
        }
    }

    @Unroll
    void 'a block that asks for the association still asks for it after #first, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrEmployee.withNewSession {
            OrEmployee.withTransaction {
                OrEmployee boss = new OrEmployee(name: 'boss').save(failOnError: true)
                new OrEmployee(name: 'worker', manager: boss).save(failOnError: true, flush: true)
                assert OrEmployee.createCriteria().list(block)*.name == ['worker']
                true
            }
        }

        where:
        [first, setting] << [['a plain block on its own class', 'a block that named a left join'], [false, true]].combinations()
        block = first == 'a plain block on its own class' ?
                { manager { }; manager(CriteriaSpecification.INNER_JOIN) { } } :
                { manager(CriteriaSpecification.LEFT_JOIN) { }; manager { } }
    }
}

@Entity
class OrClub {
    String name
}

@Entity
class OrTeam {
    String name
    OrClub club
    static hasMany = [players: OrPlayer, tags: OrTag]
    static constraints = {
        club nullable: true
    }
}

@Entity
class OrPlayer {
    String name
    static belongsTo = [team: OrTeam]
}

@Entity
class OrTag {
    String name
}

@Entity
class OrEmployee {
    String name
    OrEmployee manager
    static hasMany = [reports: OrEmployee]
    static mappedBy = [reports: 'manager']
    static constraints = {
        manager nullable: true
    }
}
