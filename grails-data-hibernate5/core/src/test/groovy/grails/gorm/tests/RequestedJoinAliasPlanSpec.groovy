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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import jakarta.persistence.criteria.JoinType
import org.hibernate.FetchMode
import org.hibernate.Hibernate
import org.hibernate.QueryException
import org.hibernate.graph.RootGraph
import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.Shared
import spock.lang.Unroll

/**
 * What the aliases of a query decide for the collection that it fetches: a join type that a fetch mode replaced
 * and that nothing joins, a first alias whose right join a later join replaces, and a right join of an alias of
 * its own. A failure shows the rows, the total, the state of the collection and the SQL.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the base specification is the one of the Hibernate 5 module, with the same configuration but the proxy factory
 *     of Hibernate 7, given the identity generator that the Hibernate 7 TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinAliasPlanSpec extends HibernateGormDatastoreSpec {

    @Shared
    RequestedJoinAliasPlanSqlCapture sqlCapture = new RequestedJoinAliasPlanSqlCapture()

    void setupSpec() {
        manager.grailsConfig['grails.gorm.leftJoinAssociationSort'] = false
        manager.grailsConfig.hibernate.session_factory.statement_inspector = sqlCapture
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinAliasPlanOwner, RequestedJoinAliasPlanLink, RequestedJoinAliasPlanTag, RequestedJoinAliasPlanMember)
    }

    void setup() {
        def tag = new RequestedJoinAliasPlanTag(name: 'linked tag').save(failOnError: true)
        new RequestedJoinAliasPlanTag(name: 'unmatched tag one').save(failOnError: true)
        new RequestedJoinAliasPlanTag(name: 'unmatched tag two').save(failOnError: true)

        def link = new RequestedJoinAliasPlanLink(name: 'linked', tag: tag).save(failOnError: true)
        new RequestedJoinAliasPlanLink(name: 'orphan one').save(failOnError: true)
        new RequestedJoinAliasPlanLink(name: 'orphan two').save(failOnError: true)

        new RequestedJoinAliasPlanOwner(name: 'A', link: link)
                .addToMembers(name: 'a').addToMembers(name: 'b').save(failOnError: true)
        new RequestedJoinAliasPlanOwner(name: 'B')
                .addToMembers(name: 'c').save(failOnError: true, flush: true)
        RequestedJoinAliasPlanOwner.withSession { it.clear() }
        sqlCapture.statements.clear()
    }

    @Unroll
    void 'unused superseded nested RIGHT does not change a parent-only sort: superseded=#superseded operation=#operation'() {
        given: 'the control sorts the same parent without the cancelled descendant request'
        Closure criteria = {
            if (superseded) {
                join('link.tag', JoinType.RIGHT)
                fetchMode('link.tag', FetchMode.SELECT)
            }
            order('link.name', 'asc')
        }

        when:
        List rows = operation == 'page' ?
                RequestedJoinAliasPlanOwner.createCriteria().list([max: 10], criteria) :
                RequestedJoinAliasPlanOwner.createCriteria().list(criteria)
        Map observation = observe(rows, operation)
        Map actual = observation.subMap(['names', 'total'])
        Map expected = [names: ['A'], total: operation == 'page' ? 1 : null]

        then: 'sorting a parent cannot revive the unused descendant RIGHT request or add orphan-link rows'
        assert actual == expected : observation.toString()

        where:
        [superseded, operation] << [[false, true], ['list', 'page']].combinations()
    }

    @Unroll
    void 'a first alias replaced by #replacementType keeps fetched-bag instance results: startedRight=#startedRight operation=#operation'() {
        given: 'the control declares the alias with its final type from the outset'
        int aliasType = replacementType == JoinType.LEFT ? 1 : 0
        if (startedRight) {
            aliasType = 2
        }
        Closure criteria = {
            createAlias('link', 'linked', aliasType)
            join('link', replacementType)
            join('members', JoinType.LEFT)
            order('members.name', 'asc')
        }

        when:
        List rows = operation == 'page' ?
                RequestedJoinAliasPlanOwner.createCriteria().list([max: 10], criteria) :
                RequestedJoinAliasPlanOwner.createCriteria().list(criteria)
        Map observation = observe(rows, operation)
        // Hibernate 7: ['A', 'B'] and ['A'], each owner once
        List expectedNames = replacementType == JoinType.LEFT ? ['A', 'A', 'B'] : ['A', 'A']
        Map actual = observation.subMap(['names', 'total', 'initialized'])
        Map expected = [
                names: expectedNames,
                total: operation == 'page' ? expectedNames.size() : null,
                initialized: operation == 'list' // Hibernate 7: true
        ]

        then: 'the list returns an owner once for each of its members and the page total counts those rows'
        assert actual == expected : observation.toString()
        !observation.sql.any { String sql -> sql.toLowerCase().contains('right join') }

        and: 'the fetched bag has each persisted member exactly once'
        rows.collectEntries { owner -> [(owner.name): owner.members*.name.sort()] } ==
                (replacementType == JoinType.LEFT ? [A: ['a', 'b'], B: ['c']] : [A: ['a', 'b']])

        where:
        [startedRight, replacementType, operation] << [
                [false, true],
                [JoinType.LEFT, JoinType.INNER],
                ['list', 'page']
        ].combinations()
    }

    /**
     * Every one-row page is read before the assertion, so a failure shows whether the offsets go through the
     * rows of the members.
     */
    @Unroll
    void 'one-row pages follow owner offsets after alias replacement: startedRight=#startedRight replacement=#replacementType'() {
        given: 'the control starts with the final alias type and otherwise makes the same requests'
        int aliasType = replacementType == JoinType.LEFT ? 1 : 0
        if (startedRight) {
            aliasType = 2
        }
        Closure criteria = {
            createAlias('link', 'linked', aliasType)
            join('link', replacementType)
            join('members', JoinType.LEFT)
            order('members.name', 'asc')
        }
        // Hibernate 7: ['A', 'B'] and ['A'], each owner once
        List expectedOwners = replacementType == JoinType.LEFT ? ['A', 'A', 'B'] : ['A', 'A']

        when: 'fresh builders and cleared sessions read offsets zero, one and two independently'
        List<Map> observations = [0, 1, 2].collect { int offset ->
            RequestedJoinAliasPlanOwner.withSession { it.clear() }
            sqlCapture.statements.clear()
            List rows = RequestedJoinAliasPlanOwner.createCriteria().list(
                    [max: 1, offset: offset], (Closure) criteria.clone())
            Map observation = observe(rows, 'page')
            observation.offset = offset
            observation
        }
        List<Map> actual = observations.collect { it.subMap(['offset', 'names', 'total', 'initialized']) }
        List<Map> expected = [0, 1, 2].collect { int offset ->
            [
                    offset: offset,
                    names: offset < expectedOwners.size() ? [expectedOwners[offset]] : [],
                    total: expectedOwners.size(),
                    initialized: offset >= expectedOwners.size() // Hibernate 7: true
            ]
        }

        then: 'the offsets go through the rows of the members, which repeat an owner on another page and count in the total'
        assert actual == expected : observations.toString()
        observations.every { Map observation ->
            !observation.sql.any { String sql -> sql.toLowerCase().contains('right join') }
        }

        where:
        [startedRight, replacementType] << [[false, true], [JoinType.LEFT, JoinType.INNER]].combinations()
    }

    @Unroll
    void 'a nested RIGHT alias retains both unmatched rows: route=#aliasRoute fetchMembers=#fetchMembers operation=#operation'() {
        given: 'canonical paths and an unfetched query control the independent-alias spelling and fetch effect'
        Closure criteria = {
            createAlias('link', 'first', 1)
            createAlias('link', 'second', 1)
            if (aliasRoute == 'independent') {
                createAlias('second.tag', 'nested', 2)
            }
            else {
                createAlias('link.tag', 'nested', 2)
            }
        }
        Map arguments = [:]
        if (fetchMembers) {
            arguments.fetch = [members: 'join']
        }
        if (operation == 'page') {
            arguments.max = 10
        }

        when:
        List rows = arguments ? RequestedJoinAliasPlanOwner.createCriteria().list(arguments, criteria) :
                RequestedJoinAliasPlanOwner.createCriteria().list(criteria)
        Map observation = observe(rows, operation)
        List names = observation.names.sort()

        then: 'the second alias of the same path is refused' // Hibernate 7: the rows [null, null, A], A with the members [a, b]
        QueryException e = thrown()
        e.message == 'duplicate association path: link'

        where:
        [aliasRoute, fetchMembers, operation] << [
                ['canonical', 'independent'],
                [false, true],
                ['list', 'page']
        ].combinations()
    }

    /**
     * A right join of the link next to an entity graph that names the members, in {@code findAllWhere} and
     * {@code findWhere}: owner A has the link "linked" and the members a and b, owner B has no link, and the links
     * "orphan one" and "orphan two" have no owner, so {@code [name: null]} selects only the two rows of the right join
     * without an owner. Hibernate 5 applies no entity graph to {@code findAllWhere}, and lists one {@code null} for
     * the two rows with and without a {@code jakarta.persistence.loadgraph} or {@code jakarta.persistence.fetchgraph}
     * hint that names the members, also next to a left join of the members. Hibernate 7 lists the same {@code null}
     * with the graph, and a {@code null} for each row without it, as the comments of the rows say.
     * {@code findWhere} returns {@code null} in every form, and {@code findAllWhere} without criteria returns no list,
     * as with Hibernate 7.
     */
    void 'findAllWhere and findWhere with a right join of the link #call read #expected'() {
        expect:
        query.call() == expected

        where:
        call | query || expected
        'Owner.findAllWhere([name: null], [fetch: [link: RIGHT]])' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([name: null], [fetch: [link: JoinType.RIGHT]])) } || 'null size=1' // Hibernate 7: 'null+null size=2'
        'Owner.findAllWhere([name: null], [fetch: [link: RIGHT, members: LEFT]])' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([name: null], [fetch: [link: JoinType.RIGHT, members: JoinType.LEFT]])) } || 'null size=1' // Hibernate 7: 'null+null size=2'
        'Owner.findAllWhere([name: null], [fetch: [link: RIGHT]] + loadgraph(members))' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([name: null], [fetch: [link: JoinType.RIGHT]] + membersGraph('jakarta.persistence.loadgraph'))) } || 'null size=1'
        'Owner.findAllWhere([name: null], [fetch: [link: RIGHT]] + fetchgraph(members))' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([name: null], [fetch: [link: JoinType.RIGHT]] + membersGraph('jakarta.persistence.fetchgraph'))) } || 'null size=1'
        'Owner.findAllWhere([name: null], [fetch: [link: RIGHT, members: LEFT]] + loadgraph(members))' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([name: null], [fetch: [link: JoinType.RIGHT, members: JoinType.LEFT]] + membersGraph('jakarta.persistence.loadgraph'))) } || 'null size=1'
        'Owner.findAllWhere([name: null], [fetch: [link: RIGHT, members: LEFT]] + fetchgraph(members))' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([name: null], [fetch: [link: JoinType.RIGHT, members: JoinType.LEFT]] + membersGraph('jakarta.persistence.fetchgraph'))) } || 'null size=1'
        'Owner.findWhere([name: null], [fetch: [link: RIGHT]])' | { owners([RequestedJoinAliasPlanOwner.findWhere([name: null], [fetch: [link: JoinType.RIGHT]])]) } || 'null size=1'
        'Owner.findWhere([name: null], [fetch: [link: RIGHT, members: LEFT]])' | { owners([RequestedJoinAliasPlanOwner.findWhere([name: null], [fetch: [link: JoinType.RIGHT, members: JoinType.LEFT]])]) } || 'null size=1'
        'Owner.findWhere([name: null], [fetch: [link: RIGHT]] + loadgraph(members))' | { owners([RequestedJoinAliasPlanOwner.findWhere([name: null], [fetch: [link: JoinType.RIGHT]] + membersGraph('jakarta.persistence.loadgraph'))]) } || 'null size=1'
        'Owner.findWhere([name: null], [fetch: [link: RIGHT]] + fetchgraph(members))' | { owners([RequestedJoinAliasPlanOwner.findWhere([name: null], [fetch: [link: JoinType.RIGHT]] + membersGraph('jakarta.persistence.fetchgraph'))]) } || 'null size=1'
        'Owner.findAllWhere([:], [fetch: [link: RIGHT]])' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([:], [fetch: [link: JoinType.RIGHT]])) } || 'no list'
        'Owner.findAllWhere([:], [fetch: [link: RIGHT]] + loadgraph(members))' | { owners(RequestedJoinAliasPlanOwner.findAllWhere([:], [fetch: [link: JoinType.RIGHT]] + membersGraph('jakarta.persistence.loadgraph'))) } || 'no list'
        'new DetachedCriteria(Owner).join(link, RIGHT).list()' | { owners(new DetachedCriteria(RequestedJoinAliasPlanOwner).join('link', JoinType.RIGHT).list()) } || 'A[lazy]+null+null size=3'
    }

    private Map membersGraph(String hint) {
        RootGraph graph = manager.hibernateSession.createEntityGraph(RequestedJoinAliasPlanOwner)
        graph.addAttributeNodes('members')
        [(hint): graph]
    }

    private static String owners(Collection result) {
        if (result == null) {
            return 'no list'
        }
        String rows = result.collect { RequestedJoinAliasPlanOwner owner ->
            owner == null ? 'null' : "${owner.name}[${Hibernate.isInitialized(owner.members) ? owner.members*.name.sort().join(',') : 'lazy'}]"
        }.sort().join('+')
        "${rows} size=${result.size()}"
    }

    /**
     * Observes the state of the collection before its elements are read.
     */
    private Map observe(List rows, String operation) {
        Map observation = [
                names: rows.collect { it?.name },
                total: operation == 'page' ? rows.totalCount : null,
                initialized: rows.findAll().every { Hibernate.isInitialized(it.members) },
                sql: new ArrayList<String>(sqlCapture.statements)
        ]
        observation
    }
}

@Entity
class RequestedJoinAliasPlanOwner {
    String name
    RequestedJoinAliasPlanLink link
    Collection<RequestedJoinAliasPlanMember> members

    static hasMany = [members: RequestedJoinAliasPlanMember]

    static constraints = {
        link nullable: true
    }
}

@Entity
class RequestedJoinAliasPlanLink {
    String name
    RequestedJoinAliasPlanTag tag

    static constraints = {
        tag nullable: true
    }
}

@Entity
class RequestedJoinAliasPlanTag {
    String name
}

@Entity
class RequestedJoinAliasPlanMember {
    String name

    static belongsTo = [owner: RequestedJoinAliasPlanOwner]
}

class RequestedJoinAliasPlanSqlCapture implements StatementInspector {
    final List<String> statements = []

    @Override
    String inspect(String sql) {
        statements.add(sql)
        sql
    }
}
