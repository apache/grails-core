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
package org.grails.orm.hibernate.cfg.domainbinding

import grails.gorm.annotation.Entity
import grails.gorm.transactions.Rollback
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class IncrementGeneratorSchemaSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore([
            'dataSource.url': 'jdbc:h2:mem:incrementGeneratorSchema;LOCK_TIMEOUT=10000;INIT=create schema if not exists fleet\\;create schema if not exists archive',
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'hibernate.default_schema': 'fleet'
    ],
            CommaTableIncrementOrder,
            SameSchemaIncrementVehicle,
            SameSchemaIncrementRover,
            SameSchemaIncrementSpaceship,
            DefaultSchemaIncrementVehicle,
            DefaultSchemaIncrementRover,
            DefaultSchemaIncrementSpaceship)

    @Shared
    PlatformTransactionManager transactionManager = datastore.transactionManager

    @Rollback
    void 'increment reads a quoted table containing a comma in the default schema'() {
        when:
        def first = new CommaTableIncrementOrder(name: 'first').save(flush: true)
        def second = new CommaTableIncrementOrder(name: 'second').save(flush: true)
        datastore.sessionFactory.currentSession.clear()

        then:
        [first.id, second.id] == [1L, 2L]
        CommaTableIncrementOrder.get(1L).name == 'first'
        CommaTableIncrementOrder.get(2L).name == 'second'
    }

    @Rollback
    void 'increment generator qualifies concrete tables when the abstract root uses another schema'() {
        given:
        datastore.sessionFactory.currentSession.createNativeMutationQuery('''
            insert into archive.rover (vehicle_pk, version, name)
            values (40, 0, 'seed rover')
        ''').executeUpdate()

        when:
        SameSchemaIncrementSpaceship spaceship = new SameSchemaIncrementSpaceship(name: 'Heart of Gold').save(flush: true)

        then:
        spaceship.id == 41L
        SameSchemaIncrementSpaceship.get(41L).name == 'Heart of Gold'
    }

    @Rollback
    void 'increment generator applies the Hibernate default schema to unqualified concrete tables'() {
        given:
        datastore.sessionFactory.currentSession.createNativeMutationQuery('''
            insert into fleet.default_schema_rover (vehicle_pk, version, name)
            values (40, 0, 'seed rover')
        ''').executeUpdate()

        when:
        DefaultSchemaIncrementSpaceship spaceship =
                new DefaultSchemaIncrementSpaceship(name: 'Heart of Gold').save(flush: true)

        then:
        spaceship.id == 41L
        DefaultSchemaIncrementSpaceship.get(41L).name == 'Heart of Gold'
    }
}

@Entity
class CommaTableIncrementOrder {
    String name

    static mapping = {
        table '`order,detail`'
        id generator: 'INCREMENT'
    }
}

@Entity
abstract class SameSchemaIncrementVehicle {
    Long id
    String name

    static mapping = {
        table name: 'vehicle', schema: 'fleet'
        tablePerConcreteClass true
        id generator: 'increment', column: 'vehicle_pk'
    }
}

@Entity
class SameSchemaIncrementRover extends SameSchemaIncrementVehicle {
    static mapping = {
        table name: 'rover', schema: 'archive'
    }
}

@Entity
class SameSchemaIncrementSpaceship extends SameSchemaIncrementVehicle {
    static mapping = {
        table name: 'spaceship', schema: 'archive'
    }
}

@Entity
abstract class DefaultSchemaIncrementVehicle {
    Long id
    String name

    static mapping = {
        table name: 'default_schema_vehicle', schema: 'fleet'
        tablePerConcreteClass true
        id generator: 'increment', column: 'vehicle_pk'
    }
}

@Entity
class DefaultSchemaIncrementRover extends DefaultSchemaIncrementVehicle {
    static mapping = {
        table name: 'default_schema_rover'
    }
}

@Entity
class DefaultSchemaIncrementSpaceship extends DefaultSchemaIncrementVehicle {
    static mapping = {
        table name: 'default_schema_spaceship'
    }
}
