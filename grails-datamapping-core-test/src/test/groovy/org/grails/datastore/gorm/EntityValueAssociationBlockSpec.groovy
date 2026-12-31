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

package org.grails.datastore.gorm

import grails.gorm.DetachedCriteria
import grails.persistence.Entity
import groovy.transform.EqualsAndHashCode
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.grails.datastore.mapping.proxy.EntityProxy
import spock.lang.Issue

/**
 * Inside a criteria block on a to-one association, eq and ne on another entity compare identifiers, on the in-memory store.
 */
@Issue('https://github.com/apache/grails-core/issues/17633')
class EntityValueAssociationBlockSpec extends GrailsDataTckSpec {

    @Override
    void setupSpec() {
        manager.domainClasses.addAll([EntityValueBlockTown, EntityValueBlockAddress, EntityValueBlockHolder, EntityValueBlockAnnexHolder, EntityValueBlockRoute, EntityValueBlockOwner])
    }

    /** The identifiers differ between the levels: the holder in town A is the third holder, town A the second town. */
    private void seed() {
        EntityValueBlockTown b = new EntityValueBlockTown(name: 'B').save(failOnError: true)
        EntityValueBlockTown a = new EntityValueBlockTown(name: 'A').save(failOnError: true)
        new EntityValueBlockHolder(name: 'unreferenced', town: a).save(failOnError: true)
        EntityValueBlockHolder inB = new EntityValueBlockHolder(name: 'inB', town: b, address: new EntityValueBlockAddress(street: 'b street')).save(failOnError: true)
        EntityValueBlockHolder inA = new EntityValueBlockHolder(name: 'inA', town: a, address: new EntityValueBlockAddress(street: 'a street')).save(failOnError: true)
        new EntityValueBlockOwner(label: 'other', holder: inB, keyedHolder: inB).save(failOnError: true)
        new EntityValueBlockOwner(label: 'linked', holder: inA, keyedHolder: inA).save(flush: true, failOnError: true)
    }

    void "eq and ne on an entity or its identifier in a block on #association compare identifiers"() {
        given:
        seed()
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')

        expect:
        EntityValueBlockOwner.createCriteria().list { "$association" { eq('town', townA) } }*.label == ['linked']
        EntityValueBlockOwner.createCriteria().list { "$association" { ne('town', townA) } }*.label == ['other']
        EntityValueBlockOwner.createCriteria().list { "$association" { eq('town', townA.id) } }*.label == ['linked']
        EntityValueBlockOwner.createCriteria().list { "$association" { ne('town', townA.id) } }*.label == ['other']

        where:
        association << ['holder', 'keyedHolder']
    }

    void "#criterion on a proxy in a block leaves the towns of the retrieved holders uninitialized"() {
        given: 'a cleared session, so every town is read as a proxy'
        seed()
        Serializable id = EntityValueBlockTown.findByName('A').id
        manager.session.clear()

        when:
        List<String> labels = EntityValueBlockOwner.createCriteria().list { holder { "$criterion"('town', EntityValueBlockTown.proxy(id)) } }*.label

        then:
        labels == expected
        EntityValueBlockHolder.list()*.town.every { it instanceof EntityProxy && !it.isInitialized() }

        where:
        criterion || expected
        'eq'      || ['linked']
        'ne'      || ['other']
    }

    void "eq and ne on a null value in a block keep their results, and ne on an entity returns an owner whose holder has no town"() {
        given:
        seed()
        new EntityValueBlockOwner(label: 'townless', holder: new EntityValueBlockHolder(name: 'nowhere').save(failOnError: true)).save(flush: true, failOnError: true)
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')

        expect:
        EntityValueBlockOwner.createCriteria().list { holder { eq('town', null) } }*.label == ['townless']
        EntityValueBlockOwner.createCriteria().list { holder { ne('town', null) } }*.label.sort() == ['linked', 'other']
        EntityValueBlockOwner.createCriteria().list { holder { eq('formerTowns', null) } }*.label == []
        EntityValueBlockOwner.createCriteria().list { holder { ne('formerTowns', null) } }*.label.sort() == ['linked', 'other', 'townless']
        EntityValueBlockOwner.createCriteria().list { holder { ne('town', townA) } }*.label.sort() == ['other', 'townless']
    }

    void "eq and ne on an entity in a block hold for a count, a single result, detached criteria and a where query"() {
        given:
        seed()
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')
        def criteria = new DetachedCriteria(EntityValueBlockOwner).build {
            holder {
                ne('town', townA)
            }
        }
        def whereEq = EntityValueBlockOwner.where { holder.town == townA }
        def whereNe = EntityValueBlockOwner.where { holder.town != townA }

        expect:
        EntityValueBlockOwner.createCriteria().count { holder { eq('town', townA) } } == 1
        EntityValueBlockOwner.createCriteria().get { holder { eq('town', townA) } }.label == 'linked'
        criteria.list()*.label == ['other']
        criteria.count() == 1
        criteria.find().label == 'other'
        whereEq.list()*.label == ['linked']
        whereNe.list()*.label == ['other']
    }

    void "eq and ne in a block hold when a subquery returns the entity"() {
        given:
        seed()
        manager.session.clear()

        expect:
        EntityValueBlockOwner.createCriteria().list { holder { eq('town', new DetachedCriteria(EntityValueBlockTown).eq('name', 'A')) } }*.label == ['linked']
        EntityValueBlockOwner.createCriteria().list { holder { ne('town', new DetachedCriteria(EntityValueBlockTown).eq('name', 'A')) } }*.label == ['other']
    }

    void "eq and ne on an embedded object in a block compare the objects, not identifiers"() {
        given: 'an address with an identifier set, which a comparison of identifiers would reduce to it'
        seed()
        manager.session.clear()
        EntityValueBlockAddress address = new EntityValueBlockAddress(street: 'a street', id: 1L)

        expect:
        EntityValueBlockOwner.createCriteria().list { holder { eq('address', address) } }*.label == ['linked']
        EntityValueBlockOwner.createCriteria().list { holder { ne('address', address) } }*.label == ['other']
    }

    void "eq and ne on an entity in a block compare identifiers for a property of a subclass of the associated entity"() {
        given: 'owners whose holders are all of the subclass'
        EntityValueBlockTown b = new EntityValueBlockTown(name: 'B').save(failOnError: true)
        EntityValueBlockTown a = new EntityValueBlockTown(name: 'A').save(failOnError: true)
        new EntityValueBlockAnnexHolder(name: 'unreferenced', annex: a).save(failOnError: true)
        new EntityValueBlockOwner(label: 'other', holder: new EntityValueBlockAnnexHolder(name: 'inB', annex: b).save(failOnError: true)).save(failOnError: true)
        new EntityValueBlockOwner(label: 'linked', holder: new EntityValueBlockAnnexHolder(name: 'inA', annex: a).save(failOnError: true)).save(flush: true, failOnError: true)
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')

        expect:
        new DetachedCriteria(EntityValueBlockOwner).build { holder { eq('annex', townA) } }.list()*.label == ['linked']
        new DetachedCriteria(EntityValueBlockOwner).build { holder { ne('annex', townA) } }.list()*.label == ['other']
    }

    void "eq on an entity inside not and or in a block compares identifiers"() {
        given:
        seed()
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')

        expect:
        EntityValueBlockOwner.createCriteria().list { holder { not { eq('town', townA) } } }*.label == ['other']
        EntityValueBlockOwner.createCriteria().list { holder { or { eq('town', townA); eq('name', 'x') } } }*.label == ['linked']
    }

    void "eq on an entity next to a criterion that a block does not evaluate returns what it returned before, also for a count and an update"() {
        given: 'no holder has two former towns, and a block leaves sizeEq out'
        seed()
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')

        expect:
        EntityValueBlockOwner.createCriteria().list { holder { eq('town', townA); sizeEq('formerTowns', 2) } }*.label == []
        EntityValueBlockOwner.createCriteria().list { holder { or { eq('town', townA); sizeEq('formerTowns', 2) } } }*.label == []

        when: 'the same criteria select the owners to count and to update'
        Number counted = new DetachedCriteria(EntityValueBlockOwner).build { holder { eq('town', townA); sizeEq('formerTowns', 2) } }.count()
        Number updated = new DetachedCriteria(EntityValueBlockOwner).build { holder { eq('town', townA); sizeEq('formerTowns', 2) } }.updateAll(label: 'unexpected')
        manager.session.flush()
        manager.session.clear()

        then: 'the stored owners keep their labels'
        counted == 0
        updated == 0
        EntityValueBlockOwner.list()*.label.sort() == ['linked', 'other']
    }

    void "eq and ne on an entity in a block inside a block return what they returned before, and eq also for a count and an update"() {
        given: 'route 1 with a holder in town A, route 2 with a holder in town B, and the only owner, on route 2'
        EntityValueBlockTown a = new EntityValueBlockTown(name: 'A').save(failOnError: true)
        EntityValueBlockTown b = new EntityValueBlockTown(name: 'B').save(failOnError: true)
        EntityValueBlockHolder inA = new EntityValueBlockHolder(name: 'inA', town: a).save(failOnError: true)
        EntityValueBlockHolder inB = new EntityValueBlockHolder(name: 'inB', town: b).save(failOnError: true)
        EntityValueBlockRoute first = new EntityValueBlockRoute(holder: inA).save(failOnError: true)
        EntityValueBlockRoute second = new EntityValueBlockRoute(holder: inB).save(failOnError: true)
        EntityValueBlockOwner owner = new EntityValueBlockOwner(label: 'onB', holder: inB, route: second).save(flush: true, failOnError: true)
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')
        EntityValueBlockTown townB = EntityValueBlockTown.findByName('B')
        EntityValueBlockHolder holderInB = EntityValueBlockHolder.findByName('inB')

        expect: 'the route that the owner is not on has the identifier of the owner, and the town of the owner is B'
        first.id == owner.id
        EntityValueBlockOwner.get(owner.id).route.holder.town.name == 'B'
        EntityValueBlockOwner.createCriteria().list { route { holder { eq('town', townA) } } }*.label == []
        EntityValueBlockOwner.createCriteria().list { route { holder { ne('town', townA) } } }*.label == ['onB']
        EntityValueBlockOwner.createCriteria().list { route { or { holder { eq('town', townA) } } } }*.label == []

        and: 'a block on a to-one association after such a block compares identifiers'
        EntityValueBlockOwner.createCriteria().list { route { holder { ne('town', townA) } }; holder { eq('town', townB) } }*.label == ['onB']

        and: 'eq on an entity next to the inner block: no route has the holder in B and a holder named inA'
        EntityValueBlockOwner.createCriteria().list { route { eq('holder', holderInB); holder { eq('name', 'inA') } } }*.label == []

        when: 'the same criteria select the owners to count and to update'
        List<Number> counted = [
                new DetachedCriteria(EntityValueBlockOwner).build { route { holder { eq('town', townA) } } }.count(),
                new DetachedCriteria(EntityValueBlockOwner).build { route { eq('holder', holderInB); holder { eq('name', 'inA') } } }.count()
        ]
        List<Number> updated = [
                new DetachedCriteria(EntityValueBlockOwner).build { route { holder { eq('town', townA) } } }.updateAll(label: 'unexpected'),
                new DetachedCriteria(EntityValueBlockOwner).build { route { eq('holder', holderInB); holder { eq('name', 'inA') } } }.updateAll(label: 'unexpected')
        ]
        manager.session.flush()
        manager.session.clear()

        then: 'the stored owner keeps its label'
        counted == [0, 0]
        updated == [0, 0]
        EntityValueBlockOwner.get(owner.id).label == 'onB'
    }

    void "eq and ne on an entity in a block on a to-many association return what they returned before, and eq also for a count and an update"() {
        given: 'an owner with a red holder in town A and a blue holder in town B, and an owner with the red holder only'
        EntityValueBlockTown a = new EntityValueBlockTown(name: 'A').save(failOnError: true)
        EntityValueBlockTown b = new EntityValueBlockTown(name: 'B').save(failOnError: true)
        EntityValueBlockHolder red = new EntityValueBlockHolder(name: 'red', town: a).save(failOnError: true)
        EntityValueBlockHolder blue = new EntityValueBlockHolder(name: 'blue', town: b).save(failOnError: true)
        new EntityValueBlockOwner(label: 'red', holder: red).addToHolders(red).save(failOnError: true)
        EntityValueBlockOwner owner = new EntityValueBlockOwner(label: 'redAndBlue', holder: red).addToHolders(red).addToHolders(blue).save(flush: true, failOnError: true)
        manager.session.clear()
        EntityValueBlockTown townA = EntityValueBlockTown.findByName('A')
        EntityValueBlockTown townB = EntityValueBlockTown.findByName('B')

        expect: 'a known limit: one eq on an entity still finds no owner in a block on a to-many association, and one ne every owner'
        EntityValueBlockOwner.get(owner.id).holders.collect { "$it.name in $it.town.name".toString() }.sort() == ['blue in B', 'red in A']
        EntityValueBlockOwner.createCriteria().list { holders { eq('town', townA) } }*.label == []
        EntityValueBlockOwner.createCriteria().list { holders { ne('town', townA) } }*.label.sort() == ['red', 'redAndBlue']

        and: 'no holder meets both criteria, in one block or in two'
        EntityValueBlockOwner.createCriteria().list { holders { eq('town', townA); eq('name', 'blue') } }*.label == []
        EntityValueBlockOwner.createCriteria().list { holders { eq('town', townA); eq('town', townB) } }*.label == []
        EntityValueBlockOwner.createCriteria().list { holders { eq('town', townA) }; holders { eq('name', 'blue') } }*.label == []

        when: 'the same criteria select the owners to count and to update'
        List<Number> counted = [
                new DetachedCriteria(EntityValueBlockOwner).build { holders { eq('town', townA); eq('name', 'blue') } }.count(),
                new DetachedCriteria(EntityValueBlockOwner).build { holders { eq('town', townA); eq('town', townB) } }.count()
        ]
        List<Number> updated = [
                new DetachedCriteria(EntityValueBlockOwner).build { holders { eq('town', townA); eq('name', 'blue') } }.updateAll(label: 'unexpected'),
                new DetachedCriteria(EntityValueBlockOwner).build { holders { eq('town', townA); eq('town', townB) } }.updateAll(label: 'unexpected')
        ]
        manager.session.flush()
        manager.session.clear()

        then: 'the stored owners keep their labels'
        counted == [0, 0]
        updated == [0, 0]
        EntityValueBlockOwner.list()*.label.sort() == ['red', 'redAndBlue']
    }
}

@Entity
class EntityValueBlockTown {
    String name
}

@Entity
@EqualsAndHashCode(includes = 'street')
class EntityValueBlockAddress {
    String street
}

@Entity
class EntityValueBlockHolder {
    String name
    EntityValueBlockTown town
    EntityValueBlockAddress address
    Set formerTowns

    static embedded = ['address']
    static hasMany = [formerTowns: EntityValueBlockTown]

    static constraints = {
        town nullable: true
        address nullable: true
    }
}

@Entity
class EntityValueBlockAnnexHolder extends EntityValueBlockHolder {
    EntityValueBlockTown annex
}

@Entity
class EntityValueBlockRoute {
    EntityValueBlockHolder holder
}

@Entity
class EntityValueBlockOwner {
    String label
    EntityValueBlockHolder holder
    EntityValueBlockHolder keyedHolder
    EntityValueBlockRoute route
    Set holders

    static hasMany = [holders: EntityValueBlockHolder]

    static constraints = {
        keyedHolder nullable: true
        route nullable: true
    }

    static mapping = {
        keyedHolder key: 'stored_holder'
    }
}
