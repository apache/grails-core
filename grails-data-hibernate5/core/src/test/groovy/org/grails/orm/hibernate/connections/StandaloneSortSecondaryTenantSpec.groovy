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

import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import grails.orm.HibernateCriteriaBuilder
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A criteria builder made from the session factory of a secondary datasource sorts by a path through an association of a
 * discriminator multi-tenant entity under the tenant that is current, and does not ask the default connection for a session.
 */
@RestoreSystemProperties
class StandaloneSortSecondaryTenantSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore

    void setupSpec() {
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'grails.gorm.multiTenancy.mode'               : MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR,
                'grails.gorm.multiTenancy.tenantResolverClass': SystemPropertyTenantResolver,
                'dataSource.url'                              : 'jdbc:h2:mem:sortTenantDefaultDB;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'                         : 'create-drop',
                'dataSource.dialect'                          : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                      : 'create-drop',
                'dataSources.analytics'                       : [url: 'jdbc:h2:mem:sortTenantAnalyticsDB;LOCK_TIMEOUT=10000'],
        ]), StAuthor, StBook, StOwner, StDefaultBook)
    }

    void setup() {
        ['tenant1', 'tenant2'].each { String tenant ->
            System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, tenant)
            StBook.analytics.withNewTransaction {
                StBook.analytics.executeUpdate('delete from StBook where 1=1')
                StAuthor.analytics.executeUpdate('delete from StAuthor where 1=1')
            }
            StDefaultBook.withNewTransaction {
                StDefaultBook.executeUpdate('delete from StDefaultBook where 1=1')
                StOwner.executeUpdate('delete from StOwner where 1=1')
            }
        }
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'tenant1')
    }

    private void seed() {
        StBook.analytics.withNewTransaction {
            ['tenant1': [['Zed', 'z-book'], ['Amy', 'a-book']], 'tenant2': [['Bob', 'b-book']]].each { String tenant, List rows ->
                System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, tenant)
                rows.each { List row ->
                    def author = new StAuthor(name: row[0]).save(flush: true)
                    new StBook(title: row[1], author: author).save(flush: true)
                }
            }
            System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'tenant1')
        }
    }

    void 'a sort through an association on the secondary datasource lists the rows of the current tenant, in order'() {
        given:
        seed()

        expect:
        StBook.analytics.withNewSession { Session s ->
            new HibernateCriteriaBuilder(StBook, s.sessionFactory).list(sort: 'author.name') { }*.title
        } == ['a-book', 'z-book']
    }

    void 'the same sort lists the rows of the other tenant when that tenant is current'() {
        given:
        seed()
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'tenant2')

        expect:
        StBook.analytics.withNewSession { Session s ->
            new HibernateCriteriaBuilder(StBook, s.sessionFactory).list(sort: 'author.name') { }*.title
        } == ['b-book']
    }

    void 'a builder made from the default session factory sorts by an association on the default connection under the current tenant'() {
        given:
        StDefaultBook.withNewTransaction {
            ['tenant1': [['Zed', 'z-book'], ['Amy', 'a-book']], 'tenant2': [['Bob', 'b-book']]].each { String tenant, List rows ->
                System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, tenant)
                rows.each { List row ->
                    new StDefaultBook(title: row[1], owner: new StOwner(name: row[0]).save(flush: true)).save(flush: true)
                }
            }
            System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'tenant1')
        }

        expect:
        datastore.withNewSession { Session s ->
            new HibernateCriteriaBuilder(StDefaultBook, s.sessionFactory).list(sort: 'owner.name') { }*.title
        } == ['a-book', 'z-book']
    }
}

@Entity
class StAuthor implements GormEntity<StAuthor>, MultiTenant<StAuthor> {
    Long id
    Long version
    String tenantId
    String name

    static mapping = {
        datasource 'analytics'
    }
}

@Entity
class StBook implements GormEntity<StBook>, MultiTenant<StBook> {
    Long id
    Long version
    String tenantId
    String title
    StAuthor author

    static mapping = {
        datasource 'analytics'
    }
}

@Entity
class StOwner implements GormEntity<StOwner>, MultiTenant<StOwner> {
    Long id
    Long version
    String tenantId
    String name
}

@Entity
class StDefaultBook implements GormEntity<StDefaultBook>, MultiTenant<StDefaultBook> {
    Long id
    Long version
    String tenantId
    String title
    StOwner owner
}
