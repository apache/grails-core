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
import org.grails.orm.hibernate.CompositeMoney
import org.grails.orm.hibernate.CompositeMoneyType
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect
import spock.lang.Specification

/**
 * In discriminator mode a datastore whose tenant id is mapped to two columns, through a composite user type, starts,
 * as it did before the tenant filter took the column the mapping gives the tenant id: the filter has no one column to
 * compare, so it keeps the default one.
 */
class MultiTenancyTwoColumnTenantIdSpec extends Specification {

    void 'a datastore whose tenant id is mapped to two columns starts'() {
        given:
        Map config = [
                'grails.gorm.multiTenancy.mode'               : MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR,
                'grails.gorm.multiTenancy.tenantResolverClass': SystemPropertyTenantResolver.name,
                'dataSource.url'                              : 'jdbc:h2:mem:multiTenancyTwoColumnTenantId;LOCK_TIMEOUT=10000',
                'dataSource.dialect'                          : H2Dialect.name,
                'hibernate.hbm2ddl.auto'                      : 'create',
        ]

        when:
        // The tenant id is bound as a component, which gets no class filter, so the collection of it is what builds a
        // filter condition from the tenant id
        HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config),
                TwoColumnLedger, TwoColumnShelf)

        then:
        noExceptionThrown()

        cleanup:
        datastore?.close()
    }
}

@Entity
class TwoColumnLedger implements MultiTenant<TwoColumnLedger> {
    String name
    CompositeMoney firmId

    static mapping = {
        tenantId name: 'firmId'
        firmId type: CompositeMoneyType, {
            column name: 'firm_amount'
            column name: 'firm_currency'
        }
    }
}

@Entity
class TwoColumnShelf {
    String name
    static hasMany = [ledgers: TwoColumnLedger]
}
