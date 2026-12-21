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
            (Settings.SETTING_DB_CREATE): 'create-drop'
    ], CrossSchemaIncrementVehicle, CrossSchemaIncrementRover)

    @Shared
    PlatformTransactionManager transactionManager = datastore.transactionManager

    @Rollback
    void 'increment generator queries every table in its mapped schema'() {
        given:
        datastore.sessionFactory.currentSession.createNativeMutationQuery('''
            insert into archive.rover (vehicle_pk, version, name)
            values (40, 0, 'seed rover')
        ''').executeUpdate()

        when:
        CrossSchemaIncrementVehicle vehicle = new CrossSchemaIncrementVehicle(name: 'vehicle').save(flush: true)

        then:
        vehicle.id == 41L
        CrossSchemaIncrementVehicle.get(41L).name == 'vehicle'
    }
}

@Entity
class CrossSchemaIncrementVehicle {
    Long id
    String name

    static mapping = {
        table name: 'vehicle', schema: 'fleet'
        tablePerConcreteClass true
        id generator: 'increment', column: 'vehicle_pk'
    }
}

@Entity
class CrossSchemaIncrementRover extends CrossSchemaIncrementVehicle {
    static mapping = {
        table name: 'rover', schema: 'archive'
    }
}