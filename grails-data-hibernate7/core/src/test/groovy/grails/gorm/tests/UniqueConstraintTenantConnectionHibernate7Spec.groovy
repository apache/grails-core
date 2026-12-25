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
package grails.gorm.tests

import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore

@Issue('https://github.com/apache/grails-core/issues/16934')
class UniqueConstraintTenantConnectionHibernate7Spec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    void setupSpec() {
        System.setProperty(SystemPropertyTenantResolver.PROPERTY_NAME, 'acme')
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'grails.gorm.multiTenancy.mode'               : 'DISCRIMINATOR',
                'grails.gorm.multiTenancy.tenantResolverClass': SystemPropertyTenantResolver,
                'dataSource.url'                              : 'jdbc:h2:mem:uniqueTenantDefault;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'                         : 'create-drop',
                'dataSource.dialect'                          : H2Dialect.name,
                'dataSources.second'                          : [url: 'jdbc:h2:mem:uniqueTenantSecond;LOCK_TIMEOUT=10000'],
                'dataSources.third'                           : [url: 'jdbc:h2:mem:uniqueTenantThird;LOCK_TIMEOUT=10000']
        ]), UnqTenantBook)
    }

    void cleanupSpec() {
        System.clearProperty(SystemPropertyTenantResolver.PROPERTY_NAME)
    }

    void 'a multi-tenant save that names a connection checks that connection'() {
        given: 'a title held by the current tenant on the second connection only'
        UnqTenantBook.second.withNewTransaction {
            new UnqTenantBook(title: 'taken', tenantId: 'acme').second.save(validate: false, flush: true)
        }

        when: 'the save names the third connection inside a block of the second'
        UnqTenantBook book = new UnqTenantBook(title: 'taken')
        UnqTenantBook saved = UnqTenantBook.third.withNewSession {
            UnqTenantBook.second.withNewSession {
                book.third.save()
            }
        }

        then:
        book.errors.allErrors.toString() == '[]'
        saved != null
    }
}

@Entity
class UnqTenantBook implements MultiTenant<UnqTenantBook> {

    String title
    String tenantId

    static constraints = {
        title(unique: true)
        tenantId(nullable: true)
    }

    static mapping = {
        version false
        datasource(ConnectionSource.ALL)
        tenantId name: 'tenantId'
    }
}
