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

import grails.gorm.annotation.Entity
import spock.lang.Issue
import spock.lang.Unroll

@Issue('https://github.com/apache/grails-core/issues/14374')
class ElementCollectionCriteriaSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(EcContact, EcMeasure, EcPerson)
    }

    EcKind wantedKind = EcKind.Email
    EcKind query = EcKind.Phone

    private static EcKind apply() {
        EcKind.None
    }

    private static EcKind otherKind() {
        EcKind.None
    }

    void setup() {
        new EcContact(name: 'a', kinds: [EcKind.Email, EcKind.Phone]).save(flush: true)
        new EcContact(name: 'b', kinds: [EcKind.None]).save(flush: true)
        session.clear()
    }

    @Unroll
    void 'a block joins the collection, as an association block does: #name'() {
        given:
        new EcPerson(name: 'k1', kinds: [EcRole.Email, EcRole.Phone]).save(flush: true)
        new EcPerson(name: 'k2', kinds: [EcRole.Email]).save(flush: true)
        new EcPerson(name: 'k3').save(flush: true)
        manager.session.clear()

        expect: 'the rows of the list and of a paged list, with each instance once as for an association block'
        EcPerson.createCriteria().list(criteria)*.name.sort() == expected
        EcPerson.createCriteria().list([max: 10], criteria)*.name.sort() == expected

        where:
        name                  | criteria || expected
        'eq'                  | { kinds { eq('elements', EcRole.Email) } } || ['k1', 'k2']
        'in two values'       | { kinds { 'in'('elements', [EcRole.Email, EcRole.Phone]) } } || ['k1', 'k2']
        'two eq in one block' | { kinds { eq('elements', EcRole.Email); eq('elements', EcRole.Phone) } } || []
        'two blocks'          | { kinds { eq('elements', EcRole.Email) }; kinds { eq('elements', EcRole.Phone) } } || []
        'block or name'       | { or { kinds { eq('elements', EcRole.Phone) }; eq('name', 'k3') } } || ['k1']
        'block or block'      | { or { kinds { eq('elements', EcRole.Email) }; kinds { eq('elements', EcRole.Phone) } } } || ['k1', 'k2']
        'not Email'           | { not { kinds { eq('elements', EcRole.Email) } } } || ['k1']
        'not Phone'           | { not { kinds { eq('elements', EcRole.Phone) } } } || ['k1', 'k2']
        'not in both'         | { not { kinds { 'in'('elements', [EcRole.Email, EcRole.Phone]) } } } || []
        'not or'              | { not { or { kinds { eq('elements', EcRole.Phone) }; eq('name', 'k2') } } } || ['k1']
        'and inside or'       | { or { and { kinds { eq('elements', EcRole.Phone) }; eq('name', 'k1') }; eq('name', 'k3') } } || ['k1']
        'empty in'            | { kinds { 'in'('elements', []) } } || []
        'eq null'             | { kinds { eq('elements', null) } } || []
        'empty block'         | { kinds { }; eq('name', 'k3') } || []
    }

    void "a block over a collection of enums restricts its elements with eq"() {
        expect:
        EcContact.createCriteria().list { kinds { eq('elements', EcKind.Email) } }*.name == ['a']
        EcContact.createCriteria().list { kinds { eq('elements', EcKind.None) } }*.name == ['b']
    }

    void "a block over a collection of enums restricts its elements with in"() {
        expect:
        EcContact.createCriteria().list { kinds { 'in'('elements', [EcKind.Phone, EcKind.None]) } }*.name.sort() == ['a', 'b']
    }

    void "two restrictions in a block over a collection of enums apply to one element"() {
        expect: 'no element is both of them, though the contact has one of each'
        EcContact.createCriteria().list {
            kinds {
                eq('elements', EcKind.Email)
                eq('elements', EcKind.Phone)
            }
        }.isEmpty()
    }

    void "an in and an eq in a block over a collection of enums apply to one element"() {
        expect: 'the Phone element is in the list and is the one eq asks for'
        EcContact.createCriteria().list {
            kinds {
                'in'('elements', [EcKind.Email, EcKind.Phone])
                eq('elements', EcKind.Phone)
            }
        }*.name == ['a']

        and: 'a contact with an Email element and a None element has no element that is both in the list and None'
        new EcContact(name: 'c', kinds: [EcKind.Email, EcKind.None]).save(flush: true)
        session.clear()
        EcContact.createCriteria().list {
            kinds {
                'in'('elements', [EcKind.Email, EcKind.Phone])
                eq('elements', EcKind.None)
            }
        }.isEmpty()
    }

    void "two restrictions that spell a number with different scales apply to the same stored number"() {
        given: 'a collection that holds 1.00'
        new EcMeasure(name: 'm', readings: [1.00G, 5.5G]).save(flush: true)
        session.clear()

        expect: '1.0 and 1.00 are one number, though they are not equal as Java values'
        EcMeasure.createCriteria().list { readings { eq('elements', 1.0G); eq('elements', 1.00G) } }*.name == ['m']
        EcMeasure.createCriteria().list { readings { 'in'('elements', [1.0G, 2.0G]); eq('elements', 1.00G) } }*.name == ['m']
        EcMeasure.createCriteria().list { readings { eq('elements', 1.0G); eq('elements', 5.50G) } }.isEmpty()
    }

    void "the block combines with other criteria"() {
        expect:
        EcContact.createCriteria().list {
            eq('name', 'b')
            kinds { eq('elements', EcKind.Email) }
        }.isEmpty()
    }

    void "the block reads a field and calls a method of the class around it"() {
        expect:
        EcContact.createCriteria().list { kinds { eq('elements', wantedKind) } }*.name == ['a']
        EcContact.createCriteria().list { kinds { eq('elements', otherKind()) } }*.name == ['b']
    }

    void "the block assigns a field of the class around it"() {
        when:
        EcContact.createCriteria().list { kinds { wantedKind = EcKind.None; eq('elements', wantedKind) } }

        then:
        wantedKind == EcKind.None
    }

    void "in and inList take an array"() {
        expect:
        EcContact.createCriteria().list { kinds { 'in'('elements', [EcKind.None] as EcKind[]) } }*.name == ['b']
        EcContact.createCriteria().list { kinds { inList('elements', [EcKind.Phone] as Object[]) } }*.name == ['a']
    }

    void "no element is null"() {
        expect:
        EcContact.createCriteria().list { kinds { eq('elements', null) } }.isEmpty()
        EcContact.createCriteria().list { kinds { 'in'('elements', [null, EcKind.None]) } }*.name == ['b']
        EcContact.createCriteria().list { kinds { eq('elements', EcKind.Email); eq('elements', null) } }.isEmpty()
    }

    void "#call inside the block does not restrict the owner"() {
        when:
        EcContact.createCriteria().list { kinds(block) }

        then:
        MissingMethodException e = thrown()
        e.method == call

        where:
        call          | block
        'or'          | { or { eq('elements', EcKind.Email); eq('elements', EcKind.None) } }
        'not'         | { not { eq('elements', EcKind.Email) } }
        'ne'          | { ne('elements', EcKind.Email) }
        'gte'         | { gte('name', 'a') }
        'eq'          | { eq('name', 'b', [ignoreCase: true]) }
        'order'       | { order('name') }
        'maxResults'  | { maxResults(1) }
    }

    void "the names of the class around the block are not those of the block itself"() {
        expect:
        EcContact.createCriteria().list { kinds { eq('elements', query) } }*.name == ['a']
        EcContact.createCriteria().list { kinds { eq('elements', apply()) } }*.name == ['b']
    }

    void "the values of an inList may be listed one by one, and only for elements"() {
        expect:
        EcContact.createCriteria().list { kinds { inList('elements', EcKind.Phone, EcKind.Email) } }*.name == ['a']

        when:
        EcContact.createCriteria().list { kinds { inList('name', 'a', 'b') } }

        then:
        thrown(IllegalArgumentException)
    }

    void "a property other than elements is rejected"() {
        when:
        EcContact.createCriteria().list { kinds { eq('id', EcKind.Email) } }

        then:
        thrown(Exception)
    }
}

enum EcKind { None, Email, Phone }

@Entity
class EcContact {
    String name
    static hasMany = [kinds: EcKind]
}

@Entity
class EcMeasure {

    String name

    static hasMany = [readings: BigDecimal]
}

enum EcRole { Email, Phone }

@Entity
class EcPerson {
    String name
    static hasMany = [kinds: EcRole]
}
