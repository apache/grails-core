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

package grails.gorm.tests

import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.config.NullKeyStrategy
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.orm.hibernate.HibernateDatastore

/**
 * Finding the {@code MODE} of an H2 database uses the connection of the current session: with a pool of one
 * connection, which a transaction holds, a validation does not wait for a second one.
 */
class UniqueNullsConnection7Spec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            'dataSource.url'                  : 'jdbc:h2:mem:uniqueNullsConnection7;LOCK_TIMEOUT=10000',
            'dataSource.dbCreate'             : 'create-drop',
            'dataSource.properties.maxActive' : 1,
            'dataSource.properties.maxIdle'   : 1,
            'dataSource.properties.initialSize': 1,
            'dataSource.properties.maxWait'   : 5000
    ]), UnqPooled)

    void 'validating inside a transaction that holds the only connection does not wait for another'() {
        expect:
        UnqPooled.withTransaction {
            new UnqPooled(language: 'en', country: 'US').save(flush: true, failOnError: true)
            millisToValidate() < 4000
        }
    }

    void 'validating inside a transaction of the Hibernate session does not wait for another connection'() {
        expect:
        UnqPooled.withNewSession { session ->
            def transaction = session.beginTransaction()
            try {
                session.createNativeQuery('select 1').list()
                millisToValidate() < 4000
            }
            finally {
                transaction.rollback()
            }
        }
    }

    void 'validating inside a JDBC transaction on a data source that is not transaction aware does not wait'() {
        given: 'a pool of one connection handed to the datastore as it is'
        def pool = new org.apache.tomcat.jdbc.pool.DataSource(
                url: "jdbc:h2:mem:uniqueNullsRaw7;LOCK_TIMEOUT=10000", driverClassName: 'org.h2.Driver',
                username: 'sa', password: '', maxActive: 1, maxIdle: 1, initialSize: 1, maxWait: 5000)
        HibernateDatastore raw = new HibernateDatastore(pool, DatastoreUtils.createPropertyResolver(
                ['dataSource.dbCreate': 'create-drop']), new DefaultApplicationEventPublisher(), UnqPooled)

        expect:
        UnqPooled.withNewSession {
            new TransactionTemplate(new DataSourceTransactionManager(pool)).execute { status ->
                // nothing to commit, and the session has no transaction of its own to flush in
                status.setRollbackOnly()
                millisToValidate() < 4000
            }
        }

        cleanup:
        raw?.close()
        pool?.close()
    }

    void 'the mode is read from the database when the bound session is #state'() {
        given: 'a mode the URL does not show'
        UnqPooled.withTransaction {
            datastore.sessionFactory.currentSession.createNativeQuery('SET MODE Oracle').executeUpdate()
        }

        expect:
        UnqPooled.withNewSession { session ->
            if (close) {
                session.close()
            }
            datastore.databaseNullKeyStrategy == NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
        }

        where:
        state    | close
        'open'   | false
        'closed' | true
    }

    void 'database nulls follow the #auditing connection mode and look up the row there'() {
        given:
        HibernateDatastore named = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSources.lookup.url': "jdbc:h2:mem:lookup;MODE=${lookup}".toString(),
                'dataSources.auditing.url': "jdbc:h2:mem:auditing;MODE=${auditing}".toString(),
                'hibernate.hbm2ddl.auto': 'create-drop'
        ]), NamedTranslation)
        NamedTranslation.auditing.withTransaction {
            new NamedTranslation(language: 'en').auditing.save(validate: false, flush: true)
        }

        expect:
        NamedTranslation.lookup.withTransaction { NamedTranslation.lookup.count() } == 0
        NamedTranslation.auditing.withTransaction {
            assert NamedTranslation.auditing.count() == 1
            def duplicate = new NamedTranslation(language: 'en')
            assert duplicate.validate() == valid
            assert duplicate.errors.hasFieldErrors('language') == !valid
            new NamedTranslation(language: 'fr').validate()
        }

        cleanup:
        named?.close()

        where:
        lookup    | auditing  || valid
        'REGULAR' | 'Oracle'  || false
        'Oracle'  | 'REGULAR' || true
    }

    private static long millisToValidate() {
        long start = System.currentTimeMillis()
        new UnqPooled(language: 'fr', country: null).validate()
        System.currentTimeMillis() - start
    }
}

@Entity
class NamedTranslation {
    String language
    String country
    static mapping = { datasources(['lookup', 'auditing']) }
    static constraints = {
        language unique: [group: 'country', nulls: 'database']
        country nullable: true
    }
}

@Entity
class UnqPooled {
    String language
    String country

    static constraints = {
        language unique: [group: 'country', nulls: 'database']
        country nullable: true
    }
}
