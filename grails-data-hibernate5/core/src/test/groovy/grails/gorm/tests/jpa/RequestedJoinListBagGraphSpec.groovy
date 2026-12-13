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
import org.hibernate.graph.RootGraph
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.hibernate.HibernateEntity
import grails.gorm.transactions.Rollback
import org.grails.orm.hibernate.HibernateDatastore

/**
 * {@code findWhere} and {@code findAllWhere} with an entity graph hint that names one {@code List} that Hibernate maps
 * as a bag, or a {@code Set}, next to a join type in the {@code fetch} argument for another such {@code List}. Each row
 * gives which collections are initialized when the call returns, captured before the collections are read, and the
 * elements of each collection.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the two lists have no {@code @Bag} annotation, which Hibernate 5 does not have: a {@code List} without an
 *     order column is a bag there</li>
 * </ul>
 */
class RequestedJoinListBagGraphSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore hibernateDatastore = new HibernateDatastore([
            'dataSource.url': 'jdbc:h2:mem:requestedJoinListBagGraph;LOCK_TIMEOUT=10000',
            'dataSource.dbCreate': 'create-drop',
            'hibernate.hbm2ddl.auto': 'create-drop'
    ], RequestedJoinListBagGraphOwner, RequestedJoinListBagGraphMember, RequestedJoinListBagGraphCoach,
            RequestedJoinListBagGraphTrainer)

    @Shared
    PlatformTransactionManager transactionManager = hibernateDatastore.getTransactionManager()

    @Rollback
    @Unroll
    void '#api with #hint naming the coaches and requestedMembers=#fetchRequested loads both lists once'() {
        when:
        Map observation = RequestedJoinListBagGraphOwner.withSession { Session session ->
            RequestedJoinListBagGraphMember firstMember = new RequestedJoinListBagGraphMember(name: 'm1')
            RequestedJoinListBagGraphMember secondMember = new RequestedJoinListBagGraphMember(name: 'm2')
            RequestedJoinListBagGraphCoach firstCoach = new RequestedJoinListBagGraphCoach(name: 'c1')
            RequestedJoinListBagGraphCoach secondCoach = new RequestedJoinListBagGraphCoach(name: 'c2')
            [firstMember, secondMember, firstCoach, secondCoach].each { session.persist(it) }
            session.persist(new RequestedJoinListBagGraphOwner(
                    name: 'A', members: [firstMember, secondMember], coaches: [firstCoach, secondCoach]))
            session.flush()
            session.clear()

            def ownerType = session.sessionFactory.metamodel.entity(RequestedJoinListBagGraphOwner)
            // Hibernate maps both lists as bags, which the metamodel names collections
            assert ownerType.getAttribute('members').isCollection()
            assert ownerType.getAttribute('coaches').isCollection()

            RootGraph<RequestedJoinListBagGraphOwner> graph = session.createEntityGraph(RequestedJoinListBagGraphOwner)
            graph.addAttributeNodes('coaches')
            Map arguments = [(hint): graph]
            if (fetchRequested) {
                arguments.fetch = [members: JoinType.LEFT]
            }
            capture({ RequestedJoinListBagGraphOwner."$api"([name: 'A'], arguments) })
        }

        then: 'no failure, one owner, the members of a requested fetch of findAllWhere, the coaches loaded after the call, and each element once'
        observation == [
                initialization: [[members: api == 'findAllWhere' && fetchRequested, coaches: false]], // Hibernate 7: [[members: fetchRequested, coaches: true]]
                rows: [[name: 'A', members: ['m1', 'm2'], coaches: ['c1', 'c2']]]
        ]

        where:
        [api, hint, fetchRequested] << [
                ['findWhere', 'findAllWhere'],
                ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph'],
                [false, true]
        ].combinations()
    }

    @Rollback
    @Unroll
    void '#api with #hint naming the trainers and requestedMembers=#fetchRequested loads the members once'() {
        when:
        Map observation = RequestedJoinListBagGraphOwner.withSession { Session session ->
            RequestedJoinListBagGraphMember firstMember = new RequestedJoinListBagGraphMember(name: 'm1')
            RequestedJoinListBagGraphMember secondMember = new RequestedJoinListBagGraphMember(name: 'm2')
            RequestedJoinListBagGraphTrainer firstTrainer = new RequestedJoinListBagGraphTrainer(name: 't1')
            RequestedJoinListBagGraphTrainer secondTrainer = new RequestedJoinListBagGraphTrainer(name: 't2')
            [firstMember, secondMember, firstTrainer, secondTrainer].each { session.persist(it) }
            session.persist(new RequestedJoinListBagGraphOwner(
                    name: 'A', members: [firstMember, secondMember], trainers: [firstTrainer, secondTrainer] as Set))
            session.flush()
            session.clear()

            RootGraph<RequestedJoinListBagGraphOwner> graph = session.createEntityGraph(RequestedJoinListBagGraphOwner)
            graph.addAttributeNodes('trainers')
            Map arguments = [(hint): graph]
            if (fetchRequested) {
                arguments.fetch = [members: JoinType.LEFT]
            }
            capture({ RequestedJoinListBagGraphOwner."$api"([name: 'A'], arguments) })
        }

        then: 'the join of the set that the graph fetches does not repeat the members'
        observation == [
                initialization: [[members: api == 'findAllWhere' && fetchRequested, coaches: false]], // Hibernate 7: [[members: fetchRequested, coaches: false, trainers: true]]
                rows: [[name: 'A', members: ['m1', 'm2'], coaches: [], trainers: ['t1', 't2']]]
        ]

        where:
        [api, hint, fetchRequested] << [
                ['findWhere', 'findAllWhere'],
                ['jakarta.persistence.loadgraph', 'jakarta.persistence.fetchgraph'],
                [false, true]
        ].combinations()
    }

    private static Map capture(Closure query) {
        try {
            Object result = query.call()
            List<RequestedJoinListBagGraphOwner> rows = result instanceof List ? (List) result : [result]
            List<Map> initialization = rows.collect { RequestedJoinListBagGraphOwner owner ->
                owner == null ? null : [
                        members: Hibernate.isInitialized(owner.members),
                        coaches: Hibernate.isInitialized(owner.coaches)
                ] + (Hibernate.isInitialized(owner.trainers) ? [trainers: true] : [:])
            }
            List<Map> contents = rows.collect { RequestedJoinListBagGraphOwner owner ->
                owner == null ? null : [
                        name: owner.name,
                        members: owner.members.collect { it.name }.sort(),
                        coaches: owner.coaches.collect { it.name }.sort()
                ] + (owner.trainers ? [trainers: owner.trainers.collect { it.name }.sort()] : [:])
            }
            [initialization: initialization, rows: contents]
        }
        catch (Exception failure) {
            List<Map> causes = []
            Throwable current = failure
            while (current != null) {
                causes.add([type: current.class.name, message: current.message])
                current = current.cause == current ? null : current.cause
            }
            [failure: causes]
        }
    }
}

@Entity
@Table(name = 'requested_join_list_bag_graph_owner')
class RequestedJoinListBagGraphOwner implements HibernateEntity<RequestedJoinListBagGraphOwner> {
    @Id
    @GeneratedValue
    Long id
    String name

    @OneToMany(fetch = FetchType.LAZY)
    @JoinTable(name = 'requested_join_list_bag_graph_members',
            joinColumns = [@JoinColumn(name = 'owner_id')],
            inverseJoinColumns = [@JoinColumn(name = 'member_id')])
    List<RequestedJoinListBagGraphMember> members = []

    @OneToMany(fetch = FetchType.LAZY)
    @JoinTable(name = 'requested_join_list_bag_graph_coaches',
            joinColumns = [@JoinColumn(name = 'owner_id')],
            inverseJoinColumns = [@JoinColumn(name = 'coach_id')])
    List<RequestedJoinListBagGraphCoach> coaches = []

    @OneToMany(fetch = FetchType.LAZY)
    @JoinTable(name = 'requested_join_list_bag_graph_trainers',
            joinColumns = [@JoinColumn(name = 'owner_id')],
            inverseJoinColumns = [@JoinColumn(name = 'trainer_id')])
    Set<RequestedJoinListBagGraphTrainer> trainers = new LinkedHashSet<>()
}

@Entity
@Table(name = 'requested_join_list_bag_graph_trainer')
class RequestedJoinListBagGraphTrainer implements HibernateEntity<RequestedJoinListBagGraphTrainer> {
    @Id
    @GeneratedValue
    Long id
    String name
}

@Entity
@Table(name = 'requested_join_list_bag_graph_member')
class RequestedJoinListBagGraphMember implements HibernateEntity<RequestedJoinListBagGraphMember> {
    @Id
    @GeneratedValue
    Long id
    String name
}

@Entity
@Table(name = 'requested_join_list_bag_graph_coach')
class RequestedJoinListBagGraphCoach implements HibernateEntity<RequestedJoinListBagGraphCoach> {
    @Id
    @GeneratedValue
    Long id
    String name
}
