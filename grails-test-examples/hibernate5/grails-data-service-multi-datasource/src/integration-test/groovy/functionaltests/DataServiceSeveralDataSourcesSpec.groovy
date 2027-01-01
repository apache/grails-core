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

package functionaltests

import example.Shipment
import example.ShipmentService
import example.StockItem
import example.StockItemService

import org.springframework.beans.factory.annotation.Autowired

import grails.testing.mixin.integration.Integration
import spock.lang.Specification

/**
 * A data service that names no connection uses the data source that the GORM methods
 * of its domain class use without a connection.
 */
@Integration
class DataServiceSeveralDataSourcesSpec extends Specification {

    @Autowired
    StockItemService stockItemService

    @Autowired
    ShipmentService shipmentService

    void cleanup() {
        StockItem.withNewTransaction {
            StockItem.executeUpdate('delete from StockItem')
        }
        Shipment.secondary.withNewTransaction {
            Shipment.secondary.executeUpdate('delete from Shipment')
        }
    }

    void 'the service uses the default data source when the domain class lists it, but not first'() {
        when: 'saving through a service that names no connection'
        final saved = stockItemService.save(new StockItem(name: 'Bolt'))

        then: 'the service finds the instance'
        saved.id
        stockItemService.get(saved.id).name == 'Bolt'
        stockItemService.count() == 1

        and: 'it is stored in the default data source only'
        StockItem.withNewTransaction { StockItem.count() } == 1
        StockItem.secondary.withNewTransaction { StockItem.secondary.count() } == 0
    }

    void 'the service uses the first data source when the domain class does not list the default one'() {
        when: 'saving through a service that names no connection'
        final saved = shipmentService.save(new Shipment(name: 'Crate'))

        then: 'the service finds the instance'
        saved.id
        shipmentService.get(saved.id).name == 'Crate'
        shipmentService.count() == 1

        and: 'it is stored in the first data source'
        Shipment.secondary.withNewTransaction { Shipment.secondary.count() } == 1
    }
}
