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

import groovy.transform.CompileStatic

import org.apache.grails.data.simple.core.GrailsDataCoreTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.Person

/**
 * The closures that the static GORM API of a domain class takes are typed with the criteria as their delegate, so a
 * statically compiled caller type checks the criteria calls in them. The calls run on the in-memory datastore, which the
 * datastore modules share the typing with.
 */
class GormStaticCriteriaTypingSpec extends GrailsDataTckSpec<GrailsDataCoreTckManager> {

    void setupSpec() {
        manager.registerDomainClasses(Person)
    }

    void setup() {
        [['Homer', 45], ['Marge', 40], ['Bart', 9], ['Lisa', 7]].each {
            new Person(firstName: it[0] as String, lastName: 'Simpson', age: it[1] as Integer).save(flush: true)
        }
    }

    void "the criteria closures of where, whereLazy, whereAny, find and findAll type check under CompileStatic and run"() {
        expect:
        TypedPersonCaller.whereCount(10) == 2
        TypedPersonCaller.lazyCount(10) == 2
        TypedPersonCaller.whereAnyNames('Bart', 'Lisa') == ['Bart', 'Lisa']
        TypedPersonCaller.findAllNames(10) == ['Homer', 'Marge']
        TypedPersonCaller.findName(41) == 'Homer'
    }
}

@CompileStatic
class TypedPersonCaller {

    static int whereCount(int above) {
        Person.where { gt('age', above) }.count() as int
    }

    static int lazyCount(int above) {
        Person.whereLazy { gt('age', above) }.count() as int
    }

    static List<String> whereAnyNames(String first, String second) {
        Person.whereAny { eq('firstName', first); eq('firstName', second) }.list(sort: 'firstName')*.firstName
    }

    static List<String> findAllNames(int above) {
        Person.findAll { gt('age', above) }*.firstName.sort()
    }

    static String findName(int above) {
        Person.find { gt('age', above) }.firstName
    }
}
