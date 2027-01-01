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

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.hibernate.Hibernate
import org.hibernate.HibernateException
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.usertype.UserType
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The properties that {@code findAll()} and {@code list()} join on their own are the to-one associations of
 * Hibernate, whatever the mapping says about the others.
 */
@Issue('https://github.com/apache/grails-core/issues/14343')
class FetchJoinScopeSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore hibernateDatastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver(
                    (Settings.SETTING_DB_CREATE): 'create-drop',
                    'grails.gorm.default.mapping': { '*'(fetch: 'join') }
            ),
            FsParcel, FsCode, FsOwner, FsSeat, FsShipment, FsExpress
    )

    void setupSpec() {
        FsParcel.withTransaction {
            new FsParcel(code: new FsCode(value: 'A1'), owner: new FsOwner(name: 'o1').save()).save()
            new FsSeat(owner: new FsOwner(name: 'o2').save(), number: 1).save()
            new FsExpress(sender: new FsOwner(name: 'o4').save(), courier: new FsOwner(name: 'o5').save()).save()
        }
    }

    @Unroll
    void "#route returns a domain typed property with a custom type, beside an association it joins"() {
        when:
        List<FsParcel> parcels = FsParcel.withTransaction { route == 'list' ? FsParcel.list() : FsParcel.findAll() }

        then:
        parcels*.code*.value == ['A1']
        Hibernate.isInitialized(parcels[0].owner)

        where:
        route << ['list', 'findAll']
    }

    @Unroll
    void "#route leaves an association of a composite identifier to Hibernate"() {
        when:
        List<FsSeat> seats = FsSeat.withTransaction { route == 'list' ? FsSeat.list() : FsSeat.findAll() }

        then:
        seats.size() == 1
        !Hibernate.isInitialized(seats[0].owner)

        where:
        route << ['list', 'findAll']
    }

    @Unroll
    void "#type.simpleName list joins the associations it declares or inherits, not those of a subclass"() {
        when:
        FsExpress express = FsShipment.withTransaction { type.list()[0] as FsExpress }

        then:
        Hibernate.isInitialized(express.sender)
        Hibernate.isInitialized(express.courier) == courierJoined

        where:
        type       || courierJoined
        FsShipment || false
        FsExpress  || true
    }

    @Unroll
    void "with max_fetch_depth #depth a criteria query loads the association: #joined"() {
        given:
        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(
                        (Settings.SETTING_DB_CREATE): 'create-drop',
                        'hibernate.max_fetch_depth': depth
                ),
                FsLetter, FsOwner
        )
        FsLetter.withTransaction { new FsLetter(owner: new FsOwner(name: 'o3').save()).save() }

        when:
        List<FsLetter> criteria = FsLetter.withTransaction { FsLetter.createCriteria().list { } }
        List<FsLetter> listed = FsLetter.withTransaction { FsLetter.list() }

        then:
        Hibernate.isInitialized(criteria[0].owner) == joined
        Hibernate.isInitialized(listed[0].owner)

        cleanup:
        datastore.close()

        where:
        depth || joined
        0     || false
        3     || true
    }
}

/** A domain class, so GORM maps a property of this type as to-one, which the custom type turns into one column. */
@Entity
class FsCode implements Serializable {
    String value
}

class FsCodeType implements UserType {
    @Override
    int[] sqlTypes() { [Types.VARCHAR] as int[] }

    @Override
    Class returnedClass() { FsCode }

    @Override
    boolean equals(Object x, Object y) throws HibernateException { x == y }

    @Override
    int hashCode(Object x) throws HibernateException { x.hashCode() }

    @Override
    Object nullSafeGet(ResultSet rs, String[] names, SharedSessionContractImplementor session, Object owner) throws HibernateException, SQLException {
        String value = rs.getString(names[0])
        value == null ? null : new FsCode(value: value)
    }

    @Override
    void nullSafeSet(PreparedStatement st, Object value, int index, SharedSessionContractImplementor session) throws HibernateException, SQLException {
        st.setString(index, value == null ? null : ((FsCode) value).value)
    }

    @Override
    Object deepCopy(Object value) throws HibernateException { value }

    @Override
    boolean isMutable() { false }

    @Override
    Serializable disassemble(Object value) throws HibernateException { (Serializable) value }

    @Override
    Object assemble(Serializable cached, Object owner) throws HibernateException { cached }

    @Override
    Object replace(Object original, Object target, Object owner) throws HibernateException { original }
}

@Entity
class FsOwner {
    String name
}

@Entity
class FsParcel {
    FsCode code
    FsOwner owner

    static mapping = {
        code type: FsCodeType
    }
}

@Entity
class FsSeat implements Serializable {
    FsOwner owner
    int number

    static mapping = {
        id composite: ['owner', 'number']
    }
}

@Entity
class FsLetter {
    FsOwner owner

    static mapping = {
        owner fetch: 'join'
    }
}

@Entity
class FsShipment {
    FsOwner sender
}

@Entity
class FsExpress extends FsShipment {
    FsOwner courier
}
