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

import jakarta.persistence.criteria.JoinType
import java.util.regex.Pattern

/**
 * The calls of a review of the requested join types, each with what it returns in one row: an update, a delete and a
 * count whose subquery requests a join of a to-many property that is mapped to a column of its owner, for an entity
 * with a composite identifier and with a generated one; a static {@code list} that is given an {@code order} and no
 * {@code sort}, for a class with and without a sort in its mapping; and the count and the total of a criteria query
 * that joins a collection, has criteria on it and orders by an association of its elements.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the specification runs on the Hibernate 5 TCK manager, given the identity generator that the Hibernate 7
 *     TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinOrderAndSubquerySpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
        manager.registerDomainClasses(RequestedJoinOrderAndSubqueryTrophy, RequestedJoinOrderAndSubqueryItem, RequestedJoinOrderAndSubqueryOrder, RequestedJoinOrderAndSubqueryPlain, RequestedJoinOrderAndSubqueryTeam, RequestedJoinOrderAndSubquerySorted, RequestedJoinOrderAndSubqueryTeamMember, RequestedJoinOrderAndSubquerySortedMember, RequestedJoinOrderAndSubqueryClub, RequestedJoinOrderAndSubquerySquad, RequestedJoinOrderAndSubqueryMember, RequestedJoinOrderAndSubqueryBadge, RequestedJoinOrderAndSubqueryContract)
    }

    void setup() {
        new RequestedJoinOrderAndSubqueryItem(name: 'A', tags: ['one', 'two'] as Set).save(failOnError: true)
        new RequestedJoinOrderAndSubqueryItem(name: 'B', tags: [] as Set).save(failOnError: true)
        ['A', 'B', 'C'].each { String code ->
            new RequestedJoinOrderAndSubqueryOrder(code: code, region: 'EU', label: 'original').save(failOnError: true)
            new RequestedJoinOrderAndSubqueryPlain(code: code, label: 'original').save(failOnError: true)
        }
        RequestedJoinOrderAndSubqueryClub club = new RequestedJoinOrderAndSubqueryClub(name: 'club').save(failOnError: true)
        ['b', 'a', 'c'].each { String name ->
            new RequestedJoinOrderAndSubqueryTeam(name: name, kind: 'x', club: club).addToMembers(name: "${name}1").save(failOnError: true)
            new RequestedJoinOrderAndSubquerySorted(name: name, kind: 'x', club: club).addToMembers(name: "${name}1").save(failOnError: true)
        }
        RequestedJoinOrderAndSubqueryContract k1 = new RequestedJoinOrderAndSubqueryContract(name: 'k1').save(failOnError: true)
        RequestedJoinOrderAndSubqueryContract k2 = new RequestedJoinOrderAndSubqueryContract(name: 'k2').save(failOnError: true)
        RequestedJoinOrderAndSubqueryContract k3 = new RequestedJoinOrderAndSubqueryContract(name: 'k3').save(failOnError: true)
        List<RequestedJoinOrderAndSubqueryBadge> badges = ['a', 'b', 'c', 'd'].collect { new RequestedJoinOrderAndSubqueryBadge(name: it).save(failOnError: true) }
        new RequestedJoinOrderAndSubquerySquad(name: 'A').addToMembers(name: 'a1', contract: k1, badge: badges[0]).addToMembers(name: 'a2', contract: k2, badge: badges[1])
                .addToMembers(name: 'a3', badge: badges[2]).addToTrophies(name: 't1').addToTrophies(name: 't2').save(failOnError: true)
        new RequestedJoinOrderAndSubquerySquad(name: 'B').addToMembers(name: 'b1', contract: k3, badge: badges[3]).addToTrophies(name: 't3').save(failOnError: true)
        new RequestedJoinOrderAndSubquerySquad(name: 'C').save(failOnError: true, flush: true)
        manager.session.clear()
    }

    /** The names of the squads of a page, and its total. */
    static String page(Object result) {
        result*.name.join(' ') + " T=${result.totalCount}"
    }

    /** The labels of the instances by their code, as the database has them. */
    static String labels(Class type) {
        type.withSession { it.clear() }
        type.list().collect { "${it.code}:${it.label}".toString() }.sort().join(' ')
    }

    private String attempt(Closure body) {
        String result
        try {
            result = String.valueOf(body.call())
        }
        catch (Throwable e) {
            Throwable root = e
            while (root.cause != null && root.cause != root) {
                root = root.cause
            }
            result = "ERR:${e.class.simpleName}/${root.class.simpleName}"
        }
        manager.session.clear()
        result
    }

    void 'an update, a delete and a count with a subquery that requests a join of a to-many property mapped to a column leave the join alone: #description'() {
        expect:
        attempt(query) == expected

        where:
        description | query || expected
        'updateAll of an entity with a composite identifier, subquery with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 A:changed B:changed C:original; Hibernate 5 message: not an association: tags
        'deleteAll of an entity with a composite identifier, subquery with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 C:original; Hibernate 5 message: not an association: tags
        'count of an entity with a composite identifier, subquery with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')) }.count() } || 'ERR:QueryException/QueryException' // Hibernate 7: 2; Hibernate 5 message: not an association: tags
        'updateAll of an entity with a composite identifier, subquery with right join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.RIGHT).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 A:changed B:changed C:original; Hibernate 5 message: not an association: tags
        'deleteAll of an entity with a composite identifier, subquery with right join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.RIGHT).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 C:original; Hibernate 5 message: not an association: tags
        'count of an entity with a composite identifier, subquery with right join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.RIGHT).distinct('name')) }.count() } || 'ERR:QueryException/QueryException' // Hibernate 7: 2; Hibernate 5 message: not an association: tags
        'updateAll of an entity with a composite identifier, subquery with left join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.LEFT).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || '2 A:changed B:changed C:original'
        'deleteAll of an entity with a composite identifier, subquery with left join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.LEFT).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || '2 C:original'
        'count of an entity with a composite identifier, subquery with left join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.LEFT).distinct('name')) }.count() } || '2'
        'updateAll of an entity with a composite identifier, subquery with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || '2 A:changed B:changed C:original'
        'deleteAll of an entity with a composite identifier, subquery with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || '2 C:original'
        'count of an entity with a composite identifier, subquery with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')) }.count() } || '2'
        'updateAll of an entity with a composite identifier, subquery inside or with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { or { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')); eq('code', 'C') } }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 3 A:changed B:changed C:changed; Hibernate 5 message: not an association: tags
        'updateAll of an entity with a composite identifier, subquery inside or with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryOrder).build { or { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')); eq('code', 'C') } }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryOrder) } || '3 A:changed B:changed C:changed'
        'updateAll of an entity with a generated identifier, subquery with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 A:changed B:changed C:original; Hibernate 5 message: not an association: tags
        'deleteAll of an entity with a generated identifier, subquery with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 C:original; Hibernate 5 message: not an association: tags
        'count of an entity with a generated identifier, subquery with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')) }.count() } || 'ERR:QueryException/QueryException' // Hibernate 7: 2; Hibernate 5 message: not an association: tags
        'updateAll of an entity with a generated identifier, subquery with right join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.RIGHT).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 A:changed B:changed C:original; Hibernate 5 message: not an association: tags
        'deleteAll of an entity with a generated identifier, subquery with right join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.RIGHT).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 2 C:original; Hibernate 5 message: not an association: tags
        'count of an entity with a generated identifier, subquery with right join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.RIGHT).distinct('name')) }.count() } || 'ERR:QueryException/QueryException' // Hibernate 7: 2; Hibernate 5 message: not an association: tags
        'updateAll of an entity with a generated identifier, subquery with left join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.LEFT).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || '2 A:changed B:changed C:original'
        'deleteAll of an entity with a generated identifier, subquery with left join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.LEFT).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || '2 C:original'
        'count of an entity with a generated identifier, subquery with left join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.LEFT).distinct('name')) }.count() } || '2'
        'updateAll of an entity with a generated identifier, subquery with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')) }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || '2 A:changed B:changed C:original'
        'deleteAll of an entity with a generated identifier, subquery with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')) }.deleteAll() + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || '2 C:original'
        'count of an entity with a generated identifier, subquery with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')) }.count() } || '2'
        'updateAll of an entity with a generated identifier, subquery inside or with inner join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { or { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).join('tags', JoinType.INNER).distinct('name')); eq('code', 'C') } }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || 'ERR:HibernateQueryException/QueryException' // Hibernate 7: 3 A:changed B:changed C:changed; Hibernate 5 message: not an association: tags
        'updateAll of an entity with a generated identifier, subquery inside or with no join of the serialized tags' | { -> new DetachedCriteria(RequestedJoinOrderAndSubqueryPlain).build { or { inList('code', new DetachedCriteria(RequestedJoinOrderAndSubqueryItem).distinct('name')); eq('code', 'C') } }.updateAll(label: 'changed') + ' ' + RequestedJoinOrderAndSubquerySpec.labels(RequestedJoinOrderAndSubqueryPlain) } || '3 A:changed B:changed C:changed'
    }

    void 'a static list with an order and no sort lists in the order of its HQL, with and without a join type: #description'() {
        expect:
        attempt(query) == expected

        where:
        description | query || expected
        'static list of a class with no sort in the mapping, order desc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order desc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order asc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'asc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order asc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'asc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order DESC and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'DESC', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order DESC and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'DESC', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order sideways and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'sideways', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with no sort in the mapping, order sideways and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'sideways', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with no sort in the mapping, no order and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list of a class with no sort in the mapping, order desc and sort name, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(sort: 'name', order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'c b a'
        'static list of a class with no sort in the mapping, order desc and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order desc and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order asc and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'asc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order asc and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'asc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order DESC and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'DESC', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order DESC and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'DESC', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order sideways and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'sideways', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with no sort in the mapping, order sideways and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'sideways', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with no sort in the mapping, no order and no sort, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(fetch: [club: JoinType.INNER])*.name.join(' ') } || 'b a c'
        'static list of a class with no sort in the mapping, order desc and sort name, club INNER' | { -> RequestedJoinOrderAndSubqueryTeam.list(sort: 'name', order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'c b a'
        'static list of a class with no sort in the mapping, order desc and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order desc and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order asc and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'asc', fetch: [club: 'join'])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order asc and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'asc', fetch: [club: 'join'])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order DESC and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'DESC', fetch: [club: 'join'])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order DESC and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'DESC', fetch: [club: 'join'])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order sideways and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'sideways', fetch: [club: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with no sort in the mapping, order sideways and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'sideways', fetch: [club: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with no sort in the mapping, no order and no sort, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(fetch: [club: 'join'])*.name.join(' ') } || 'b a c'
        'static list of a class with no sort in the mapping, order desc and sort name, club join' | { -> RequestedJoinOrderAndSubqueryTeam.list(sort: 'name', order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || 'c b a'
        'static list of a class with no sort in the mapping, order desc and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order desc and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order asc and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'asc', fetch: [members: 'join'])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order asc and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'asc', fetch: [members: 'join'])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order DESC and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'DESC', fetch: [members: 'join'])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order DESC and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'DESC', fetch: [members: 'join'])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order sideways and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'sideways', fetch: [members: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with no sort in the mapping, order sideways and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'sideways', fetch: [members: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with no sort in the mapping, no order and no sort, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(fetch: [members: 'join'])*.name.join(' ') } || 'b a c'
        'static list of a class with no sort in the mapping, order desc and sort name, bag join' | { -> RequestedJoinOrderAndSubqueryTeam.list(sort: 'name', order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || 'c b a'
        'static list of a class with no sort in the mapping, order desc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order desc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order asc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'asc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order asc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'asc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order DESC and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'DESC', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order DESC and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'DESC', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order sideways and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'sideways', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with no sort in the mapping, order sideways and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'sideways', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with no sort in the mapping, no order and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'b a c'
        'static list of a class with no sort in the mapping, order desc and sort name, bag LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.list(sort: 'name', order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'c b a'
        'static list of a class with no sort in the mapping, order desc and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'desc')*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order desc and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'desc')*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order asc and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'asc')*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order asc and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'asc')*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order DESC and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'DESC')*.name.join(' ') } || 'b a c'
        'static list max 1 of a class with no sort in the mapping, order DESC and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'DESC')*.name.join(' ') } || 'b'
        'static list of a class with no sort in the mapping, order sideways and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(order: 'sideways')*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with no sort in the mapping, order sideways and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(max: 1, order: 'sideways')*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with no sort in the mapping, no order and no sort, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list()*.name.join(' ') } || 'b a c'
        'static list of a class with no sort in the mapping, order desc and sort name, no fetch' | { -> RequestedJoinOrderAndSubqueryTeam.list(sort: 'name', order: 'desc')*.name.join(' ') } || 'c b a'
        'criteria list of a class with no sort in the mapping, order desc and no sort' | { -> RequestedJoinOrderAndSubqueryTeam.createCriteria().list(order: 'desc') { }*.name.join(' ') } || 'b a c'
        'finder of a class with no sort in the mapping, order desc and no sort' | { -> RequestedJoinOrderAndSubqueryTeam.findAllByNameLike('%', [order: 'desc'])*.name.join(' ') } || 'c a b'
        'findAllWhere of a class with no sort in the mapping, order desc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubqueryTeam.findAllWhere([kind: 'x'], [order: 'desc', fetch: [club: JoinType.LEFT]])*.name.join(' ') } || 'b a c'
        'findAllWhere of a class with no sort in the mapping, order desc and no sort' | { -> RequestedJoinOrderAndSubqueryTeam.findAllWhere([kind: 'x'], [order: 'desc'])*.name.join(' ') } || 'b a c'
        'static list of a class with a sort in the mapping, order desc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order desc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order asc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'asc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order asc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'asc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order DESC and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'DESC', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order DESC and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'DESC', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order sideways and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'sideways', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with a sort in the mapping, order sideways and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'sideways', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with a sort in the mapping, no order and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list of a class with a sort in the mapping, order desc and sort name, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(sort: 'name', order: 'desc', fetch: [club: JoinType.LEFT])*.name.join(' ') } || 'c b a'
        'static list of a class with a sort in the mapping, order desc and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order desc and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order asc and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'asc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order asc and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'asc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order DESC and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'DESC', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order DESC and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'DESC', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order sideways and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'sideways', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with a sort in the mapping, order sideways and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'sideways', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with a sort in the mapping, no order and no sort, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(fetch: [club: JoinType.INNER])*.name.join(' ') } || 'a b c'
        'static list of a class with a sort in the mapping, order desc and sort name, club INNER' | { -> RequestedJoinOrderAndSubquerySorted.list(sort: 'name', order: 'desc', fetch: [club: JoinType.INNER])*.name.join(' ') } || 'c b a'
        'static list of a class with a sort in the mapping, order desc and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order desc and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order asc and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'asc', fetch: [club: 'join'])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order asc and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'asc', fetch: [club: 'join'])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order DESC and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'DESC', fetch: [club: 'join'])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order DESC and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'DESC', fetch: [club: 'join'])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order sideways and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'sideways', fetch: [club: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with a sort in the mapping, order sideways and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'sideways', fetch: [club: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with a sort in the mapping, no order and no sort, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(fetch: [club: 'join'])*.name.join(' ') } || 'a b c'
        'static list of a class with a sort in the mapping, order desc and sort name, club join' | { -> RequestedJoinOrderAndSubquerySorted.list(sort: 'name', order: 'desc', fetch: [club: 'join'])*.name.join(' ') } || 'c b a'
        'static list of a class with a sort in the mapping, order desc and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order desc and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order asc and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'asc', fetch: [members: 'join'])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order asc and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'asc', fetch: [members: 'join'])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order DESC and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'DESC', fetch: [members: 'join'])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order DESC and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'DESC', fetch: [members: 'join'])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order sideways and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'sideways', fetch: [members: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with a sort in the mapping, order sideways and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'sideways', fetch: [members: 'join'])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with a sort in the mapping, no order and no sort, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(fetch: [members: 'join'])*.name.join(' ') } || 'a b c'
        'static list of a class with a sort in the mapping, order desc and sort name, bag join' | { -> RequestedJoinOrderAndSubquerySorted.list(sort: 'name', order: 'desc', fetch: [members: 'join'])*.name.join(' ') } || 'c b a'
        'static list of a class with a sort in the mapping, order desc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order desc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order asc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'asc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order asc and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'asc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order DESC and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'DESC', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order DESC and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'DESC', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order sideways and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'sideways', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with a sort in the mapping, order sideways and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'sideways', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with a sort in the mapping, no order and no sort, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'a b c'
        'static list of a class with a sort in the mapping, order desc and sort name, bag LEFT' | { -> RequestedJoinOrderAndSubquerySorted.list(sort: 'name', order: 'desc', fetch: [members: JoinType.LEFT])*.name.join(' ') } || 'c b a'
        'static list of a class with a sort in the mapping, order desc and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'desc')*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order desc and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'desc')*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order asc and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'asc')*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order asc and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'asc')*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order DESC and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'DESC')*.name.join(' ') } || 'a b c'
        'static list max 1 of a class with a sort in the mapping, order DESC and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'DESC')*.name.join(' ') } || 'a'
        'static list of a class with a sort in the mapping, order sideways and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(order: 'sideways')*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list max 1 of a class with a sort in the mapping, order sideways and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(max: 1, order: 'sideways')*.name.join(' ') } || 'ERR:IllegalArgumentException/IllegalArgumentException'
        'static list of a class with a sort in the mapping, no order and no sort, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list()*.name.join(' ') } || 'a b c'
        'static list of a class with a sort in the mapping, order desc and sort name, no fetch' | { -> RequestedJoinOrderAndSubquerySorted.list(sort: 'name', order: 'desc')*.name.join(' ') } || 'c b a'
        'criteria list of a class with a sort in the mapping, order desc and no sort' | { -> RequestedJoinOrderAndSubquerySorted.createCriteria().list(order: 'desc') { }*.name.join(' ') } || 'a b c' // Hibernate 7: b a c
        'finder of a class with a sort in the mapping, order desc and no sort' | { -> RequestedJoinOrderAndSubquerySorted.findAllByNameLike('%', [order: 'desc'])*.name.join(' ') } || 'c a b'
        'findAllWhere of a class with a sort in the mapping, order desc and no sort, club LEFT' | { -> RequestedJoinOrderAndSubquerySorted.findAllWhere([kind: 'x'], [order: 'desc', fetch: [club: JoinType.LEFT]])*.name.join(' ') } || 'a b c' // Hibernate 7: b a c
        'findAllWhere of a class with a sort in the mapping, order desc and no sort' | { -> RequestedJoinOrderAndSubquerySorted.findAllWhere([kind: 'x'], [order: 'desc'])*.name.join(' ') } || 'a b c' // Hibernate 7: b a c
    }

    void 'the pages of a criteria list that joins or fetches the members and orders by their contract name what its total counts: #description'() {
        expect:
        expected instanceof Pattern ? attempt(query) ==~ expected : attempt(query) == expected

        where:
        description | query || expected
        'criteria page max 1 offset 0 with left join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 1 with left join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 2 with left join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 3 with left join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 0 with join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members'); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 1 with join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members'); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 2 with join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members'); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 3 with join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members'); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 0 with left join of members.badge, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members.badge', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 1 with left join of members.badge, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members.badge', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 2 with left join of members.badge, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members.badge', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 3 with left join of members.badge, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members.badge', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 0 with the fetch argument members LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 1 with the fetch argument members LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 2 with the fetch argument members LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 3 with the fetch argument members LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 0 with the fetch argument members join, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: 'join']) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 1 with the fetch argument members join, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: 'join']) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 2 with the fetch argument members join, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: 'join']) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 3 with the fetch argument members join, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: 'join']) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 0 with the fetch argument members.badge LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 1 with the fetch argument members.badge LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 2 with the fetch argument members.badge LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 3 with the fetch argument members.badge LEFT, like members.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('members.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=4; Hibernate 5 message: could not resolve property: members.name
        'criteria page max 1 offset 0 with left join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 1 with left join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 2 with left join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 3 with left join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'B T=4'
        'criteria page max 1 offset 0 with join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members'); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 1 with join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members'); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 2 with join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members'); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 3 with join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members'); members { like('name', '%') }; order('members.contract.name') }) } || 'B T=4'
        'criteria page max 1 offset 0 with left join of members.badge, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members.badge', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 1 with left join of members.badge, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members.badge', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 2 with left join of members.badge, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members.badge', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'A T=4'
        'criteria page max 1 offset 3 with left join of members.badge, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members.badge', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }) } || 'B T=4'
        'criteria page max 1 offset 0 with the fetch argument members LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 1 with the fetch argument members LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 2 with the fetch argument members LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 3 with the fetch argument members LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { members { like('name', '%') } }) } || 'B T=4'
        'criteria page max 1 offset 0 with the fetch argument members join, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: 'join']) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 1 with the fetch argument members join, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: 'join']) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 2 with the fetch argument members join, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: 'join']) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 3 with the fetch argument members join, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: 'join']) { members { like('name', '%') } }) } || 'B T=4'
        'criteria page max 1 offset 0 with the fetch argument members.badge LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 1 with the fetch argument members.badge LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 2 with the fetch argument members.badge LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { members { like('name', '%') } }) } || 'A T=4'
        'criteria page max 1 offset 3 with the fetch argument members.badge LEFT, members block, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { members { like('name', '%') } }) } || 'B T=4'
        'criteria page max 1 offset 0 with left join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 1 with left join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 2 with left join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 3 with left join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 0 with join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members'); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 1 with join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members'); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 2 with join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members'); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 3 with join of members, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members'); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 0 with left join of members.badge, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members.badge', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 1 with left join of members.badge, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members.badge', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 2 with left join of members.badge, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members.badge', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 3 with left join of members.badge, like trophies.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members.badge', JoinType.LEFT); like('trophies.name', '%'); order('members.contract.name') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 0 with the fetch argument members LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 1 with the fetch argument members LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 2 with the fetch argument members LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 3 with the fetch argument members LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 0 with the fetch argument members join, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: 'join']) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 1 with the fetch argument members join, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: 'join']) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 2 with the fetch argument members join, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: 'join']) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 3 with the fetch argument members join, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: 'join']) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 0 with the fetch argument members.badge LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: A T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 1 with the fetch argument members.badge LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7: B T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 2 with the fetch argument members.badge LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        'criteria page max 1 offset 3 with the fetch argument members.badge LEFT, like trophies.name, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) { like('trophies.name', '%') }) } || 'ERR:QueryException/QueryException' // Hibernate 7:  T=2; Hibernate 5 message: could not resolve property: trophies.name
        // the rows of a3 of A and of C have no contract name and tie for the first two places, which a query can give in either order
        'criteria page max 1 offset 0 with left join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members', JoinType.LEFT); order('members.contract.name') }) } || ~/[AC] T=5/ // Hibernate 7: A T=3
        'criteria page max 1 offset 1 with left join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members', JoinType.LEFT); order('members.contract.name') }) } || ~/[AC] T=5/ // Hibernate 7: C T=3
        'criteria page max 1 offset 2 with left join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members', JoinType.LEFT); order('members.contract.name') }) } || 'A T=5' // Hibernate 7: B T=3
        'criteria page max 1 offset 3 with left join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members', JoinType.LEFT); order('members.contract.name') }) } || 'A T=5' // Hibernate 7:  T=3
        'criteria page max 1 offset 0 with join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members'); order('members.contract.name') }) } || ~/[AC] T=5/ // Hibernate 7: A T=3
        'criteria page max 1 offset 1 with join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members'); order('members.contract.name') }) } || ~/[AC] T=5/ // Hibernate 7: C T=3
        'criteria page max 1 offset 2 with join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members'); order('members.contract.name') }) } || 'A T=5' // Hibernate 7: B T=3
        'criteria page max 1 offset 3 with join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members'); order('members.contract.name') }) } || 'A T=5' // Hibernate 7:  T=3
        'criteria page max 1 offset 0 with left join of members.badge, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0) { join('members.badge', JoinType.LEFT); order('members.contract.name') }) } || ~/[AC] T=5/ // Hibernate 7: A T=3
        'criteria page max 1 offset 1 with left join of members.badge, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1) { join('members.badge', JoinType.LEFT); order('members.contract.name') }) } || ~/[AC] T=5/ // Hibernate 7: C T=3
        'criteria page max 1 offset 2 with left join of members.badge, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2) { join('members.badge', JoinType.LEFT); order('members.contract.name') }) } || 'A T=5' // Hibernate 7: B T=3
        'criteria page max 1 offset 3 with left join of members.badge, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3) { join('members.badge', JoinType.LEFT); order('members.contract.name') }) } || 'A T=5' // Hibernate 7:  T=3
        'criteria page max 1 offset 0 with the fetch argument members LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) {  }) } || ~/[AC] T=5/ // Hibernate 7: A T=3
        'criteria page max 1 offset 1 with the fetch argument members LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) {  }) } || ~/[AC] T=5/ // Hibernate 7: C T=3
        'criteria page max 1 offset 2 with the fetch argument members LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) {  }) } || 'A T=5' // Hibernate 7: B T=3
        'criteria page max 1 offset 3 with the fetch argument members LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: JoinType.LEFT]) {  }) } || 'A T=5' // Hibernate 7:  T=3
        'criteria page max 1 offset 0 with the fetch argument members join, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: [members: 'join']) {  }) } || ~/[AC] T=5/ // Hibernate 7: A T=3
        'criteria page max 1 offset 1 with the fetch argument members join, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: [members: 'join']) {  }) } || ~/[AC] T=5/ // Hibernate 7: C T=3
        'criteria page max 1 offset 2 with the fetch argument members join, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: [members: 'join']) {  }) } || 'A T=5' // Hibernate 7: B T=3
        'criteria page max 1 offset 3 with the fetch argument members join, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: [members: 'join']) {  }) } || 'A T=5' // Hibernate 7:  T=3
        'criteria page max 1 offset 0 with the fetch argument members.badge LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 0, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) {  }) } || ~/[AC] T=5/ // Hibernate 7: A T=3
        'criteria page max 1 offset 1 with the fetch argument members.badge LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 1, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) {  }) } || ~/[AC] T=5/ // Hibernate 7: C T=3
        'criteria page max 1 offset 2 with the fetch argument members.badge LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 2, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) {  }) } || 'A T=5' // Hibernate 7: B T=3
        'criteria page max 1 offset 3 with the fetch argument members.badge LEFT, no criteria, sorted by members.contract.name' | { -> RequestedJoinOrderAndSubquerySpec.page(RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 1, offset: 3, sort: 'members.contract.name', fetch: ['members.badge': JoinType.LEFT]) {  }) } || 'A T=5' // Hibernate 7:  T=3
    }

    void 'the count and the total of a criteria query that joins the members, has criteria on them and orders by their contract: #description'() {
        expect:
        attempt(query) == expected

        where:
        description | query || expected
        'criteria count with left join of members.badge, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members.badge', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with left join of members.badge, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members.badge', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with left join of members.badge, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members.badge', JoinType.LEFT); like('members.name', '%') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with left join of members.badge, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members.badge', JoinType.LEFT); like('members.name', '%') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with left join of members.badge, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members.badge', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 4; Hibernate 5 message: Column "CONTRACT_A3_.NAME" must be in the GROUP BY list
        'criteria page total with left join of members.badge, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members.badge', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }.totalCount } || '4'
        'criteria count with left join of members.badge, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members.badge', JoinType.LEFT); members { like('name', '%') } } } || '4'
        'criteria page total with left join of members.badge, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members.badge', JoinType.LEFT); members { like('name', '%') } }.totalCount } || '4'
        'criteria count with left join of members.badge, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members.badge', JoinType.LEFT); order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 3; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with left join of members.badge, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members.badge', JoinType.LEFT); order('members.contract.name') }.totalCount } || '5' // Hibernate 7: 3
        'criteria count with left join of members.badge, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members.badge', JoinType.LEFT) } } || '3'
        'criteria page total with left join of members.badge, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members.badge', JoinType.LEFT) }.totalCount } || '3'
        'criteria count with left join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with left join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.LEFT); like('members.name', '%'); order('members.contract.name') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with left join of members, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.LEFT); like('members.name', '%') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with left join of members, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.LEFT); like('members.name', '%') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with left join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 4; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with left join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.LEFT); members { like('name', '%') }; order('members.contract.name') }.totalCount } || '4'
        'criteria count with left join of members, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.LEFT); members { like('name', '%') } } } || '4'
        'criteria page total with left join of members, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.LEFT); members { like('name', '%') } }.totalCount } || '4'
        'criteria count with left join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.LEFT); order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 3; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with left join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.LEFT); order('members.contract.name') }.totalCount } || '5' // Hibernate 7: 3
        'criteria count with left join of members, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.LEFT) } } || '3'
        'criteria page total with left join of members, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.LEFT) }.totalCount } || '3'
        'criteria count with inner join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.INNER); like('members.name', '%'); order('members.contract.name') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with inner join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.INNER); like('members.name', '%'); order('members.contract.name') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with inner join of members, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.INNER); like('members.name', '%') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with inner join of members, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.INNER); like('members.name', '%') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with inner join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.INNER); members { like('name', '%') }; order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 4; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with inner join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.INNER); members { like('name', '%') }; order('members.contract.name') }.totalCount } || '4'
        'criteria count with inner join of members, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.INNER); members { like('name', '%') } } } || '4'
        'criteria page total with inner join of members, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.INNER); members { like('name', '%') } }.totalCount } || '4'
        'criteria count with inner join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.INNER); order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 2; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with inner join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.INNER); order('members.contract.name') }.totalCount } || '4' // Hibernate 7: 2
        'criteria count with inner join of members, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members', JoinType.INNER) } } || '2'
        'criteria page total with inner join of members, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members', JoinType.INNER) }.totalCount } || '2'
        'criteria count with join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members'); like('members.name', '%'); order('members.contract.name') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with join of members, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members'); like('members.name', '%'); order('members.contract.name') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with join of members, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members'); like('members.name', '%') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with join of members, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members'); like('members.name', '%') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members'); members { like('name', '%') }; order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 4; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with join of members, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members'); members { like('name', '%') }; order('members.contract.name') }.totalCount } || '4'
        'criteria count with join of members, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members'); members { like('name', '%') } } } || '4'
        'criteria page total with join of members, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members'); members { like('name', '%') } }.totalCount } || '4'
        'criteria count with join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members'); order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 3; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with join of members, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members'); order('members.contract.name') }.totalCount } || '5' // Hibernate 7: 3
        'criteria count with join of members, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { join('members') } } || '3'
        'criteria page total with join of members, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { join('members') }.totalCount } || '3'
        'criteria count with no join, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { like('members.name', '%'); order('members.contract.name') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with no join, like members.name, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { like('members.name', '%'); order('members.contract.name') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with no join, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { like('members.name', '%') } } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria page total with no join, like members.name, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { like('members.name', '%') }.totalCount } || 'ERR:QueryException/QueryException' // Hibernate 7: 4; Hibernate 5 message: could not resolve property: members.name
        'criteria count with no join, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { members { like('name', '%') }; order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 4; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with no join, members block, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { members { like('name', '%') }; order('members.contract.name') }.totalCount } || '4'
        'criteria count with no join, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { members { like('name', '%') } } } || '4'
        'criteria page total with no join, members block, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { members { like('name', '%') } }.totalCount } || '4'
        'criteria count with no join, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count { order('members.contract.name') } } || 'ERR:SQLGrammarException/JdbcSQLSyntaxErrorException' // Hibernate 7: 3; Hibernate 5 message: Column "CONTRACT_A2_.NAME" must be in the GROUP BY list
        'criteria page total with no join, no criteria, ordered by members.contract.name' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) { order('members.contract.name') }.totalCount } || '5' // Hibernate 7: 3
        'criteria count with no join, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().count {  } } || '3'
        'criteria page total with no join, no criteria, not ordered' | { -> RequestedJoinOrderAndSubquerySquad.createCriteria().list(max: 10) {  }.totalCount } || '3'
    }
}

@Entity
class RequestedJoinOrderAndSubqueryItem {
    Long id
    String name
    Set<String> tags
    static hasMany = [tags: String]
    static mapping = {
        tags type: 'serializable'
    }
}

@Entity
class RequestedJoinOrderAndSubqueryOrder implements Serializable {
    String code
    String region
    String label
    static mapping = {
        id composite: ['code', 'region']
    }
}

@Entity
class RequestedJoinOrderAndSubqueryPlain {
    String code
    String label
}

@Entity
class RequestedJoinOrderAndSubqueryClub {
    String name
}

@Entity
class RequestedJoinOrderAndSubqueryTeam {
    String name
    String kind
    RequestedJoinOrderAndSubqueryClub club
    Collection<RequestedJoinOrderAndSubqueryTeamMember> members
    static hasMany = [members: RequestedJoinOrderAndSubqueryTeamMember]
}

@Entity
class RequestedJoinOrderAndSubqueryTeamMember {
    String name
    static belongsTo = [team: RequestedJoinOrderAndSubqueryTeam]
}

@Entity
class RequestedJoinOrderAndSubquerySorted {
    String name
    String kind
    RequestedJoinOrderAndSubqueryClub club
    Collection<RequestedJoinOrderAndSubquerySortedMember> members
    static hasMany = [members: RequestedJoinOrderAndSubquerySortedMember]
    static mapping = {
        sort name: 'asc'
    }
}

@Entity
class RequestedJoinOrderAndSubquerySortedMember {
    String name
    static belongsTo = [team: RequestedJoinOrderAndSubquerySorted]
}

@Entity
class RequestedJoinOrderAndSubqueryBadge {
    String name
}

@Entity
class RequestedJoinOrderAndSubqueryContract {
    String name
}

@Entity
class RequestedJoinOrderAndSubquerySquad {
    String name
    Collection<RequestedJoinOrderAndSubqueryMember> members
    static hasMany = [members: RequestedJoinOrderAndSubqueryMember, trophies: RequestedJoinOrderAndSubqueryTrophy]
}

@Entity
class RequestedJoinOrderAndSubqueryTrophy {
    String name
    static belongsTo = [squad: RequestedJoinOrderAndSubquerySquad]
}

@Entity
class RequestedJoinOrderAndSubqueryMember {
    String name
    RequestedJoinOrderAndSubqueryBadge badge
    RequestedJoinOrderAndSubqueryContract contract
    static belongsTo = [squad: RequestedJoinOrderAndSubquerySquad]
    static constraints = {
        badge nullable: true
        contract nullable: true
    }
}
