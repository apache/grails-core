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
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

/**
 * A criteria block on a to-one association that is mapped under another key reads the association there, on the
 * in-memory store.
 */
@Issue('https://github.com/apache/grails-core/issues/17112')
class MappedKeyAssociationBlockSpec extends GrailsDataTckSpec {

    @Override
    void setupSpec() {
        manager.domainClasses.addAll([MappedKeyBlockHolder, MappedKeyBlockOwner, MappedKeyBlockPlace, MappedKeyBlockTown])
    }

    private void seed() {
        MappedKeyBlockHolder h1 = new MappedKeyBlockHolder(name: 'h1', note: 'text', rank: 11).save(failOnError: true)
        MappedKeyBlockHolder h2 = new MappedKeyBlockHolder(name: 'h2', rank: 22).save(failOnError: true)
        new MappedKeyBlockOwner(label: 'o1', holder: h1, plain: h1).save(failOnError: true)
        new MappedKeyBlockOwner(label: 'o2', holder: h2, plain: h2).save(flush: true, failOnError: true)
        manager.session.clear()
    }

    void "a block on an association mapped under another key finds the owner of the holder named h1"() {
        given:
        seed()

        expect:
        MappedKeyBlockOwner.createCriteria().list { holder { eq('name', 'h1') } }*.label == ['o1']
    }

    void "a block on an association mapped under another key reads it there, for every kind of criterion"() {
        given:
        seed()

        expect:
        MappedKeyBlockOwner.createCriteria().list { holder { ne('name', 'h1') } }*.label == ['o2']
        MappedKeyBlockOwner.createCriteria().list { holder { like('name', 'h%') } }*.label.sort() == ['o1', 'o2']
        MappedKeyBlockOwner.createCriteria().list { holder { isNotNull('name') } }*.label.sort() == ['o1', 'o2']
        MappedKeyBlockOwner.createCriteria().list { holder { isNull('note') } }*.label == ['o2']
        MappedKeyBlockOwner.createCriteria().list { holder { eq('name', 'nobody') } } == []
    }

    void "ilike in a block on the #association association does not match an associated entity whose property is null"() {
        given: 'the note of h2 is null'
        seed()

        expect:
        MappedKeyBlockOwner.createCriteria().list { "$association" { ilike('note', 'TE%') } }*.label == ['o1']

        where:
        association << ['holder', 'plain']
    }

    void "ilike in a block matches a number property of the associated entity as like does"() {
        given:
        seed()

        expect:
        MappedKeyBlockOwner.createCriteria().list { holder { ilike('rank', '1%') } }*.label == ['o1']
    }

    void "a nested block returns the owner linked to the matching entity, not the one that shares its identifier"() {
        given: 'identifiers that differ between the levels, and a matching middle entity nobody refers to'
        seedTowns()

        expect:
        MappedKeyBlockOwner.createCriteria().list { "$association" { town { eq('name', 'A') } } }*.label == ['linked']

        where:
        association << ['holder', 'plain']
    }

    void "a nested block holds through detached criteria and a count"() {
        given:
        seedTowns()
        def criteria = new DetachedCriteria(MappedKeyBlockOwner).build {
            holder {
                town { ilike('name', 'b') }
            }
        }

        expect:
        criteria.list()*.label == ['other']
        criteria.count() == 1
    }

    void "a nested block that matches nothing returns nothing"() {
        given:
        seedTowns()

        expect:
        MappedKeyBlockOwner.createCriteria().list { holder { town { eq('name', 'nowhere') } } } == []
    }

    void "ilike in a block matches the whole value: #name like #pattern"() {
        given:
        seed()
        new MappedKeyBlockOwner(label: 'o3', holder: new MappedKeyBlockHolder(name: 'other', rank: 21).save(failOnError: true)).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        MappedKeyBlockOwner.createCriteria().list { holder { ilike(name, pattern) } }*.label.sort() == labels

        where:
        name   | pattern || labels
        'name' | '1%'    || []
        'name' | '%1'    || ['o1']
        'name' | 'H%'    || ['o1', 'o2']
        'rank' | '1%'    || ['o1']
        'rank' | '2%'    || ['o2', 'o3']
    }

    private void seedTowns() {
        MappedKeyBlockTown b = new MappedKeyBlockTown(name: 'B').save(failOnError: true)
        MappedKeyBlockTown a = new MappedKeyBlockTown(name: 'A').save(failOnError: true)
        MappedKeyBlockHolder unreferenced = new MappedKeyBlockHolder(name: 'unreferenced', town: a).save(failOnError: true)
        MappedKeyBlockHolder inB = new MappedKeyBlockHolder(name: 'inB', town: b).save(failOnError: true)
        MappedKeyBlockHolder inA = new MappedKeyBlockHolder(name: 'inA', town: a).save(failOnError: true)
        new MappedKeyBlockOwner(label: 'other', holder: inB, plain: inB).save(failOnError: true)
        new MappedKeyBlockOwner(label: 'linked', holder: inA, plain: inA).save(flush: true, failOnError: true)
        assert unreferenced.id != null
        manager.session.clear()
    }

    void "a block on an embedded association mapped under another key returns no rows rather than failing"() {
        given:
        new MappedKeyBlockPlace(label: 'p1', address: new MappedKeyBlockAddress(city: 'x')).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        MappedKeyBlockPlace.createCriteria().list { address { eq('city', 'x') } } == []
    }

    void "a block on an association that is not remapped still works"() {
        given:
        seed()

        expect:
        MappedKeyBlockOwner.createCriteria().list { plain { eq('name', 'h2') } }*.label == ['o2']
        MappedKeyBlockOwner.createCriteria().list { plain { ne('name', 'h2') } }*.label == ['o1']
    }

    void "an owner without a holder is not found by a block on the association"() {
        given:
        seed()
        new MappedKeyBlockOwner(label: 'lonely').save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        MappedKeyBlockOwner.createCriteria().list { holder { like('name', 'h%') } }*.label.sort() == ['o1', 'o2']
    }
}

@Entity
class MappedKeyBlockHolder {
    String name
    String note
    Integer rank
    MappedKeyBlockTown town

    static constraints = {
        note nullable: true
        rank nullable: true
        town nullable: true
    }

    static mapping = {
        town key: 'stored_town'
    }
}

@Entity
class MappedKeyBlockOwner {
    String label
    MappedKeyBlockHolder holder
    MappedKeyBlockHolder plain

    static constraints = {
        holder nullable: true
        plain nullable: true
    }

    static mapping = {
        holder key: 'stored_holder'
    }
}

@Entity
class MappedKeyBlockTown {
    String name
}

class MappedKeyBlockAddress {
    String city
}

@Entity
class MappedKeyBlockPlace {
    String label
    MappedKeyBlockAddress address

    static embedded = ['address']

    static mapping = {
        address key: 'stored_address'
    }
}
