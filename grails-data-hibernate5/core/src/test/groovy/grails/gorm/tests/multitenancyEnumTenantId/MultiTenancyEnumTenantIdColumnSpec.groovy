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
package grails.gorm.tests.multitenancyEnumTenantId

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * In discriminator mode an enum tenant id is filtered by the column it is bound to. An enum is bound to its own
 * column, or else its default one, so a {@code '*'} entry of the mapping, which gives a column to every other
 * property, does not change the column the filter compares. The datastore is its own, as the tenant filter of a
 * datastore takes the type of its tenant id.
 */
class MultiTenancyEnumTenantIdColumnSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore

    void setupSpec() {
        Map config = [
                'grails.gorm.multiTenancy.mode'               : MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR,
                'grails.gorm.multiTenancy.tenantResolverClass': FirmTenantResolver.name,
                'dataSource.url'                              : 'jdbc:h2:mem:multiTenancyEnumTenantIdColumn;LOCK_TIMEOUT=10000',
                'dataSource.dialect'                          : H2Dialect.name,
                'hibernate.flush.mode'                        : 'COMMIT',
                'hibernate.hbm2ddl.auto'                      : 'create',
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), EnumWildcardLedger)

        FirmTenantResolver.current = Firm.ACME
        EnumWildcardLedger.withTransaction {
            new EnumWildcardLedger(name: 'An acme ledger').save(failOnError: true, flush: true)
        }
        FirmTenantResolver.current = Firm.BETA
        EnumWildcardLedger.withTransaction {
            new EnumWildcardLedger(name: 'A beta ledger').save(failOnError: true, flush: true)
        }
    }

    void cleanupSpec() {
        FirmTenantResolver.current = null
    }

    void 'an enum tenant id under a wildcard mapping is filtered by the column it is bound to'() {
        when:
        FirmTenantResolver.current = firm

        then:
        EnumWildcardLedger.withTransaction { EnumWildcardLedger.list()*.name } == expected

        where:
        firm       || expected
        Firm.ACME  || ['An acme ledger']
        Firm.BETA  || ['A beta ledger']
        Firm.OTHER || []
    }
}

enum Firm {
    ACME, BETA, OTHER
}

class FirmTenantResolver implements TenantResolver {

    static Firm current

    @Override
    Serializable resolveTenantIdentifier() throws TenantNotFoundException {
        if (current == null) {
            throw new TenantNotFoundException('No firm is set')
        }
        current
    }
}

@Entity
class EnumWildcardLedger implements MultiTenant<EnumWildcardLedger> {
    String name
    Firm firmId

    static mapping = {
        version false
        id column: 'ledger_id'
        '*'(column: 'org_ref')
        name column: 'ledger_name'
        tenantId name: 'firmId'
    }
}
