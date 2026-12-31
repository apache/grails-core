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
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue
import spock.lang.Unroll

@Issue('https://github.com/apache/grails-core/issues/14374')
class ElementCollectionCriteriaSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([EcContact, EcPerson, EcAlloy, EcWanted, EcShelf, EcLabelledShelf, EcRack])
    }

    void setup() {
        new EcContact(name: 'a', kinds: [EcKind.Email, EcKind.Phone]).save(flush: true)
        new EcContact(name: 'b', kinds: [EcKind.None]).save(flush: true)
        manager.session.clear()
    }

    @Unroll
    void 'a block joins the collection, as an association block does: #name'() {
        given:
        new EcPerson(name: 'k1', kinds: [EcRole.Email, EcRole.Phone]).save(flush: true)
        new EcPerson(name: 'k2', kinds: [EcRole.Email]).save(flush: true)
        new EcPerson(name: 'k3').save(flush: true)
        manager.session.clear()

        expect: 'the rows of the list and of a paged list, with an instance for each value that matches, as for an association block'
        EcPerson.createCriteria().list(criteria)*.name.sort() == expected
        EcPerson.createCriteria().list([max: 10], criteria)*.name.sort() == expected

        where:
        name                  | criteria || expected
        'eq'                  | { kinds { eq('elements', EcRole.Email) } } || ['k1', 'k2']
        'in two values'       | { kinds { 'in'('elements', [EcRole.Email, EcRole.Phone]) } } || ['k1', 'k1', 'k2']
        'two eq in one block' | { kinds { eq('elements', EcRole.Email); eq('elements', EcRole.Phone) } } || []
        'two blocks'          | { kinds { eq('elements', EcRole.Email) }; kinds { eq('elements', EcRole.Phone) } } || []
        'block or name'       | { or { kinds { eq('elements', EcRole.Phone) }; eq('name', 'k3') } } || ['k1']
        'block or block'      | { or { kinds { eq('elements', EcRole.Email) }; kinds { eq('elements', EcRole.Phone) } } } || ['k1', 'k1', 'k2']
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
        manager.session.clear()
        EcContact.createCriteria().list {
            kinds {
                'in'('elements', [EcKind.Email, EcKind.Phone])
                eq('elements', EcKind.None)
            }
        }.isEmpty()
    }

    void "the block combines with other criteria"() {
        expect:
        EcContact.createCriteria().list {
            eq('name', 'b')
            kinds { eq('elements', EcKind.Email) }
        }.isEmpty()
    }

    @Unroll
    void 'a block restricts its elements with a subquery: #name'() {
        given:
        new EcAlloy(name: 'x', elements: ['iron']).save(flush: true)
        new EcAlloy(name: 'y', elements: ['copper']).save(flush: true)
        new EcWanted(metal: 'iron').save(flush: true, failOnError: true)
        manager.session.clear()
        def wanted = new DetachedCriteria(EcWanted).build { projections { property('metal') } }

        expect:
        EcAlloy.createCriteria().list { elements { "$method"('elements', wanted) } }*.name == expected

        where:
        name     | method   || expected
        'in'     | 'in'     || ['x']
        'inList' | 'inList' || ['x']
        'notIn'  | 'notIn'  || ['y']
    }

    void "a block restricts its elements with a subquery written as a closure"() {
        given:
        new EcAlloy(name: 'x', elements: ['iron']).save(flush: true)
        new EcAlloy(name: 'iron', elements: ['copper']).save(flush: true)
        manager.session.clear()

        expect: 'the names of the owners are the subquery, as for any subquery closure'
        EcAlloy.createCriteria().list { elements { inList('elements') { projections { property('name') } } } }*.name == ['x']
    }

    @Unroll
    void 'a collection that is itself named elements: #name'() {
        given:
        new EcAlloy(name: 'x', elements: ['iron']).save(flush: true)
        new EcAlloy(name: 'y', elements: ['copper']).save(flush: true)
        new EcAlloy(name: 'z', elements: ['tin']).save(flush: true)
        manager.session.clear()

        expect:
        EcAlloy.createCriteria().list(criteria)*.name.sort() == ['x', 'y']

        where:
        name                                 | criteria
        'eq in the block'                    | { elements { or { eq('elements', 'iron'); eq('elements', 'copper') } } }
        'in a list in the block'             | { elements { 'in'('elements', ['iron', 'copper']) } }
        'inList a list in the block'         | { elements { inList('elements', ['iron', 'copper']) } }
        'in an array in the block'           | { elements { 'in'('elements', ['iron', 'copper'] as Object[]) } }
        'inList an array in the block'       | { elements { inList('elements', ['iron', 'copper'] as Object[]) } }
        'inList on the owner, with no block' | { inList('elements', ['iron', 'copper']) }
    }

    @Unroll
    void 'every kind of collection, own, inherited and through an association: #collection'() {
        given:
        def shelves = [EcShelf, EcLabelledShelf].collectMany { type ->
            [['a', 'iron', 1], ['z', 'tin', 2]].collect { name, metal, number ->
                type.newInstance(name: name, plain: [metal], listed: [metal], sorted: new TreeSet([metal]),
                        collected: [metal], numbers: [number], keyed: [key: metal]).save(flush: true, failOnError: true)
            }
        }
        new EcRack(name: 'r', shelf: shelves.first()).save(flush: true)
        new EcWanted(metal: 'iron', number: 1).save(flush: true)
        manager.session.clear()
        def wanted = new DetachedCriteria(EcWanted).build { projections { property(wantedProperty) } }
        List<Closure> matching = [
                { eq('elements', value) },
                { inList('elements', [value]) },
                { 'in'('elements', [value] as Object[]) },
                { inList('elements', wanted) }
        ]

        expect:
        matching.every { restriction ->
            EcShelf.createCriteria().list { "$collection"(restriction) }*.name.sort() == ['a', 'a'] &&
            EcLabelledShelf.createCriteria().list { "$collection"(restriction) }*.name == ['a'] &&
            EcRack.createCriteria().list { shelf { "$collection"(restriction) } }*.name == ['r']
        }
        EcLabelledShelf.createCriteria().list { "$collection" { notIn('elements', wanted) } }*.name == ['z']

        where:
        collection  | value  | wantedProperty
        'plain'     | 'iron' | 'metal'
        'listed'    | 'iron' | 'metal'
        'sorted'    | 'iron' | 'metal'
        'collected' | 'iron' | 'metal'
        'keyed'     | 'iron' | 'metal'
        'numbers'   | 1      | 'number'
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

enum EcRole { Email, Phone }

@Entity
class EcPerson {
    String name
    static hasMany = [kinds: EcRole]
}

@Entity
class EcAlloy {
    String name
    static hasMany = [elements: String]
}

@Entity
class EcWanted {
    String metal
    Integer number

    static constraints = {
        number nullable: true
    }
}

@Entity
class EcShelf {
    String name
    List<String> listed
    SortedSet<String> sorted
    Collection<String> collected
    Map<String, String> keyed
    static hasMany = [plain: String, listed: String, sorted: String, collected: String, numbers: Integer]
}

@Entity
class EcLabelledShelf extends EcShelf {
}

@Entity
class EcRack {
    String name
    EcShelf shelf
}
