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
 * instances without the association when it is on an association to one entity. Without it, the default, the block is an inner join and leaves them out. A block on a collection
 * is an inner join either way.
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
        'a collection'            : [['Squad'], ['Squad']],
        'a collection in a table' : [['Squad'], ['Squad']],
    ]

    private static final Map<String, Closure> NEGATIONS = [
        'a block'              : { or { not { club { eq('name', 'Arsenal') } }; eq('name', 'Empty') } },
        'a block and a name'   : { or { not { club { eq('name', 'Arsenal') }; eq('name', 'nobody') }; eq('name', 'Empty') } },
        'a block in an and'    : { or { not { and { club { eq('name', 'Arsenal') }; eq('name', 'Arsenal') } }; eq('name', 'Empty') } },
        'a block in two nots'  : { or { not { not { club { eq('name', 'Arsenal') } } }; eq('name', 'Empty') } },
        'a block with a not'   : { or { club { not { eq('name', 'Arsenal') } }; eq('name', 'Empty') } },
    ]

    private static final Map<String, List<List<String>>> NEGATION_ROWS = [
        'a block'              : [['Squad'], ['Empty', 'Squad']],
        'a block and a name'   : [['Squad'], ['Empty', 'Squad']],
        'a block in an and'    : [['Squad'], ['Empty', 'Squad']],
        'a block in two nots'  : [['Arsenal'], ['Arsenal', 'Empty']],
        'a block with a not'   : [['Squad'], ['Empty', 'Squad']],
    ]

    private static final Map<String, Closure> AFTER_OR = [
        'a negated block'      : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; not { club { eq('name', 'Arsenal') } } },
        'an empty block'       : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; club { } },
        'a null test'          : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; club { isNull('name') } },
        'a block in an and'    : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; and { club { ne('name', 'nobody') } } },
        'a named null test'    : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; club('c') { isNull('name') } },
        'a named block'        : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; club('c') { ne('name', 'nobody') } },
        'a named negated block': { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; club('c') { not { eq('name', 'Arsenal') } } },
        'a named empty block'  : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; club('c') { } },
        'a named block in an and': { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; and { club('c') { ne('name', 'nobody') } } },
        'a named block before the or': { club('c') { ne('name', 'nobody') }; or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') } },
        'a collection with a named null test': { or { players { eq('name', 'Squad A') }; eq('name', 'Empty') }; players('p') { isNull('name') } },
        'a collection with a named block': { or { players { eq('name', 'Squad A') }; eq('name', 'Empty') }; players('p') { ne('name', 'nobody') } },
    ]

    /** the shapes that name the alias of a block, which the criteria builder does not take as an alias */
    private static final Set<String> NAMED_BLOCKS = AFTER_OR.keySet().findAll { it.contains('named') } as Set

    private static final Map<String, List<String>> AFTER_OR_ROWS = [
        'a negated block'      : [],
        'an empty block'       : ['Arsenal'],
        'a null test'          : [],
        'a block in an and'    : ['Arsenal'],
        'a named null test'    : [],
        'a named block'        : ['Arsenal'],
        'a named negated block': [],
        'a named empty block'  : ['Arsenal'],
        'a named block in an and': ['Arsenal'],
        'a named block before the or': ['Arsenal'],
        'a collection with a named null test': [],
        'a collection with a named block': ['Squad'],
    ]

    private static final List<String> CRITERIA_EMPTY = []
    private static final List<String> DETACHED_EMPTY = ['Arsenal', 'Squad']

    private static final Closure NULL_TEST_IN_OR = { or { club { isNull('name') }; eq('name', 'nobody') } }

    private static final Map<String, Closure> LEFT_JOIN_REQUESTS = [
        'join before the or in a criteria query' : { OrTeam.createCriteria().list { join('club', JoinType.LEFT); or { club { isNull('name') }; eq('name', 'nobody') } } },
        'join after the or in a criteria query'  : { OrTeam.createCriteria().list { or { club { isNull('name') }; eq('name', 'nobody') }; join('club', JoinType.LEFT) } },
        'the fetch argument of a criteria query' : { OrTeam.createCriteria().list(fetch: [club: JoinType.LEFT], NULL_TEST_IN_OR) },
        'a left alias in a criteria query'       : { OrTeam.createCriteria().list { createAlias('club', 'c', CriteriaSpecification.LEFT_JOIN); or { club { isNull('name') }; eq('name', 'nobody') } } },
        'a block that names the left join'       : { OrTeam.createCriteria().list { or { club(CriteriaSpecification.LEFT_JOIN) { isNull('name') }; eq('name', 'nobody') } } },
        'join of a detached criteria'            : { new DetachedCriteria(OrTeam).build(NULL_TEST_IN_OR).join('club', JoinType.LEFT).list() },
        'the fetch argument of a detached criteria' : { new DetachedCriteria(OrTeam).build(NULL_TEST_IN_OR).list(fetch: [club: JoinType.LEFT]) },
        'join of a where query'                  : { OrTeam.where { club.name == null || name == 'nobody' }.join('club', JoinType.LEFT).list() },
        'the fetch argument of a where query'    : { OrTeam.where { club.name == null || name == 'nobody' }.list(fetch: [club: JoinType.LEFT]) },
    ]

    @Unroll
    void 'a requested left join keeps the instances without the association for a null test, through #request, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                List<OrTeam> found = LEFT_JOIN_REQUESTS[request].call()
                assert found*.name.sort() == ['Empty', 'Unattached']
                true
            }
        }

        where:
        [request, setting] << [LEFT_JOIN_REQUESTS.keySet().toList(), [false, true]].combinations()
    }

    private static final Closure PLAYER_IN_OR = { or { players { eq('name', 'Squad A') }; eq('name', 'Empty') } }

    private static final Map<String, Closure> COLLECTION_LEFT_JOIN_REQUESTS = [
        'join before the or'            : { OrTeam.createCriteria().list { join('players', JoinType.LEFT); or { players { eq('name', 'Squad A') }; eq('name', 'Empty') } } },
        'join after the or'             : { OrTeam.createCriteria().list { or { players { eq('name', 'Squad A') }; eq('name', 'Empty') }; join('players', JoinType.LEFT) } },
        'the fetch argument'            : { OrTeam.createCriteria().list(fetch: [players: JoinType.LEFT], PLAYER_IN_OR) },
        'the fetch argument of a where query' : { OrTeam.where { players.name == 'Squad A' || name == 'Empty' }.list(fetch: [players: JoinType.LEFT]) },
    ]

    private static final Set<String> LEFT_UNFETCHED_REQUESTS = ['the fetch argument of a where query'] as Set

    @Unroll
    void 'a collection that the query requests a left join of is filled from that join, through #request, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                datastore.currentSession.clear()
                List<OrTeam> found = COLLECTION_LEFT_JOIN_REQUESTS[request].call()
                assert found*.name.unique().sort() == ['Empty', 'Squad']
                OrTeam squad = found.find { it.name == 'Squad' }
                if (request in LEFT_UNFETCHED_REQUESTS) {
                    // a where query that restricts a collection leaves it unfetched, with or without the setting: it loads
                    // all of its elements when it is read
                    assert !Hibernate.isInitialized(squad.players)
                    assert squad.players*.name.sort() == ['Squad A', 'Squad B', 'Squad C']
                }
                else {
                    assert Hibernate.isInitialized(squad.players)
                    assert squad.players*.name == ['Squad A']
                }
                true
            }
        }

        where:
        [request, setting] << [COLLECTION_LEFT_JOIN_REQUESTS.keySet().toList(), [false, true]].combinations()
    }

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

    void 'a join that only a projection made before the or stays a left join, through #request, with the setting #setting'() {
        given:
        start(setting)
        DetachedCriteria<OrTeam> projected = new DetachedCriteria(OrTeam).build { projections { property('club.name') } }

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                List found = request == 'the closure of list'
                        ? projected.list { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }
                        : projected.build { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } }.list()
                assert found.collect { String.valueOf(it) }.sort() == expected
                true
            }
        }

        where:
        request               | setting || expected
        'the closure of list' | true    || ['Arsenal', 'null']
        'the closure of list' | false   || ['Arsenal']
        'the closure of list' | null    || ['Arsenal']
        'one query'           | true    || ['Arsenal', 'null']
        'one query'           | false   || ['Arsenal']
        'one query'           | null    || ['Arsenal']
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
    void 'a not inside an or adds only the instances with the association, #shape, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert query.call(NEGATIONS[shape])*.name.sort() == NEGATION_ROWS[shape][setting ? 1 : 0]
                true
            }
        }

        where:
        [shape, api, setting] << [NEGATIONS.keySet().toList(), ['a criteria query', 'a detached criteria'], [false, true]].combinations()
        query = api == 'a criteria query' ?
                { Closure block -> OrTeam.createCriteria().list(block) } :
                { Closure block -> new DetachedCriteria(OrTeam).build(block).list() }
    }

    @Unroll
    void 'a where query with a negated comparison in || adds only the instances with the association, with the setting #setting'() {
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
    void 'a block outside an or requires the association also after one inside it, #shape, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert query.call(AFTER_OR[shape])*.name.sort() == AFTER_OR_ROWS[shape]
                true
            }
        }

        where:
        [shape, api, setting] << [AFTER_OR.keySet().toList(), ['a criteria query', 'a detached criteria'], [false, true]].combinations()
                .findAll { shapeOf, apiOf, settingOf -> apiOf == 'a detached criteria' || !NAMED_BLOCKS.contains(shapeOf) }
        query = api == 'a criteria query' ?
                { Closure block -> OrTeam.createCriteria().list(block) } :
                { Closure block -> new DetachedCriteria(OrTeam).build(block).list() }
    }

    private static final Map<String, Closure> NAMED_IN_OR = [
        'a named block beside an unnamed one'   : { or { club { eq('name', 'Arsenal') }; club('c') { isNull('name') }; eq('name', 'Empty') } },
        'a named block in an and in the or'     : { or { club { eq('name', 'Arsenal') }; and { club('c') { ne('name', 'nobody') } }; eq('name', 'Empty') } },
        'a negated named block in the or'       : { or { club { eq('name', 'Arsenal') }; not { club('c') { eq('name', 'Arsenal') } }; eq('name', 'Empty') } },
        'a named null test before the unnamed'  : { or { club('c') { isNull('name') }; club { eq('name', 'Arsenal') }; eq('name', 'Empty') } },
        'a named block in two ors'              : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; or { club('c') { isNull('name') }; eq('name', 'Unattached') } },
        'a named block in a second or'          : { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; or { club('c') { ne('name', 'nobody') }; eq('name', 'Empty') } },
    ]

    // a block that names an alias keeps the association required of the whole query, as the inner join did, whichever branch of the or makes the join first
    private static final Map<String, Map<Boolean, List<String>>> NAMED_IN_OR_ROWS = [
        'a named block beside an unnamed one'   : [(false): ['Arsenal'], (true): ['Arsenal']],
        'a named block in an and in the or'     : [(false): ['Arsenal', 'Squad'], (true): ['Arsenal', 'Squad']],
        'a negated named block in the or'       : [(false): ['Arsenal', 'Squad'], (true): ['Arsenal', 'Squad']],
        'a named null test before the unnamed'  : [(false): ['Arsenal'], (true): ['Arsenal']],
        'a named block in two ors'              : [(false): [], (true): []],
        'a named block in a second or'          : [(false): ['Arsenal'], (true): ['Arsenal']],
    ]

    @Unroll
    void 'a block that names an alias inside an or keeps the association required of the whole query, #shape, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert new DetachedCriteria(OrTeam).build(NAMED_IN_OR[shape]).list()*.name.sort() == NAMED_IN_OR_ROWS[shape][setting]
                true
            }
        }

        where:
        [shape, setting] << [NAMED_IN_OR.keySet().toList(), [false, true]].combinations()
    }

    @Unroll
    void 'a named block finds the same rows whether the unnamed block comes before it or after it in the or, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                List<String> unnamedFirst = new DetachedCriteria(OrTeam).build { or { club { eq('name', 'Arsenal') }; club('c') { isNull('name') }; eq('name', 'Empty') } }.list()*.name.sort()
                List<String> namedFirst = new DetachedCriteria(OrTeam).build { or { club('c') { isNull('name') }; club { eq('name', 'Arsenal') }; eq('name', 'Empty') } }.list()*.name.sort()
                assert unnamedFirst == namedFirst
                assert unnamedFirst == ['Arsenal']
                true
            }
        }

        where:
        setting << [false, true]
    }

    private static final Map<String, Closure> GRID_BRANCHES = [
        'unnamed block'        : { club { eq('name', 'Arsenal') } },
        'named null test'      : { club('c') { isNull('name') } },
        'named block'          : { club('c') { ne('name', 'nobody') } },
        'negated named block'  : { not { club('c') { eq('name', 'Arsenal') } } },
        'negated unnamed block': { not { club { eq('name', 'Arsenal') } } },
        'plain restriction'    : { eq('name', 'Empty') },
    ]

    private static final Map<String, Closure> GRID_CONTEXTS = [
        'alone'             : { Closure query -> query },
        'beside another or' : { Closure query ->
            return { Object criteria ->
                Object builder = delegate
                or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }
                Closure copy = (Closure) query.clone()
                copy.delegate = builder
                copy.resolveStrategy = Closure.DELEGATE_FIRST
                copy.call()
            }
        },
        'in an and'         : { Closure query ->
            return { Object criteria ->
                and {
                    Object builder = delegate
                    Closure copy = (Closure) query.clone()
                    copy.delegate = builder
                    copy.resolveStrategy = Closure.DELEGATE_FIRST
                    copy.call()
                    ne('name', 'nobody')
                }
            }
        },
    ]

    private static Closure orOf(List<String> branchNames) {
        List<Closure> branches = branchNames.collect { GRID_BRANCHES[it] }
        return { Object criteria ->
            or {
                Object builder = delegate
                branches.each { Closure branch ->
                    Closure copy = (Closure) branch.clone()
                    copy.delegate = builder
                    copy.resolveStrategy = Closure.DELEGATE_FIRST
                    copy.call()
                }
            }
        }
    }

    private static Map<List<String>, List<String>> gridRows(String context, List<String> combination) {
        Map<List<String>, List<String>> rows = [:]
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                combination.permutations().each { List<String> order ->
                    rows[order] = new DetachedCriteria(OrTeam).build(GRID_CONTEXTS[context].call(orOf(order))).list()*.name.sort()
                }
                true
            }
        }
        rows
    }

    @Unroll
    void 'every order of the branches of an or finds the same rows, #context, #combination, with the setting #setting'() {
        given:
        start(setting)

        when:
        Map<List<String>, List<String>> rows = gridRows(context, combination)

        then:
        rows.values().toSet().size() == 1

        where:
        [context, combination, setting] << [GRID_CONTEXTS.keySet().toList(),
                                            GRID_BRANCHES.keySet().toList().subsequences().findAll { it.size() == 3 }.toList(),
                                            [false, true]].combinations()
    }

    @Unroll
    void 'a combination with a block that names an alias finds what it found with the setting off, #context, #combination'() {
        given:
        start(false)
        Map<List<String>, List<String>> before = gridRows(context, combination)
        datastore.close()
        start(true)

        expect:
        gridRows(context, combination) == before

        where:
        [context, combination] << [GRID_CONTEXTS.keySet().toList(),
                                   GRID_BRANCHES.keySet().toList().subsequences().findAll { it.size() == 3 && it.any { name -> name.contains('named block') || name == 'named null test' } && it.any { name -> name.startsWith('named') || name.startsWith('negated named') } }.toList()].combinations()
    }

    private static final Map<String, List<Closure>> NAMED_AND_UNNAMED_TWINS = [
        'in an or in a not'             : [{ or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; not { or { club { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } },
                                           { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; not { or { club('c') { eq('name', 'Arsenal') }; eq('name', 'Unattached') } } }],
        'in a not in an or'             : [{ or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; or { not { club { eq('name', 'Arsenal') } }; eq('name', 'Unattached') } },
                                           { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; or { not { club('c') { eq('name', 'Arsenal') } }; eq('name', 'Unattached') } }],
        'in an and in an or'            : [{ or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; or { and { club { ne('name', 'nobody') } }; eq('name', 'Unattached') } },
                                           { or { club { eq('name', 'Arsenal') }; eq('name', 'Empty') }; or { and { club('c') { ne('name', 'nobody') } }; eq('name', 'Unattached') } }],
        'in a nested or'                : [{ or { club { eq('name', 'Arsenal') }; or { club { isNull('name') }; eq('name', 'Empty') } } },
                                           { or { club { eq('name', 'Arsenal') }; or { club('c') { isNull('name') }; eq('name', 'Empty') } } }],
    ]

    private static final Map<String, List<String>> NAMED_AS_BEFORE = [
        'in an or in a not': [],
        'in a not in an or': [],
        'in an and in an or': ['Arsenal'],
        'in a nested or': ['Arsenal'],
    ]

    @Unroll
    void 'a block that names an alias and reuses the left join finds what it found with the setting off, #shape, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                List<String> named = new DetachedCriteria(OrTeam).build(NAMED_AND_UNNAMED_TWINS[shape][1]).list()*.name.sort()
                assert named == NAMED_AS_BEFORE[shape]
                true
            }
        }

        where:
        [shape, setting] << [NAMED_AND_UNNAMED_TWINS.keySet().toList(), [false, true]].combinations()
    }

    @Unroll
    void 'a null test matches no missing association and an empty block in an or is unchanged, through #api, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OrTeam.withNewSession {
            OrTeam.withTransaction {
                createTeams()
                assert query.call({ or { club { isNull('name') }; eq('name', 'nobody') } })*.name == []
                assert query.call({ or { club { }; eq('name', 'Empty') } })*.name.sort() == emptyBlockRows
                true
            }
        }

        where:
        [api, setting] << [['a criteria query', 'a detached criteria'], [false, true]].combinations()
        query = api == 'a criteria query' ?
                { Closure block -> OrTeam.createCriteria().list(block) } :
                { Closure block -> new DetachedCriteria(OrTeam).build(block).list() }
        // the two APIs differ for an empty block with or without the setting
        emptyBlockRows = api == 'a criteria query' ? CRITERIA_EMPTY : DETACHED_EMPTY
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
