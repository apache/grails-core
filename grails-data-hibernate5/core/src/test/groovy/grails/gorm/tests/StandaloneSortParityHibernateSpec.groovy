/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import grails.gorm.annotation.Entity
import grails.orm.HibernateCriteriaBuilder
import jakarta.persistence.criteria.JoinType
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * A sort that goes through a criteria builder constructed with a class and a session factory returns what the
 * criteria builder of the class returns for the same sort and the same block. Each row runs one query through both
 * builders: the builder of the class is the oracle, and the row's expected column is checked against it by hand.
 * The builder of its own looks up the datastore of the class when a sort needs the mapping. A row with a value in the gap column is a case that it does not do like the builder of the class, pinned to what it does.
 */
class StandaloneSortParityHibernateSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver((Settings.SETTING_DB_CREATE): 'create-drop'),
            SpClub, SpTeam, SpPlayer, SpSquad, SpMember, SpTrophy)

    void setupSpec() {
        SpTeam.withNewTransaction {
            SpClub zulu = new SpClub(name: 'Zulu').save(failOnError: true)
            SpClub alpha = new SpClub(name: 'Alpha').save(failOnError: true)
            SpTeam a = new SpTeam(name: 'A', club: zulu).save(failOnError: true)
            SpTeam b = new SpTeam(name: 'B', club: alpha).save(failOnError: true)
            SpTeam c = new SpTeam(name: 'C').save(failOnError: true)
            new SpPlayer(name: 'p1', team: a).save(failOnError: true)
            new SpPlayer(name: 'p2', team: b).save(failOnError: true)
            new SpPlayer(name: 'p3', team: c).save(failOnError: true, flush: true)
            SpSquad squad = new SpSquad(name: 'S')
            squad.addToRegulars(new SpMember(name: 'r1'))
            squad.addToRegulars(new SpMember(name: 'r2'))
            squad.addToTrophies(new SpTrophy(title: 't1'))
            squad.addToTrophies(new SpTrophy(title: 't2'))
            squad.save(failOnError: true, flush: true)
        }
    }

    private HibernateCriteriaBuilder standalone(Class cls) {
        HibernateCriteriaBuilder builder = new HibernateCriteriaBuilder(cls, datastore.sessionFactory)
        builder.conversionService = datastore.mappingContext.conversionService
        builder
    }

    private static String outcome(Closure query) {
        try {
            def result = query.call()
            result instanceof List ? result.collect { it instanceof String ? it : it.name }.toString() : String.valueOf(result)
        }
        catch (Throwable t) {
            'throws ' + t.getClass().simpleName
        }
    }

    void "a sort through a builder of its own returns what the builder of the class returns: #row"() {
        when:
        String fromClass = cls.withNewSession { outcome { query.call(cls.createCriteria()) } }
        String fromFactory = cls.withNewSession { outcome { query.call(standalone(cls)) } }

        then:
        fromClass == expected
        fromFactory == (gap ?: expected)

        where:
        row                            | cls      | query                                                                                                          || expected          | gap
        'own property'                 | SpTeam   | { b -> b.list(sort: 'name') { } }                                                                              || '[A, B, C]'       | null
        'own property, desc'           | SpTeam   | { b -> b.list(sort: 'name', order: 'desc') { } }                                                               || '[C, B, A]'       | null
        'association property'         | SpTeam   | { b -> b.list(sort: 'club.name') { } }                                                                         || '[B, A]'          | null
        'association property, desc'   | SpTeam   | { b -> b.list(sort: 'club.name', order: 'desc') { } }                                                          || '[A, B]'          | null
        'no case folding'              | SpTeam   | { b -> b.list(sort: 'club.name', ignoreCase: false) { } }                                                      || '[B, A]'          | null
        'explicit left join'           | SpTeam   | { b -> b.list(sort: 'club.name', fetch: [club: JoinType.LEFT]) { } }                                           || '[C, B, A]'       | null
        'explicit left join, desc'     | SpTeam   | { b -> b.list(sort: 'club.name', order: 'desc', fetch: [club: JoinType.LEFT]) { } }                            || '[A, B, C]'       | null
        'block without a condition, explicit left join' | SpTeam | { b -> b.list(sort: 'club.name', fetch: [club: JoinType.LEFT]) { club { } } }                                    || '[C, B, A]'       | '[B, A]'
        'explicit inner join'          | SpTeam   | { b -> b.list(sort: 'club.name', fetch: [club: JoinType.INNER]) { } }                                          || '[B, A]'          | null
        'join fetch mode'              | SpTeam   | { b -> b.list(sort: 'club.name', fetch: [club: 'join']) { } }                                                  || '[B, A]'          | null
        'block joins the association'  | SpTeam   | { b -> b.list(sort: 'club.name') { club { isNotNull('name') } } }                                              || '[B, A]'          | null
        'block, explicit left join'    | SpTeam   | { b -> b.list(sort: 'club.name', fetch: [club: JoinType.LEFT]) { club { isNotNull('name') } } }                || '[B, A]'          | null
        'paged first'                  | SpTeam   | { b -> b.list(sort: 'club.name', max: 1) { } }                                                                 || '[B]'             | null
        'paged second'                 | SpTeam   | { b -> b.list(sort: 'club.name', max: 1, offset: 1) { } }                                                      || '[A]'             | null
        'paged with left join'         | SpTeam   | { b -> b.list(sort: 'club.name', max: 2, fetch: [club: JoinType.LEFT]) { } }                                   || '[C, B]'          | null
        'paged total'                  | SpTeam   | { b -> def r = b.list(sort: 'club.name', max: 10) { }; "${r*.name} ${r.totalCount}".toString() }               || '[B, A] 2'        | null
        'paged total with left join'   | SpTeam   | { b -> def r = b.list(sort: 'club.name', max: 2, fetch: [club: JoinType.LEFT]) { }; "${r*.name} ${r.totalCount}".toString() } || '[C, B] 3' | null
        'two associations'             | SpPlayer | { b -> b.list(sort: 'team.club.name') { } }                                                                    || '[p2, p1]'        | null
        'two associations, left join'  | SpPlayer | { b -> b.list(sort: 'team.club.name', fetch: ['team.club': JoinType.LEFT]) { } }                             || '[p3, p2, p1]'    | null
        'two associations, paged'      | SpPlayer | { b -> b.list(sort: 'team.club.name', max: 1) { } }                                                            || '[p2]'            | null
        'collection'                   | SpTeam   | { b -> b.list(sort: 'players.name') { } }                                                                      || '[A, B, C]'       | null
        'collection, paged'            | SpTeam   | { b -> b.list(sort: 'players.name', max: 2) { } }                                                              || '[A, B]'          | null
        'alias, own property'          | SpPlayer | { b -> b.list(sort: 't.name') { createAlias('team', 't') } }                                                   || '[p1, p2, p3]'    | null
        'alias, then association'      | SpPlayer | { b -> b.list(sort: 't.club.name') { createAlias('team', 't') } }                                              || '[p2, p1]'        | null
    }
    void "a fetched collection of a builder of its own comes back with its elements once: #form"() {
        expect: 'a squad of two regulars and two trophies, read through a sort by another collection and a fetched join'
        SpSquad.withNewSession {
            (ownBuilder ? standalone(SpSquad) : SpSquad.createCriteria())
                    .list(sort: 'trophies.title', fetch: [regulars: 'join']) { }*.regulars*.size().unique() == [2]
        }

        where:
        form                     | ownBuilder
        'the builder of a class' | false
        'a session factory only' | true
    }
}

@Entity class SpClub { String name }
@Entity class SpTeam { String name; SpClub club; static hasMany = [players: SpPlayer]; static constraints = { club nullable: true } }
@Entity class SpPlayer { String name; SpTeam team }

@Entity class SpMember { String name; SpSquad squad }
@Entity class SpTrophy { String title; SpSquad squad }
@Entity class SpSquad { String name; Collection regulars; Collection trophies; static hasMany = [regulars: SpMember, trophies: SpTrophy] }
