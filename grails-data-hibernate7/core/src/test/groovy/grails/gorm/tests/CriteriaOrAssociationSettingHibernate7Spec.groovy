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

import org.hibernate.Hibernate
import org.springframework.dao.InvalidDataAccessResourceUsageException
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
        datastore = new HibernateDatastore(config, OrClub, OrTeam, OrPlayer, OrTag, OrStadium, OrEmployee, OjTop, OjMid, OjLeaf, EcPerson)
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
    void 'an inner block keeps its join beside a block that names none, #order, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                assert OrTeam.createCriteria().list(block)*.name.sort() == ['Arsenal', 'Squad']
                assert OrTeam.createCriteria().count(block) == 2
                true
            }
        }

        where:
        [order, setting] << [['plain first', 'inner first'], [null, false, true]].combinations()
        block = order == 'plain first' ?
                { or { club { eq('name', 'Arsenal') }; club(0) { eq('name', 'Chelsea') }; eq('name', 'Unattached') } } :
                { or { club(0) { eq('name', 'Chelsea') }; club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }
    }

    @Unroll
    void 'an explicit alias with the name of an association is that alias in an or, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                new OrTeam(name: 'Sponsored', sponsor: new OrClub(name: 'Spurs').save(failOnError: true))
                        .save(failOnError: true, flush: true)
                datastore.currentSession.clear()
                Closure block = {
                    createAlias('sponsor', 'club', 0)
                    or { club { eq('name', 'Arsenal') }; eq('club.name', 'Spurs') }
                }
                assert OrTeam.createCriteria().list(block)*.name == rows
                assert OrTeam.createCriteria().count(block) == rows.size()
                true
            }
        }

        where:
        setting || rows
        null    || []
        false   || []
        true    || ['Sponsored']
    }

    @Unroll
    void 'a null test of a root identifier is a test of the foreign key, #shape, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                assert OrTeam.createCriteria().list(block)*.name.sort() == rows
                assert OrTeam.createCriteria().count(block) == rows.size()
                true
            }
        }

        where:
        [shape, setting] << [['outside an or', 'in an or'], [null, false, true]].combinations()
        block = shape == 'outside an or' ?
                { isNull('root.club.id') } :
                { or { isNull('root.club.id'); eq('name', 'Arsenal') } }
        rows = shape == 'outside an or' ? ['Empty', 'Unattached'] : ['Arsenal', 'Empty', 'Unattached']
    }

    @Unroll
    void 'a query after one that fails inside an or returns its own rows, through #api'() {
        given:
        start(true)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                Closure failing = { or { club { eq('name', 'Arsenal') }; eq('noSuchProperty', 'x') } }
                Exception failure = null
                try {
                    query.call(failing)
                }
                catch (Exception e) {
                    failure = e
                }
                assert failure != null
                assert query.call(BLOCKS['a to-one association'])*.name.sort() == ROWS['a to-one association'][1]
                true
            }
        }

        where:
        api << ['a criteria query', 'a detached criteria']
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
                'a null test'  : [['boss', 'orphan'], ['boss', 'orphan']],
                'a restriction': [['orphan', 'worker'], ['orphan', 'worker']],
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
                // a block that names a join type is not covered by the setting: a criteria query applies the join type it names, and a detached
                // criteria ignores it, with the setting as without it; a block of the same association that names none keeps the association required, as 8.0.x does
                assert query.call(block)*.name.unique().sort() == expected[api == 'a criteria query' ? 1 : 0]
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
                    [['Arsenal'], ['Arsenal']]],
    ]

    @Unroll
    void 'a join configured for the association, with a block that names none in an or, gives the rows it gives without the setting, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect: 'the configured left join is the join of the association, so both branches of the or match as they do with the setting off'
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                assert found(api)*.name.sort() == ['Arsenal', 'Unattached']
                true
            }
        }

        where:
        [api, setting] << [['a criteria query', 'a detached criteria'], [null, false, true]].combinations()
    }

    private static List found(String api) {
        api == 'a criteria query' ?
                OrTeam.createCriteria().list { join('club', JoinType.LEFT); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } :
                new DetachedCriteria(OrTeam).join('club', JoinType.LEFT).build { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }.list()
    }

    @Unroll
    void 'a left join given to a block in an or does not reach a block outside the or, #order, through a detached criteria, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert new DetachedCriteria(OrTeam).build(leakBlock(order)).list().isEmpty()
                true
            }
        }

        where:
        [order, setting] << [['the outer block first', 'the or first'], [null, false, true]].combinations()
    }

    @Unroll
    void 'a left join given to a block in an or is the join of the block outside the or, #order, through a criteria query, with the setting #setting'() {
        given:
        start(setting)

        expect: 'a criteria query takes the join type of an earlier block only, as 8.0.x does, with the setting as without it'
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert OrTeam.createCriteria().list(leakBlock(order))*.name == (order == 'the outer block first' ? [] : ['Unattached'])
                true
            }
        }

        where:
        [order, setting] << [['the outer block first', 'the or first'], [null, false, true]].combinations()
    }

    private static Closure leakBlock(String order) {
        order == 'the outer block first' ?
                { club { isNull('name') }; or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } :
                { or { club(1) { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; club { isNull('name') } }
    }

    @Unroll
    void 'a criterion on a dotted property requires the association, #shape, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        dottedFound(shape, api) == DOTTED[shape][1]

        where:
        [shape, api, setting] << [DOTTED.keySet().toList(), ['a criteria query', 'a detached criteria'], [null, false, true]]
                .combinations()
                .findAll { shape, api, setting -> !(api == 'a criteria query' && shape == DOTTED_LEFT_JOIN_OUTSIDE) }
    }

    @Unroll
    void 'a criterion on a dotted property takes the join of the block in the or, #shape, through a criteria query, with the setting #setting'() {
        given:
        start(setting)

        expect: 'the left join that a block in the or names does not reach a criterion outside it, as on 8.0.x and with the setting off'
        dottedFound(shape, 'a criteria query') == []

        where:
        [shape, setting] << [[DOTTED_LEFT_JOIN_OUTSIDE], [null, false, true]].combinations()
    }

    private static final String DOTTED_LEFT_JOIN_OUTSIDE = 'outside an or whose block names a left join'

    private static List<String> dottedFound(String shape, String api) {
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                Closure block = DOTTED[shape][0]
                (api == 'a criteria query' ? OrTeam.createCriteria().list(block) : new DetachedCriteria(OrTeam).build(block).list())*.name.sort()
            }
        }
    }

    private static final Map<String, List> DOTTED = [
            'outside the or'                          : [
                    { isNull('club.name'); or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } },
                    []],
            (DOTTED_LEFT_JOIN_OUTSIDE)                : [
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
    void 'a not or a dotted property in an or, #shape, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        notAndDottedFound(shape, api) == NOT_AND_DOTTED[shape][1][setting ? 1 : 0]

        where:
        [shape, api, setting] << [NOT_AND_DOTTED.keySet().toList(), ['a criteria query', 'a detached criteria'], [null, false, true]]
                .combinations()
                .findAll { shape, api, setting -> api == 'a criteria query' || shape != 'a join that the caller named' }
    }

    private List<String> notAndDottedFound(String shape, String api) {
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                Closure block = NOT_AND_DOTTED[shape][0]
                (api == 'a criteria query' ? OrTeam.createCriteria().list(block) : new DetachedCriteria(OrTeam).build(block).list())*.name.unique().sort()
            }
        }
    }

    private static final Map<String, List> NOT_AND_DOTTED = [
            'a not of a block'                         : [
                    { or { not { club { eq('name', 'Arsenal') } }; eq('name', 'Empty') } },
                    [['Squad'], ['Empty', 'Squad']]],
            'a not of a block and a criterion'         : [
                    { or { not { club { eq('name', 'Arsenal') }; eq('name', 'nobody') }; eq('name', 'Empty') } },
                    [['Squad'], ['Empty', 'Squad']]],
            'a not of a not'                           : [
                    { or { not { not { club { eq('name', 'Arsenal') } } }; eq('name', 'Empty') } },
                    [['Arsenal'], ['Arsenal', 'Empty']]],
            'a not in an and'                          : [
                    { or { and { not { club { eq('name', 'Arsenal') } }; ne('name', 'nobody') }; eq('name', 'Empty') } },
                    [['Squad'], ['Empty', 'Squad']]],
            'a not of an or'                           : [
                    { or { not { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') } }; eq('name', 'nobody') } },
                    [['Squad'], ['Squad', 'Unattached']]],
            'a not after an or of the same association': [
                    { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; not { club { eq('name', 'Arsenal') } } },
                    [[], []]],
            'an equality'                              : [
                    { or { eq('club.name', 'Arsenal'); eq('name', 'Unattached') } },
                    [['Arsenal'], ['Arsenal', 'Unattached']]],
            'a dotted property beside a block'         : [
                    { or { club { eq('name', 'Arsenal') }; eq('club.name', 'Chelsea'); eq('name', 'Unattached') } },
                    [['Arsenal', 'Squad'], ['Arsenal', 'Squad', 'Unattached']]],
            'a dotted null test beside a block'        : [
                    { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached'); isNull('club.name') } },
                    [['Arsenal'], ['Arsenal', 'Unattached']]],
            'a dotted null test'                       : [
                    { or { isNull('club.name'); eq('name', 'Empty') } },
                    [[], ['Empty']]],
            'a dotted inequality'                      : [
                    { or { ne('club.name', 'Arsenal'); eq('name', 'Empty') } },
                    [['Squad'], ['Empty', 'Squad']]],
            'a comparison with a dotted property'      : [
                    { or { eqProperty('club.name', 'name'); eq('name', 'Empty') } },
                    [['Arsenal'], ['Arsenal', 'Empty']]],
            'a dotted property of a collection'        : [
                    { or { eq('players.name', 'Squad A'); eq('name', 'Empty') } },
                    [['Squad'], ['Empty', 'Squad']]],
            'a dotted property in an and'              : [
                    { or { and { eq('club.name', 'Arsenal'); eq('name', 'Arsenal') }; eq('name', 'Empty') } },
                    [['Arsenal'], ['Arsenal', 'Empty']]],
            'a not of a dotted property'               : [
                    { or { not { eq('club.name', 'Arsenal') }; eq('name', 'Empty') } },
                    [['Squad'], ['Empty', 'Squad']]],
            'a null test on the association id'        : [
                    { or { isNull('club.id'); eq('name', 'Squad') } },
                    [['Squad'], ['Squad']]],
            'a dotted property before an or'           : [
                    { isNotNull('club.name'); or { eq('club.name', 'Arsenal'); eq('name', 'Empty') } },
                    [['Arsenal'], ['Arsenal']]],
            'a dotted property that starts at an alias': [
                    { createAlias('club', 'c'); or { eq('c.name', 'Arsenal'); eq('name', 'Empty') } },
                    [['Arsenal'], ['Arsenal']]],
            'a block that names an alias'              : [
                    { or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Empty') } },
                    [['Arsenal'], ['Arsenal']]],
            'a null test through a block alias'        : [
                    { or { club('c') { eq('name', 'Arsenal') }; isNull('c.name') } },
                    [['Arsenal'], ['Arsenal']]],
            'a block alias used after the or'          : [
                    { or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; isNull('c.name') },
                    [[], []]],
            'a null test through the root prefix'      : [
                    { or { club { eq('name', 'Arsenal') }; isNull('root.club.name') } },
                    [['Arsenal'], ['Arsenal']]],
            'the root prefix after an or'              : [
                    { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') }; isNull('root.club.name') },
                    [[], []]],
            'the root prefix in an or'                 : [
                    { or { eq('root.club.name', 'Arsenal'); eq('name', 'Empty') } },
                    [['Arsenal'], ['Arsenal', 'Empty']]],
            'a join that the caller named'             : [
                    { join('club', JoinType.LEFT); or { isNull('club.name'); eq('name', 'nobody') } },
                    [['Empty', 'Unattached'], ['Empty', 'Unattached']]],
    ]

    @Unroll
    void 'a where query negates an association comparison beside an or, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                List<OrTeam> found = OrTeam.where { !(club.name == 'Arsenal') || name == 'Empty' }.list()
                assert found*.name.sort() == (setting ? ['Empty', 'Squad'] : ['Squad'])
                true
            }
        }

        where:
        setting << [false, true]
    }

    @Unroll
    void 'a not inside a block in an or requires the association that it negates, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrPlayer.withNewSession {
            OrPlayer.withTransaction {
                createTeams()
                OrTeam.findByName('Unattached').addToPlayers(new OrPlayer(name: 'Loner')).save(failOnError: true, flush: true)
                List<OrPlayer> found = OrPlayer.createCriteria().list {
                    or { team { not { club { eq('name', 'Arsenal') } } }; eq('name', 'Squad A') }
                }
                assert found*.name.sort() == ['Squad A', 'Squad B', 'Squad C']
                true
            }
        }

        where:
        setting << [false, true]
    }

    @Unroll
    void 'a dotted property two associations past an alias requires them in an or, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrPlayer.withNewSession {
            OrPlayer.withTransaction {
                createTeams()
                OrTeam.findByName('Unattached').addToPlayers(new OrPlayer(name: 'Loner')).save(failOnError: true, flush: true)
                Closure block = { createAlias('team', 't'); or { isNull('t.club.name'); eq('name', 'nobody') } }
                List<OrPlayer> found = api == 'a criteria query' ?
                        OrPlayer.createCriteria().list(block) : new DetachedCriteria(OrPlayer).build(block).list()
                assert found.isEmpty()
                true
            }
        }

        where:
        [api, setting] << [['a criteria query', 'a detached criteria'], [null, false, true]].combinations()
    }

    @Unroll
    void 'a count with a dotted property in an or counts the rows that the list returns, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                Closure block = { or { eq('club.name', 'Arsenal'); eq('name', 'Unattached') } }
                int expected = setting ? 2 : 1
                assert OrTeam.createCriteria().count(block) == expected
                assert OrTeam.createCriteria().list(max: 10, block).totalCount == expected
                true
            }
        }

        where:
        setting << [false, true]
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

    @Unroll
    void 'a second block that gives its join type as a Long keeps its inner join, with the setting #setting'() {
        given:
        start(setting)
        Closure block = { or { club { eq('name', 'Arsenal') }; club(0L) { eq('name', 'Chelsea') }; eq('name', 'Unattached') } }

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                assert OrTeam.createCriteria().list(block)*.name.sort() == ['Arsenal', 'Squad']
                assert OrTeam.createCriteria().count(block) == 2
                true
            }
        }

        where:
        setting << [null, false, true]
    }

    @Unroll
    void 'a join type on a nested block is kept beside a dotted property, leaf(#joinType), #order, with the setting #setting'() {
        given:
        start(setting)
        Closure typed = { leaf(joinType) { eq('name', 'A') } }
        Closure block = {
            mid {
                or {
                    if (order == 'block first') {
                        typed.delegate = delegate
                        typed()
                        eq('leaf.name', 'B')
                    } else {
                        eq('leaf.name', 'B')
                        typed.delegate = delegate
                        typed()
                    }
                    eq('name', 'M')
                }
            }
        }

        expect:
        OjTop.withNewSession {
            OjTop.withTransaction {
                new OjTop(name: 'a', mid: new OjMid(name: 'x', leaf: new OjLeaf(name: 'A').save()).save()).save()
                new OjTop(name: 'b', mid: new OjMid(name: 'y', leaf: new OjLeaf(name: 'B').save()).save()).save()
                new OjTop(name: 'leafless', mid: new OjMid(name: 'M').save()).save(flush: true)
                datastore.currentSession.clear()
                assert OjTop.createCriteria().list(block)*.name.sort() == ['a', 'b']
                assert OjTop.createCriteria().count(block) == 2
                true
            }
        }

        where:
        [joinType, order, setting] << [[0, 1], ['block first', 'dotted first'], [null, false, true]].combinations()
    }

    @Unroll
    void 'an identifier through #property is not a foreign key of the queried entity in an or, with the setting #setting'() {
        given:
        start(setting)
        Closure block = { or { isNull(property); eq('name', 'nobody') } }

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                assert OrTeam.createCriteria().list(block).isEmpty()
                assert OrTeam.createCriteria().count(block) == 0
                assert new DetachedCriteria(OrTeam).build(block).list().isEmpty()
                true
            }
        }

        where:
        [property, setting] << [['root.players.id', 'root.tags.id', 'root.stadium.id', 'players.id'], [null, false, true]].combinations()
    }

    @Unroll
    void 'an unresolved property comparison through an association in an or is left out, with the setting #setting'() {
        given:
        start(setting)
        Closure block = { or { eqProperty('club.name', 'missing'); eq('name', 'Arsenal') } }

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                assert OrTeam.createCriteria().list(block)*.name == ['Arsenal']
                true
            }
        }

        where:
        setting << [null, false, true]
    }

    @Unroll
    void 'a block over a collection of basic values, #name, with the setting #setting'() {
        given:
        start(setting)
        Map<String, List> forms = [
            'block or name' : [{ or { kinds { eq('elements', EcRole.Phone) }; eq('name', 'k3') } }, ['k1'], ['k1', 'k3']],
            'block or block' : [{ or { kinds { eq('elements', EcRole.Email) }; kinds { eq('elements', EcRole.Phone) } } }, ['k1', 'k2'], ['k1', 'k2']],
            'in values or name' : [{ or { kinds { 'in'('elements', [EcRole.Phone]) }; eq('name', 'k3') } }, ['k1'], ['k1', 'k3']],
            'two restrictions of one element or name' : [{ or { kinds { eq('elements', EcRole.Email); eq('elements', EcRole.Phone) }; eq('name', 'k3') } }, [], ['k3']],
            'empty in or name' : [{ or { kinds { 'in'('elements', []) }; eq('name', 'k3') } }, [], ['k3']],
            'eq null or name' : [{ or { kinds { eq('elements', null) }; eq('name', 'k3') } }, [], ['k3']],
            'and inside or' : [{ or { and { kinds { eq('elements', EcRole.Phone) }; eq('name', 'k1') }; eq('name', 'k3') } }, ['k1'], ['k1', 'k3']],
            'not in or' : [{ or { not { kinds { eq('elements', EcRole.Email) } }; eq('name', 'k3') } }, ['k1'], ['k1', 'k3']],
            'not or' : [{ not { or { kinds { eq('elements', EcRole.Phone) }; eq('name', 'k2') } } }, ['k1'], ['k1', 'k3']],
            'isEmpty or name' : [{ or { isEmpty('kinds'); eq('name', 'k1') } }, ['k1', 'k3'], ['k1', 'k3']],
            'isNotEmpty or name' : [{ or { isNotEmpty('kinds'); eq('name', 'k3') } }, ['k1', 'k2', 'k3'], ['k1', 'k2', 'k3']],
            'block or isEmpty' : [{ or { kinds { eq('elements', EcRole.Phone) }; isEmpty('kinds') } }, ['k1'], ['k1', 'k3']],
        ]
        def (Closure criteria, List<String> unset, List<String> left) = forms[name]

        expect:
        EcPerson.withNewSession {
            EcPerson.withTransaction {
                new EcPerson(name: 'k1', kinds: [EcRole.Email, EcRole.Phone]).save()
                new EcPerson(name: 'k2', kinds: [EcRole.Email]).save()
                new EcPerson(name: 'k3').save(flush: true)
                datastore.currentSession.clear()
                assert EcPerson.createCriteria().list(criteria)*.name.unique().sort() == (setting ? left : unset)
                assert EcPerson.createCriteria().list([max: 10], criteria)*.name.unique().sort() == (setting ? left : unset)
                true
            }
        }

        where:
        [name, setting] << [['block or name', 'block or block', 'in values or name', 'two restrictions of one element or name', 'empty in or name', 'eq null or name', 'and inside or', 'not in or', 'not or', 'isEmpty or name', 'isNotEmpty or name', 'block or isEmpty'], [null, false, true]].combinations()
    }

    @Unroll
    void 'an update or a delete through an association in an or is refused and writes nothing, #form, #write, with the setting #setting'() {
        given:
        start(setting)
        Map<String, Closure> queries = [
            'a where query'       : { OrTeam.where { club.name == 'Arsenal' || name == 'Unattached' } },
            'a dotted property'   : { new DetachedCriteria(OrTeam).build { or { eq('club.name', 'Arsenal'); eq('name', 'Unattached') } } },
            'an association block': { new DetachedCriteria(OrTeam).build { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } },
        ]

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                try {
                    write == 'updateAll' ? queries[form].call().updateAll(name: 'hit') : queries[form].call().deleteAll()
                    assert false : 'the statement ran'
                } catch (InvalidDataAccessResourceUsageException ignored) {
                    // a statement cannot join
                }
                datastore.currentSession.clear()
                assert OrTeam.list()*.name.sort() == ['Arsenal', 'Empty', 'Squad', 'Unattached']
                true
            }
        }

        where:
        [form, write, setting] << [['a where query', 'a dotted property', 'an association block'], ['updateAll', 'deleteAll'], [null, false, true]].combinations()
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
    OrClub sponsor
    static hasMany = [players: OrPlayer, tags: OrTag]
    static hasOne = [stadium: OrStadium]
    static constraints = {
        stadium nullable: true
        club nullable: true
        sponsor nullable: true
    }
}

@Entity
class OrStadium {
    String name
    OrTeam team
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
