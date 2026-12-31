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

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

import org.hibernate.MappingException
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.usertype.UserType
import spock.lang.Specification

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.orm.hibernate.HibernateDatastore

class DiscriminatorTenantMappingSpec extends Specification {

    void 'a two-column tenant identifier is rejected when the datastore starts'() {
        when:
        new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'grails.gorm.multiTenancy.mode': 'DISCRIMINATOR',
                'grails.gorm.multiTenancy.tenantResolverClass': SystemPropertyTenantResolver,
                'dataSource.url': 'jdbc:h2:mem:twoColumnTenant'
        ]), TwoColumnLedger)

        then:
        def error = thrown(MappingException)
        error.message.contains("${TwoColumnLedger.name}.firmId")
        error.message.contains('must map to a single column, but maps to 2')
    }
}

@Entity
class TwoColumnLedger implements MultiTenant<TwoColumnLedger> {
    String firmId

    static mapping = {
        tenantId name: 'firmId'
        firmId type: TwoColumnTenantType, {
            column name: 'firm_code'
            column name: 'firm_copy'
        }
    }
}

class TwoColumnTenantType implements UserType {
    int[] sqlTypes() { [Types.VARCHAR, Types.VARCHAR] as int[] }
    Class returnedClass() { String }
    boolean equals(Object left, Object right) { left == right }
    int hashCode(Object value) { value.hashCode() }
    boolean isMutable() { false }
    Object deepCopy(Object value) { value }
    Serializable disassemble(Object value) { (String) value }
    Object assemble(Serializable cached, Object owner) { cached }
    Object replace(Object original, Object target, Object owner) { original }

    Object nullSafeGet(ResultSet rs, String[] names, SharedSessionContractImplementor session, Object owner) {
        rs.getString(names[0])
    }

    void nullSafeSet(PreparedStatement statement, Object value, int index, SharedSessionContractImplementor session) {
        statement.setString(index, (String) value)
        statement.setString(index + 1, (String) value)
    }
}
