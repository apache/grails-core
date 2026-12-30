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
import grails.gorm.hibernate.HibernateEntity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

@SuppressWarnings("GrMethodMayBeStatic")
class DetachCriteriaSubquerySpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {
    void setupSpec() {
        manager.domainClasses.addAll([User, Group, GroupAssignment, Organisation])
    }

    void "test detached associated criteria in subquery"() {

        setup:
        User supVisor = createUser('supervisor@company.com')
        User user1 = createUser('user1@company.com')
        User user2 = createUser('user2@company.com')

        Group group1 = createGroup('Group 1', supVisor)
        Group group2 = createGroup('Group 2', supVisor)

        assignGroup(user1, group1)
        assignGroup(user1, group2)

        when:
        String supervisorEmail = 'supervisor@company.com'
        DetachedCriteria<User> criteria = User.where {
            def u = User
            exists(
                    GroupAssignment.where {
                        def ga0 = GroupAssignment
                        user.id == u.id && group.supervisor.email == supervisorEmail
                    }.id()
            )
        }
        List<User> result = criteria.list()

        then:
        noExceptionThrown()
        result.size() == 1
    }

    void "test executing detached criteria in sub-query multiple times"() {

        setup:
        Organisation orgA = new Organisation(name: "A")
        orgA.addToUsers(email: 'user1@a')
        orgA.addToUsers(email: 'user2@a')
        orgA.addToUsers(email: 'user3@a')
        orgA.save(flush: true)
        Organisation orgB = new Organisation(name: "B")
        orgB.addToUsers(email: 'user1@b')
        orgB.addToUsers(email: 'user2@b')
        orgB.save(flush: true)

        when:
        DetachedCriteria<User> criteria = User.where {
            inList('organisation', Organisation.where { name == 'A' || name == 'B' }.id())
        }
        List<User> result = criteria.list()
        result = criteria.list()

        then:
        result.size() == 5
    }

    @Issue('https://github.com/apache/grails-core/issues/17573')
    void "test executing detached notIn criteria multiple times"() {
        given:
        Organisation organisation = new Organisation(name: 'A')
        organisation.addToUsers(email: 'user1@a')
        organisation.addToUsers(email: 'user2@a')
        organisation.addToUsers(email: 'user3@a')
        organisation.save(flush: true)
        DetachedCriteria<User> criteria = User.where {
            notIn('id', User.where { email == 'user1@a' }.property('id'))
        }

        expect:
        criteria.list()*.email.sort() == ['user2@a', 'user3@a']
        criteria.list()*.email.sort() == ['user2@a', 'user3@a']
    }

    void "an executed scalar comparison can be reused as a notIn subquery"() {
        given:
        User first = createUser('first@a')
        User second = createUser('second@a')
        def minimum = new DetachedCriteria(User).min('id')
        def earliest = new DetachedCriteria(User).build { eq('id', minimum) }

        expect:
        earliest.list()*.id == [first.id]

        when:
        def others = new DetachedCriteria(User).build { notIn('id', earliest.id()) }

        then:
        others.list()*.id == [second.id]
    }

    void "a scalar subquery with notIn in a disjunction can be executed twice"() {
        given:
        createUser('blocked@a')
        User eligible = createUser('eligible@a')
        createUser('other@a')
        def blockedIds = User.where { email == 'blocked@a' }.id()
        def firstEligibleId = new DetachedCriteria(User).build {
            or {
                notIn('id', blockedIds)
                eq('email', 'featured@a')
            }
        }.min('id')
        def criteria = new DetachedCriteria(User).build { eq('id', firstEligibleId) }

        expect:
        criteria.list()*.id == [eligible.id]
        criteria.list()*.id == [eligible.id]
    }

    void "test that detached criteria subquery should create implicit alias instead of using this_"() {

        setup:
        User supVisor = createUser('supervisor@company.com')
        User user1 = createUser('user1@company.com')
        User user2 = createUser('user2@company.com')

        Group group1 = createGroup('Group 1', supVisor)
        Group group2 = createGroup('Group 2', supVisor)

        assignGroup(user1, group1)
        assignGroup(user1, group2)

        when:
        String supervisorEmail = 'supervisor@company.com'
        DetachedCriteria<User> criteria = User.where {
            def u = User
            exists(
                    GroupAssignment.where {
                        user.id == u.id && group.supervisor.email == supervisorEmail
                    }.id()
            )
        }
        List<User> result = criteria.list()

        then:
        noExceptionThrown()
        result.size() == 1
    }

    private User createUser(String email) {
        User user = new User(email: email)
        Organisation defaultOrg = Organisation.findOrCreateByName("default")
        defaultOrg.addToUsers(user)
        defaultOrg.save(flush: true)
        user
    }

    private Group createGroup(String name, User supervisor) {
        Group group = new Group()
        group.name = name
        group.supervisor = supervisor
        group.save(flush: true)
    }

    private void assignGroup(User user, Group group) {
        GroupAssignment groupAssignment = new GroupAssignment()
        groupAssignment.user = user
        groupAssignment.group = group
        groupAssignment.save(flush: true)
    }

}


@Entity
class User implements HibernateEntity<User> {
    String email
    static belongsTo = [organisation: Organisation]
    static mapping = {
        table 'T_USER'
    }
}

@Entity
class Group implements HibernateEntity<Group> {
    String name
    User supervisor
    static mapping = {
        table 'T_GROUP'
    }
}

@Entity
class GroupAssignment implements HibernateEntity<GroupAssignment> {
    User user
    Group group
    static mapping = {
        table 'T_GROUP_ASSIGNMENT'
    }
}

@Entity
class Organisation implements HibernateEntity<Organisation> {
    String name
    static hasMany = [users: User]
}
