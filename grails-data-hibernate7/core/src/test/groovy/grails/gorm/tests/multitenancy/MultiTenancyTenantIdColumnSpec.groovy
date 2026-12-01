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
package grails.gorm.tests.multitenancy

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * In discriminator mode the tenant filter compares the column the mapping gives the tenant id property, as in
 * {@code tenantId name: 'firmId'} with {@code firmId column: 'ledger_firm'}, not the default column of the property.
 */
class MultiTenancyTenantIdColumnSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore

    void setupSpec() {
        Map config = [
                'grails.gorm.multiTenancy.mode'               : MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR,
                'grails.gorm.multiTenancy.tenantResolverClass': SystemPropertyTenantResolver.name,
                'dataSource.url'                              : 'jdbc:h2:mem:multiTenancyTenantIdColumn;LOCK_TIMEOUT=10000',
                'dataSource.dialect'                          : H2Dialect.name,
                'hibernate.flush.mode'                        : 'COMMIT',
                'hibernate.hbm2ddl.auto'                      : 'create',
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), TenantColumnLedger,
                TenantColumnSubLedger, TenantColumnJournal, TenantColumnShelf, TenantColumnBook, TenantColumnCase,
                TenantColumnItem)

        // The data is written without reading a filtered collection, so that a broken filter fails the features
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'acme')
        TenantColumnLedger.withTransaction {
            new TenantColumnLedger(name: 'Acme ledger').save(failOnError: true)
            new TenantColumnSubLedger(name: 'Acme sub ledger').save(failOnError: true)
            new TenantColumnJournal(name: 'Acme journal').save(failOnError: true)
            new TenantColumnShelf(name: 'Shared shelf')
                    .addToBooks(new TenantColumnBook(title: 'An acme book'))
                    .addToBooks(new TenantColumnBook(title: 'A beta book'))
                    .save(failOnError: true)
            new TenantColumnCase(name: 'Shared case')
                    .addToItems(new TenantColumnItem(title: 'An acme item'))
                    .addToItems(new TenantColumnItem(title: 'A beta item'))
                    .save(failOnError: true, flush: true)
            def session = datastore.sessionFactory.currentSession
            session.createNativeQuery("update tenant_column_book set book_firm = 'beta' where title = 'A beta book'").executeUpdate()
            session.createNativeQuery("update tenant_column_item set item_firm = 'beta' where title = 'A beta item'").executeUpdate()
        }
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'beta')
        TenantColumnLedger.withTransaction {
            new TenantColumnLedger(name: 'Beta ledger').save(failOnError: true, flush: true)
        }
    }

    void setup() {
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'acme')
    }

    void cleanupSpec() {
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
    }

    void 'a query of #type.simpleName returns the instances of the current tenant only'() {
        when:
        List<String> names = type.withTransaction { type.list()*.name.sort() }

        then:
        names == expected

        when: 'a tenant that has none'
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'other')

        then:
        type.withTransaction { type.count() } == 0

        where:
        type                  || expected
        TenantColumnLedger    || ['Acme ledger', 'Acme sub ledger']
        TenantColumnSubLedger || ['Acme sub ledger']
        TenantColumnJournal   || ['Acme journal']
    }

    void 'a collection holds the elements of the current tenant only, through #description'() {
        when:
        List<String> titles = TenantColumnShelf.withTransaction { elements.call()*.title.sort() }

        then:
        titles == ['An acme book']

        where:
        description           | elements
        'a foreign key'       | { -> TenantColumnShelf.findByName('Shared shelf').books }
        'a criteria join'     | { -> TenantColumnShelf.where { books { title ==~ '%book' } }.list()*.books.flatten().unique() }
    }

    void 'a collection with a join table holds the elements of the current tenant only'() {
        when:
        List<String> titles = TenantColumnCase.withTransaction {
            TenantColumnCase.findByName('Shared case').items*.title.sort()
        }

        then:
        titles == ['An acme item']

        when:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'beta')
        titles = TenantColumnCase.withTransaction {
            TenantColumnCase.findByName('Shared case').items*.title.sort()
        }

        then:
        titles == ['A beta item']
    }
}

@Entity
class TenantColumnLedger implements MultiTenant<TenantColumnLedger> {
    String name
    String firmId

    static mapping = {
        tenantId name: 'firmId'
        firmId column: 'ledger_firm'
    }
}

@Entity
class TenantColumnSubLedger extends TenantColumnLedger {
}

@Entity
class TenantColumnJournal implements MultiTenant<TenantColumnJournal> {
    String name
    String firmId

    static mapping = {
        tenantId name: 'firmId'
    }
}

@Entity
class TenantColumnShelf {
    String name
    static hasMany = [books: TenantColumnBook]
}

@Entity
class TenantColumnBook implements MultiTenant<TenantColumnBook> {
    String title
    String firmId
    static belongsTo = [shelf: TenantColumnShelf]

    static mapping = {
        tenantId name: 'firmId'
        firmId column: 'book_firm'
    }
}

@Entity
class TenantColumnCase {
    String name
    static hasMany = [items: TenantColumnItem]
}

@Entity
class TenantColumnItem implements MultiTenant<TenantColumnItem> {
    String title
    String firmId

    static mapping = {
        tenantId name: 'firmId'
        firmId column: 'item_firm'
    }
}
