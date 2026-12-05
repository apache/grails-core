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
 * A subclass is filtered by the column of the topmost class that declares its tenant id, which is where an inherited
 * property is stored, and a quoted column name is quoted for the database.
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
                TenantColumnItem, OverrideLedger, OverrideSubLedger, OverrideJoinedLedger, OverrideJoinedSubLedger,
                OverrideUnionLedger, OverrideUnionSubLedger, OverrideShelf, OverrideUnionShelf,
                PlainRecord, TenantRecord, TenantRecordShelf, MiddleBase, MiddleLedger, MiddleSubLedger, MiddleShelf,
                QuotedLedger, QuotedShelf, CaseQuotedLedger, CaseQuotedShelf)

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
            // A subclass that maps a column of its own for the tenant id, in each inheritance mode
            new OverrideShelf(name: 'Shared shelf')
                    .addToLedgers(new OverrideSubLedger(name: 'An acme sub ledger'))
                    .addToLedgers(new OverrideSubLedger(name: 'A beta sub ledger'))
                    .save(failOnError: true)
            new OverrideJoinedSubLedger(name: 'An acme sub ledger').save(failOnError: true)
            new OverrideJoinedSubLedger(name: 'A beta sub ledger').save(failOnError: true)
            new OverrideUnionShelf(name: 'Shared shelf')
                    .addToLedgers(new OverrideUnionSubLedger(name: 'An acme sub ledger'))
                    .addToLedgers(new OverrideUnionSubLedger(name: 'A beta sub ledger'))
                    .save(failOnError: true, flush: true)
            // A root that is not multi-tenant, whose subclass takes a property the root declares as its tenant id
            new TenantRecordShelf(name: 'Shared shelf')
                    .addToRecords(new TenantRecord(name: 'An acme record'))
                    .addToRecords(new TenantRecord(name: 'A beta record'))
                    .save(failOnError: true, flush: true)
            session.createNativeQuery("update plain_record set record_firm = 'beta' where name = 'A beta record'").executeUpdate()
            // A subclass whose tenant id a class between it and its root declares
            new MiddleShelf(name: 'Shared shelf')
                    .addToLedgers(new MiddleSubLedger(name: 'An acme sub ledger'))
                    .addToLedgers(new MiddleSubLedger(name: 'A beta sub ledger'))
                    .save(failOnError: true, flush: true)
            session.createNativeQuery("update middle_base set middle_firm = 'beta' where name = 'A beta sub ledger'").executeUpdate()
            // A tenant id mapped to a quoted column
            new QuotedShelf(name: 'Shared shelf')
                    .addToLedgers(new QuotedLedger(name: 'An acme quoted ledger'))
                    .addToLedgers(new QuotedLedger(name: 'A beta quoted ledger'))
                    .save(failOnError: true, flush: true)
            new CaseQuotedShelf(name: 'Shared shelf')
                    .addToLedgers(new CaseQuotedLedger(name: 'An acme quoted ledger'))
                    .addToLedgers(new CaseQuotedLedger(name: 'A beta quoted ledger'))
                    .save(failOnError: true, flush: true)
            session.createNativeQuery('update quoted_ledger set "FIRM_ID" = \'beta\' where name = \'A beta quoted ledger\'').executeUpdate()
            session.createNativeQuery('update case_quoted_ledger set "ledgerFirm" = \'beta\' where name = \'A beta quoted ledger\'').executeUpdate()
            // Each subclass's tenant id lives in the column its root maps: the subclass's mapping creates none
            session.createNativeQuery("update override_ledger set ledger_firm = 'beta' where name = 'A beta sub ledger'").executeUpdate()
            session.createNativeQuery("update override_joined_ledger set joined_firm = 'beta' where name = 'A beta sub ledger'").executeUpdate()
            session.createNativeQuery("update override_union_sub_ledger set union_firm = 'beta' where name = 'A beta sub ledger'").executeUpdate()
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

    void 'a subclass that maps a tenant id column of its own is filtered by the column of its root, #mode'() {
        when:
        List<String> names = type.withTransaction { type.list()*.name.sort() }

        then:
        names == ['An acme sub ledger']

        when: 'a tenant that has none'
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'other')

        then:
        type.withTransaction { type.count() } == 0

        where:
        mode                           | type
        'in one table'                 | OverrideSubLedger
        'with a table per subclass'    | OverrideJoinedSubLedger
        'with a table per class'       | OverrideUnionSubLedger
    }

    void 'a collection of a subclass that maps a tenant id column of its own holds the elements of the current tenant only, #mode'() {
        when:
        List<String> names = shelf.withTransaction { shelf.findByName('Shared shelf').ledgers*.name.sort() }

        then:
        names == ['An acme sub ledger']

        when:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'beta')
        names = shelf.withTransaction { shelf.findByName('Shared shelf').ledgers*.name.sort() }

        then:
        names == ['A beta sub ledger']

        // A joined subclass is left out: the collection filter names the subclass's own table, while its tenant id
        // column is in its root's table, whatever column it maps
        where:
        mode                           | shelf
        'in one table'                 | OverrideShelf
        'with a table per class'       | OverrideUnionShelf
    }

    void 'a collection of a subclass whose tenant id is a property its root declares is filtered by the column the root maps'() {
        when:
        List<String> held = TenantRecordShelf.withTransaction {
            TenantRecordShelf.findByName('Shared shelf').records*.name.sort()
        }

        then:
        held == ['An acme record']

        when:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'beta')
        held = TenantRecordShelf.withTransaction { TenantRecordShelf.findByName('Shared shelf').records*.name.sort() }

        then:
        held == ['A beta record']
    }

    void 'a collection of a subclass whose tenant id a class above it declares is filtered by the column that class maps'() {
        when:
        List<String> held = MiddleShelf.withTransaction { MiddleShelf.findByName('Shared shelf').ledgers*.name.sort() }

        then:
        held == ['An acme sub ledger']

        when:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'beta')
        held = MiddleShelf.withTransaction { MiddleShelf.findByName('Shared shelf').ledgers*.name.sort() }

        then:
        held == ['A beta sub ledger']
    }

    void 'a tenant id mapped to the quoted column #column is filtered by that column, quoted for the database'() {
        when:
        List<String> names = ledger.withTransaction { ledger.list()*.name.sort() }
        List<String> held = shelf.withTransaction { shelf.findByName('Shared shelf').ledgers*.name.sort() }

        then:
        names == ['An acme quoted ledger']
        held == ['An acme quoted ledger']

        when:
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'beta')
        held = shelf.withTransaction { shelf.findByName('Shared shelf').ledgers*.name.sort() }

        then:
        held == ['A beta quoted ledger']

        // A name the database would fold to another case is found only when it is quoted
        where:
        column           | ledger           | shelf
        '[FIRM_ID]'      | QuotedLedger     | QuotedShelf
        '[ledgerFirm]'   | CaseQuotedLedger | CaseQuotedShelf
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

@Entity
class OverrideLedger implements MultiTenant<OverrideLedger> {
    String name
    String firmId

    static mapping = {
        tenantId name: 'firmId'
        firmId column: 'ledger_firm'
    }
}

@Entity
class OverrideSubLedger extends OverrideLedger {

    static mapping = {
        firmId column: 'sub_firm'
    }
}

@Entity
class OverrideJoinedLedger implements MultiTenant<OverrideJoinedLedger> {
    String name
    String firmId

    static mapping = {
        tablePerHierarchy false
        tenantId name: 'firmId'
        firmId column: 'joined_firm'
    }
}

@Entity
class OverrideJoinedSubLedger extends OverrideJoinedLedger {

    static mapping = {
        firmId column: 'joined_sub_firm'
    }
}

@Entity
class OverrideUnionLedger implements MultiTenant<OverrideUnionLedger> {
    String name
    String firmId

    static mapping = {
        tablePerConcreteClass true
        id generator: 'increment'
        tenantId name: 'firmId'
        firmId column: 'union_firm'
    }
}

@Entity
class OverrideUnionSubLedger extends OverrideUnionLedger {

    static mapping = {
        firmId column: 'union_sub_firm'
    }
}

@Entity
class OverrideShelf {
    String name
    static hasMany = [ledgers: OverrideSubLedger]
}

@Entity
class OverrideUnionShelf {
    String name
    static hasMany = [ledgers: OverrideUnionSubLedger]
}

@Entity
class PlainRecord {
    String name
    String firmId

    static mapping = {
        firmId column: 'record_firm'
    }
}

@Entity
class TenantRecord extends PlainRecord implements MultiTenant<TenantRecord> {

    static mapping = {
        tenantId name: 'firmId'
        firmId column: 'tenant_record_firm'
    }
}

@Entity
class TenantRecordShelf {
    String name
    static hasMany = [records: TenantRecord]
}

@Entity
class MiddleBase {
    String name
}

@Entity
class MiddleLedger extends MiddleBase implements MultiTenant<MiddleLedger> {
    String firmId

    static mapping = {
        tenantId name: 'firmId'
        firmId column: 'middle_firm'
    }
}

@Entity
class MiddleSubLedger extends MiddleLedger {

    static mapping = {
        firmId column: 'middle_sub_firm'
    }
}

@Entity
class MiddleShelf {
    String name
    static hasMany = [ledgers: MiddleSubLedger]
}

@Entity
class QuotedLedger implements MultiTenant<QuotedLedger> {
    String name
    String firmId
    static belongsTo = [shelf: QuotedShelf]

    static mapping = {
        tenantId name: 'firmId'
        firmId column: '[FIRM_ID]'
    }
}

@Entity
class QuotedShelf {
    String name
    static hasMany = [ledgers: QuotedLedger]
}

@Entity
class CaseQuotedLedger implements MultiTenant<CaseQuotedLedger> {
    String name
    String firmId
    static belongsTo = [shelf: CaseQuotedShelf]

    static mapping = {
        tenantId name: 'firmId'
        firmId column: '[ledgerFirm]'
    }
}

@Entity
class CaseQuotedShelf {
    String name
    static hasMany = [ledgers: CaseQuotedLedger]
}
