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
 * {@code inList} returned no row and {@code ne} and {@code isNull} returned every row, with no error. It fails as the
 * association block does, and a name that does reach a field of the document keeps working.
 */
class DottedAssociationPropertySpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([DottedMember, DottedTeam, DottedFace, DottedNose, DottedCompositeTeam, DottedCompositeMember])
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
    void 'a #criterion on #property is refused by #entry, and does not match nothing or everything'() {
        given:
        seed()

        when:
        Closure criteria = { delegate."$criterion"(property, *arguments) }
        if (entry == 'a criteria builder') {
            DottedMember.createCriteria().list(criteria)
        }
        else {
            new DetachedCriteria(DottedMember).build(criteria).list()
        }

        then:
        UnsupportedOperationException error = thrown()
        error.message.contains(property)

        where:
        [entry, criterion, property, arguments] << [
            ['a criteria builder', 'a detached criteria'],
            [['eq', 'team.name', ['red']], ['ne', 'team.name', ['red']], ['inList', 'team.name', [['red']]],
             ['isNull', 'team.name', []], ['isNotNull', 'team.name', []], ['eq', 'team.id', ['1']], ['ne', 'team.id', ['1']]]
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
    void 'a sort by #sort is refused'() {
        given:
        seed()

        when:
        if (form == 'list') {
            DottedMember.list(sort: sort)
        }
        else {
            DottedMember.createCriteria().list { order(sort) }
        }

        then:
        UnsupportedOperationException error = thrown()
        error.message.contains(sort)

        where:
        form       | sort
        'list'     | 'team.name'
        'criteria' | 'team.name'
    }

    void 'the advice names the association itself when this entity stores it'() {
        given:
        seed()

        when:
        DottedMember.createCriteria().list { eq('team.name', 'red') }

        then:
        UnsupportedOperationException error = thrown()
        error.message.contains("eq('team', value)")
    }

    void 'the advice does not send a hasOne whose key is stored on the other entity to eq on the association'() {
        given:
        DottedFace face = new DottedFace(name: 'f1').save(failOnError: true)
        new DottedNose(name: 'n1', face: face).save(failOnError: true)
        manager.session.flush()
        manager.session.clear()

        when:
        DottedFace.createCriteria().list { eq('nose.name', 'n1') }

        then:
        UnsupportedOperationException error = thrown()
        error.message.contains('nose.name')
        error.message.contains('stored on the associated entity')
        !error.message.contains("eq('nose'")
    }

    void 'a name that is not checked behaves as it does on 7.0.x'() {
        given:
        seed()

        expect: 'a projection and a get pass a dotted sort on, as the notes say'
        DottedMember.createCriteria().list { projections { property('name') }; order('team.name') } != null
        DottedMember.createCriteria().get { eq('name', 'Ann'); order('team.name') }.name == 'Ann'
    }

    void 'an association to an entity with a composite id keeps a name that reaches a field of the document'() {
        given:
        DottedCompositeTeam team = new DottedCompositeTeam(code: 'a', region: 'eu', name: 'red').save(failOnError: true)
        new DottedCompositeMember(name: 'Ann', ref: team).save(failOnError: true)
        manager.session.flush()
        manager.session.clear()

        expect:
        DottedCompositeMember.createCriteria().list { eq('name', 'Ann') }*.name == ['Ann']
        DottedCompositeMember.createCriteria().list { eq('ref.$ref', DottedCompositeTeam.collection.namespace.collectionName) }*.name == ['Ann']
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

    static hasMany = [teams: DottedTeam]
    static embedded = ['address']
    static mapping = {
        ref reference: true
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
class DottedCompositeTeam implements Serializable {

    String code
    String region
    String name

    static mapping = {
        id composite: ['code', 'region']
    }
}

@Entity
class DottedCompositeMember {

    String name
    DottedCompositeTeam ref

    static mapping = {
        ref reference: true
    }
    static constraints = {
        ref nullable: true
    }
}
