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

import jakarta.persistence.criteria.JoinType

import org.testcontainers.mysql.MySQLContainer
import spock.lang.Issue
import spock.lang.PendingFeature
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.HibernateDatastore

/**
 * On MySQL, an update and a delete with a join type requested for an association to a sibling class that has a
 * table of its own: the subquery does not select from the table that is modified. A sibling of a joined hierarchy
 * shares the table of the root, so the update and the delete select the identifiers first, which a class with a
 * composite identifier does not support. The container is private to this spec and is stopped in cleanupSpec; every
 * feature rolls back its fixture and its write.
 */
@Requires({ HibernateGormDatastoreSpec.isDockerAvailable() })
class RequestedJoinSiblingTableSpec extends Specification {

    @Shared
    MySQLContainer mysql

    @Shared
    HibernateDatastore datastore

    void setupSpec() {
        mysql = new MySQLContainer('mysql:8.0')
                .withDatabaseName('requested_join_dialect')
                .withUsername('gorm')
                .withPassword('disposable-password')
                .withReuse(false)
        mysql.start()

        datastore = new HibernateDatastore([
                'dataSource.url': mysql.jdbcUrl,
                'dataSource.driverClassName': mysql.driverClassName,
                'dataSource.username': mysql.username,
                'dataSource.password': mysql.password,
                'dataSource.dbCreate': 'create-drop',
                'dataSource.logSql': true
        ], RequestedJoinSiblingTableRoot, RequestedJoinSiblingTablePeer, RequestedJoinSiblingTableOwner,
                RequestedJoinSiblingTableJoinedRoot, RequestedJoinSiblingTableJoinedPeer, RequestedJoinSiblingTableJoinedOwner,
                RequestedJoinSiblingTableCompositeRoot, RequestedJoinSiblingTableCompositePeer,
                RequestedJoinSiblingTableCompositeOwner)

        datastore.dataSource.connection.withCloseable { connection ->
            final metadata = connection.metaData
            assert metadata.databaseProductName == 'MySQL'
        }
    }

    void cleanupSpec() {
        try {
            datastore?.close()
        }
        finally {
            mysql?.stop()
        }
    }

    void 'actual MySQL persists and reloads an association between concrete sibling tables'() {
        expect:
        withFixture { Long ownerId, Long peerId ->
            assert RequestedJoinSiblingTableRoot.count() == 3
            assert RequestedJoinSiblingTableOwner.count() == 2
            assert RequestedJoinSiblingTablePeer.count() == 1
            assert RequestedJoinSiblingTableOwner.get(ownerId).peer.id == peerId
            assert new DetachedCriteria(RequestedJoinSiblingTableOwner)
                    .join('peer', JoinType.INNER).list()*.id == [ownerId]
            true
        }
    }

    @Unroll
    void 'actual MySQL permits correlated sibling-table HQL #operation'() {
        when:
        final result = withFixture { Long ownerId, Long peerId ->
            final String restriction = 'where owner.name = :selected and exists (select 1 from grails.gorm.tests.RequestedJoinSiblingTablePeer peer where peer = owner.peer)'
            final String hql = operation == 'updateAll' ?
                    'update grails.gorm.tests.RequestedJoinSiblingTableOwner owner set owner.name = :changed ' + restriction :
                    'delete from grails.gorm.tests.RequestedJoinSiblingTableOwner owner ' + restriction
            final Map parameters = operation == 'updateAll' ?
                    [selected: 'selected', changed: 'changed'] : [selected: 'selected']
            final Number changed = RequestedJoinSiblingTableOwner.executeUpdate(hql, parameters)
            rowsAfterMutation(changed, ownerId, peerId)
        }

        then:
        result == [changed: 1, ownerName: expectedName, unlinked: 1, peerName: 'peer', peers: 1]

        where:
        operation   || expectedName
        'updateAll' || 'changed'
        'deleteAll' || null
    }

    @Unroll
    void 'actual MySQL requested join permits sibling-table #operation'() {
        when:
        final result = withFixture { Long ownerId, Long peerId ->
            final query = new DetachedCriteria(RequestedJoinSiblingTableOwner)
                    .build { eq('name', 'selected') }
                    .join('peer', JoinType.INNER)
            assert query.list()*.id == [ownerId]
            final Number changed = operation == 'updateAll' ? query.updateAll(name: 'changed') : query.deleteAll()
            rowsAfterMutation(changed, ownerId, peerId)
        }

        then:
        result == [changed: 1, ownerName: expectedName, unlinked: 1, peerName: 'peer', peers: 1]

        where:
        operation   || expectedName
        'updateAll' || 'changed'
        'deleteAll' || null
    }

    void 'actual MySQL persists joined siblings in the table of their root and a table of their own'() {
        expect:
        withJoinedFixture { Long ownerId, Long otherId, Long peerId ->
            assert RequestedJoinSiblingTableJoinedRoot.count() == 3
            assert RequestedJoinSiblingTableJoinedOwner.count() == 2
            assert RequestedJoinSiblingTableJoinedPeer.count() == 1
            assert RequestedJoinSiblingTableJoinedOwner.get(ownerId).peer.id == peerId
            assert RequestedJoinSiblingTableJoinedOwner.get(otherId).peer == null
            RequestedJoinSiblingTableJoinedOwner.withSession { session ->
                assert session.createNativeQuery('select count(*) from requested_join_sibling_joined_root', Long).uniqueResult() == 3L
                assert session.createNativeQuery('select count(*) from requested_join_sibling_joined_owner', Long).uniqueResult() == 2L
                assert session.createNativeQuery('select count(*) from requested_join_sibling_joined_peer', Long).uniqueResult() == 1L
            }
            true
        }
    }

    @Unroll
    void 'actual MySQL permits a correlated HQL #operation of a joined sibling'() {
        when:
        final result = withJoinedFixture { Long ownerId, Long otherId, Long peerId ->
            final String restriction = 'where owner.name = :selected and exists (select 1 from grails.gorm.tests.RequestedJoinSiblingTableJoinedPeer peer where peer = owner.peer)'
            final String hql = operation == 'updateAll' ?
                    'update grails.gorm.tests.RequestedJoinSiblingTableJoinedOwner owner set owner.name = :changed ' + restriction :
                    'delete from grails.gorm.tests.RequestedJoinSiblingTableJoinedOwner owner ' + restriction
            final Map parameters = operation == 'updateAll' ?
                    [selected: 'selected', changed: 'changed'] : [selected: 'selected']
            final Number changed = RequestedJoinSiblingTableJoinedOwner.executeUpdate(hql, parameters)
            joinedRowsAfterMutation(changed, ownerId, otherId, peerId)
        }

        then:
        result == [changed: 1, selectedName: expectedName, otherName: 'other', otherPeer: null,
                   peerName: 'peer', peers: 1, owners: expectedOwners, roots: expectedOwners + 1]

        where:
        operation   || expectedName | expectedOwners
        'updateAll' || 'changed'    | 2
        'deleteAll' || null         | 1
    }

    @Unroll
    void 'actual MySQL #operation of a joined sibling with requestedJoin=#requestedJoin writes the selected owner'() {
        when:
        final result = withJoinedFixture { Long ownerId, Long otherId, Long peerId ->
            final query = new DetachedCriteria(RequestedJoinSiblingTableJoinedOwner).build {
                eq('name', 'selected')
            }
            if (requestedJoin) {
                query.join('peer', JoinType.INNER)
            }
            assert query.list()*.id == [ownerId]
            RequestedJoinSiblingTableJoinedOwner.withSession { session -> session.clear() }
            final Number changed = operation == 'updateAll' ? query.updateAll(name: 'changed') : query.deleteAll()
            joinedRowsAfterMutation(changed, ownerId, otherId, peerId)
        }

        then: 'the join type is applied by selecting the identifiers first, which MySQL allows'
        result == [changed: 1, selectedName: expectedName, otherName: 'other', otherPeer: null,
                   peerName: 'peer', peers: 1, owners: expectedOwners, roots: expectedOwners + 1]

        where:
        operation   | requestedJoin || expectedName | expectedOwners
        'updateAll' | false         || 'changed'    | 2
        'deleteAll' | false         || null         | 1
        'updateAll' | true          || 'changed'    | 2
        'deleteAll' | true          || null         | 1
    }

    /**
     * A class with a composite identifier whose requested inner join reaches a sibling class in the same table: the
     * update and the delete would select the identifiers first, since MySQL does not allow them to select from the
     * table that they modify, and a composite identifier is not supported there, so they refuse the write and change
     * no row. 8.0.x ignored the join type and wrote both selected owners, also the one without a peer; GORM for
     * Hibernate 5 fails with a {@code NullPointerException} and writes nothing. The list with the join returns the
     * owner with a peer only, and the write without the join changes both selected owners.
     */
    @Unroll
    void 'actual MySQL #operation of a composite-identifier owner with requestedJoin=#requestedJoin: #expected.changed'() {
        when:
        final result = withCompositeFixture {
            final query = compositeQuery(requestedJoin)
            final listed = query.list()*.code.sort()
            RequestedJoinSiblingTableCompositeOwner.withSession { session -> session.clear() }
            Object changed
            Boolean namesCompositeIdentifier = null
            try {
                changed = operation == 'updateAll' ? query.updateAll(name: 'changed') : query.deleteAll()
            }
            catch (UnsupportedOperationException refusal) {
                changed = refusal.class.simpleName
                namesCompositeIdentifier = refusal.message.contains('a composite identifier is not supported')
            }
            compositeRowsAfterMutation(listed, changed) + [namesCompositeIdentifier: namesCompositeIdentifier]
        }

        then:
        result == expected

        where:
        operation   | requestedJoin || expected
        'updateAll' | false         || [listed: ['linked', 'unlinked'], changed: 2, owners: [linked: 'changed', other: 'other', unlinked: 'changed'], peers: 1, roots: 4, namesCompositeIdentifier: null]
        'deleteAll' | false         || [listed: ['linked', 'unlinked'], changed: 2, owners: [other: 'other'], peers: 1, roots: 2, namesCompositeIdentifier: null]
        'updateAll' | true          || [listed: ['linked'], changed: 'UnsupportedOperationException', owners: [linked: 'selected', other: 'other', unlinked: 'selected'], peers: 1, roots: 4, namesCompositeIdentifier: true]
        'deleteAll' | true          || [listed: ['linked'], changed: 'UnsupportedOperationException', owners: [linked: 'selected', other: 'other', unlinked: 'selected'], peers: 1, roots: 4, namesCompositeIdentifier: true]
    }

    /**
     * The update and the delete with the requested join write the owner that the list with the join returns, and no
     * other: the selected owner without a peer and the other owner are left as they are.
     */
    @PendingFeature
    @Issue('https://github.com/apache/grails-core/issues/ISSUE_A3')
    @Unroll
    void 'actual MySQL #operation of a composite-identifier owner with a requested join writes only the owner that the join finds'() {
        when:
        final result = withCompositeFixture {
            final query = compositeQuery(true)
            final listed = query.list()*.code.sort()
            RequestedJoinSiblingTableCompositeOwner.withSession { session -> session.clear() }
            Object changed
            try {
                changed = operation == 'updateAll' ? query.updateAll(name: 'changed') : query.deleteAll()
            }
            catch (UnsupportedOperationException refusal) {
                changed = refusal.class.simpleName
            }
            compositeRowsAfterMutation(listed, changed)
        }

        then:
        result == expected

        where:
        operation   || expected
        'updateAll' || [listed: ['linked'], changed: 1, owners: [linked: 'changed', other: 'other', unlinked: 'selected'], peers: 1, roots: 4]
        'deleteAll' || [listed: ['linked'], changed: 1, owners: [other: 'other', unlinked: 'selected'], peers: 1, roots: 3]
    }

    private static DetachedCriteria compositeQuery(boolean requestedJoin) {
        final query = new DetachedCriteria(RequestedJoinSiblingTableCompositeOwner).build {
            eq('name', 'selected')
        }
        requestedJoin ? query.join('peer', JoinType.INNER) : query
    }

    private Object withCompositeFixture(Closure work) {
        RequestedJoinSiblingTableCompositeOwner.withNewTransaction { status ->
            try {
                final peer = new RequestedJoinSiblingTableCompositePeer(code: 'peer', revision: 1, name: 'peer').save(failOnError: true)
                new RequestedJoinSiblingTableCompositeOwner(code: 'linked', revision: 1, name: 'selected', peer: peer).save(failOnError: true)
                new RequestedJoinSiblingTableCompositeOwner(code: 'unlinked', revision: 1, name: 'selected').save(failOnError: true)
                new RequestedJoinSiblingTableCompositeOwner(code: 'other', revision: 1, name: 'other', peer: peer).save(failOnError: true, flush: true)
                RequestedJoinSiblingTableCompositeOwner.withSession { session -> session.clear() }
                assert RequestedJoinSiblingTableCompositeRoot.count() == 4
                work.call()
            }
            finally {
                status.setRollbackOnly()
            }
        }
    }

    private Map compositeRowsAfterMutation(List listed, Object changed) {
        RequestedJoinSiblingTableCompositeOwner.withSession { session -> session.clear() }
        [listed: listed,
         changed: changed instanceof Number ? ((Number) changed).intValue() : changed,
         owners: RequestedJoinSiblingTableCompositeOwner.list().collectEntries { [(it.code): it.name] }.sort(),
         peers: RequestedJoinSiblingTableCompositePeer.count(),
         roots: RequestedJoinSiblingTableCompositeRoot.count()]
    }

    private Object withJoinedFixture(Closure work) {
        RequestedJoinSiblingTableJoinedOwner.withNewTransaction { status ->
            try {
                final peer = new RequestedJoinSiblingTableJoinedPeer(name: 'peer').save(failOnError: true)
                final owner = new RequestedJoinSiblingTableJoinedOwner(name: 'selected', peer: peer).save(failOnError: true)
                final other = new RequestedJoinSiblingTableJoinedOwner(name: 'other').save(failOnError: true, flush: true)
                final Long ownerId = owner.id
                final Long otherId = other.id
                final Long peerId = peer.id
                RequestedJoinSiblingTableJoinedOwner.withSession { session -> session.clear() }
                assert RequestedJoinSiblingTableJoinedOwner.get(ownerId)?.peer?.id == peerId
                assert RequestedJoinSiblingTableJoinedOwner.get(otherId)?.peer == null
                RequestedJoinSiblingTableJoinedOwner.withSession { session -> session.clear() }
                work.call(ownerId, otherId, peerId)
            }
            finally {
                status.setRollbackOnly()
            }
        }
    }

    private Map joinedRowsAfterMutation(Number changed, Long ownerId, Long otherId, Long peerId) {
        RequestedJoinSiblingTableJoinedOwner.withSession { session -> session.clear() }
        [changed: changed,
         selectedName: RequestedJoinSiblingTableJoinedOwner.get(ownerId)?.name,
         otherName: RequestedJoinSiblingTableJoinedOwner.get(otherId)?.name,
         otherPeer: RequestedJoinSiblingTableJoinedOwner.get(otherId)?.peer,
         peerName: RequestedJoinSiblingTableJoinedPeer.get(peerId)?.name,
         peers: RequestedJoinSiblingTableJoinedPeer.count(),
         owners: RequestedJoinSiblingTableJoinedOwner.count(),
         roots: RequestedJoinSiblingTableJoinedRoot.count()]
    }

    private Object withFixture(Closure work) {
        RequestedJoinSiblingTableOwner.withNewTransaction { status ->
            try {
                final peer = new RequestedJoinSiblingTablePeer(name: 'peer').save(failOnError: true)
                final owner = new RequestedJoinSiblingTableOwner(name: 'selected', peer: peer).save(failOnError: true)
                new RequestedJoinSiblingTableOwner(name: 'unlinked').save(failOnError: true, flush: true)
                final Long ownerId = owner.id
                final Long peerId = peer.id
                RequestedJoinSiblingTableOwner.withSession { session -> session.clear() }
                assert RequestedJoinSiblingTableOwner.get(ownerId)?.peer?.id == peerId
                work.call(ownerId, peerId)
            }
            finally {
                status.setRollbackOnly()
            }
        }
    }

    private Map rowsAfterMutation(Number changed, Long ownerId, Long peerId) {
        RequestedJoinSiblingTableOwner.withSession { session -> session.clear() }
        [changed: changed,
         ownerName: RequestedJoinSiblingTableOwner.get(ownerId)?.name,
         unlinked: RequestedJoinSiblingTableOwner.countByName('unlinked'),
         peerName: RequestedJoinSiblingTablePeer.get(peerId)?.name,
         peers: RequestedJoinSiblingTablePeer.count()]
    }
}

@Entity
class RequestedJoinSiblingTableRoot {
    String name

    static mapping = {
        tablePerConcreteClass true
        id generator: 'table'
    }
}

@Entity
class RequestedJoinSiblingTablePeer extends RequestedJoinSiblingTableRoot {
}

@Entity
class RequestedJoinSiblingTableOwner extends RequestedJoinSiblingTableRoot {
    RequestedJoinSiblingTablePeer peer

    static constraints = {
        peer nullable: true
    }
}

@Entity
class RequestedJoinSiblingTableJoinedRoot {
    String name

    static mapping = {
        table 'requested_join_sibling_joined_root'
        tablePerHierarchy false
        id generator: 'table'
    }
}

@Entity
class RequestedJoinSiblingTableJoinedPeer extends RequestedJoinSiblingTableJoinedRoot {
    static mapping = {
        table 'requested_join_sibling_joined_peer'
    }
}

@Entity
class RequestedJoinSiblingTableJoinedOwner extends RequestedJoinSiblingTableJoinedRoot {
    RequestedJoinSiblingTableJoinedPeer peer

    static constraints = {
        peer nullable: true
    }

    static mapping = {
        table 'requested_join_sibling_joined_owner'
    }
}

@Entity
class RequestedJoinSiblingTableCompositeRoot implements Serializable {
    String code
    Integer revision
    String name

    static mapping = {
        table 'requested_join_sibling_composite_root'
        id composite: ['code', 'revision']
    }
}

@Entity
class RequestedJoinSiblingTableCompositePeer extends RequestedJoinSiblingTableCompositeRoot {
}

@Entity
class RequestedJoinSiblingTableCompositeOwner extends RequestedJoinSiblingTableCompositeRoot {
    RequestedJoinSiblingTableCompositePeer peer

    static constraints = {
        peer nullable: true
    }
}
