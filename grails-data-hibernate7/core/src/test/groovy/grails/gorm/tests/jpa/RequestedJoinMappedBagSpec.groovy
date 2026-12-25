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
package grails.gorm.tests.jpa

import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinTable
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import jakarta.persistence.criteria.JoinType

import org.hibernate.Hibernate
import org.hibernate.Session
import org.hibernate.annotations.Bag
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec

/**
 * {@code findWhere} and {@code findAllWhere} with a join type in the {@code fetch} argument for a {@code List} that
 * Hibernate maps as a bag, for a {@code Set}, or for both, of an owner with two members and two trainers. Each row
 * counts how often each element occurs in both collections, so a bag that a join of the other collection repeats
 * shows up.
 */
class RequestedJoinMappedBagSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinMappedBagOwner, RequestedJoinMappedBagMember, RequestedJoinMappedBagTrainer)
    }

    void setup() {
        RequestedJoinMappedBagOwner.withSession { Session session ->
            RequestedJoinMappedBagMember firstMember = new RequestedJoinMappedBagMember(name: 'm1')
            RequestedJoinMappedBagMember secondMember = new RequestedJoinMappedBagMember(name: 'm2')
            RequestedJoinMappedBagTrainer firstTrainer = new RequestedJoinMappedBagTrainer(name: 't1')
            RequestedJoinMappedBagTrainer secondTrainer = new RequestedJoinMappedBagTrainer(name: 't2')
            [firstMember, secondMember, firstTrainer, secondTrainer].each { session.persist(it) }
            session.persist(new RequestedJoinMappedBagOwner(
                    name: 'owner',
                    members: [firstMember, secondMember],
                    trainers: [firstTrainer, secondTrainer] as Set))
            session.flush()
            session.clear()
        }
    }

    /**
     * Each member and each trainer occurs once, except where {@code findAllWhere} fetches both collections. GORM for
     * Hibernate 5 on 7.0.x (f3e134d2445) gives the same result in every row: its {@code findAllWhere} with both
     * fetches fetches the members, an unindexed {@code List} that Hibernate 5 maps as a bag, and the trainers in one
     * query, and each member occurs once for each trainer; its {@code findWhere} applies no requested fetch and reads
     * each element once in every row. {@code findWhere} with both fetches here fetches the trainers and loads the
     * members after the query, so each member occurs once, as with Hibernate 5 and on 8.0.x.
     */
    @Unroll
    void '#api with the fetch of #fetchCase holds members #members and trainers #trainers'() {
        when:
        Object result = RequestedJoinMappedBagOwner."$api"([name: 'owner'], [fetch: fetches])
        List<RequestedJoinMappedBagOwner> owners = result instanceof List ? (List) result : [result]
        List<Map> contents = owners.collect { RequestedJoinMappedBagOwner owner ->
            [name: owner.name,
             members: owner.members.countBy { it.name },
             trainers: owner.trainers.countBy { it.name }]
        }

        then:
        contents == [[name: 'owner', members: members, trainers: trainers]]

        where:
        api            | fetchCase              | fetches                                           || members          | trainers
        'findWhere'    | 'nothing'              | [:]                                               || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findWhere'    | 'the members'          | [members: JoinType.LEFT]                          || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findWhere'    | 'the trainers'         | [trainers: JoinType.LEFT]                         || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findWhere'    | 'both collections'     | [members: JoinType.LEFT, trainers: JoinType.LEFT] || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findAllWhere' | 'nothing'              | [:]                                               || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findAllWhere' | 'the members'          | [members: JoinType.LEFT]                          || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findAllWhere' | 'the trainers'         | [trainers: JoinType.LEFT]                         || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findAllWhere' | 'both collections'     | [members: JoinType.LEFT, trainers: JoinType.LEFT] || [m1: 2, m2: 2]   | [t1: 1, t2: 1]
    }

    /**
     * A single result with a left join of both collections. {@code findWhere}, sorted or not, limits its query to one
     * instance, fetches the trainers and loads the members after the query, so both are initialized when the call
     * returns and each member occurs once, as with GORM for Hibernate 5 on 7.0.x (f3e134d2445), whose
     * {@code findWhere} fetches nothing. The other calls that return a single instance fetch both collections in one
     * query and hold each member once for each trainer, as before: Hibernate 5 fetches a requested join type with the
     * query of its dynamic finders, detached criteria and criteria ({@code FetchMode.JOIN}), as in its
     * {@code findAllWhere} above, where it holds each member twice.
     */
    @Unroll
    void '#api with a left join of both collections holds members #members'() {
        when:
        RequestedJoinMappedBagOwner owner = singleResult(api)
        Map observed = [membersInitialized: Hibernate.isInitialized(owner.members),
                        trainersInitialized: Hibernate.isInitialized(owner.trainers),
                        members: owner.members.countBy { it.name }, trainers: owner.trainers.countBy { it.name }]

        then:
        observed == [membersInitialized: true, trainersInitialized: true, members: members, trainers: [t1: 1, t2: 1]]

        where:
        api                            || members
        'findWhere'                    || [m1: 1, m2: 1]
        'findWhere sorted by name'     || [m1: 1, m2: 1]
        'findByName'                   || [m1: 2, m2: 2]
        'detached criteria get'        || [m1: 2, m2: 2]
        'where query find'             || [m1: 2, m2: 2]
        'criteria get'                 || [m1: 2, m2: 2]
    }

    private static RequestedJoinMappedBagOwner singleResult(String api) {
        Map fetch = [members: JoinType.LEFT, trainers: JoinType.LEFT]
        switch (api) {
            case 'findWhere':
                return RequestedJoinMappedBagOwner.findWhere([name: 'owner'], [fetch: fetch])
            case 'findWhere sorted by name':
                return RequestedJoinMappedBagOwner.findWhere([name: 'owner'], [fetch: fetch, sort: 'name'])
            case 'findByName':
                return RequestedJoinMappedBagOwner.findByName('owner', [fetch: fetch])
            case 'detached criteria get':
                return new DetachedCriteria<RequestedJoinMappedBagOwner>(RequestedJoinMappedBagOwner).eq('name', 'owner')
                        .join('members', JoinType.LEFT).join('trainers', JoinType.LEFT).get()
            case 'where query find':
                return RequestedJoinMappedBagOwner.where { name == 'owner' }.find([fetch: fetch])
            case 'criteria get':
                return RequestedJoinMappedBagOwner.createCriteria().get {
                    eq('name', 'owner')
                    join('members', JoinType.LEFT)
                    join('trainers', JoinType.LEFT)
                } as RequestedJoinMappedBagOwner
            default:
                throw new IllegalArgumentException("Unknown api: ${api}")
        }
    }

    void 'a criteria get limited to one row holds each element of both joined collections once'() {
        when:
        RequestedJoinMappedBagOwner owner = RequestedJoinMappedBagOwner.createCriteria().get {
            eq('name', 'owner')
            join('members', JoinType.LEFT)
            join('trainers', JoinType.LEFT)
            order('name', 'asc')
            maxResults(1)
        }

        then:
        owner.members*.name.sort() == ['m1', 'm2']
        owner.trainers*.name.sort() == ['t1', 't2']
    }

    void 'a criteria get limited to one row answers with the instance, not a proxy the session holds'() {
        given:
        Long id = RequestedJoinMappedBagOwner.findByName('owner').id
        RequestedJoinMappedBagOwner.withSession { Session session -> session.clear() }
        RequestedJoinMappedBagOwner proxy = RequestedJoinMappedBagOwner.load(id)

        when:
        def owner = RequestedJoinMappedBagOwner.createCriteria().get {
            eq('name', 'owner')
            maxResults(1)
        }

        then:
        proxy != null
        !(owner instanceof org.hibernate.proxy.HibernateProxy)
    }

}

@Entity
@Table(name = 'requested_join_mapped_bag_owner')
class RequestedJoinMappedBagOwner implements HibernateEntity<RequestedJoinMappedBagOwner> {
    @Id
    @GeneratedValue
    Long id
    String name

    @Bag
    @OneToMany(fetch = FetchType.LAZY)
    @JoinTable(name = 'requested_join_mapped_bag_members',
            joinColumns = [@JoinColumn(name = 'owner_id')],
            inverseJoinColumns = [@JoinColumn(name = 'member_id')])
    List<RequestedJoinMappedBagMember> members = []

    @OneToMany(fetch = FetchType.LAZY)
    @JoinTable(name = 'requested_join_mapped_bag_trainers',
            joinColumns = [@JoinColumn(name = 'owner_id')],
            inverseJoinColumns = [@JoinColumn(name = 'trainer_id')])
    Set<RequestedJoinMappedBagTrainer> trainers = new LinkedHashSet<>()
}

@Entity
@Table(name = 'requested_join_mapped_bag_member')
class RequestedJoinMappedBagMember implements HibernateEntity<RequestedJoinMappedBagMember> {
    @Id
    @GeneratedValue
    Long id
    String name
}

@Entity
@Table(name = 'requested_join_mapped_bag_trainer')
class RequestedJoinMappedBagTrainer implements HibernateEntity<RequestedJoinMappedBagTrainer> {
    @Id
    @GeneratedValue
    Long id
    String name
}
