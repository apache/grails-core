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
package org.grails.orm.hibernate.connections

import java.sql.Connection

import org.hibernate.StatelessSession
import org.hibernate.Transaction
import org.hibernate.dialect.H2Dialect
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.DefaultTransactionDefinition
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.multitenancy.Tenants
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore

/**
 * Integration tests verifying {@code withStatelessSession} routing across multiple datasources
 * and all three GORM multi-tenancy modes ({@code DATABASE}, {@code SCHEMA}, and {@code DISCRIMINATOR}).
 */
@RestoreSystemProperties
class StatelessSessionMultiConnectionSpec extends Specification {

    void 'withStatelessSession routes to default, named namespace, entity-mapped secondary, and datastore connectionName'() {
        given:
        String prefix = "h7_ss_mds_${UUID.randomUUID().toString().replace('-', '')}"
        String defaultUrl = "jdbc:h2:mem:${prefix}_default;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"
        String secondaryUrl = "jdbc:h2:mem:${prefix}_secondary;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"
        Map<String, Object> config = [
                'dataSource.url'             : defaultUrl,
                'dataSource.dbCreate'        : 'create-drop',
                'dataSource.dialect'         : H2Dialect.name,
                'hibernate.hbm2ddl.auto'     : 'create-drop',
                'dataSources.secondary.url'  : secondaryUrl,
                'dataSources.secondary.dbCreate': 'create-drop'
        ] as Map<String, Object>

        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessMultiDsItem,
                StatelessSecondaryOnlyItem
        )

        when: 'inserting into default and secondary via domain namespace and entity-mapped secondary'
        String defaultConnUrl = StatelessMultiDsItem.withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            ss.insert(new StatelessMultiDsItem(name: 'in-default'))
            tx.commit()
            ss.doReturningWork { Connection c -> c.metaData.URL }
        }

        String secondaryConnUrl = StatelessMultiDsItem.secondary.withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            ss.insert(new StatelessMultiDsItem(name: 'in-secondary'))
            tx.commit()
            ss.doReturningWork { Connection c -> c.metaData.URL }
        }

        String secondaryOnlyUrl = StatelessSecondaryOnlyItem.withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            ss.insert(new StatelessSecondaryOnlyItem(code: 'SEC-ONLY'))
            tx.commit()
            ss.doReturningWork { Connection c -> c.metaData.URL }
        }

        List<String> dsSecondaryNames = datastore.withStatelessSession('secondary') { StatelessSession ss ->
            ss.createSelectionQuery('select i.name from StatelessMultiDsItem i', String).list()
        }

        List<String> dsDefaultNames = datastore.withStatelessSession { StatelessSession ss ->
            ss.createSelectionQuery('select i.name from StatelessMultiDsItem i', String).list()
        }

        then:
        defaultConnUrl == "jdbc:h2:mem:${prefix}_default"
        secondaryConnUrl == "jdbc:h2:mem:${prefix}_secondary"
        secondaryOnlyUrl == "jdbc:h2:mem:${prefix}_secondary"
        dsDefaultNames == ['in-default']
        dsSecondaryNames == ['in-secondary']
        StatelessSecondaryOnlyItem.withNewTransaction {
            StatelessSecondaryOnlyItem.countByCode('SEC-ONLY')
        } == 1L

        when: 'requesting an unknown connection name'
        datastore.withStatelessSession('missingConnection') { StatelessSession ss -> ss.isOpen() }

        then:
        thrown(ConfigurationException)

        cleanup:
        datastore?.close()
    }

    void 'withStatelessSession routes to the tenant database in DATABASE multi-tenancy mode'() {
        given:
        String prefix = "h7_ss_db_${UUID.randomUUID().toString().replace('-', '')}"
        Map<String, Object> config = [
                'grails.gorm.multiTenancy.mode'          : MultiTenancySettings.MultiTenancyMode.DATABASE,
                'grails.gorm.multiTenancy.tenantResolver': new SystemPropertyTenantResolver(),
                'dataSource.url'                         : "jdbc:h2:mem:${prefix}_default;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'                    : 'create-drop',
                'dataSource.dialect'                     : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                 : 'create-drop',
                'dataSources.tenantA.url'                : "jdbc:h2:mem:${prefix}_a;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSources.tenantB.url'                : "jdbc:h2:mem:${prefix}_b;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString()
        ] as Map<String, Object>

        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessDbTenantItem
        )

        when: 'inserting via Tenants.withId and Domain.withTenant'
        Tenants.withId('tenantA') {
            StatelessDbTenantItem.withStatelessSession { StatelessSession ss ->
                Transaction tx = ss.beginTransaction()
                ss.insert(new StatelessDbTenantItem(name: 'alpha-1'))
                tx.commit()
            }
        }

        StatelessDbTenantItem.withTenant('tenantB').withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            ss.insert(new StatelessDbTenantItem(name: 'beta-1'))
            ss.insert(new StatelessDbTenantItem(name: 'beta-2'))
            tx.commit()
        }

        List<String> tenantANames = datastore.withStatelessSession('tenantA') { StatelessSession ss ->
            ss.createSelectionQuery('select i.name from StatelessDbTenantItem i order by i.name', String).list()
        }

        List<String> tenantBNames = datastore.withStatelessSession((Serializable) 'tenantB') { StatelessSession ss ->
            ss.createSelectionQuery('select i.name from StatelessDbTenantItem i order by i.name', String).list()
        }

        then:
        tenantANames == ['alpha-1']
        tenantBNames == ['beta-1', 'beta-2']
        Tenants.withId('tenantA') { StatelessDbTenantItem.count() } == 1L
        Tenants.withId('tenantB') { StatelessDbTenantItem.count() } == 2L

        cleanup:
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
        datastore?.close()
    }

    void 'withStatelessSession routes to the tenant schema in SCHEMA multi-tenancy mode including inside a transaction'() {
        given:
        String prefix = "h7_ss_schema_${UUID.randomUUID().toString().replace('-', '')}"
        Map<String, Object> config = [
                'grails.gorm.multiTenancy.mode'          : MultiTenancySettings.MultiTenancyMode.SCHEMA,
                'grails.gorm.multiTenancy.tenantResolver': new SystemPropertyTenantResolver(),
                'dataSource.url'                         : "jdbc:h2:mem:${prefix};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'                    : 'create-drop',
                'dataSource.dialect'                     : H2Dialect.name,
                'hibernate.flush.mode'                   : 'COMMIT'
        ] as Map<String, Object>

        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessSchemaTenantItem
        )
        datastore.addTenantForSchema('schemaA')
        datastore.addTenantForSchema('schemaB')

        when: 'inserting into schemaA inside an outer transaction and into schemaB via withTenant'
        Tenants.withId('schemaA') {
            StatelessSchemaTenantItem.withTransaction {
                new StatelessSchemaTenantItem(name: 'outer-schemaA').save(failOnError: true)
                StatelessSchemaTenantItem.withStatelessSession { StatelessSession ss ->
                    Transaction tx = ss.beginTransaction()
                    ss.insert(new StatelessSchemaTenantItem(name: 'stateless-schemaA'))
                    tx.commit()
                }
            }
        }

        StatelessSchemaTenantItem.withTenant('schemaB').withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            ss.insert(new StatelessSchemaTenantItem(name: 'stateless-schemaB'))
            tx.commit()
        }

        then:
        Tenants.withId('schemaA') {
            StatelessSchemaTenantItem.withStatelessSession { StatelessSession ss ->
                ss.createSelectionQuery('select i.name from StatelessSchemaTenantItem i order by i.name', String).list()
            }
        } == ['outer-schemaA', 'stateless-schemaA']

        Tenants.withId('schemaB') {
            StatelessSchemaTenantItem.withStatelessSession { StatelessSession ss ->
                ss.createSelectionQuery('select i.name from StatelessSchemaTenantItem i order by i.name', String).list()
            }
        } == ['stateless-schemaB']

        cleanup:
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
        datastore?.close()
    }

    void 'withStatelessSession in SCHEMA mode isolates inner commit from outer transaction rollback on separate connections'() {
        given:
        String prefix = "h7_ss_schema_iso_${UUID.randomUUID().toString().replace('-', '')}"
        Map<String, Object> config = [
                'grails.gorm.multiTenancy.mode'          : MultiTenancySettings.MultiTenancyMode.SCHEMA,
                'grails.gorm.multiTenancy.tenantResolver': new SystemPropertyTenantResolver(),
                'dataSource.url'                         : "jdbc:h2:mem:${prefix};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'                    : 'create-drop',
                'dataSource.dialect'                     : H2Dialect.name,
                'hibernate.flush.mode'                   : 'COMMIT'
        ] as Map<String, Object>

        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessSchemaTenantItem
        )
        datastore.addTenantForSchema('schemaIso')

        when: 'outer schema transaction inserts a row and rolls back after inner withStatelessSession commits'
        Tenants.withId('schemaIso') {
            StatelessSchemaTenantItem.withTransaction { status ->
                new StatelessSchemaTenantItem(name: 'outer-rolled-back').save(flush: true, failOnError: true)

                StatelessSchemaTenantItem.withStatelessSession { StatelessSession ss ->
                    Transaction tx = ss.beginTransaction()
                    ss.insert(new StatelessSchemaTenantItem(name: 'inner-committed'))
                    tx.commit()
                }

                status.setRollbackOnly()
            }
        }

        then: 'inner stateless commit survives and outer schema transaction rolled back cleanly'
        Tenants.withId('schemaIso') {
            StatelessSchemaTenantItem.withStatelessSession { StatelessSession ss ->
                ss.createSelectionQuery('select i.name from StatelessSchemaTenantItem i order by i.name', String).list()
            }
        } == ['inner-committed']

        cleanup:
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
        datastore?.close()
    }

    void 'withStatelessSession enables tenant filter in DISCRIMINATOR mode and respects Tenants.withoutId'() {
        given:
        String prefix = "h7_ss_disc_${UUID.randomUUID().toString().replace('-', '')}"
        Map<String, Object> config = [
                'grails.gorm.multiTenancy.mode'          : MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR,
                'grails.gorm.multiTenancy.tenantResolver': new SystemPropertyTenantResolver(),
                'dataSource.url'                         : "jdbc:h2:mem:${prefix};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'                    : 'create-drop',
                'dataSource.dialect'                     : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                 : 'create-drop',
                'hibernate.cache.use_second_level_cache' : false,
                'hibernate.cache.use_query_cache'        : false
        ] as Map<String, Object>

        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessDiscTenantItem
        )

        when: 'inserting rows for two tenants with explicit tenantId'
        Tenants.withId('discA') {
            StatelessDiscTenantItem.withStatelessSession { StatelessSession ss ->
                Transaction tx = ss.beginTransaction()
                ss.insert(new StatelessDiscTenantItem(name: 'a-1', tenantId: 'discA'))
                ss.insert(new StatelessDiscTenantItem(name: 'a-2', tenantId: 'discA'))
                tx.commit()
            }
        }
        StatelessDiscTenantItem.withTenant('discB').withStatelessSession { StatelessSession ss ->
            Transaction tx = ss.beginTransaction()
            ss.insert(new StatelessDiscTenantItem(name: 'b-1', tenantId: 'discB'))
            tx.commit()
        }

        then: 'queries inside withStatelessSession filter strictly to the current tenant'
        Tenants.withId('discA') {
            StatelessDiscTenantItem.withStatelessSession { StatelessSession ss ->
                ss.createSelectionQuery('select i.name from StatelessDiscTenantItem i order by i.name', String).list()
            }
        } == ['a-1', 'a-2']

        StatelessDiscTenantItem.withTenant('discB').withStatelessSession { StatelessSession ss ->
            ss.createSelectionQuery('select i.name from StatelessDiscTenantItem i order by i.name', String).list()
        } == ['b-1']

        and: 'Tenants.withoutId disables the tenant filter so all tenants are visible'
        Tenants.withoutId { ->
            StatelessDiscTenantItem.withStatelessSession { StatelessSession ss ->
                ss.createSelectionQuery('select i.name from StatelessDiscTenantItem i order by i.name', String).list()
            }
        } == ['a-1', 'a-2', 'b-1']

        when: 'no tenant is bound'
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
        StatelessDiscTenantItem.withStatelessSession { StatelessSession ss ->
            ss.createSelectionQuery('from StatelessDiscTenantItem', StatelessDiscTenantItem).list()
        }

        then:
        thrown(TenantNotFoundException)

        cleanup:
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
        datastore?.close()
    }

    void 'withTenant in DISCRIMINATOR mode preserves ambient tenant for withTransaction and withNewSession while targeting tenant for withStatelessSession'() {
        given:
        String prefix = "h7_ss_disc_wt_${UUID.randomUUID().toString().replace('-', '')}"
        Map<String, Object> config = [
                'grails.gorm.multiTenancy.mode'          : MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR,
                'grails.gorm.multiTenancy.tenantResolver': new SystemPropertyTenantResolver(),
                'dataSource.url'                         : "jdbc:h2:mem:${prefix};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'                    : 'create-drop',
                'dataSource.dialect'                     : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                 : 'create-drop',
                'hibernate.cache.use_second_level_cache' : false,
                'hibernate.cache.use_query_cache'        : false
        ] as Map<String, Object>

        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessDiscTenantItem
        )

        and: 'two rows for ambient tenant t1 and one row for tenant t2'
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 't1')
        StatelessDiscTenantItem.withTransaction {
            new StatelessDiscTenantItem(name: 't1-first').save(flush: true, failOnError: true)
            new StatelessDiscTenantItem(name: 't1-second').save(flush: true, failOnError: true)
        }
        StatelessDiscTenantItem.withTenant('t2') {
            StatelessDiscTenantItem.withTransaction {
                new StatelessDiscTenantItem(name: 't2-only').save(flush: true, failOnError: true)
            }
        }

        expect: 'withTransaction, withNewTransaction, withSession, and withNewSession on withTenant leave unqualified calls on the ambient tenant'
        StatelessDiscTenantItem.withTenant('t2').withTransaction { StatelessDiscTenantItem.count() } == 2L
        StatelessDiscTenantItem.withTenant('t2').withTransaction([readOnly: true]) { StatelessDiscTenantItem.count() } == 2L
        StatelessDiscTenantItem.withTenant('t2').withTransaction(new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRED)) {
            StatelessDiscTenantItem.count()
        } == 2L
        StatelessDiscTenantItem.withTenant('t2').withNewTransaction { StatelessDiscTenantItem.count() } == 2L
        StatelessDiscTenantItem.withTenant('t2').withNewTransaction([readOnly: true]) { StatelessDiscTenantItem.count() } == 2L
        StatelessDiscTenantItem.withNewSession {
            StatelessDiscTenantItem.withTenant('t2').withSession { StatelessDiscTenantItem.count() }
        } == 2L
        StatelessDiscTenantItem.withTenant('t2').withNewSession { StatelessDiscTenantItem.count() } == 2L

        and: 'direct domain operation on withTenant targets t2'
        StatelessDiscTenantItem.withTransaction {
            StatelessDiscTenantItem.withTenant('t2').count()
        } == 1L

        and: 'withStatelessSession on withTenant targets t2 without disturbing the ambient tenant'
        StatelessDiscTenantItem.withTenant('t2').withStatelessSession { StatelessSession ss ->
            ss.createSelectionQuery('select i.name from StatelessDiscTenantItem i order by i.name', String).list()
        } == ['t2-only']
        StatelessDiscTenantItem.withTransaction { StatelessDiscTenantItem.count() } == 2L

        cleanup:
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
        datastore?.close()
    }

    void 'withTenant in DISCRIMINATOR mode targets requested tenant for save, insert, HQL queries, HQL updates, and withStatelessSession under ambient t1'() {
        given:
        String prefix = "h7_ss_disc_hql_${UUID.randomUUID().toString().replace('-', '')}"
        Map<String, Object> config = [
                'grails.gorm.multiTenancy.mode'          : MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR,
                'grails.gorm.multiTenancy.tenantResolver': new SystemPropertyTenantResolver(),
                'dataSource.url'                         : "jdbc:h2:mem:${prefix};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'                    : 'create-drop',
                'dataSource.dialect'                     : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                 : 'create-drop',
                'hibernate.cache.use_second_level_cache' : false,
                'hibernate.cache.use_query_cache'        : false
        ] as Map<String, Object>

        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config),
                StatelessDiscTenantItem
        )

        and: 'ambient tenant is t1 with two initial rows (one sharing a name with t2)'
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 't1')
        StatelessDiscTenantItem.withTransaction {
            new StatelessDiscTenantItem(name: 't1-only').save(flush: true, failOnError: true)
            new StatelessDiscTenantItem(name: 'shared-name').save(flush: true, failOnError: true)
        }

        when: 'saving and inserting via withTenant(t2) under ambient tenant t1'
        StatelessDiscTenantItem savedInT2 = null
        StatelessDiscTenantItem insertedInT2 = null
        StatelessDiscTenantItem.withTransaction {
            savedInT2 = StatelessDiscTenantItem.withTenant('t2').save(
                    new StatelessDiscTenantItem(name: 'shared-name'),
                    [flush: true, failOnError: true]
            )
            insertedInT2 = StatelessDiscTenantItem.withTenant('t2').insert(
                    new StatelessDiscTenantItem(name: 't2-inserted'),
                    [flush: true, failOnError: true]
            )
        }

        then: 'writes persisted under t2 while ambient t1 count did not increase'
        savedInT2.tenantId == 't2'
        insertedInT2.tenantId == 't2'
        StatelessDiscTenantItem.withTransaction { StatelessDiscTenantItem.count() } == 2L
        StatelessDiscTenantItem.withTransaction { StatelessDiscTenantItem.withTenant('t2').count() } == 2L

        and: 'Hibernate HQL executeQuery, findAll, and find via withTenant(t2) are scoped to t2'
        StatelessDiscTenantItem.withTransaction {
            StatelessDiscTenantItem.withTenant('t2').executeQuery(
                    'select i.name from StatelessDiscTenantItem i order by i.name'
            )
        } == ['shared-name', 't2-inserted']

        StatelessDiscTenantItem.withTransaction {
            StatelessDiscTenantItem.withTenant('t2').findAll(
                    'from StatelessDiscTenantItem i order by i.name'
            )*.name
        } == ['shared-name', 't2-inserted']

        StatelessDiscTenantItem.withTransaction {
            StatelessDiscTenantItem.withTenant('t2').find(
                    'from StatelessDiscTenantItem i where i.name = :name',
                    [name: 't2-inserted']
            )?.tenantId
        } == 't2'

        StatelessDiscTenantItem.withTransaction {
            StatelessDiscTenantItem.withTenant('t2').find(
                    'from StatelessDiscTenantItem i where i.name = :name',
                    [name: 't1-only']
            )
        } == null

        when: 'executing an HQL update via withTenant(t2) matching a name present in both t1 and t2'
        Integer updatedCount = StatelessDiscTenantItem.withTransaction {
            StatelessDiscTenantItem.withTenant('t2').executeUpdate(
                    'update StatelessDiscTenantItem i set i.name = :newName where i.name = :oldName',
                    [newName: 't2-renamed', oldName: 'shared-name']
            )
        }

        then: 'only the t2 row is updated and t1 remains untouched'
        updatedCount == 1
        StatelessDiscTenantItem.withTransaction {
            StatelessDiscTenantItem.executeQuery(
                    'select i.name from StatelessDiscTenantItem i order by i.name'
            )
        } == ['shared-name', 't1-only']
        StatelessDiscTenantItem.withTenant('t2').withStatelessSession { StatelessSession ss ->
            ss.createSelectionQuery('select i.name from StatelessDiscTenantItem i order by i.name', String).list()
        } == ['t2-inserted', 't2-renamed']

        cleanup:
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
        datastore?.close()
    }
}

@Entity
class StatelessMultiDsItem implements HibernateEntity<StatelessMultiDsItem> {
    Long id
    String name

    static mapping = {
        datasource 'ALL'
    }
}

@Entity
class StatelessSecondaryOnlyItem implements HibernateEntity<StatelessSecondaryOnlyItem> {
    Long id
    String code

    static mapping = {
        datasource 'secondary'
    }
}

@Entity
class StatelessDbTenantItem implements HibernateEntity<StatelessDbTenantItem>, MultiTenant<StatelessDbTenantItem> {
    Long id
    String name
}

@Entity
class StatelessSchemaTenantItem implements HibernateEntity<StatelessSchemaTenantItem>, MultiTenant<StatelessSchemaTenantItem> {
    Long id
    String name
}

@Entity
class StatelessDiscTenantItem implements HibernateEntity<StatelessDiscTenantItem>, MultiTenant<StatelessDiscTenantItem> {
    Long id
    String name
    String tenantId
}
