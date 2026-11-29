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
class CriteriaOrAssociationSettingHibernate7Spec extends Specification {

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
    void 'a block on an association of its own class in an or, #shape, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrEmployee.withNewSession {
            OrEmployee.withTransaction {
                OrEmployee boss = new OrEmployee(name: 'boss').save(failOnError: true)
                new OrEmployee(name: 'worker', manager: boss).save(failOnError: true)
                new OrEmployee(name: 'orphan').save(failOnError: true, flush: true)
                assert OrEmployee.createCriteria().list(block)*.name.sort() == expected[setting ? 1 : 0]
                true
            }
        }

        where:
        [shape, setting] << [['a null test', 'a restriction'], [null, false, true]].combinations()
        block = [
                'a null test'  : { or { manager { isNull('name') }; eq('name', 'orphan') } },
                'a restriction': { or { manager { eq('name', 'boss') }; eq('name', 'orphan') } },
        ][shape]
        expected = [
                'a null test'  : [[], ['orphan']],
                'a restriction': [['worker'], ['orphan', 'worker']],
        ][shape]
    }

    @Unroll
    void 'a join type given to a block in an or, #shape, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                assert query.call(block)*.name.unique().sort() == expected[setting ? 1 : 0]
                true
            }
        }

        where:
        [shape, api, setting] << [JOIN_TYPES.keySet().toList(), ['a criteria query', 'a detached criteria'], [null, false, true]].combinations()
        query = api == 'a criteria query' ?
                { Closure closure -> OrTeam.createCriteria().list(closure) } :
                { Closure closure -> new DetachedCriteria(OrTeam).build(closure).list() }
        block = JOIN_TYPES[shape][0]
        expected = JOIN_TYPES[shape][1]
    }

    private static final Map<String, List> JOIN_TYPES = [
            'an inner join'                 : [
                    { or { club(0) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                    [['Arsenal'], ['Arsenal']]],
            'a left join with a null test'  : [
                    { or { club(1) { isNull('name') }; eq('name', 'nobody') } },
                    [[], ['Empty', 'Unattached']]],
            'a left join beside a plain one': [
                    { or { club { eq('name', 'Arsenal') }; club(1) { isNull('name') } } },
                    [['Arsenal'], ['Arsenal', 'Empty', 'Unattached']]],
    ]

    @Unroll
    void 'a left join given to a block in an or does not reach a block outside the or, #order, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert query.call(block).isEmpty()
                true
            }
        }

        where:
        [order, api, setting] << [['the outer block first', 'the or first'], ['a criteria query', 'a detached criteria'], [null, false, true]].combinations()
        query = api == 'a criteria query' ?
                { Closure closure -> OrTeam.createCriteria().list(closure) } :
                { Closure closure -> new DetachedCriteria(OrTeam).build(closure).list() }
        block = order == 'the outer block first' ?
                { club { isNull('name') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } :
                { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; club { isNull('name') } }
    }

    @Unroll
    void 'a criterion on a dotted property requires the association, #shape, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert query.call(block)*.name.sort() == expected
                true
            }
        }

        where:
        [shape, api, setting] << [DOTTED.keySet().toList(), ['a criteria query', 'a detached criteria'], [null, false, true]].combinations()
        query = api == 'a criteria query' ?
                { Closure closure -> OrTeam.createCriteria().list(closure) } :
                { Closure closure -> new DetachedCriteria(OrTeam).build(closure).list() }
        block = DOTTED[shape][0]
        expected = DOTTED[shape][1]
    }

    private static final Map<String, List> DOTTED = [
            'outside the or'                          : [
                    { isNull('club.name'); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                    []],
            'outside an or whose block names a left join': [
                    { isNull('club.name'); or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                    []],
            'after the or'                            : [
                    { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; isNull('club.name') },
                    []],
            'beside the block in the or'              : [
                    { or { club { eq('name', 'Arsenal') }; isNull('club.name') } },
                    ['Arsenal']],
    ]

    @Unroll
    void 'a block in a not that is inside an or is a branch of it, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                Closure block = { or { not { club { eq('name', 'Arsenal') } }; eq('name', 'Empty') } }
                List<OrTeam> found = api == 'a criteria query' ?
                        OrTeam.createCriteria().list(block) : new DetachedCriteria(OrTeam).build(block).list()
                assert found*.name.sort() == (setting ? ['Empty', 'Squad', 'Unattached'] : ['Squad'])
                true
            }
        }

        where:
        [api, setting] << [['a criteria query', 'a detached criteria'], [null, false, true]].combinations()
    }

    @Unroll
    void 'a detached criteria with a join type on a block in an or does not fetch the association, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                List<OrTeam> found = new DetachedCriteria(OrTeam).build {
                    or { players(1) { eq('name', 'Squad A') }; eq('name', 'Empty') }
                }.list()
                OrTeam squad = found.find { it.name == 'Squad' }
                assert !Hibernate.isInitialized(squad.players)
                assert squad.players*.name.sort() == ['Squad A', 'Squad B', 'Squad C']
                true
            }
        }

        where:
        setting << [null, false, true]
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
