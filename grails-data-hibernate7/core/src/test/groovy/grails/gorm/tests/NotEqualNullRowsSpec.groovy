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

import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

class NotEqualNullRowsSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(NotEqualNullRowsItem, NotEqualNullRowsOwner)
    }

    void setup() {
        NotEqualNullRowsOwner two = new NotEqualNullRowsOwner(name: 'two').save(failOnError: true)
        NotEqualNullRowsOwner three = new NotEqualNullRowsOwner(name: 'three').save(failOnError: true)
        new NotEqualNullRowsItem(label: 'two', qty: 2, owner: two).save(failOnError: true)
        new NotEqualNullRowsItem(label: 'three', qty: 3, owner: three).save(failOnError: true)
        new NotEqualNullRowsItem(label: 'none').save(flush: true, failOnError: true)
    }

    @Unroll
    void 'list, count, updateAll and deleteAll agree that the row without a value is not unequal: #form'() {
        given:
        DetachedCriteria<NotEqualNullRowsItem> query = criteria.call()

        expect:
        query.list()*.label == ['three']
        query.count() == 1
        query.updateAll(mark: 'hit') == 1
        query.deleteAll() == 1
        NotEqualNullRowsItem.list()*.label.sort() == ['none', 'two']

        where:
        form                         | criteria
        '!='                         | { NotEqualNullRowsItem.where { qty != 2 } }
        'ne'                         | { new DetachedCriteria(NotEqualNullRowsItem).ne('qty', 2) }
        '!(==)'                      | { NotEqualNullRowsItem.where { !(qty == 2) } }
        '!= inside ||'               | { NotEqualNullRowsItem.where { qty != 2 || qty == 99 } }
        'ne of an association'       | { new DetachedCriteria(NotEqualNullRowsItem).ne('owner', NotEqualNullRowsOwner.findByName('two')) }
    }

    void 'the NotEqual finders leave out the row without a value'() {
        expect:
        NotEqualNullRowsItem.findAllByQtyNotEqual(2)*.label == ['three']
        NotEqualNullRowsItem.countByQtyNotEqual(2) == 1
    }

    void 'a criteria query keeps the row without a value when it asks for it'() {
        when: 'the queries run outside a condition, which Spock would rewrite'
        List<NotEqualNullRowsItem> criteriaRows = NotEqualNullRowsItem.createCriteria().list {
            or {
                ne('qty', 2)
                isNull('qty')
            }
        }
        List<NotEqualNullRowsItem> whereRows = NotEqualNullRowsItem.where { qty != 2 || qty == null }.list()

        then:
        criteriaRows*.label.sort() == ['none', 'three']
        whereRows*.label.sort() == ['none', 'three']
    }
}

@Entity
class NotEqualNullRowsItem {
    String label
    Integer qty
    String mark
    NotEqualNullRowsOwner owner

    static constraints = {
        qty nullable: true
        mark nullable: true
        owner nullable: true
    }
}

@Entity
class NotEqualNullRowsOwner {
    String name
}
