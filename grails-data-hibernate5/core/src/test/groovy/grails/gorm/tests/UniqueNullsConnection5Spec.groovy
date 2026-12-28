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
class UniqueNullsConnection5Spec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            'dataSource.url'                  : 'jdbc:h2:mem:uniqueNullsConnection5;LOCK_TIMEOUT=10000',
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
                url: "jdbc:h2:mem:uniqueNullsRaw5;LOCK_TIMEOUT=10000", driverClassName: 'org.h2.Driver',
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

    void 'a mode set by INIT is read with #identifiers identifiers: #mode gives #strategy'() {
        given: 'a mode the URL has no MODE setting for, on a database whose identifier case is #identifiers'
        HibernateDatastore h2 = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url'     : "jdbc:h2:mem:uniqueNullsCase5${row};${settings}INIT=SET MODE ${mode};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate': 'create-drop'
        ]), UnqPooled)

        expect:
        h2.databaseNullKeyStrategy == strategy

        cleanup:
        h2?.close()

        where:
        row | identifiers       | settings                                          | mode          || strategy
        1   | 'upper-case'      | ''                                                | 'MSSQLServer' || NullKeyStrategy.VALUE
        2   | 'upper-case'      | ''                                                | 'Oracle'      || NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
        3   | 'case-preserving' | 'DATABASE_TO_UPPER=FALSE;'                        | 'MSSQLServer' || NullKeyStrategy.VALUE
        4   | 'case-preserving' | 'DATABASE_TO_UPPER=FALSE;'                        | 'Oracle'      || NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
        5   | 'lower-case'      | 'DATABASE_TO_LOWER=TRUE;DATABASE_TO_UPPER=FALSE;' | 'MSSQLServer' || NullKeyStrategy.VALUE
        6   | 'lower-case'      | 'DATABASE_TO_LOWER=TRUE;DATABASE_TO_UPPER=FALSE;' | 'Oracle'      || NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
    }

    void 'validation through an initialized parent proxy uses the #child.simpleName mapping'() {
        given:
        HibernateDatastore products = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url': 'jdbc:h2:mem:uniqueNullProxy',
                'dataSource.dbCreate': 'create-drop',
                'grails.gorm.default.mapping': { uniqueNulls parentReading }
        ]), ProductOwner, RegionalProduct, StrictProduct, OptionalProduct)
        def ownerId = ProductOwner.withTransaction {
            child.newInstance(name: name, region: region).save(flush: true, failOnError: true)
            def product = child.newInstance(name: 'B', region: region).save(flush: true, failOnError: true)
            new ProductOwner(product: product).save(flush: true, failOnError: true).id
        }

        expect:
        ProductOwner.withNewSession { session ->
            def owner = ProductOwner.get(ownerId)
            def proxy = owner.product
            assert proxy instanceof org.hibernate.proxy.HibernateProxy
            org.hibernate.Hibernate.initialize(proxy)
            def product = org.hibernate.Hibernate.unproxy(proxy)
            assert product.class == child
            product.name = name
            assert owner.product.is(proxy)
            assert owner.validate() == valid
            assert owner.errors.hasFieldErrors('product.name') == !valid
            child.newInstance(name: name, region: region).validate() == valid
        }

        cleanup:
        products?.close()

        where:
        parentReading | child           | name | region || valid
        'skip'        | StrictProduct   | 'A'  | null   || false
        'value'       | OptionalProduct | null | 'US'   || true
    }

    void 'a value reading from #source looks the key up on the connection of the transaction: #key stored on #stored'() {
        given:
        HibernateDatastore named = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSources.lookup.url'  : 'jdbc:h2:mem:valueLookup5',
                'dataSources.auditing.url': 'jdbc:h2:mem:valueAuditing5',
                'hibernate.hbm2ddl.auto'  : 'create-drop'
        ]), NamedValueTranslation, NamedMappedTranslation)
        entity."$stored".withTransaction {
            entity.newInstance(key)."$stored".save(validate: false, flush: true)
        }

        expect: 'the duplicate is found only inside a transaction of the connection that holds the row'
        ['lookup', 'auditing'].every { String connection ->
            entity."$connection".withTransaction {
                def duplicate = entity.newInstance(key)
                duplicate.validate() == (connection != stored) && duplicate.errors.hasFieldErrors('language') == (connection == stored)
            }
        }

        cleanup:
        named?.close()

        where:
        [source, entity, key, stored] << [
                [['the constraint', NamedValueTranslation], ['the mapping', NamedMappedTranslation]],
                [[language: 'en', country: null], [language: null, country: 'US']],
                ['auditing', 'lookup']
        ].combinations().collect { List row -> [row[0][0], row[0][1], row[1], row[2]] }
    }

    private static long millisToValidate() {
        long start = System.currentTimeMillis()
        new UnqPooled(language: 'fr', country: null).validate()
        System.currentTimeMillis() - start
    }
}

@Entity
class ProductOwner {
    RegionalProduct product
    static mapping = { product cascadeValidate: 'default' }
}

@Entity
abstract class RegionalProduct {
    String name
    String region
    static constraints = {
        name nullable: true, unique: 'region'
        region nullable: true
    }
}

@Entity
class StrictProduct extends RegionalProduct {
    static mapping = { uniqueNulls 'value' }
}

@Entity
class OptionalProduct extends RegionalProduct {
    static mapping = { uniqueNulls 'skip' }
}

@Entity
class NamedValueTranslation {
    String language
    String country
    static mapping = { datasources(['lookup', 'auditing']) }
    static constraints = {
        language nullable: true, unique: [group: 'country', nulls: 'value']
        country nullable: true
    }
}

@Entity
class NamedMappedTranslation {
    String language
    String country
    static mapping = {
        datasources(['lookup', 'auditing'])
        uniqueNulls 'value'
    }
    static constraints = {
        language nullable: true, unique: 'country'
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
