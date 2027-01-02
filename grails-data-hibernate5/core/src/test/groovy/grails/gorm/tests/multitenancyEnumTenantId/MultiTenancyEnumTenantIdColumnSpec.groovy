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

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.usertype.UserType
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * Enum tenants have their own datastore since the tenant filter parameter type is shared across entities.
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
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), EnumWildcardLedger,
                CompositeEnumLedger, UserTypeEnumLedger)

        FirmTenantResolver.current = Firm.ACME
        EnumWildcardLedger.withTransaction {
            new EnumWildcardLedger(name: 'An acme ledger').save(failOnError: true, flush: true)
            new CompositeEnumLedger(firmId: Firm.ACME, ledgerNo: 1L).save(failOnError: true, flush: true)
            new UserTypeEnumLedger().save(failOnError: true, flush: true)
        }
        FirmTenantResolver.current = Firm.BETA
        EnumWildcardLedger.withTransaction {
            new EnumWildcardLedger(name: 'A beta ledger').save(failOnError: true, flush: true)
        }
    }

    void cleanupSpec() {
        FirmTenantResolver.current = null
    }

    void 'a wildcard user type maps the tenant to #column for #ledger.simpleName'() {
        when:
        FirmTenantResolver.current = Firm.ACME

        then:
        ledger.withTransaction { ledger.count() } == 1

        when:
        FirmTenantResolver.current = Firm.BETA

        then:
        ledger.withTransaction { ledger.count() } == 0

        where:
        ledger              | column
        CompositeEnumLedger | 'firm_id'
        UserTypeEnumLedger  | 'org_ref'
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

@Entity
class CompositeEnumLedger implements MultiTenant<CompositeEnumLedger>, Serializable {
    Firm firmId
    Long ledgerNo

    static mapping = {
        version false
        id composite: ['firmId', 'ledgerNo']
        ledgerNo column: 'ledger_no'
        tenantId name: 'firmId'
        '*'(column: 'org_ref', type: FirmUserType)
    }
}

@Entity
class UserTypeEnumLedger implements MultiTenant<UserTypeEnumLedger> {
    Firm firmId

    static mapping = {
        version false
        id column: 'ledger_id'
        tenantId name: 'firmId'
        '*'(column: 'org_ref', type: FirmUserType)
    }
}

class FirmUserType implements UserType {

    int[] sqlTypes() { [Types.VARCHAR] as int[] }

    Class returnedClass() { Firm }

    boolean equals(Object x, Object y) { x == y }

    int hashCode(Object x) { x.hashCode() }

    Object nullSafeGet(ResultSet rs, String[] names, SharedSessionContractImplementor session, Object owner) {
        String name = rs.getString(names[0])
        name == null ? null : Firm.valueOf(name)
    }

    void nullSafeSet(PreparedStatement st, Object value, int index, SharedSessionContractImplementor session) {
        st.setString(index, value?.name())
    }

    Object deepCopy(Object value) { value }

    boolean isMutable() { false }

    Serializable disassemble(Object value) { (Serializable) value }

    Object assemble(Serializable cached, Object owner) { cached }

    Object replace(Object original, Object target, Object owner) { original }
}
