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

import org.hibernate.Session
import org.hibernate.annotations.Bag
import spock.lang.Unroll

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
     * Each member and each trainer occurs once, except where both collections are fetched. GORM for Hibernate 5 on
     * 7.0.x gives the same result for every {@code findAllWhere} row: with both fetches it fetches the members, an
     * unindexed {@code List} that Hibernate 5 maps as a bag, and the trainers in one query, and each member occurs
     * once for each trainer. Its {@code findWhere} applies no requested fetch and reads each element once in every
     * row; {@code findWhere} with both fetches here fetches both collections as {@code findAllWhere} does, so each
     * member occurs twice, which differs from Hibernate 5 and from 8.0.x (once).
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
        'findWhere'    | 'both collections'     | [members: JoinType.LEFT, trainers: JoinType.LEFT] || [m1: 2, m2: 2]   | [t1: 1, t2: 1]
        'findAllWhere' | 'nothing'              | [:]                                               || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findAllWhere' | 'the members'          | [members: JoinType.LEFT]                          || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findAllWhere' | 'the trainers'         | [trainers: JoinType.LEFT]                         || [m1: 1, m2: 1]   | [t1: 1, t2: 1]
        'findAllWhere' | 'both collections'     | [members: JoinType.LEFT, trainers: JoinType.LEFT] || [m1: 2, m2: 2]   | [t1: 1, t2: 1]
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
