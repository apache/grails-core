/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.grails.data.testing.tck.tests

import grails.gorm.DetachedCriteria

import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.GridAddress
import org.apache.grails.data.testing.tck.domains.GridMember
import org.apache.grails.data.testing.tck.domains.GridTeam
import spock.lang.IgnoreIf

/**
 * The criteria grid: every criteria that a small grammar builds, run against one set of members, through each way a user
 * writes it, and compared with what a reference evaluator says it returns.
 *
 * <p>The grid has four dimensions. The <b>criterion</b> is {@code eq}, {@code ne}, {@code inList}, {@code isNull} or
 * {@code isNotNull}. The <b>property kind</b> says what the name means: a plain value, a plain value that may be null, the
 * identifier, an association given as an entity, an association given as its id ({@code team.id}), a property of the
 * association written as a dotted name or as a block, and an embedded value written as a dotted name or as a block. The
 * <b>nesting</b> is the top level, {@code not}, {@code or} and {@code and} of one or two criteria, and a group of groups.
 * The <b>entry point</b> is a criteria builder and a detached criteria.</p>
 *
 * <p>The reference evaluator follows SQL three-valued logic, and is the same for every store: a condition on a value that is
 * not there is unknown, an unknown that is negated is still unknown, and only a row for which the whole criteria is true is
 * returned. A store that returns the null rows for {@code ne} therefore differs from it, and lists those cells. The three
 * association kinds mean the same thing to it, and so do the two ways to write a property of an association; a store that
 * answers them differently is resolving the property name differently, which is what the grid is there to show.</p>
 *
 * <p>A cell is one criteria through one entry point. A store lists, in {@code criteria-grid-differences.txt} on its test
 * classpath, the cells whose answer is not the evaluator's, one per line: the cell, the answer of the store, and how that
 * answer compares with Hibernate 5 ({@code hibernate5-reference} in the file of Hibernate 5 itself,
 * {@code same-as-hibernate5} or {@code differs-from-hibernate5} elsewhere). The answer is the positions of the members that
 * are returned, or {@code THROWS} and the type of the error. A group that is answered as its own criteria are, with the
 * answers the store gives them, is explained by those criteria, which are listed, and is not listed again; a group that is
 * not is a difference in how the store combines criteria, and is listed. The spec fails for a cell that differs and is not
 * listed, for a listed cell that now agrees, and for a listed cell that gives another answer than the one listed.</p>
 *
 * <p>The answer of every cell is written to {@code build/criteria-grid/<store>.tsv} so that stores can be compared with each
 * other, and the list as it should be now to {@code build/criteria-grid/<store>-differences.txt}. A cell that is new to that
 * list is marked {@code unclassified}, which the spec does not accept: whoever adds it compares it with Hibernate 5.</p>
 */
@IgnoreIf({ !CriteriaGridSpec.hasDifferencesFile() })
class CriteriaGridSpec extends GrailsDataTckSpec {

    static final String DIFFERENCES = 'criteria-grid-differences.txt'

    static final List<String> CLASSES = ['hibernate5-reference', 'same-as-hibernate5', 'differs-from-hibernate5']

    private static final String HEADER = '''\
        # The cells of CriteriaGridSpec whose answer is not the one of the reference evaluator (SQL three-valued logic), and
        # the groups that a store does not answer as its own criteria are answered. One cell per line, separated by tabs:
        # the cell, the answer of this store, and how it compares with Hibernate 5. The spec writes the list as it should be
        # now to build/criteria-grid/.
        '''.stripIndent()

    /** name, age, team, city: every member has a name, and a null is a value that is not there */
    static final List<List> MEMBERS = [
        ['Ann', 30, 'red', 'Paris'],
        ['Bob', 30, 'blue', 'Rome'],
        ['Bob', 40, 'red', 'Rome'],
        ['Cleo', 40, 'blue', 'Paris'],
        ['Dan', 30, null, null],
        ['Eve', null, 'red', null]
    ]

    /** the criteria of the grid at its leaves: kind, criterion and value */
    static final List<List> LEAVES = [
        ['name', 'eq', 'Bob'], ['name', 'ne', 'Bob'], ['name', 'inList', ['Ann', 'Bob']],
        ['age', 'eq', 30], ['age', 'ne', 30], ['age', 'isNull', null], ['age', 'isNotNull', null],
        ['id', 'eq', 2], ['id', 'ne', 2], ['id', 'inList', [1, 2]],
        ['team', 'eq', 'red'], ['team', 'ne', 'red'], ['team', 'inList', ['red']], ['team', 'isNull', null], ['team', 'isNotNull', null],
        ['teamId', 'eq', 'red'], ['teamId', 'ne', 'red'], ['teamId', 'inList', ['red']], ['teamId', 'isNull', null], ['teamId', 'isNotNull', null],
        ['teamName', 'eq', 'red'], ['teamName', 'ne', 'red'], ['teamName', 'inList', ['red']], ['teamName', 'isNull', null],
        ['teamName', 'isNotNull', null],
        ['city', 'eq', 'Paris'], ['city', 'ne', 'Paris'], ['city', 'inList', ['Paris']], ['city', 'isNull', null], ['city', 'isNotNull', null]
    ]

    /** the leaves that the groups of two are built from: one of each kind and criterion that matter */
    static final List<List> PAIR_LEAVES = [
        ['name', 'eq', 'Bob'], ['age', 'ne', 30], ['id', 'eq', 2], ['team', 'eq', 'red'], ['team', 'ne', 'red'],
        ['teamId', 'eq', 'red'], ['teamName', 'eq', 'red'], ['teamName', 'ne', 'red'], ['city', 'eq', 'Paris'],
        ['city', 'ne', 'Paris']
    ]

    /** the kinds whose name is written either as a dotted property or as a block on the association */
    static final Map<String, List> BLOCKS = [teamName: ['team', 'name'], city: ['address', 'city']]

    /** a store takes part in the grid when it has listed what differs; a store without the file has not been through the grid yet */
    static boolean hasDifferencesFile() {
        CriteriaGridSpec.classLoader.getResource(DIFFERENCES) != null
    }

    @Override
    void setupSpec() {
        manager.registerDomainClasses(GridMember, GridTeam)
    }

    void 'the grid answers as the reference evaluator does, or as the store lists'() {
        given:
        List<Long> ids = seed()
        Map<String, Object> teams = [red: GridTeam.findByName('red'), blue: GridTeam.findByName('blue')]
        Map<String, Map> cells = new TreeMap<String, Map>()

        when:
        for (List query : queries()) {
            List<Integer> expected = (0..<MEMBERS.size()).findAll { evaluate(query, it) == Boolean.TRUE }.collect { it + 1 }
            for (boolean block : [false, true]) {
                if (block && !blockable(query)) {
                    continue
                }
                for (String entry : ['criteria', 'detached']) {
                    String cell = "${entry} ${block ? 'block' : 'dotted'} ${describe(query)}".toString()
                    Object actual = run(query, block, entry, ids, teams)
                    cells[cell] = [actual: actual, expected: expected, same: actual == expected, query: query, entry: entry, block: block]
                }
            }
        }
        cells.each { String cell, Map result -> result.explained = !result.same && composes(result, cells) }
        Map<String, List<String>> listed = listed()
        Map<String, String> differing = cells.findAll { !it.value.same && !it.value.explained }
                .collectEntries { [(it.key): answer(it.value.actual)] }
        write(cells, differing, listed)
        Map<String, List<String>> report = compare(differing, listed)

        then: 'every cell that differs is listed'
        report.unlisted.take(40) == []

        and: 'every listed cell still differs'
        report.stale.take(40) == []

        and: 'every listed cell still gives the listed answer'
        report.changed.take(40) == []

        and: 'every listed cell is compared with Hibernate 5'
        listed.findAll { !(it.value[1] in CLASSES) }.keySet().take(40) as List == []
    }

    void 'a listed cell that gives another answer is reported'() {
        given:
        Map<String, List<String>> listed = [kept: ['[1]', 'hibernate5-reference'], other: ['[1, 2]', 'hibernate5-reference'],
                                            threw: ['THROWS IllegalStateException', 'hibernate5-reference']]

        when:
        Map<String, List<String>> report = compare([kept: '[1]', other: '[2]', threw: answer('THROWS NullPointerException: null')], listed)

        then:
        report.unlisted == []
        report.stale == []
        report.changed == ['other: listed [1, 2], got [2]', 'threw: listed THROWS IllegalStateException, got THROWS NullPointerException']
    }

    /** the answer of a cell as the list pins it: the rows, or the type of the error, whose message may change between runs */
    static String answer(Object actual) {
        actual instanceof String ? actual.tokenize(':').first() : actual.toString()
    }

    static Map<String, List<String>> compare(Map<String, String> differing, Map<String, List<String>> listed) {
        [
            unlisted: (differing.keySet() - listed.keySet()).sort().collect { "${it}: got ${differing[it]}".toString() },
            stale: (listed.keySet() - differing.keySet()).sort() as List<String>,
            changed: differing.keySet().intersect(listed.keySet()).sort()
                    .findAll { differing[it] != listed[it][0] }
                    .collect { "${it}: listed ${listed[it][0]}, got ${differing[it]}".toString() }
        ]
    }

    /**
     * Whether a group is answered as its own criteria are. The store answers each criterion on its own, and that answer says,
     * for each member, whether the store takes the criterion as true: a member it returns is true, and a member that the
     * evaluator says is true and the store leaves out is unknown, as a member that a join drops is. A group is composed when
     * the evaluator, given those answers in place of its own, returns what the store returned for the group: the group then
     * adds nothing, and the criteria that differ are the ones to look at. A group with a criterion that throws on its own
     * is composed when it throws the same type of error as that criterion.
     */
    private boolean composes(Map result, Map<String, Map> cells) {
        List query = result.query
        if (!(query[0] in ['not', 'and', 'or'])) {
            return false
        }
        Map<String, Map> own = [:]
        leaves(query).each { List leaf ->
            Map leafResult = cells["${result.entry} ${result.block && BLOCKS.containsKey(leaf[0]) ? 'block' : 'dotted'} ${describe(leaf)}".toString()]
            own[describe(leaf)] = leafResult
        }
        List<String> errors = own.values().findAll { it.actual instanceof String }.collect { answer(it.actual) }
        if (errors) {
            return answer(result.actual) in errors
        }
        if (result.actual instanceof String) {
            return false
        }
        List<Integer> composed = (0..<MEMBERS.size()).findAll { int member ->
            evaluate(query, member) { List leaf, int at ->
                Map leafResult = own[describe(leaf)]
                Boolean reference = evaluate(leaf, at)
                leafResult.actual.contains(at + 1) ? true : reference == Boolean.TRUE ? null : reference
            } == Boolean.TRUE
        }.collect { it + 1 }
        result.actual == composed
    }

    private static List<List> leaves(List query) {
        query[0] in ['not', 'and', 'or'] ? query.tail().collectMany { leaves(it) } : [query]
    }

    /** saves the members, and returns their ids in the order of {@link #MEMBERS}, which is the order of the identifiers */
    private List<Long> seed() {
        Map<String, GridTeam> teams = ['red', 'blue'].collectEntries { String name -> [(name): new GridTeam(name: name).save(flush: true, failOnError: true)] }
        List<Long> ids = MEMBERS.collect { List row ->
            new GridMember(name: row[0], age: row[1], team: row[2] ? teams[row[2]] : null, address: row[3] ? new GridAddress(city: row[3]) : null)
                    .save(flush: true, failOnError: true).id
        }
        manager.session.clear()
        ids
    }

    private Object run(List query, boolean block, String entry, List<Long> ids, Map<String, Object> teams) {
        try {
            Closure criteria = { render(query, delegate, block, ids, teams) }
            List<GridMember> members = entry == 'criteria' ?
                    GridMember.createCriteria().list(criteria) :
                    new DetachedCriteria(GridMember).build(criteria).list()
            return members.collect { GridMember member -> ids.indexOf(member.id) + 1 }.sort()
        }
        catch (Throwable error) {
            return "THROWS ${error.class.simpleName}: ${error.message?.readLines()?.find()?.take(70)}".toString()
        }
    }

    static List<List> queries() {
        List<List> all = []
        LEAVES.each { all << it }
        LEAVES.each { all << ['not', it] }
        LEAVES.each { List leaf -> all << ['or', leaf, ['name', 'eq', 'Bob']] }
        LEAVES.each { List leaf -> all << ['and', leaf, ['age', 'isNotNull', null]] }
        List<List> pairs = []
        for (int i = 0; i < PAIR_LEAVES.size(); i++) {
            for (int j = i + 1; j < PAIR_LEAVES.size(); j++) {
                ['and', 'or'].each { String junction -> pairs << [junction, PAIR_LEAVES[i], PAIR_LEAVES[j]] }
            }
        }
        pairs.each { all << it }
        pairs.each { all << ['not', it] }
        pairs.each { List pair -> PAIR_LEAVES.each { List leaf -> ['and', 'or'].each { String junction -> all << [junction, pair, leaf] } } }
        all
    }

    static boolean blockable(List query) {
        if (query[0] == 'not') {
            return blockable(query[1])
        }
        if (query[0] in ['and', 'or']) {
            return query.tail().any { blockable(it) }
        }
        BLOCKS.containsKey(query[0])
    }

    /** writes a query on a builder */
    private static void render(List query, Object builder, boolean block, List<Long> ids, Map<String, Object> teams) {
        switch (query[0]) {
            case 'not':
                builder.not { render(query[1], builder, block, ids, teams) }
                break
            case 'and':
                builder.and { query.tail().each { render(it, builder, block, ids, teams) } }
                break
            case 'or':
                builder.or { query.tail().each { render(it, builder, block, ids, teams) } }
                break
            default:
                leaf(query[0], query[1], query[2], builder, block, ids, teams)
        }
    }

    private static void leaf(String kind, String criterion, Object value, Object builder, boolean block, List<Long> ids, Map<String, Object> teams) {
        boolean unary = criterion in ['isNull', 'isNotNull']
        String property
        Object operand
        switch (kind) {
            case 'id':
                property = 'id'
                operand = value instanceof List ? value.collect { ids[it - 1] } : ids[value - 1]
                break
            case 'team':
                property = 'team'
                operand = value instanceof List ? value.collect { teams[it] } : teams[value]
                break
            case 'teamId':
                property = 'team.id'
                operand = value instanceof List ? value.collect { teams[it].id } : teams[value]?.id
                break
            case 'teamName':
                property = 'team.name'
                operand = value
                break
            case 'city':
                property = 'address.city'
                operand = value
                break
            default:
                property = kind
                operand = value
        }
        if (block && BLOCKS.containsKey(kind)) {
            List<String> path = BLOCKS[kind]
            Closure inner = { ->
                if (unary) {
                    delegate."$criterion"(path[1])
                }
                else {
                    delegate."$criterion"(path[1], operand)
                }
            }
            builder."${path[0]}"(inner)
        }
        else if (unary) {
            builder."$criterion"(property)
        }
        else {
            builder."$criterion"(property, operand)
        }
    }

    /** true, false or null for unknown, as SQL answers a condition on one member */
    private Boolean evaluate(List query, int member, Closure<Boolean> leafTruth = null) {
        switch (query[0]) {
            case 'not':
                Boolean inner = evaluate(query[1], member, leafTruth)
                return inner == null ? null : !inner
            case 'and':
                List<Boolean> parts = query.tail().collect { evaluate(it, member, leafTruth) }
                if (parts.any { it == Boolean.FALSE }) {
                    return false
                }
                return parts.every { it == Boolean.TRUE } ? true : null
            case 'or':
                List<Boolean> parts = query.tail().collect { evaluate(it, member, leafTruth) }
                if (parts.any { it == Boolean.TRUE }) {
                    return true
                }
                return parts.every { it == Boolean.FALSE } ? false : null
            default:
                if (leafTruth != null) {
                    return leafTruth(query, member)
                }
                List row = MEMBERS[member]
                Object value = [name: row[0], age: row[1], id: member + 1, team: row[2], teamId: row[2], teamName: row[2], city: row[3]][query[0]]
                if (query[1] == 'isNull') {
                    return value == null
                }
                if (query[1] == 'isNotNull') {
                    return value != null
                }
                if (value == null) {
                    return null
                }
                switch (query[1]) {
                    case 'eq': return value == query[2]
                    case 'ne': return value != query[2]
                    default: return query[2].contains(value)
                }
        }
    }

    static String describe(List query) {
        switch (query[0]) {
            case 'not': return "not { ${describe(query[1])} }"
            case 'and': return "and { ${query.tail().collect { describe(it) }.join('; ')} }"
            case 'or': return "or { ${query.tail().collect { describe(it) }.join('; ')} }"
            default: return query[2] == null ? "${query[1]}(${query[0]})" : "${query[1]}(${query[0]}, ${query[2]})"
        }
    }

    /** the cells the store lists, from the file on its test classpath: the answer and the comparison with Hibernate 5 */
    private Map<String, List<String>> listed() {
        InputStream stream = CriteriaGridSpec.classLoader.getResourceAsStream(DIFFERENCES)
        Map<String, List<String>> listed = [:]
        stream?.withCloseable { InputStream input ->
            input.eachLine('UTF-8') { String line ->
                if (line && !line.startsWith('#')) {
                    List<String> parts = line.split('\t', 3) as List<String>
                    listed[parts[0]] = [parts[1], parts[2]]
                }
            }
        }
        listed
    }

    /** the answer of every cell, and the list as it should be now, where a run can read them */
    private void write(Map<String, Map> cells, Map<String, String> differing, Map<String, List<String>> listed) {
        File directory = new File(System.getProperty('criteria.grid.directory', 'build/criteria-grid'))
        directory.mkdirs()
        String store = manager.getClass().simpleName
        new File(directory, "${store}.tsv").withWriter('UTF-8') { Writer out ->
            cells.each { String cell, Map result -> out.write("${cell}\t${result.same ? 'same' : result.explained ? 'explained' : 'differs'}\t${result.actual}\t${result.expected}\n") }
        }
        new File(directory, "${store}-differences.txt").withWriter('UTF-8') { Writer out ->
            out.write(HEADER)
            differing.sort().each { String cell, String answer -> out.write("${cell}\t${answer}\t${listed[cell]?.getAt(1) ?: 'unclassified'}\n") }
        }
    }
}
