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

import org.hibernate.FetchMode
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.orm.HibernateCriteriaBuilder
import org.grails.orm.hibernate.HibernateDatastore

/**
 * With {@code grails.gorm.leftJoinAssociationInOr}, a block on a collection in an {@code or} keeps the instances that
 * have no element. A collection that the query fetches next to it holds all of its elements, also on a page, and a
 * collection that the mapping orders keeps the inner join, so a count over it does not carry an order that is not valid
 * there.
 */
@Issue('https://github.com/apache/grails-core/issues/16924')
class CriteriaOrCollectionJoinSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    @Shared
    List<Class> collectionTypes = [OcSquad, OcBag, OcList]

    private void start(boolean setting) {
        datastore = new HibernateDatastore(['dataSource.dbCreate': 'create-drop', 'grails.gorm.leftJoinAssociationInOr': setting],
                OcSquad, OcBag, OcList, OcMember, OcSorted, OcSortedMember)
        OcSquad.withTransaction {
            collectionTypes.each { Class type ->
                def first = type.newInstance(name: 'First')
                2.times { first.addToPlayers(new OcMember(name: 'p' + it, kind: 'Regular')) }
                2.times { first.addToReserves(new OcMember(name: 'r' + it, kind: 'Reserve')) }
                first.save(failOnError: true)
                def bench = type.newInstance(name: 'Bench')
                2.times { bench.addToReserves(new OcMember(name: 'b' + it, kind: 'Reserve')) }
                bench.save(failOnError: true)
                def solo = type.newInstance(name: 'Solo')
                solo.addToPlayers(new OcMember(name: 'x', kind: 'Regular'))
                solo.save(failOnError: true)
            }
            OcSorted sorted = new OcSorted(name: 'First')
            sorted.addToPlayers(new OcSortedMember(name: 'p1', kind: 'Regular'))
            sorted.save(failOnError: true)
            new OcSorted(name: 'Bench').save(failOnError: true, flush: true)
        }
    }

    private static Map<String, List<String>> reservesOf(List squads) {
        squads.collectEntries { [(it.name): it.reserves*.name.unique().sort()] }
    }

    private static final Map<String, Closure<List>> SQUADS = [
        'criteria'       : { Class type -> type.createCriteria().list { or { players { eq('kind', 'Regular') }; eq('name', 'Bench') }; fetchMode('reserves', FetchMode.JOIN) } },
        'criteria paged' : { Class type -> type.createCriteria().list(max: 5) { or { players { eq('kind', 'Regular') }; eq('name', 'Bench') }; fetchMode('reserves', FetchMode.JOIN) } },
        'detached'       : { Class type -> new DetachedCriteria(type).build { or { players { eq('kind', 'Regular') }; eq('name', 'Bench') } }.join('reserves').list() },
        'detached paged' : { Class type -> new DetachedCriteria(type).build { or { players { eq('kind', 'Regular') }; eq('name', 'Bench') } }.join('reserves').list(max: 5) },
    ]

    @Unroll
    void 'a collection fetched next to the block of an or holds all of its elements: #type.simpleName, #form'() {
        given:
        start(true)

        expect:
        OcSquad.withNewSession { reservesOf(SQUADS[form].call(type)) } == [First: ['r0', 'r1'], Bench: ['b0', 'b1'], Solo: []]

        where:
        [type, form] << [[OcSquad, OcBag, OcList], SQUADS.keySet().toList()].combinations()
    }

    @Unroll
    void 'without the setting the block of an or leaves out the instance without elements, as before: #type.simpleName, #form'() {
        given:
        start(false)

        expect:
        OcSquad.withNewSession { reservesOf(SQUADS[form].call(type)) } == [First: ['r0', 'r1'], Solo: []]

        where:
        [type, form] << [[OcSquad, OcBag, OcList], SQUADS.keySet().toList()].combinations()
    }

    @Unroll
    void 'a count over a collection that the mapping orders succeeds and counts what the list finds: #form'() {
        given:
        start(true)

        expect:
        OcSorted.withNewSession {
            Closure criteria = { or { players { eq('kind', 'Regular') }; eq('name', 'Bench') } }
            switch (form) {
                case 'criteria count': return OcSorted.createCriteria().count(criteria)
                case 'criteria paged total': return OcSorted.createCriteria().list(max: 1, criteria).totalCount
                case 'detached count': return new DetachedCriteria(OcSorted).build(criteria).count()
                default: return new DetachedCriteria(OcSorted).build(criteria).list(max: 1).totalCount
            }
        } == 1

        and: 'the list of the same query finds the instance the count counts'
        OcSorted.withNewSession { OcSorted.createCriteria().list { or { players { eq('kind', 'Regular') }; eq('name', 'Bench') } }*.name } == ['First']

        where:
        form << ['criteria count', 'criteria paged total', 'detached count', 'detached paged total']
    }

    @Unroll
    void 'a criteria builder made from a session factory alone takes an association block, with the setting #setting'() {
        given:
        start(setting)

        expect:
        OcSquad.withNewSession {
            new HibernateCriteriaBuilder(OcSquad, datastore.sessionFactory).list {
                or { players { eq('kind', 'Regular') }; eq('name', 'Bench') }
            }*.name.unique().sort()
        } == ['First', 'Solo']

        where:
        setting << [true, false]
    }

    void 'a collection that the mapping does not order still keeps the instance without elements'() {
        given:
        start(true)

        expect:
        OcSquad.withNewSession {
            OcSquad.createCriteria().list { or { players { eq('kind', 'Regular') }; eq('name', 'Bench') } }*.name.unique().sort()
        } == ['Bench', 'First', 'Solo']
    }
}

@Entity
class OcSquad {

    String name

    static hasMany = [players: OcMember, reserves: OcMember]
    static mapping = {
        players joinTable: [name: 'oc_squad_players', key: 'squad_id', column: 'member_id']
        reserves joinTable: [name: 'oc_squad_reserves', key: 'squad_id', column: 'member_id']
    }
}

@Entity
class OcBag {

    String name
    Collection players
    Collection reserves

    static hasMany = [players: OcMember, reserves: OcMember]
    static mapping = {
        players joinTable: [name: 'oc_bag_players', key: 'bag_id', column: 'member_id']
        reserves joinTable: [name: 'oc_bag_reserves', key: 'bag_id', column: 'member_id']
    }
}

@Entity
class OcList {

    String name
    List players
    List reserves

    static hasMany = [players: OcMember, reserves: OcMember]
    static mapping = {
        players joinTable: [name: 'oc_list_players', key: 'list_id', column: 'member_id']
        reserves joinTable: [name: 'oc_list_reserves', key: 'list_id', column: 'member_id']
    }
}

@Entity
class OcMember {

    String name
    String kind
}

@Entity
class OcSorted {

    String name

    static hasMany = [players: OcSortedMember]
    static mapping = {
        players sort: 'kind', order: 'asc'
    }
}

@Entity
class OcSortedMember {

    String name
    String kind

    static belongsTo = [squad: OcSorted]
    static constraints = {
        squad nullable: true
    }
}
