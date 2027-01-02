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

import example.Product
import example.ReadOnlyConnectionProductService
import example.ReadOnlyValueProductService
import example.TransactionalConnectionProductService
import example.TransactionalValueProductService

import org.springframework.beans.factory.annotation.Autowired

import grails.testing.mixin.integration.Integration
import spock.lang.Specification

/**
 * An abstract data service that Spring injects, and that names its connection, runs its methods
 * in a transaction of that connection, also those with a transactional annotation of their own.
 */
@Integration
class DataServiceNamedConnectionSpec extends Specification {

    @Autowired
    TransactionalValueProductService transactionalValueProductService

    @Autowired
    TransactionalConnectionProductService transactionalConnectionProductService

    @Autowired
    ReadOnlyValueProductService readOnlyValueProductService

    @Autowired
    ReadOnlyConnectionProductService readOnlyConnectionProductService

    void cleanup() {
        Product.secondary.withNewTransaction {
            Product.secondary.executeUpdate('delete from Product')
        }
    }

    void 'an injected service with #annotation saves and reads in the data source it names'() {
        given: 'a service that names its connection'
        final service = this."$serviceName"

        when: 'saving with a method that has no annotation and with one that has its own'
        final saved = service.save(new Product(name: 'Saved', amount: 1))
        final persisted = service.persist(new Product(name: 'Persisted', amount: 2))

        then: 'the service finds both'
        service.get(saved.id).name == 'Saved'
        service.findByName('Persisted').id == persisted.id

        and: 'they are stored in the named data source'
        Product.secondary.withNewTransaction { Product.secondary.count() } == 2

        where:
        serviceName                             | annotation
        'transactionalValueProductService'      | "@Transactional('secondary')"
        'transactionalConnectionProductService' | "@Transactional(connection = 'secondary')"
        'readOnlyValueProductService'           | "@ReadOnly('secondary')"
        'readOnlyConnectionProductService'      | "@ReadOnly(connection = 'secondary')"
    }
}
