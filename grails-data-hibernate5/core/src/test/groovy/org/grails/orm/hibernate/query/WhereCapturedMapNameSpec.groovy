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
package org.grails.orm.hibernate.query

import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

import org.grails.orm.hibernate.HibernateDatastore

/**
 * A value that a {@code where} query reads from a map the method holds, {@code t.author.name}, is a value, also when
 * another method of the same class declares an alias named {@code t} for the queried class: an alias lives as long as
 * the query that declares it. The same scenario runs on Hibernate 7 in {@code WhereCapturedMapNameHibernate7Spec}.
 */
class WhereCapturedMapNameSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(WcmBook)

    void setup() {
        WcmBook.withNewTransaction {
            WcmBook.executeUpdate('delete from WcmBook')
            ['A', 'B'].each { new WcmBook(title: it).save(failOnError: true, flush: true) }
        }
    }

    void "a value read from a map the method holds is compared as a value, though another method declares an alias with that name"() {
        expect:
        titles(valueFromMap()) == ['A']
        titles(aliasQuery()) == ['A', 'B']
    }

    void "an alias declared in a query is not known to a sibling query of the same method"() {
        expect:
        titles(siblings()[1]) == ['A']
    }

    static DetachedCriteria<WcmBook> aliasQuery() {
        WcmBook.where { def t = WcmBook; title != 'x' }
    }

    static DetachedCriteria<WcmBook> valueFromMap() {
        Map t = [author: [name: 'A']]
        WcmBook.where { title == t.author.name }
    }

    static List<DetachedCriteria<WcmBook>> siblings() {
        DetachedCriteria<WcmBook> declaring = WcmBook.where { def t = WcmBook; title != 'x' }
        Map t = [author: [name: 'A']]
        [declaring, WcmBook.where { title == t.author.name }]
    }

    private static List<String> titles(DetachedCriteria<WcmBook> query) {
        (WcmBook.withNewTransaction { query.list() } as List<WcmBook>)*.title.sort()
    }
}

@Entity
class WcmBook {

    String title
}
