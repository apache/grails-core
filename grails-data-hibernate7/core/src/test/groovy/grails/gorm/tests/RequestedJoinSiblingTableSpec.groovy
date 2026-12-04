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
 * table of its own: the subquery does not select from the table that is modified. The container is private to this
 * spec and is stopped in cleanupSpec; every feature rolls back its fixture and its write.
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
        ], RequestedJoinSiblingTableRoot, RequestedJoinSiblingTablePeer, RequestedJoinSiblingTableOwner)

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
