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
 * shares the table of the root, so the update and the delete select the identifiers first. The container is private
 * to this spec and is stopped in cleanupSpec; every feature rolls back its fixture and its write.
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
                RequestedJoinSiblingTableJoinedRoot, RequestedJoinSiblingTableJoinedPeer, RequestedJoinSiblingTableJoinedOwner)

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
