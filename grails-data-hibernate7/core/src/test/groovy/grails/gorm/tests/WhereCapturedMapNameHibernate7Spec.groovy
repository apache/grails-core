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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

/**
 * A value that a {@code where} query reads from a map the method holds, {@code t.author.name}, is a value, also when
 * another method of the same class declares an alias named {@code t} for the queried class: an alias lives as long as
 * the query that declares it. The same scenario runs on Hibernate 5 in {@code WhereCapturedMapNameSpec}.
 */
class WhereCapturedMapNameHibernate7Spec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(WcmBook7)
    }

    private void seed() {
        ['A', 'B'].each { new WcmBook7(title: it).save(failOnError: true, flush: true) }
        manager.session.clear()
    }

    void "a value read from a map the method holds is compared as a value, though another method declares an alias with that name"() {
        given:
        seed()

        expect:
        titles(valueFromMap()) == ['A']
        titles(aliasQuery()) == ['A', 'B']
    }

    void "an alias declared in a query is not known to a sibling query of the same method"() {
        given:
        seed()

        expect:
        titles(siblings()[1]) == ['A']
    }

    static DetachedCriteria<WcmBook7> aliasQuery() {
        WcmBook7.where { def t = WcmBook7; title != 'x' }
    }

    static DetachedCriteria<WcmBook7> valueFromMap() {
        Map t = [author: [name: 'A']]
        WcmBook7.where { title == t.author.name }
    }

    static List<DetachedCriteria<WcmBook7>> siblings() {
        DetachedCriteria<WcmBook7> declaring = WcmBook7.where { def t = WcmBook7; title != 'x' }
        Map t = [author: [name: 'A']]
        [declaring, WcmBook7.where { title == t.author.name }]
    }

    private static List<String> titles(DetachedCriteria<WcmBook7> query) {
        query.list()*.title.sort()
    }
}

@Entity
class WcmBook7 {

    String title
}
