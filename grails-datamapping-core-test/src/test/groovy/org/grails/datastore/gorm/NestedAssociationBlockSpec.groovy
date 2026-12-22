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

import grails.persistence.Entity
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/** Blocks nested in association blocks, with identifiers that differ between the levels. */
class NestedAssociationBlockSpec extends GrailsDataTckSpec {

    @Override
    void setupSpec() {
        manager.domainClasses.addAll([NestedTown, NestedNose, NestedFace, NestedOwner, NestedItem, NestedParent, NestedChild, NestedBig, NestedBigRef,
                NestedKeyedOwner, NestedCar, NestedEngine, NestedDriver])
    }

    private NestedTown town(String name) {
        new NestedTown(name: name).save(failOnError: true)
    }

    void "a nested block through a hasOne finds the owner as before"() {
        given:
        NestedTown b = town('B')
        NestedTown a = town('A')
        NestedFace f1 = new NestedFace(label: 'f1')
        f1.nose = new NestedNose(town: b, face: f1)
        f1.save(failOnError: true)
        NestedFace f2 = new NestedFace(label: 'f2')
        f2.nose = new NestedNose(town: a, face: f2)
        f2.save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        NestedFace.createCriteria().list { nose { town { eq('name', 'A') } } }*.label == ['f2']
    }

    void "not inside a nested block negates the entities of that level"() {
        given:
        NestedTown b = town('B')
        NestedTown a = town('A')
        new NestedFace(label: 'unreferenced', town: b).save(failOnError: true)
        NestedFace inA = new NestedFace(label: 'inA', town: a).save(failOnError: true)
        NestedFace inB = new NestedFace(label: 'inB', town: b).save(failOnError: true)
        new NestedOwner(label: 'o1', face: inB).save(failOnError: true)
        new NestedOwner(label: 'o2', face: inA).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        NestedOwner.createCriteria().list { face { town { not { eq('name', 'A') } } } }*.label == ['o1']
    }

    void "a nested block through a hasMany declared on a parent class finds a child queried on the parent"() {
        given:
        NestedChild child = new NestedChild(label: 'child')
        child.addToItems(new NestedItem(town: town('A')))
        child.save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        NestedParent.createCriteria().list { items { town { eq('name', 'A') } } }*.label == ['child']
    }

    void "a nested block through an entity with a BigInteger identifier finds its owner"() {
        given:
        NestedBig stored = new NestedBig(town: town('A')).save(failOnError: true)
        new NestedBigRef(label: 'r', big: stored).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        NestedBigRef.createCriteria().list { big { town { eq('name', 'A') } } }*.label == ['r']
    }

    void "a remapped block above a hasOne finds the owner as before"() {
        given:
        NestedTown b = town('B')
        NestedTown a = town('A')
        NestedFace f1 = new NestedFace(label: 'f1')
        f1.nose = new NestedNose(town: b, face: f1)
        f1.save(failOnError: true)
        NestedFace f2 = new NestedFace(label: 'f2')
        f2.nose = new NestedNose(town: a, face: f2)
        f2.save(failOnError: true)
        new NestedKeyedOwner(label: 'o1', face: f1).save(failOnError: true)
        new NestedKeyedOwner(label: 'o2', face: f2).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        NestedKeyedOwner.createCriteria().list { face { nose { town { eq('name', 'A') } } } }*.label == ['o2']
    }

    void "a remapped block below the inverse side of a one-to-one finds the owner as before"() {
        given:
        NestedCar stored = new NestedCar(label: 'c1')
        stored.engine = new NestedEngine(label: 'e1', driver: new NestedDriver(town: town('A')).save(failOnError: true), car: stored)
        stored.save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        NestedEngine.createCriteria().list { car { engine { driver { town { eq('name', 'A') } } } } }*.label == ['e1']
    }

    void "ilike in a block matches a value of several lines: #pattern"() {
        given:
        new NestedOwner(label: 'o', face: new NestedFace(label: 'first line\nsecond line').save(failOnError: true)).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        NestedOwner.createCriteria().list { face { ilike('label', pattern) } }*.label == ['o']

        where:
        pattern << ['%SECOND%', '%first%', 'first%']
    }
}

@Entity
class NestedTown {
    String name
}

@Entity
class NestedNose {
    NestedTown town
    static belongsTo = [face: NestedFace]
}

@Entity
class NestedFace {
    String label
    NestedTown town
    static hasOne = [nose: NestedNose]

    static constraints = {
        label nullable: true
        town nullable: true
        nose nullable: true
    }
}

@Entity
class NestedOwner {
    String label
    NestedFace face

    static constraints = {
        face nullable: true
    }
}

@Entity
class NestedItem {
    NestedTown town
}

@Entity
class NestedParent {
    String label
    Set items
    static hasMany = [items: NestedItem]
}

@Entity
class NestedChild extends NestedParent {
}

@Entity
class NestedBig {
    BigInteger id
    NestedTown town
}

@Entity
class NestedBigRef {
    String label
    NestedBig big
}

@Entity
class NestedKeyedOwner {
    String label
    NestedFace face

    static mapping = {
        face key: 'stored_face'
    }
}

@Entity
class NestedCar {
    String label
    NestedEngine engine

    static constraints = {
        engine nullable: true
    }
}

@Entity
class NestedEngine {
    String label
    NestedDriver driver
    static belongsTo = [car: NestedCar]

    static mapping = {
        driver key: 'stored_driver'
    }
}

@Entity
class NestedDriver {
    NestedTown town
}
