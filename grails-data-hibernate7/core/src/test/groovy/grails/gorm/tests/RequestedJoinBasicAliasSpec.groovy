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

import jakarta.persistence.criteria.JoinType

import org.hibernate.Hibernate
import spock.lang.Unroll

import grails.gorm.annotation.Entity

/**
 * An alias of a collection of a basic type that nothing in the query refers to: Hibernate makes no join for it, as
 * the owner without an element of the collection shows, so it cannot change the result, and a criteria list that
 * fetches a bag and sorts by it lists, pages and counts the owners as the same list without the alias does. Every page
 * and the count are observed before the assertion.
 */
class RequestedJoinBasicAliasSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinBasicAliasOwner, RequestedJoinBasicAliasMember)
    }

    void setup() {
        new RequestedJoinBasicAliasOwner(name: 'A', tags: ['alpha', 'beta'] as Set)
                .addToMembers(name: 'a1')
                .addToMembers(name: 'a2')
                .save(failOnError: true)
        new RequestedJoinBasicAliasOwner(name: 'B', tags: [] as Set)
                .addToMembers(name: 'b1')
                .save(failOnError: true, flush: true)
        clearSession()
    }

    @Unroll
    void 'a fetched bag sorted by its elements pages through the owners with an unused alias of the tags: #aliasMode'() {
        when:
        Map actual = observe(aliasMode)
        Map withoutAlias = observe('none')
        List<Map> expectedRows = [
                [name: 'A', membersInitialized: true, members: ['a1', 'a2'], tags: ['alpha', 'beta']],
                [name: 'B', membersInitialized: true, members: ['b1'], tags: []]
        ]

        then: 'the alias changes nothing: the list, the pages and the count are those of the query without it'
        actual == withoutAlias

        and: 'each owner once, in every page, and the count of the owners'
        actual == [list: expectedRows, pages: expectedPages(expectedRows), count: 2]

        where:
        aliasMode << ['none', 'default inner', 'explicit inner', 'left']
    }

    private static Map observe(String aliasMode) {
        [
                list: capture {
                    ownerRows(RequestedJoinBasicAliasOwner.createCriteria().list(ownerCriteria(aliasMode)))
                },
                pages: pageArguments().collect { Map arguments ->
                    [arguments: arguments, result: capture {
                        def page = RequestedJoinBasicAliasOwner.createCriteria().list(arguments, ownerCriteria(aliasMode))
                        [rows: ownerRows(page), total: page.totalCount]
                    }]
                },
                count: capture {
                    RequestedJoinBasicAliasOwner.createCriteria().count(ownerCriteria(aliasMode))
                }
        ]
    }

    private static Closure ownerCriteria(String aliasMode) {
        return {
            if (aliasMode == 'default inner') {
                createAlias('tags', 'unusedTags')
            }
            else if (aliasMode == 'explicit inner') {
                createAlias('tags', 'unusedTags', 0)
            }
            else if (aliasMode == 'left') {
                createAlias('tags', 'unusedTags', 1)
            }
            join('members', JoinType.LEFT)
            order('members.name', 'asc')
        }
    }

    private static List<Map> ownerRows(List rows) {
        rows.collect { RequestedJoinBasicAliasOwner owner ->
            boolean initialized = Hibernate.isInitialized(owner.members)
            [name: owner.name, membersInitialized: initialized,
             members: owner.members.collect { it.name }.sort(), tags: owner.tags.toList().sort()]
        }
    }

    private static List<Map> pageArguments() {
        [[max: 10, offset: 0]] + (0..3).collect { int offset -> [max: 1, offset: offset] }
    }

    private static List<Map> expectedPages(List<Map> rows) {
        pageArguments().collect { Map arguments ->
            int from = Math.min((int) arguments.offset, rows.size())
            int to = Math.min(from + (int) arguments.max, rows.size())
            [arguments: arguments, result: [rows: rows.subList(from, to), total: rows.size()]]
        }
    }

    private static Object capture(Closure action) {
        clearSession()
        try {
            return action.call()
        }
        catch (Exception e) {
            return [exception: e.getClass().name, message: e.message]
        }
        finally {
            clearSession()
        }
    }

    private static void clearSession() {
        RequestedJoinBasicAliasOwner.withSession { it.clear() }
    }
}

@Entity
class RequestedJoinBasicAliasOwner {
    String name
    Collection<RequestedJoinBasicAliasMember> members
    Set<String> tags

    static hasMany = [members: RequestedJoinBasicAliasMember, tags: String]
}

@Entity
class RequestedJoinBasicAliasMember {
    String name

    static belongsTo = [owner: RequestedJoinBasicAliasOwner]
}
