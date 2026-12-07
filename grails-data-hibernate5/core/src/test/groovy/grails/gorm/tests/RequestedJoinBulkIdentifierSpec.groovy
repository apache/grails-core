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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.springframework.dao.DataIntegrityViolationException
import spock.lang.Issue
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * An update and a delete with a requested join type write the instances by their identifiers: a row of a right join
 * without an instance has no identifier to write, a subquery without a projection selects its instances, as in the
 * statement of the update, and a delete that is restricted cannot remove instances that refer to each other in a
 * ring, with or without a requested join, as H2 checks the foreign key for each row.
 *
 * <p>The same rows with Hibernate 5, with the values that Hibernate 5 returns; a value that differs from Hibernate 7
 * gives the Hibernate 7 value in a comment. A call that fails is observed as the simple name of its exception and the
 * first sentence of the message of its cause ({@code attempt}). With Hibernate 5 a comparison with a subquery without
 * a projection selects nothing from the subquery, so the {@code updateAll} with the requested join, and each list and
 * count of the features that the Hibernate 7 specification marks pending for the issues 17335 and 16815, which run as
 * ordinary features here, fail; the subquery is left as it was. The {@code deleteAll} of a ring without a restriction
 * fails on the foreign key of the tags, which the statement of Hibernate 5 does not delete first.
 */
class RequestedJoinBulkIdentifierSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    /**
     * The failure of a criteria query that compares with a subquery without a projection with Hibernate 5, which
     * selects nothing from the subquery.
     */
    private static final String GRAMMAR_FAILURE = 'SQLGrammarException: Values of types "BIGINT" and "ROW()" are not comparable'

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinBulkIdentifierPrimitiveItem, RequestedJoinBulkIdentifierItemGroup, RequestedJoinBulkIdentifierRingNode,
                RequestedJoinBulkIdentifierLinkedNode, RequestedJoinBulkIdentifierTreeNode, RequestedJoinBulkIdentifierCategory,
                RequestedJoinBulkIdentifierCategoryTag)
    }

    @Unroll
    void '#operation ignores unmatched right-join rows when mutating primitive identifiers'() {
        given: 'one real item and a group that contributes an unmatched right-join row'
        final linkedGroup = new RequestedJoinBulkIdentifierItemGroup(name: 'linked group').save(failOnError: true)
        new RequestedJoinBulkIdentifierItemGroup(name: 'unmatched group').save(failOnError: true)
        new RequestedJoinBulkIdentifierPrimitiveItem(name: 'original', group: linkedGroup).save(failOnError: true, flush: true)
        manager.session.clear()
        assert RequestedJoinBulkIdentifierPrimitiveItem.count() == 1
        assert RequestedJoinBulkIdentifierItemGroup.count() == 2

        and: 'the subquery requests a join, and the outer disjunction preserves null root rows'
        final selected = new DetachedCriteria(RequestedJoinBulkIdentifierPrimitiveItem)
                .join('group', JoinType.INNER)
                .id()
        final query = new DetachedCriteria(RequestedJoinBulkIdentifierPrimitiveItem).build {
            or {
                inList('id', selected)
                isNull('name')
            }
        }.join('group', JoinType.RIGHT)

        when:
        final changed = operation == 'updateAll' ? query.updateAll(name: 'changed') : query.deleteAll()
        manager.session.clear()

        then: 'only the real item is changed, and both groups remain'
        changed == 1
        RequestedJoinBulkIdentifierPrimitiveItem.list()*.name == expectedNames
        RequestedJoinBulkIdentifierItemGroup.list(sort: 'name')*.name == ['linked group', 'unmatched group']

        where:
        operation   || expectedNames
        'updateAll' || ['changed']
        'deleteAll' || []
    }

    /**
     * {@code inList('next', subquery)} keeps the nodes whose {@code next} is a node that the subquery selects, which is
     * the second node, so the first node is the one to update, with or without the inner join of the tags, which every
     * node has.
     */
    @Unroll
    void 'updateAll with a subquery that selects the second node itself changes the first node with requestedJoin=#requestedJoin'() {
        given: 'a ring first -> second -> third -> first, with a tag on every node'
        final List<RequestedJoinBulkIdentifierLinkedNode> nodes = ['first', 'second', 'third'].collect { String name ->
            new RequestedJoinBulkIdentifierLinkedNode(name: name, label: 'original')
                    .addToTags('x')
                    .save(failOnError: true)
        }
        manager.session.flush()
        nodes.eachWithIndex { RequestedJoinBulkIdentifierLinkedNode node, int index ->
            node.next = nodes[(index + 1) % nodes.size()]
        }
        manager.session.flush()
        manager.session.clear()

        and: 'the subquery has no projection, so it selects the second node and not a property of it'
        final selected = new DetachedCriteria(RequestedJoinBulkIdentifierLinkedNode).build {
            eq('name', 'second')
        }
        if (requestedJoin) {
            selected.join('tags', JoinType.INNER)
        }
        final query = new DetachedCriteria(RequestedJoinBulkIdentifierLinkedNode).build {
            inList('next', selected)
        }

        when:
        final changed = attempt { query.updateAll(label: 'changed') }
        manager.session.clear()
        final List<RequestedJoinBulkIdentifierLinkedNode> rows = RequestedJoinBulkIdentifierLinkedNode.list(sort: 'name')

        then: 'only the first node refers to the second node, and the ring is unchanged'
        [count: changed, labels: rows.collectEntries { [(it.name): it.label] }, links: rows.collectEntries { [(it.name): it.next.name] }] == [
                count: expectedCount,
                labels: [first: expectedFirstLabel, second: 'original', third: 'original'],
                links: [first: 'second', second: 'third', third: 'first']
        ]

        where:
        requestedJoin || expectedCount                                                                          | expectedFirstLabel
        false         || 1                                                                                      | 'changed'
        true          || 'BadSqlGrammarException: Values of types "BIGINT" and "ROW()" are not comparable' | 'original' // Hibernate 7: 1 | 'changed'
    }

    @Unroll
    void 'deleteAll of a #nodeCount-node ring restricted by #restriction: #expected'() {
        given: 'persisted nodes with basic collection rows, initially without references'
        final List<RequestedJoinBulkIdentifierRingNode> nodes = (0..<nodeCount).collect { int index ->
            new RequestedJoinBulkIdentifierRingNode(name: "node-${index}")
                    .addToTags('tag')
                    .save(failOnError: true)
        }
        manager.session.flush()

        and: 'every node refers to the next, including the last node back to the first'
        nodes.eachWithIndex { RequestedJoinBulkIdentifierRingNode node, int index ->
            node.next = nodes[(index + 1) % nodeCount]
        }
        manager.session.flush()
        manager.session.clear()

        and: 'the complete ring and its collection values survive a reload before mutation'
        final List<RequestedJoinBulkIdentifierRingNode> persisted = RequestedJoinBulkIdentifierRingNode.list()
        assert persisted.size() == nodeCount
        assert persisted.every { it.next != null && (it.tags as Set) == (['tag'] as Set) }
        assert persisted*.next*.id.toSet() == persisted*.id.toSet()
        manager.session.clear()

        when:
        DetachedCriteria query = new DetachedCriteria(RequestedJoinBulkIdentifierRingNode)
        if (restriction == 'join') {
            query = query.join('tags', JoinType.INNER)
        }
        else if (restriction == 'criterion') {
            query = query.build { like('name', 'node-%') }
        }
        else if (restriction == 'identifiers') {
            query = query.build { inList('id', RequestedJoinBulkIdentifierRingNode.list()*.id) }
        }
        String outcome
        try {
            outcome = "deleted ${query.deleteAll()}"
        }
        catch (DataIntegrityViolationException ignored) {
            outcome = 'foreign key violation'
        }
        manager.session.clear()

        then: 'a requested join restricts the delete as a criterion does, which the database refuses for a ring, as on 8.0.x for the criterion'
        outcome == expected

        where:
        nodeCount | restriction || expected
        500       | 'join'      || 'foreign key violation'
        501       | 'join'      || 'foreign key violation'
        3         | 'criterion' || 'foreign key violation'
        3         | 'identifiers' || 'foreign key violation'
        3         | 'none'      || 'foreign key violation' // Hibernate 7: 'deleted 3'
        501       | 'none'      || 'foreign key violation' // Hibernate 7: 'deleted 501'
    }

    /**
     * A criteria query that lists or counts with {@code inList('next', subquery)} or {@code notIn('next', subquery)},
     * where the subquery has no projection, compares {@code next} with the nodes that the subquery selects, the second
     * node, as the statement of an update does in the feature above: {@code inList} keeps the first node, and
     * {@code notIn} the second and the third. Hibernate 7 selects {@code next} of the second node from the subquery,
     * which is the third node, so it keeps the second node, or the first and the third; GORM for Hibernate 5 fails
     * with an empty select list.
     */
    @Issue('https://github.com/apache/grails-core/issues/17335')
    @Unroll
    void '#api with #shape of a subquery without a projection compares with the nodes of the subquery'() {
        given:
        seedLinkedRing()
        final subquery = new DetachedCriteria(RequestedJoinBulkIdentifierLinkedNode).build {
            eq('name', 'second')
        }

        expect:
        attempt { readLinkedNodes(api, shape, subquery) } == expected

        where:
        api                   | shape    || expected
        'detached list'       | 'inList' || GRAMMAR_FAILURE // Hibernate 7: ['first']
        'detached list'       | 'notIn'  || GRAMMAR_FAILURE // Hibernate 7: ['second', 'third']
        'createCriteria list' | 'inList' || GRAMMAR_FAILURE // Hibernate 7: ['first']
        'createCriteria list' | 'notIn'  || GRAMMAR_FAILURE // Hibernate 7: ['second', 'third']
    }

    /**
     * The count of the same criteria: in a ring every node is the {@code next} of exactly one node, so the count is
     * the same whether {@code next} is compared with the second node or with the node that the second node refers to.
     */
    @Unroll
    void 'detached count with #shape of a subquery without a projection counts #expected nodes'() {
        given:
        seedLinkedRing()
        final subquery = new DetachedCriteria(RequestedJoinBulkIdentifierLinkedNode).build {
            eq('name', 'second')
        }

        expect:
        attempt { readLinkedNodes('detached count', shape, subquery) } == expected

        where:
        shape    || expected
        'inList' || GRAMMAR_FAILURE // Hibernate 7: 1
        'notIn'  || GRAMMAR_FAILURE // Hibernate 7: 2
    }

    /**
     * Comparing with a subquery leaves the subquery as it was: it still has no projection and still lists the second
     * node. Hibernate 7 adds the projection of {@code next} to it, so that it lists the third node afterwards.
     */
    @Issue('https://github.com/apache/grails-core/issues/16815')
    @Unroll
    void '#api with #shape of a subquery without a projection leaves the subquery as it was'() {
        given:
        seedLinkedRing()
        final subquery = new DetachedCriteria(RequestedJoinBulkIdentifierLinkedNode).build {
            eq('name', 'second')
        }
        assert subquery.projections.isEmpty()

        when:
        final Object read = attempt { readLinkedNodes(api, shape, subquery) }

        then:
        [projections: subquery.projections.size(), listed: subquery.list()*.name] == [projections: 0, listed: ['second']]

        and: 'Hibernate 5 cannot read the nodes: it selects nothing from the subquery'
        read == GRAMMAR_FAILURE

        where:
        api                   | shape
        'detached list'       | 'inList'
        'detached list'       | 'notIn'
        'createCriteria list' | 'inList'
        'createCriteria list' | 'notIn'
        'detached count'      | 'inList'
        'detached count'      | 'notIn'
    }

    /**
     * The value of a call, or, when it fails, the simple name of its exception and the first sentence of the message
     * of the exception that caused it.
     */
    private static Object attempt(Closure call) {
        try {
            return call.call()
        }
        catch (Exception e) {
            Throwable root = e
            while (root.cause != null && !root.cause.is(root)) {
                root = root.cause
            }
            return "${e.class.simpleName}: ${root.message.split(';')[0]}".toString()
        }
    }

    /**
     * Node A has the tag x, node B has the parent A and the tag y, and node C has the parent B and no tag; the tags
     * are a {@code List} of strings, in a table of their own. Category A has the tag t1, category B has the parent A and
     * the tag t2, category C has the parent B, and category D has neither; the tags are entities, in a join table. The
     * inner join of {@code parent.tags} selects B and C in the list, the count and the update. Without the referential
     * checks of H2, the delete of Hibernate 5 deletes B and C of the nodes, and B alone of the categories: it clears the
     * tags of B before it reads the restriction of the categories, which then no longer finds C. H2 checks a foreign key
     * for each row, so with them each delete fails on the reference of C to B.
     */
    void 'with join(parent.tags, INNER), #operation of the #fixture reads #expected'() {
        given:
        Class type = saveTree(fixture)
        DetachedCriteria query = operation.contains('inList') ?
                new DetachedCriteria(type).build { inList('name', ['B', 'C']) } :
                new DetachedCriteria(type).join('parent.tags', JoinType.INNER)

        expect:
        "${operate(type, query, operation)}; ${rest(type)}" == expected

        where:
        fixture    | operation                                      || expected
        'node'     | 'list'                                         || 'B,C; A:o[x]+B:o[y]+C:o[]'
        'node'     | 'count'                                        || '2; A:o[x]+B:o[y]+C:o[]'
        'node'     | 'updateAll'                                    || 'changed 2; A:o[x]+B:c[y]+C:c[]'
        'node'     | 'deleteAll'                                    || 'ERR:DataIntegrityViolationException; A:o[x]+B:o[y]+C:o[]' // Hibernate 7: 'ERR:DataIntegrityViolationException; A:o[x]+B:o[]+C:o[]'
        'node'     | 'deleteAll without referential checks'         || 'deleted 2; A:o[x]'
        'node'     | 'deleteAll inList'                             || 'ERR:DataIntegrityViolationException; A:o[x]+B:o[y]+C:o[]' // Hibernate 7: 'ERR:DataIntegrityViolationException; A:o[x]+B:o[]+C:o[]'
        'node'     | 'deleteAll inList without referential checks'  || 'deleted 2; A:o[x]'
        'category' | 'list'                                         || 'B,C; A:o[t1]+B:o[t2]+C:o[]+D:o[]'
        'category' | 'count'                                        || '2; A:o[t1]+B:o[t2]+C:o[]+D:o[]'
        'category' | 'updateAll'                                    || 'changed 2; A:o[t1]+B:c[t2]+C:c[]+D:o[]'
        'category' | 'deleteAll'                                    || 'ERR:DataIntegrityViolationException; A:o[t1]+B:o[]+C:o[]+D:o[]'
        'category' | 'deleteAll without referential checks'         || 'deleted 1; A:o[t1]+C:o[]+D:o[]' // Hibernate 7: 'deleted 2; A:o[t1]+D:o[]'
        'category' | 'deleteAll inList'                             || 'ERR:DataIntegrityViolationException; A:o[t1]+B:o[]+C:o[]+D:o[]'
        'category' | 'deleteAll inList without referential checks'  || 'deleted 2; A:o[t1]+D:o[]'
    }

    private Class saveTree(String fixture) {
        if (fixture == 'node') {
            RequestedJoinBulkIdentifierTreeNode a = new RequestedJoinBulkIdentifierTreeNode(name: 'A', label: 'o').addToTags('x').save(failOnError: true)
            RequestedJoinBulkIdentifierTreeNode b = new RequestedJoinBulkIdentifierTreeNode(name: 'B', label: 'o', parent: a).addToTags('y').save(failOnError: true)
            new RequestedJoinBulkIdentifierTreeNode(name: 'C', label: 'o', parent: b).save(failOnError: true, flush: true)
        }
        else {
            RequestedJoinBulkIdentifierCategoryTag t1 = new RequestedJoinBulkIdentifierCategoryTag(name: 't1').save(failOnError: true)
            RequestedJoinBulkIdentifierCategoryTag t2 = new RequestedJoinBulkIdentifierCategoryTag(name: 't2').save(failOnError: true)
            RequestedJoinBulkIdentifierCategory a = new RequestedJoinBulkIdentifierCategory(name: 'A', label: 'o').addToTags(t1).save(failOnError: true)
            RequestedJoinBulkIdentifierCategory b = new RequestedJoinBulkIdentifierCategory(name: 'B', label: 'o', parent: a).addToTags(t2).save(failOnError: true)
            new RequestedJoinBulkIdentifierCategory(name: 'C', label: 'o', parent: b).save(failOnError: true)
            new RequestedJoinBulkIdentifierCategory(name: 'D', label: 'o').save(failOnError: true, flush: true)
        }
        manager.session.clear()
        fixture == 'node' ? RequestedJoinBulkIdentifierTreeNode : RequestedJoinBulkIdentifierCategory
    }

    /**
     * Runs the operation, the delete without referential checks with the checks of H2 turned off around it, and
     * gives what it returned or the simple name of the exception that it raised.
     */
    private String operate(Class type, DetachedCriteria query, String operation) {
        boolean unchecked = operation.endsWith('without referential checks')
        try {
            if (unchecked) {
                type.withSession { session -> session.createNativeQuery('SET REFERENTIAL_INTEGRITY FALSE').executeUpdate() }
            }
            switch (operation.tokenize(' ').first()) {
                case 'list':
                    return query.list()*.name.sort().join(',')
                case 'count':
                    return String.valueOf(query.count())
                case 'updateAll':
                    return "changed ${query.updateAll(label: 'c')}"
                default:
                    return "deleted ${query.deleteAll()}"
            }
        }
        catch (Exception e) {
            return "ERR:${e.class.simpleName}"
        }
        finally {
            if (unchecked) {
                type.withSession { session -> session.createNativeQuery('SET REFERENTIAL_INTEGRITY TRUE').executeUpdate() }
            }
            manager.session.clear()
        }
    }

    /**
     * The instances that are left, each with its label and its tags.
     */
    private static String rest(Class type) {
        type.list(sort: 'name').collect { "${it.name}:${it.label}[${it.tags.collect { tag -> tag instanceof String ? tag : tag.name }.sort().join(',')}]" }.join('+')
    }

    private void seedLinkedRing() {
        final List<RequestedJoinBulkIdentifierLinkedNode> nodes = ['first', 'second', 'third'].collect { String name ->
            new RequestedJoinBulkIdentifierLinkedNode(name: name, label: 'original')
                    .addToTags('x')
                    .save(failOnError: true)
        }
        manager.session.flush()
        nodes.eachWithIndex { RequestedJoinBulkIdentifierLinkedNode node, int index ->
            node.next = nodes[(index + 1) % nodes.size()]
        }
        manager.session.flush()
        manager.session.clear()
    }

    private static Object readLinkedNodes(String api, String shape, DetachedCriteria subquery) {
        if (api == 'createCriteria list') {
            return RequestedJoinBulkIdentifierLinkedNode.createCriteria().list {
                if (shape == 'inList') {
                    inList('next', subquery)
                }
                else {
                    notIn('next', subquery)
                }
            }*.name.sort()
        }
        final query = new DetachedCriteria(RequestedJoinBulkIdentifierLinkedNode).build {
            if (shape == 'inList') {
                inList('next', subquery)
            }
            else {
                notIn('next', subquery)
            }
        }
        api == 'detached count' ? query.count() : query.list()*.name.sort()
    }
}

@Entity
class RequestedJoinBulkIdentifierPrimitiveItem {
    long id
    String name
    RequestedJoinBulkIdentifierItemGroup group

    static constraints = {
        group nullable: true
    }

    static mapping = {
        version false
    }
}

@Entity
class RequestedJoinBulkIdentifierItemGroup {
    String name
}

@Entity
class RequestedJoinBulkIdentifierLinkedNode {
    String name
    String label
    RequestedJoinBulkIdentifierLinkedNode next

    static hasMany = [tags: String]

    static constraints = {
        next nullable: true
    }

    static mapping = {
        next cascade: 'none'
    }
}

@Entity
class RequestedJoinBulkIdentifierTreeNode {
    String name
    String label
    RequestedJoinBulkIdentifierTreeNode parent
    List<String> tags

    static hasMany = [tags: String]

    static constraints = {
        parent nullable: true
    }

    static mapping = {
        parent cascade: 'none'
    }
}

@Entity
class RequestedJoinBulkIdentifierCategory {
    String name
    String label
    RequestedJoinBulkIdentifierCategory parent

    static hasMany = [tags: RequestedJoinBulkIdentifierCategoryTag]

    static constraints = {
        parent nullable: true
    }

    static mapping = {
        parent cascade: 'none'
    }
}

@Entity
class RequestedJoinBulkIdentifierCategoryTag {
    String name
}

@Entity
class RequestedJoinBulkIdentifierRingNode {
    String name
    RequestedJoinBulkIdentifierRingNode next

    static hasMany = [tags: String]

    static constraints = {
        next nullable: true
    }

    static mapping = {
        next cascade: 'none'
    }
}
