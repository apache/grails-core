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

class SequenceAndTableGeneratorSchemaSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore([
            'dataSource.url': 'jdbc:h2:mem:sequenceAndTableGeneratorSchema;INIT=create schema if not exists fleet',
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'hibernate.default_schema': 'fleet'
    ], FleetSequenceVehicle, FleetHiloVehicle, FleetTableVehicle, PublicSequenceVehicle, PublicTableVehicle)

    @Shared
    PlatformTransactionManager transactionManager = datastore.transactionManager

    @Rollback
    void 'identifier allocation uses the exported generator object for #entityType.simpleName'() {
        expect:
        entityType.newInstance().save(flush: true, failOnError: true).id == initialValue

        where:
        entityType            | initialValue
        FleetSequenceVehicle  | 401L
        FleetHiloVehicle      | 501L
        FleetTableVehicle     | 601L
        PublicSequenceVehicle | 701L
        PublicTableVehicle    | 801L
    }
}

@Entity
class FleetSequenceVehicle {
    static mapping = {
        id generator: 'Sequence', params: [sequence_name: 'vehicle_seq', initial_value: 401]
    }
}

@Entity
class FleetHiloVehicle {
    static mapping = {
        id generator: 'Hilo', params: [initial_value: 501]
    }
}

@Entity
class FleetTableVehicle {
    static mapping = {
        id generator: 'Table', params: [table_name: 'vehicle_ids', segment_value: 'vehicle', initial_value: 601]
    }
}

@Entity
class PublicSequenceVehicle {
    static mapping = {
        id generator: 'Sequence', params: [schema: 'PUBLIC', sequence_name: 'vehicle_seq', initial_value: 701]
    }
}

@Entity
class PublicTableVehicle {
    static mapping = {
        id generator: 'Table', params: [schema: 'PUBLIC', table_name: 'vehicle_ids', segment_value: 'vehicle', initial_value: 801]
    }
}
