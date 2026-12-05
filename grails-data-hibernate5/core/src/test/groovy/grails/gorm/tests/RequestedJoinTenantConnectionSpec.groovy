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

import java.util.UUID

import jakarta.persistence.criteria.JoinType

import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import grails.gorm.multitenancy.Tenants
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A static list, {@code findWhere}, {@code findAllWhere}, and {@code find} and {@code findAll} with an example, on a
 * named connection read that connection while a DATABASE tenant is bound, with and without a requested join type,
 * and inside a transaction of the connection. The entities do not implement MultiTenant: they are mapped to both
 * connections through datasource 'ALL'.
 *
 * <p>The same rows with Hibernate 5, each of which returns the value of the Hibernate 7 specification. The features that
 * the Hibernate 7 specification marks pending for issue 17336 run as ordinary features here.
 */
class RequestedJoinTenantConnectionSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    void setupSpec() {
        final database = 'requested_join_connection_' + UUID.randomUUID().toString().replace('-', '')
        datastore = new HibernateDatastore([
                'grails.gorm.multiTenancy.mode': MultiTenancySettings.MultiTenancyMode.DATABASE,
                'grails.gorm.multiTenancy.tenantResolverClass': RequestedJoinConnectionTenantResolver,
                'dataSource.url': "jdbc:h2:mem:${database}_default;DB_CLOSE_DELAY=-1".toString(),
                'dataSource.dbCreate': 'create-drop',
                'dataSource.dialect': H2Dialect.name,
                'dataSources.secondary.url': "jdbc:h2:mem:${database}_secondary;DB_CLOSE_DELAY=-1".toString(),
                'dataSources.secondary.dbCreate': 'create-drop',
                'dataSources.secondary.dialect': H2Dialect.name
        ], RequestedJoinConnectionBook, RequestedJoinConnectionAuthor, RequestedJoinConnectionSharedBook,
                RequestedJoinConnectionSharedAuthor)

        RequestedJoinConnectionBook.'default'.withNewTransaction {
            final author = new RequestedJoinConnectionAuthor(name: 'Default author').save(failOnError: true)
            new RequestedJoinConnectionBook(title: 'Default book', author: author).save(failOnError: true, flush: true)
        }
        RequestedJoinConnectionBook.secondary.withNewTransaction {
            final author = new RequestedJoinConnectionAuthor(name: 'Secondary author').secondary.save(failOnError: true)
            new RequestedJoinConnectionBook(title: 'Secondary book', author: author).secondary.save(failOnError: true)
            new RequestedJoinConnectionBook(title: 'Secondary unlinked').secondary.save(failOnError: true, flush: true)
        }
        // a book with the same title on both connections, so that a finder that reads the wrong one finds a book too
        RequestedJoinConnectionSharedBook.'default'.withNewTransaction {
            final author = new RequestedJoinConnectionSharedAuthor(name: 'Default shared author')
                    .'default'.save(failOnError: true)
            new RequestedJoinConnectionSharedBook(title: 'Shared title', author: author)
                    .'default'.save(failOnError: true, flush: true)
        }
        RequestedJoinConnectionSharedBook.secondary.withNewTransaction {
            final author = new RequestedJoinConnectionSharedAuthor(name: 'Secondary shared author')
                    .secondary.save(failOnError: true)
            new RequestedJoinConnectionSharedBook(title: 'Shared title', author: author)
                    .secondary.save(failOnError: true, flush: true)
        }
    }

    @Unroll
    void 'HQL list and page retain explicit #connection with tenant scope #tenantScope'() {
        when:
        final actual = withConnections(tenantScope) {
            final api = RequestedJoinConnectionBook."$connection"
            final books = api.list()
            final page = api.list(max: 10)
            [titles: books*.title.sort(), pageTitles: page*.title.sort(), total: page.totalCount]
        }

        then:
        actual == [titles: expectedTitles, pageTitles: expectedTitles, total: expectedTitles.size()]

        where:
        connection  | tenantScope || expectedTitles
        'default'   | false       || ['Default book']
        'default'   | true        || ['Default book']
        'secondary' | false       || ['Secondary book', 'Secondary unlinked']
        'secondary' | true        || ['Secondary book', 'Secondary unlinked']
    }

    @Unroll
    void 'requested LEFT list retains explicit #connection with tenant scope #tenantScope'() {
        when:
        final titles = withConnections(tenantScope) {
            RequestedJoinConnectionBook."$connection".list(fetch: [author: JoinType.LEFT])*.title.sort()
        }

        then:
        titles == expectedTitles

        where:
        connection  | tenantScope || expectedTitles
        'default'   | false       || ['Default book']
        'default'   | true        || ['Default book']
        'secondary' | false       || ['Secondary book', 'Secondary unlinked']
        'secondary' | true        || ['Secondary book', 'Secondary unlinked']
    }

    @Unroll
    void 'requested LEFT page and total retain explicit #connection with tenant scope #tenantScope'() {
        when:
        final actual = withConnections(tenantScope) {
            final page = RequestedJoinConnectionBook."$connection".list(fetch: [author: JoinType.LEFT], max: 10)
            [titles: page*.title.sort(), total: page.totalCount]
        }

        then:
        actual == [titles: expectedTitles, total: expectedTitles.size()]

        where:
        connection  | tenantScope || expectedTitles
        'default'   | false       || ['Default book']
        'default'   | true        || ['Default book']
        'secondary' | false       || ['Secondary book', 'Secondary unlinked']
        'secondary' | true        || ['Secondary book', 'Secondary unlinked']
    }

    @Unroll
    void 'explicit default #method with requestedLeft=#requestedLeft, transaction=#transactional and tenant scope #tenantScope reads the default connection'() {
        when:
        final authors = withConnections(tenantScope) {
            final Closure read = {
                assert RequestedJoinConnectionSharedBook.'default'.withSession { Session session -> session.transaction.active } == transactional
                final Map arguments = requestedLeft ? [fetch: [author: JoinType.LEFT]] : [:]
                final Object criterion = method in ['find', 'findAll'] ?
                        new RequestedJoinConnectionSharedBook(title: 'Shared title') : [title: 'Shared title']
                final Object result = RequestedJoinConnectionSharedBook.'default'."$method"(criterion, arguments)
                final List books = result instanceof List ? (List) result : result == null ? [] : [result]
                // read while both sessions are bound, so that the author of the call without a join type loads
                books.collect { it.author?.name }
            }
            transactional ? RequestedJoinConnectionSharedBook.'default'.withTransaction { read.call() } : read.call()
        }

        then: 'the book of the default connection, and not the book with the same title on the tenant connection'
        authors == ['Default shared author']

        where:
        [method, requestedLeft, transactional, tenantScope] << [
                ['findWhere', 'findAllWhere', 'find', 'findAll'],
                [false, true],
                [false, true],
                [false, true]
        ].combinations()
    }

    /**
     * A sorted {@code findWhere} or {@code findAllWhere} on the default connection reads the default connection, with
     * and without a transaction, as long as no DATABASE tenant is bound; the feature below covers a bound tenant.
     */
    @Unroll
    void 'explicit default sorted #method with transaction=#transactional and no tenant scope reads the default connection'() {
        when:
        final authors = withConnections(false) { readSorted(method, transactional) }

        then:
        authors == ['Default shared author']

        where:
        [method, transactional] << [['findWhere', 'findAllWhere'], [false, true]].combinations()
    }

    /**
     * A sorted {@code findWhere} or {@code findAllWhere} on the default connection reads the default connection while a
     * DATABASE tenant is bound, as the same call without a sort does, and as GORM for Hibernate 5 does with and without
     * a sort. Hibernate 7 runs the sorted call on the session of the tenant: it reads the book of the tenant connection,
     * and inside a transaction of the default connection it fails with a {@code TransactionRequiredException}.
     */
    @Issue('https://github.com/apache/grails-core/issues/17336')
    @Unroll
    void 'explicit default sorted #method with transaction=#transactional and tenant scope reads the default connection'() {
        when:
        final authors = withConnections(true) { readSorted(method, transactional) }

        then:
        authors == ['Default shared author']

        where:
        [method, transactional] << [['findWhere', 'findAllWhere'], [false, true]].combinations()
    }

    /**
     * The sorted calls of the features above with a join type for the author, {@code fetch: [author: JoinType.LEFT]},
     * read the default connection as long as no DATABASE tenant is bound, as on 8.0.x (847e06d5f92) and with
     * Hibernate 5; the feature below covers a bound tenant.
     */
    @Unroll
    void 'explicit default sorted #method with a join type, transaction=#transactional and no tenant scope reads the default connection'() {
        when:
        final authors = withConnections(false) {
            readShared('default', method, [sort: 'title', fetch: [author: JoinType.LEFT]], transactional)
        }

        then:
        authors == ['Default shared author']

        where:
        [method, transactional] << [['findWhere', 'findAllWhere'], [false, true]].combinations()
    }

    /**
     * A sorted {@code findWhere} or {@code findAllWhere} with a join type for the author on the default connection reads
     * the default connection while a DATABASE tenant is bound, as GORM for Hibernate 5 does with and without a sort and
     * a join type. Hibernate 7 runs the sorted call on the session of the tenant with a join type as well, as it runs
     * the sorted call without one (the pending feature above) and as on 8.0.x (847e06d5f92): it reads the book of the
     * tenant connection, and inside a transaction of the default connection it fails with a
     * {@code TransactionRequiredException}. The same call without a sort reads the default connection (the first
     * feature of {@code findWhere} above).
     */
    @Issue('https://github.com/apache/grails-core/issues/17336')
    @Unroll
    void 'explicit default sorted #method with a join type, transaction=#transactional and tenant scope reads the default connection'() {
        when:
        final authors = withConnections(true) {
            readShared('default', method, [sort: 'title', fetch: [author: JoinType.LEFT]], transactional)
        }

        then:
        authors == ['Default shared author']

        where:
        [method, transactional] << [['findWhere', 'findAllWhere'], [false, true]].combinations()
    }

    /**
     * {@code findWhere} and {@code findAllWhere} on the named connection {@code secondary} read that connection, with
     * and without a sort and a join type for the author, inside a transaction of the connection and outside one, also
     * while the DATABASE tenant {@code default} is bound: a named connection is not routed to the tenant. That is the
     * result of 8.0.x (847e06d5f92) and of GORM for Hibernate 5 for each of these calls.
     */
    @Unroll
    void 'explicit secondary #method with sorted=#sorted, requestedLeft=#requestedLeft, transaction=#transactional and tenant scope #tenantScope reads the secondary connection'() {
        given:
        final Map arguments = [:]
        if (sorted) {
            arguments.sort = 'title'
        }
        if (requestedLeft) {
            arguments.fetch = [author: JoinType.LEFT]
        }

        when:
        final authors = withConnectionsAndTenant(tenantScope ? ConnectionSource.DEFAULT : null) {
            readShared('secondary', method, arguments, transactional)
        }

        then: 'the book of the secondary connection, and not the book with the same title on the tenant connection'
        authors == ['Secondary shared author']

        where:
        [method, sorted, requestedLeft, transactional, tenantScope] << [
                ['findWhere', 'findAllWhere'],
                [false, true],
                [false, true],
                [false, true],
                [false, true]
        ].combinations()
    }

    /**
     * The authors of the books with the shared title that {@code findWhere} or {@code findAllWhere} on the connection
     * returns, read while both sessions are bound, inside a transaction of the connection or outside one.
     */
    private static List<String> readShared(String connection, String method, Map arguments, boolean transactional) {
        final Closure read = {
            assert RequestedJoinConnectionSharedBook."$connection".withSession { Session session -> session.transaction.active } == transactional
            final Object result = RequestedJoinConnectionSharedBook."$connection"."$method"([title: 'Shared title'], arguments)
            final List books = result instanceof List ? (List) result : result == null ? [] : [result]
            books.collect { it.author?.name }
        }
        (List<String>) (transactional ? RequestedJoinConnectionSharedBook."$connection".withTransaction { read.call() } : read.call())
    }

    private static List<String> readSorted(String method, boolean transactional) {
        final Closure read = {
            final Object result = RequestedJoinConnectionSharedBook.'default'."$method"([title: 'Shared title'], [sort: 'title'])
            final List books = result instanceof List ? (List) result : result == null ? [] : [result]
            books.collect { it.author?.name }
        }
        (List<String>) (transactional ? RequestedJoinConnectionSharedBook.'default'.withTransaction { read.call() } : read.call())
    }

    private Object withConnections(boolean tenantScope, Closure work) {
        // Bind both native sessions before the tenant scope, so a wrong connection produces observable rows
        // rather than a missing-session exception. Each case gets fresh persistence contexts.
        RequestedJoinConnectionBook.'default'.withNewSession {
            RequestedJoinConnectionBook.secondary.withNewSession {
                if (tenantScope) {
                    return Tenants.withId(datastore, 'secondary') { -> work.call() }
                }
                work.call()
            }
        }
    }

    /**
     * Runs the work as {@link #withConnections} does, with the given tenant bound, or without a tenant for
     * {@code null}.
     */
    private Object withConnectionsAndTenant(String tenant, Closure work) {
        RequestedJoinConnectionBook.'default'.withNewSession {
            RequestedJoinConnectionBook.secondary.withNewSession {
                if (tenant != null) {
                    return Tenants.withId(datastore, tenant) { -> work.call() }
                }
                work.call()
            }
        }
    }
}

class RequestedJoinConnectionTenantResolver implements TenantResolver {

    @Override
    Serializable resolveTenantIdentifier() {
        ConnectionSource.DEFAULT
    }
}

@Entity
class RequestedJoinConnectionBook {

    String title
    RequestedJoinConnectionAuthor author

    static belongsTo = [RequestedJoinConnectionAuthor]
    static mapping = { datasource 'ALL' }
    static constraints = { author nullable: true }
}

@Entity
class RequestedJoinConnectionAuthor {

    String name
    Collection<RequestedJoinConnectionBook> books

    static hasMany = [books: RequestedJoinConnectionBook]
    static mapping = { datasource 'ALL' }
}

@Entity
class RequestedJoinConnectionSharedBook {

    String title
    RequestedJoinConnectionSharedAuthor author

    static mapping = { datasource 'ALL' }
    static constraints = { author nullable: true }
}

@Entity
class RequestedJoinConnectionSharedAuthor {

    String name

    static mapping = { datasource 'ALL' }
}
