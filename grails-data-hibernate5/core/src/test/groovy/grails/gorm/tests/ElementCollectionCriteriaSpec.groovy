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
        manager.domainClasses.addAll([EcContact, EcPerson, EcAlloy, EcWanted, EcShelf, EcLabelledShelf, EcRack, EcTicket, EcQueue])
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
        EcLabelledShelf.createCriteria().list { inList(collection, [value]) }*.name == ['a']
        EcRack.createCriteria().list { shelf { inList(collection, [value]) } }*.name == ['r']

        where:
        collection  | value  | wantedProperty
        'plain'     | 'iron' | 'metal'
        'listed'    | 'iron' | 'metal'
        'sorted'    | 'iron' | 'metal'
        'collected' | 'iron' | 'metal'
        'keyed'     | 'iron' | 'metal'
        'numbers'   | 1      | 'number'
    }

    @Issue('https://github.com/apache/grails-core/issues/17763')
    @Unroll
    void 'in on the collection inside an association block: #name'() {
        given:
        def a = EcContact.findByName('a')
        def b = EcContact.findByName('b')
        def t1 = new EcTicket(name: 't1', contact: a, backup: b).save(flush: true, failOnError: true)
        def t2 = new EcTicket(name: 't2', contact: b, backup: a).save(flush: true, failOnError: true)
        new EcQueue(name: 'q1', ticket: t1).save(flush: true, failOnError: true)
        new EcQueue(name: 'q2', ticket: t2).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        type.createCriteria().list(criteria)*.name.sort() == expected
        type.createCriteria().list([max: 10], criteria)*.name.sort() == expected

        where:
        name                                         | type     | criteria || expected
        'inList a list'                              | EcTicket | { contact { inList('kinds', [EcKind.Phone]) } } || ['t1']
        'inList an array'                            | EcTicket | { contact { inList('kinds', [EcKind.Phone] as Object[]) } } || ['t1']
        'in a list'                                  | EcTicket | { contact { 'in'('kinds', [EcKind.Phone]) } } || ['t1']
        'in an array'                                | EcTicket | { contact { 'in'('kinds', [EcKind.Phone] as Object[]) } } || ['t1']
        'a row for each matching value'              | EcTicket | { contact { inList('kinds', [EcKind.Email, EcKind.Phone]) } } || ['t1', 't1']
        'an empty list'                              | EcTicket | { contact { inList('kinds', []) } } || []
        'with a criterion of the block'              | EcTicket | { contact { inList('kinds', [EcKind.Phone, EcKind.None]); eq('name', 'b') } } || ['t2']
        'in an or'                                   | EcTicket | { contact { or { inList('kinds', [EcKind.Phone]); inList('kinds', [EcKind.None]) } } } || ['t1', 't2']
        'in a not'                                   | EcTicket | { contact { not { inList('kinds', [EcKind.Phone, EcKind.Email]) } } } || ['t2']
        'twice, for one element'                     | EcTicket | { contact { inList('kinds', [EcKind.Phone]); inList('kinds', [EcKind.Email]) } } || []
        'after a block, for one element'             | EcTicket | { contact { kinds { eq('elements', EcKind.Email) }; inList('kinds', [EcKind.Phone]) } } || []
        'before a block, for one element'            | EcTicket | { contact { inList('kinds', [EcKind.Phone]); kinds { eq('elements', EcKind.Email) } } } || []
        'with an alias made before'                  | EcTicket | { createAlias('contact', 'c'); createAlias('c.kinds', 'k'); contact { inList('kinds', [EcKind.Phone]) }; eq('k.elements', EcKind.Phone) } || ['t1']
        'with an alias made before, for one element' | EcTicket | { createAlias('contact', 'c'); createAlias('c.kinds', 'k'); contact { inList('kinds', [EcKind.Phone]) }; eq('k.elements', EcKind.Email) } || []
        'in the blocks of two contacts'              | EcTicket | { contact { inList('kinds', [EcKind.Phone]) }; backup { inList('kinds', [EcKind.None]) } } || ['t1']
        'in a nested block'                          | EcQueue  | { ticket { contact { inList('kinds', [EcKind.Phone]) } } } || ['q1']
        'in two nested blocks'                       | EcQueue  | { ticket { contact { inList('kinds', [EcKind.None]) }; backup { inList('kinds', [EcKind.Phone]) } } } || ['q2']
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

@Entity
class EcTicket {
    String name
    EcContact contact
    EcContact backup
}

@Entity
class EcQueue {
    String name
    EcTicket ticket
}
