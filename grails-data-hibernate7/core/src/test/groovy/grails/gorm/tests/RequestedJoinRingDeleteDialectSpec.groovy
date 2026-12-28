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
import org.springframework.dao.DataIntegrityViolationException
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.spock.Testcontainers
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Requires
import spock.lang.Shared

import jakarta.persistence.criteria.JoinType

/**
 * On PostgreSQL, which checks a foreign key when a statement ends, a delete of instances that refer to each other
 * in a ring: one statement removes the ring, and a delete with a requested join type through a join table, which goes
 * by identifiers in batches, removes a ring that fits one batch; a larger one is refused, which the pending feature records.
 * A delete with a requested join type through the tags of the parent of a node removes the nodes that it selects.
 */
@Testcontainers
@Requires({ isDockerAvailable() })
class RequestedJoinRingDeleteDialectSpec extends HibernateGormDatastoreSpec {

    @Shared PostgreSQLContainer postgres = new PostgreSQLContainer(DatabaseContainers.postgresImage)

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinRingDeleteDialectNode, RequestedJoinRingDeleteDialectTreeNode)
    }

    void 'deleteAll of a #nodeCount-node ring restricted by #restriction on PostgreSQL: #expected'() {
        expect:
        deleteRing(nodeCount, restriction) == expected

        where:
        nodeCount | restriction || expected
        3         | 'none'      || 'deleted 3'
        3         | 'criterion' || 'deleted 3'
        3         | 'join'      || 'deleted 3'
        500       | 'join'      || 'deleted 500'
        501       | 'none'      || 'deleted 501'
        501       | 'criterion' || 'deleted 501'
    }

    @Issue('https://github.com/apache/grails-core/issues/17334')
    @PendingFeature(reason = 'the first batch of identifiers leaves an instance that refers to a deleted one')
    void 'deleteAll with a requested join deletes a ring of more instances than one batch of identifiers holds'() {
        expect:
        deleteRing(501, 'join') == 'deleted 501'
    }

    /**
     * Node A has the tag x, node B has the parent A and the tag y, and node C has the parent B and no tag. The inner
     * join of {@code parent.tags} selects B and C, and PostgreSQL checks a foreign key when a statement ends, so the
     * delete removes both, as the delete restricted to their names does, and A keeps its tag. The path reaches the
     * tags of the queried class through the parent, which Hibernate clears before it deletes, so the delete selects
     * the identifiers first. 8.0.x (847e06d5f92) ignored the join type and deleted all three nodes. At 8019e003ff0 the
     * delete was one statement, and Hibernate cleared the tags of B before it read the restriction, which then no
     * longer found C: the delete of B alone was refused for the reference of C to B.
     */
    void 'deleteAll of a tree restricted by #restriction on PostgreSQL: #expected'() {
        expect:
        deleteTree(restriction) == expected

        where:
        restriction                 || expected
        "join('parent.tags', INNER)" || 'deleted 2; A[x]'
        "inList('name', [B, C])"     || 'deleted 2; A[x]'
    }

    private String deleteTree(String restriction) {
        startOnPostgres()
        RequestedJoinRingDeleteDialectTreeNode a = new RequestedJoinRingDeleteDialectTreeNode(name: 'A').addToTags('x').save(failOnError: true)
        RequestedJoinRingDeleteDialectTreeNode b = new RequestedJoinRingDeleteDialectTreeNode(name: 'B', parent: a).addToTags('y').save(failOnError: true)
        new RequestedJoinRingDeleteDialectTreeNode(name: 'C', parent: b).save(failOnError: true)
        session.flush()
        session.clear()

        DetachedCriteria query = restriction.startsWith('join') ?
                new DetachedCriteria(RequestedJoinRingDeleteDialectTreeNode).join('parent.tags', JoinType.INNER) :
                new DetachedCriteria(RequestedJoinRingDeleteDialectTreeNode).build { inList('name', ['B', 'C']) }
        String outcome
        try {
            outcome = "deleted ${query.deleteAll()}"
        }
        catch (DataIntegrityViolationException ignored) {
            outcome = 'foreign key violation'
        }
        session.clear()
        "${outcome}; ${RequestedJoinRingDeleteDialectTreeNode.list(sort: 'name').collect { "${it.name}[${it.tags.sort().join(',')}]" }.join('+')}"
    }

    private void startOnPostgres() {
        if (!postgres.isRunning()) {
            postgres.start()
        }
        manager.destroy()
        manager.grailsConfig = [
                'dataSource.url'            : postgres.jdbcUrl,
                'dataSource.driverClassName': postgres.driverClassName,
                'dataSource.username'       : postgres.username,
                'dataSource.password'       : postgres.password,
                'dataSource.dbCreate'       : 'create-drop',
                'hibernate.hbm2ddl.auto'    : 'create',
        ]
        manager.setup(this.class)
    }

    /**
     * Deletes a ring of nodes with a tag each, every one referring to the next and the last one to the first.
     */
    private String deleteRing(int nodeCount, String restriction) {
        startOnPostgres()

        List<RequestedJoinRingDeleteDialectNode> nodes = (0..<nodeCount).collect { int index ->
            new RequestedJoinRingDeleteDialectNode(name: "node-${index}").addToTags('tag').save(failOnError: true)
        }
        session.flush()
        nodes.eachWithIndex { RequestedJoinRingDeleteDialectNode node, int index ->
            node.next = nodes[(index + 1) % nodeCount]
        }
        session.flush()
        session.clear()
        assert RequestedJoinRingDeleteDialectNode.count() == nodeCount
        assert RequestedJoinRingDeleteDialectNode.countByNextIsNotNull() == nodeCount

        DetachedCriteria query = new DetachedCriteria(RequestedJoinRingDeleteDialectNode)
        if (restriction == 'join') {
            query = query.join('tags', JoinType.INNER)
        }
        else if (restriction == 'criterion') {
            query = query.build { like('name', 'node-%') }
        }
        try {
            return "deleted ${query.deleteAll()}"
        }
        catch (DataIntegrityViolationException ignored) {
            return 'foreign key violation'
        }

    }
}

@Entity
class RequestedJoinRingDeleteDialectNode {
    String name
    RequestedJoinRingDeleteDialectNode next

    static hasMany = [tags: String]

    static constraints = {
        next nullable: true
    }

    static mapping = {
        next cascade: 'none'
    }
}

@Entity
class RequestedJoinRingDeleteDialectTreeNode {
    String name
    RequestedJoinRingDeleteDialectTreeNode parent
    List<String> tags

    static hasMany = [tags: String]

    static constraints = {
        parent nullable: true
    }

    static mapping = {
        parent cascade: 'none'
    }
}
