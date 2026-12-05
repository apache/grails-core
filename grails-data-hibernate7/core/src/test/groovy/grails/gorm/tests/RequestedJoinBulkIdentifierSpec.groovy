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
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.springframework.dao.DataIntegrityViolationException
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Unroll

import jakarta.persistence.criteria.JoinType

/**
 * An update and a delete with a requested join type write the instances by their identifiers: a row of a right join
 * without an instance has no identifier to write, a subquery without a projection selects its instances, as in the
 * statement of the update, and a delete that is restricted cannot remove instances that refer to each other in a
 * ring, with or without a requested join, as H2 checks the foreign key for each row.
 */
class RequestedJoinBulkIdentifierSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinBulkIdentifierPrimitiveItem, RequestedJoinBulkIdentifierItemGroup, RequestedJoinBulkIdentifierRingNode,
                RequestedJoinBulkIdentifierLinkedNode)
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
        final changed = query.updateAll(label: 'changed')
        manager.session.clear()
        final List<RequestedJoinBulkIdentifierLinkedNode> rows = RequestedJoinBulkIdentifierLinkedNode.list(sort: 'name')

        then: 'only the first node refers to the second node, and the ring is unchanged'
        [count: changed, labels: rows.collectEntries { [(it.name): it.label] }, links: rows.collectEntries { [(it.name): it.next.name] }] == [
                count: 1,
                labels: [first: 'changed', second: 'original', third: 'original'],
                links: [first: 'second', second: 'third', third: 'first']
        ]

        where:
        requestedJoin << [false, true]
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
        3         | 'none'      || 'deleted 3'
        501       | 'none'      || 'deleted 501'
    }

    /**
     * A criteria query that lists or counts with {@code inList('next', subquery)} or {@code notIn('next', subquery)},
     * where the subquery has no projection, compares {@code next} with the nodes that the subquery selects, the second
     * node, as the statement of an update does in the feature above: {@code inList} keeps the first node, and
     * {@code notIn} the second and the third. Hibernate 7 selects {@code next} of the second node from the subquery,
     * which is the third node, so it keeps the second node, or the first and the third; GORM for Hibernate 5 fails
     * with an empty select list.
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/17335')
    @Unroll
    void '#api with #shape of a subquery without a projection compares with the nodes of the subquery'() {
        given:
        seedLinkedRing()
        final subquery = new DetachedCriteria(RequestedJoinBulkIdentifierLinkedNode).build {
            eq('name', 'second')
        }

        expect:
        readLinkedNodes(api, shape, subquery) == expected

        where:
        api                   | shape    || expected
        'detached list'       | 'inList' || ['first']
        'detached list'       | 'notIn'  || ['second', 'third']
        'createCriteria list' | 'inList' || ['first']
        'createCriteria list' | 'notIn'  || ['second', 'third']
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
        readLinkedNodes('detached count', shape, subquery) == expected

        where:
        shape    || expected
        'inList' || 1
        'notIn'  || 2
    }

    /**
     * Comparing with a subquery leaves the subquery as it was: it still has no projection and still lists the second
     * node. Hibernate 7 adds the projection of {@code next} to it, so that it lists the third node afterwards.
     */
    @PendingFeature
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
        readLinkedNodes(api, shape, subquery)

        then:
        [projections: subquery.projections.size(), listed: subquery.list()*.name] == [projections: 0, listed: ['second']]

        where:
        api                   | shape
        'detached list'       | 'inList'
        'detached list'       | 'notIn'
        'createCriteria list' | 'inList'
        'createCriteria list' | 'notIn'
        'detached count'      | 'inList'
        'detached count'      | 'notIn'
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
