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

import javax.sql.DataSource

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.JdbcTemplate

import example.AnnotatedInvoiceDataService
import example.AnnotatedInvoiceService
import example.InheritingInvoiceService
import example.Invoice
import example.PlainInvoiceService
import grails.testing.mixin.integration.Integration
import spock.lang.Specification

/**
 * Tests that every method of an injected data service uses the connection that the service names,
 * for a domain class that uses another one by default. Both data sources have an invoice with the
 * same id and code, and the rows are read with JDBC, so that a method that uses the wrong data
 * source is noticed.
 */
@Integration
class DataServiceMethodConnectionSpec extends Specification {

    private static final List<String> UNCHANGED = ['A:1']

    @Autowired
    AnnotatedInvoiceService annotatedInvoiceService

    @Autowired
    AnnotatedInvoiceDataService annotatedInvoiceDataService

    @Autowired
    PlainInvoiceService plainInvoiceService

    @Autowired
    InheritingInvoiceService inheritingInvoiceService

    @Autowired
    @Qualifier('dataSource')
    DataSource defaultDataSource

    @Autowired
    @Qualifier('dataSource_secondary')
    DataSource secondaryDataSource

    void setup() {
        addInvoice(defaultDataSource, 1)
        addInvoice(secondaryDataSource, 2)
    }

    void cleanup() {
        [defaultDataSource, secondaryDataSource].each {
            new JdbcTemplate(it).update('delete from invoice')
        }
    }

    void '#service.key: #method changes the data source of the service'() {
        when:
        call(this."$service.value")

        then:
        rows(secondaryDataSource) == expected
        rows(defaultDataSource) == UNCHANGED

        where:
        [service, [method, call, expected]] << [services(), [
                ['save', { it.save(new Invoice(code: 'B', amount: 3)) }, ['A:2', 'B:3']],
                ['saveInvoice', { it.saveInvoice('B', 3) }, ['A:2', 'B:3']],
                ['update', { it.update(1000L, 'B') }, ['B:2']],
                ['updateCode', { it.updateCode('A', 'B') }, ['B:2']],
                ['deleteInvoice', { it.deleteInvoice(1000L) }, []],
                ['deleteByCode', { it.deleteByCode('A') }, []]
        ]].combinations()
    }

    void '#service.key: #method reads the data source of the service'() {
        expect:
        call(this."$service.value").amount == expected

        where:
        [service, [method, call, expected]] << [services(), [
                ['get', { it.get(1000L) }, 2],
                ['findByCode', { it.findByCode('A') }, 2],
                ['list', { it.list() }, [2]],
                ['findWanted', { it.findWanted('A') }, 2],
                ['findByQuery', { it.findByQuery('A') }, 2]
        ]].combinations()
    }

    private static Set<Map.Entry<String, String>> services() {
        [
                'abstract class with annotated methods': 'annotatedInvoiceService',
                'interface with annotated methods': 'annotatedInvoiceDataService',
                'abstract class without annotated methods': 'plainInvoiceService',
                'abstract class that inherits its methods': 'inheritingInvoiceService'
        ].entrySet()
    }

    private static void addInvoice(DataSource dataSource, int amount) {
        new JdbcTemplate(dataSource).update("insert into invoice (id, version, code, amount) values (1000, 0, 'A', ?)", amount)
    }

    private static List<String> rows(DataSource dataSource) {
        new JdbcTemplate(dataSource)
                .queryForList('select code, amount from invoice order by id')
                .collect { "$it.code:$it.amount".toString() }
                .sort()
    }
}
