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
package grails.gorm.tests.multitenancyTwoColumn

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.usertype.UserType
import spock.lang.Specification

/**
 * In discriminator mode a datastore whose tenant id is mapped to two columns, through a user type, starts, as it did
 * before the tenant filter took the column the mapping gives the tenant id: the filter has no one column to compare,
 * so it keeps the default one.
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
    String firmId

    static mapping = {
        tenantId name: 'firmId'
        firmId type: TwoColumnTenantType, {
            column name: 'firm_code'
            column name: 'firm_copy'
        }
    }
}

@Entity
class TwoColumnShelf {
    String name
    static hasMany = [ledgers: TwoColumnLedger]
}

/**
 * Writes a tenant id to two columns.
 */
class TwoColumnTenantType implements UserType {

    int[] sqlTypes() { [Types.VARCHAR, Types.VARCHAR] as int[] }

    Class returnedClass() { String }

    boolean equals(Object x, Object y) { x == y }

    int hashCode(Object x) { x == null ? 0 : x.hashCode() }

    Object nullSafeGet(ResultSet rs, String[] names, SharedSessionContractImplementor session, Object owner) {
        rs.getString(names[0])
    }

    void nullSafeSet(PreparedStatement st, Object value, int index, SharedSessionContractImplementor session) {
        st.setString(index, (String) value)
        st.setString(index + 1, (String) value)
    }

    Object deepCopy(Object value) { value }

    boolean isMutable() { false }

    Serializable disassemble(Object value) { (Serializable) value }

    Object assemble(Serializable cached, Object owner) { cached }

    Object replace(Object original, Object target, Object owner) { original }
}
