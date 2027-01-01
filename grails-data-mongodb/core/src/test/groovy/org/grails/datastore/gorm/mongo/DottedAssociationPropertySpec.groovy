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
package org.grails.datastore.gorm.mongo

import grails.gorm.DetachedCriteria
import grails.persistence.Entity
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Unroll

/**
 * A property of an association written as a dotted name, {@code team.name}, is a join, which MongoDB does not do. It
 * used to be sent to the server as the name of a field of the document, which has no such field, so {@code eq} and
 * {@code inList} returned no row and {@code ne} and {@code isNull} returned every row, with no error. That result is
 * kept, as 7.0.x returns it, and a warning says why. A name that does reach a field of the document is not warned about.
 */
class DottedAssociationPropertySpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([DottedMember, DottedTeam, DottedFace, DottedNose, DottedOwner, DottedDog, DottedHolder, DottedRoot, DottedChild, DottedScalar,
                DottedTarget, DottedReferrer, DottedRoster,
                DottedPrice, DottedTicket, DottedScalarReferrer, DottedMovedReferrer, DottedShelf, DottedRefShelf, DottedBox, DottedPiece, DottedLid, DottedSwap,
                DottedMovedRoster])
    }

    private void seed() {
        DottedTeam red = new DottedTeam(name: 'red').save(failOnError: true)
        DottedTeam blue = new DottedTeam(name: 'blue').save(failOnError: true)
        new DottedMember(name: 'Ann', team: red, ref: red, address: new DottedAddress(city: 'Paris'), teams: [red, blue])
                .save(failOnError: true)
        new DottedMember(name: 'Bob', team: blue, ref: blue, address: new DottedAddress(city: 'Rome'), teams: [blue, red])
                .save(failOnError: true)
        new DottedMember(name: 'Cleo').save(failOnError: true)
        manager.session.flush()
        manager.session.clear()
    }

    @Unroll
    void 'a #criterion on #property through #entry matches what it did and warns'() {
        given:
        seed()

        when:
        DottedWarnings run = DottedWarnings.during {
            Closure criteria = { delegate."$criterion"(property, *arguments) }
            entry == 'a criteria builder' ? DottedMember.createCriteria().list(criteria) : new DetachedCriteria(DottedMember).build(criteria).list()
        }

        then:
        run.result*.name.sort() == names
        run.messages.size() == 1
        run.messages[0].contains("[$property]")

        where:
        [entry, criterion, property, arguments, names] << [
            ['a criteria builder', 'a detached criteria'],
            [['eq', 'team.name', ['red'], []], ['ne', 'team.name', ['red'], ['Ann', 'Bob', 'Cleo']], ['inList', 'team.name', [['red']], []],
             ['isNull', 'team.name', [], ['Ann', 'Bob', 'Cleo']], ['isNotNull', 'team.name', [], []], ['eq', 'team.id', ['1'], []],
             ['ne', 'team.id', ['1'], ['Ann', 'Bob', 'Cleo']]]
        ].combinations().collect { List pair -> [pair[0], *pair[1]] }
    }

    void 'a name that reaches a field of the document keeps working'() {
        given:
        seed()
        DottedTeam red = DottedTeam.findByName('red')

        expect:
        DottedMember.createCriteria().list { eq('address.city', 'Paris') }*.name == ['Ann']
        DottedMember.createCriteria().list { eq('team', red) }*.name == ['Ann']
        new DetachedCriteria(DottedMember).build { eq('team', red) }.list()*.name == ['Ann']
        DottedMember.createCriteria().list { eq('name', 'Bob') }*.name == ['Bob']
    }

    void 'a name that starts at an association and reaches a field of the document keeps working'() {
        given:
        seed()
        DottedTeam red = DottedTeam.findByName('red')
        String collection = DottedTeam.collection.namespace.collectionName

        expect:
        DottedMember.createCriteria().list { eq('ref.$id', red.id) }*.name == ['Ann']
        new DetachedCriteria(DottedMember).build { eq('ref.$id', red.id) }.list()*.name == ['Ann']
        DottedMember.createCriteria().list { eq('ref.$ref', collection) }*.name.sort() == ['Ann', 'Bob']
        DottedMember.createCriteria().list { eq('teams.0', red.id) }*.name == ['Ann']
        DottedMember.createCriteria().list { order('ref.$id', 'desc') }*.name.take(2) == ['Bob', 'Ann']
    }

    @Unroll
    void 'a sort by an association property through #form lists every instance and warns'() {
        given:
        seed()

        when:
        DottedWarnings run = DottedWarnings.during {
            form == 'list' ? DottedMember.list(sort: 'team.name') : DottedMember.createCriteria().list { order('team.name') }
        }

        then:
        run.result.size() == 3
        run.messages.any { it.contains('[team.name]') }

        where:
        form << ['list', 'criteria']
    }

    @Unroll
    void 'the advice for #property is a query that finds the instance: #advice'() {
        given:
        seed()
        DottedTeam red = DottedTeam.findByName('red')
        DottedMember ann = DottedMember.findByName('Ann')
        ann.addToRefs(red)
        ann.save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        DottedWarnings run = DottedWarnings.during { DottedMember.createCriteria().list { eq(property, 'red') } }

        then:
        run.messages[0].contains(advice)
        DottedMember.createCriteria().list(suggested.curry(red))*.name.contains('Ann')

        where:
        property     | advice                  | suggested
        'team.name'  | "eq('team', value)"     | { t -> eq('team', t) }
        'teams.name' | "eq('teams', value)"    | { t -> eq('teams', t) }
        'refs.name'  | "eq('refs.\$id', id)"  | { t -> eq('refs.$id', t.id) }
    }

    void 'the advice for a hasOne is to query the associated entity'() {
        given:
        DottedFace face = new DottedFace(name: 'f1').save(failOnError: true)
        new DottedNose(name: 'n1', face: face).save(failOnError: true)
        manager.session.flush()
        manager.session.clear()

        when:
        DottedWarnings run = DottedWarnings.during { DottedFace.createCriteria().list { eq('nose.name', 'n1') } }

        then:
        run.result == []
        run.messages[0].contains('stored on the associated entity')
        !run.messages[0].contains("eq('nose'")
    }

    void 'the advice for a bidirectional collection is to query the associated entity'() {
        when:
        DottedWarnings run = DottedWarnings.during { DottedOwner.createCriteria().list { eq('dogs.name', 'red') } }

        then:
        run.messages[0].contains('query that entity')
    }

    void 'a name that is not checked behaves as it does on 7.0.x'() {
        given:
        seed()

        expect: 'a projection and a get pass a dotted sort on, as the notes say'
        DottedMember.createCriteria().list { projections { property('name') }; order('team.name') } != null
        DottedMember.createCriteria().get { eq('name', 'Ann'); order('team.name') }.name == 'Ann'
    }

    @Unroll
    void 'a name that another property maps to a field of the document reaches that field: #query'() {
        given: 'the association team is stored as teamKey, and the embedded value snapshot as team'
        new DottedHolder(label: 'h', team: new DottedTeam(name: 'blue').save(failOnError: true),
                snapshot: new DottedSnapshot(name: 'red')).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        run() == expected

        where:
        query                        | expected | run
        'a count of eq'              | 1        | { DottedHolder.createCriteria().count { eq('team.name', 'red') } }
        'a count of ne'              | 0        | { DottedHolder.createCriteria().count { ne('team.name', 'red') } }
        'a count of a detached one'  | 1        | { new DetachedCriteria(DottedHolder).build { eq('team.name', 'red') }.count() }
        'a projection'               | ['h']    | { DottedHolder.createCriteria().list { eq('team.name', 'red'); projections { property('label') } } }
    }

    void 'a name that a subclass maps to a field of the document reaches that field from the root class'() {
        given:
        new DottedChild(label: 'c', snapshot: new DottedSnapshot(name: 'red')).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        DottedRoot.createCriteria().count { eq('team.name', 'red') } == 1
    }

    @Unroll
    void 'the own field of an association is warned about when another property is stored under its name: #query'() {
        expect:
        DottedWarnings.during(run).messages.any { it.contains('[teamKey.name]') }

        where:
        query                                | run
        'a count of ne'                      | { DottedHolder.createCriteria().count { ne('teamKey.name', 'red') } }
        'a sort'                             | { DottedHolder.createCriteria().list { order('teamKey.name') } }
        'deleteAll of a detached criteria'   | { new DetachedCriteria(DottedHolder).build { ne('teamKey.name', 'red') }.deleteAll() }
        'updateAll of a detached criteria'   | { new DetachedCriteria(DottedHolder).build { ne('teamKey.name', 'red') }.updateAll(label: 'x') }
        'a property that a subclass stores'  | { DottedRoot.createCriteria().count { eq('teamKey.name', 'red') } }
    }

    @Unroll
    void 'a single value stored under the name of an association has no property to reach: #query'() {
        expect:
        DottedWarnings.during(run).messages.size() == 1

        where:
        query                   | run
        'a count of eq'         | { DottedScalar.createCriteria().count { eq('team.name', 'red') } }
        'a count of ne'         | { DottedScalar.createCriteria().count { ne('team.name', 'red') } }
        'the own field'         | { DottedScalar.createCriteria().count { eq('teamKey.name', 'red') } }
    }

    @Unroll
    void 'the parts of a reference are reached when the associated entity maps fields of the same names: #query'() {
        given:
        DottedTarget red = new DottedTarget(name: 'red').save(failOnError: true)
        DottedTarget blue = new DottedTarget(name: 'blue').save(failOnError: true)
        new DottedReferrer(name: 'Ann', ref: red).save(failOnError: true)
        new DottedReferrer(name: 'Bob', ref: blue).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        run(red.id) == expected

        where:
        query                  | expected       | run
        'eq on $id'            | ['Ann']        | { id -> DottedReferrer.createCriteria().list { eq('ref.$id', id) }*.name }
        'a detached count'     | 1              | { id -> new DetachedCriteria(DottedReferrer).build { eq('ref.$id', id) }.count() }
        'isNotNull on $ref'    | ['Ann', 'Bob'] | { id -> DottedReferrer.createCriteria().list { isNotNull('ref.$ref'); order('name') }*.name }
        'a sort by $id'        | ['Bob', 'Ann'] | { id -> DottedReferrer.createCriteria().list { order('ref.$id', 'desc') }*.name }
    }

    @Unroll
    void 'an element of a collection stored under the name of another association is reached: #query'() {
        given: 'the association team is stored as teamKey, and the collection teams as team'
        DottedTeam red = new DottedTeam(name: 'red').save(failOnError: true)
        DottedTeam blue = new DottedTeam(name: 'blue').save(failOnError: true)
        new DottedRoster(label: 'East', team: blue, teams: [red, blue]).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        run(red.id) == expected

        where:
        query          | expected | run
        'a count'      | 1        | { id -> DottedRoster.createCriteria().count { eq('team.0', id) } }
        'a projection' | ['East'] | { id -> DottedRoster.createCriteria().list { eq('team.0', id); projections { property('label') } } }
    }

    @Unroll
    void 'a property of an association is warned about beside a collection stored under its name: #property'() {
        expect:
        DottedWarnings.during { DottedRoster.createCriteria().count { eq(property, 'red') } }.messages.size() == 1

        where:
        property << ['team.name', 'teamKey.0', 'teamKey.name']
    }

    @Unroll
    void 'a dotted name is warned about when nothing stored at that key has such a field: #property of #entity.simpleName'() {
        expect:
        DottedWarnings.during { entity.createCriteria().count { eq(property, 'x') } }.messages.any { it.contains("[$property]") }

        where:
        entity              | property
        DottedTicket        | 'price.$currency'
        DottedTicket        | 'refPrice.$currency'
        DottedScalarReferrer | 'ref.$id'
        DottedScalarReferrer | 'ref.$ref'
        DottedMovedReferrer | 'ref.$id'
        DottedShelf         | 'targets.$id'
        DottedBox           | 'pieces.$id'
        DottedBox           | 'pieces.0'
        DottedBox           | 'lid.$id'
    }

    void 'a detached write on a part of a reference that a scalar association does not store writes what it did and warns'() {
        given:
        DottedTarget red = new DottedTarget(name: 'red').save(failOnError: true)
        new DottedScalarReferrer(name: 'Ann', ref: red).save(flush: true, failOnError: true)
        manager.session.clear()

        when:
        DottedWarnings update = DottedWarnings.during {
            new DetachedCriteria(DottedScalarReferrer).build { ne('ref.$id', red.id) }.updateAll(name: 'changed')
        }
        DottedWarnings delete = DottedWarnings.during {
            new DetachedCriteria(DottedScalarReferrer).build { ne('ref.$id', red.id) }.deleteAll()
        }

        then:
        update.messages
        update.result == 1
        delete.result == 1
    }

    void 'the parts of the references in a collection are reached'() {
        given:
        DottedTarget red = new DottedTarget(name: 'red').save(failOnError: true)
        new DottedRefShelf(label: 'East', targets: [red]).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        DottedRefShelf.createCriteria().count { eq('targets.$id', red.id) } == 1
    }

    void 'a reference stored under the name of another association is reached'() {
        given: 'the association ref is stored as refKey, and the reference other as ref'
        DottedTarget red = new DottedTarget(name: 'red').save(failOnError: true)
        DottedTarget blue = new DottedTarget(name: 'blue').save(failOnError: true)
        new DottedSwap(label: 'East', ref: blue, other: red).save(flush: true, failOnError: true)
        manager.session.clear()

        expect:
        DottedSwap.createCriteria().count { eq('ref.$id', red.id) } == 1
    }

    void 'an element of a collection is not warned about under the name of the property, where the legacy engine stores it'() {
        expect: 'no match with the default engine, which stores the renamed field, as on 7.0.x'
        DottedMovedRoster.createCriteria().count { eq('teams.0', 'x') } == 0
    }

    void 'a name that reaches a field of the document does not warn'() {
        given:
        seed()
        DottedTeam red = DottedTeam.findByName('red')

        expect:
        DottedWarnings.during {
            DottedMember.createCriteria().list { eq('address.city', 'Paris') }
            DottedMember.createCriteria().list { eq('ref.$id', red.id) }
            DottedMember.createCriteria().list { eq('teams.0', red.id) }
            DottedMember.createCriteria().list { eq('team', red) }
        }.messages == []
    }

    void 'a dotted name is logged once, without the rest of what the caller passed'() {
        given:
        seed()

        when:
        DottedWarnings run = DottedWarnings.during {
            DottedMember.list(sort: 'team.name.\nFORGED line')
            DottedMember.list(sort: 'team.name')
            DottedMember.createCriteria().list { eq('team.name', 'red') }
            DottedMember.createCriteria().list { eq('team.id', 1L) }
        }

        then:
        run.messages.size() == 2
        run.messages[0].contains('[team.name]')
        run.messages[1].contains('[team.id]')
        !run.messages.any { it.contains('FORGED') }
        run.messages[0].contains('with a null value eq matches every document')
    }

    void 'the association block is still refused'() {
        given:
        seed()

        when:
        DottedMember.createCriteria().list { team { eq('name', 'red') } }

        then:
        thrown(UnsupportedOperationException)
    }
}

@Entity
class DottedMember {

    String name
    DottedTeam team
    DottedTeam ref
    DottedAddress address

    static hasMany = [teams: DottedTeam, refs: DottedTeam]
    static embedded = ['address']
    static mapping = {
        ref reference: true
        refs reference: true
    }
    static constraints = {
        team nullable: true
        ref nullable: true
        address nullable: true
    }
}

@Entity
class DottedTeam {

    String name

    static mapping = {
        name field: '0'
    }
}

class DottedAddress {

    String city
}

@Entity
class DottedFace {

    String name
    DottedNose nose

    static hasOne = [nose: DottedNose]
    static constraints = {
        nose nullable: true
    }
}

@Entity
class DottedNose {

    String name
    DottedFace face

    static belongsTo = [face: DottedFace]
}

@Entity
class DottedOwner {

    String name

    static hasMany = [dogs: DottedDog]
}

@Entity
class DottedDog {

    String name

    static belongsTo = [owner: DottedOwner]
}

@Entity
class DottedHolder {

    String label
    DottedTeam team
    DottedSnapshot snapshot

    static embedded = ['snapshot']
    static mapping = {
        team field: 'teamKey'
        snapshot field: 'team'
    }
}

class DottedSnapshot {

    String name
}

@Entity
class DottedRoot {

    String label
    DottedTeam team

    static mapping = {
        team field: 'teamKey'
    }
    static constraints = {
        team nullable: true
    }
}

@Entity
class DottedChild extends DottedRoot {

    DottedSnapshot snapshot

    static embedded = ['snapshot']
    static mapping = {
        snapshot field: 'team'
    }
}

@Entity
class DottedScalar {

    DottedTeam team
    String title

    static mapping = {
        team field: 'teamKey'
        title field: 'team'
    }
    static constraints = {
        team nullable: true
        title nullable: true
    }
}

@Entity
class DottedTarget {

    String name
    String sourceId
    String referenceCode

    static mapping = {
        sourceId field: '$id'
        referenceCode field: '$ref'
    }
    static constraints = {
        sourceId nullable: true
        referenceCode nullable: true
    }
}

@Entity
class DottedReferrer {

    String name
    DottedTarget ref

    static mapping = {
        ref reference: true
    }
}

@Entity
class DottedRoster {

    String label
    DottedTeam team

    static hasMany = [teams: DottedTeam]
    static mapping = {
        team field: 'teamKey'
        teams field: 'team'
    }
}

@Entity
class DottedPrice {

    String $currency

    static mapping = {
        '$currency' field: 'currency'
    }
}

@Entity
class DottedTicket {

    String name
    DottedPrice price
    DottedPrice refPrice

    static mapping = {
        refPrice reference: true
    }
    static constraints = {
        price nullable: true
        refPrice nullable: true
    }
}

@Entity
class DottedScalarReferrer {

    String name
    DottedTarget ref
}

@Entity
class DottedMovedReferrer {

    String name
    DottedTarget ref

    static mapping = {
        ref reference: true, field: 'refKey'
    }
}

@Entity
class DottedShelf {

    String label

    static hasMany = [targets: DottedTarget]
}

@Entity
class DottedRefShelf {

    String label

    static hasMany = [targets: DottedTarget]
    static mapping = {
        targets reference: true
    }
}

@Entity
class DottedBox {

    String label

    static hasMany = [pieces: DottedPiece]
    static hasOne = [lid: DottedLid]
    static constraints = {
        lid nullable: true
    }
}

@Entity
class DottedPiece {

    String sourceId
    String name

    static belongsTo = [box: DottedBox]
    static mapping = {
        sourceId field: '$id'
        name field: '0'
    }
}

@Entity
class DottedLid {

    String sourceId

    static belongsTo = [box: DottedBox]
    static mapping = {
        sourceId field: '$id'
    }
}

@Entity
class DottedSwap {

    String label
    DottedTarget ref
    DottedTarget other

    static mapping = {
        ref field: 'refKey'
        other field: 'ref', reference: true
    }
}

@Entity
class DottedMovedRoster {

    String label

    static hasMany = [teams: DottedTeam]
    static mapping = {
        teams field: 'crew'
    }
}
