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
 * An alias of a collection of a basic type that nothing in the query refers to, next to a criteria list that fetches a
 * bag and sorts by it: what the list, its pages and its count return, compared with the same list without the alias.
 * Every page and the count are observed before the assertion.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the base specification is the one of the Hibernate 5 module, with the same configuration but the proxy factory
 *     of Hibernate 7, given the identity generator that the Hibernate 7 TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinBasicAliasSpec extends HibernateGormDatastoreSpec {

    /** One of the tags {@code alpha} and {@code beta}, which one is not given. */
    private static final List<String> ONE_TAG = ['alpha or beta']

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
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

        then: 'only the query without the alias reads as the query without it' // Hibernate 7: the same in every row
        (actual == withoutAlias) == (aliasMode == 'none')

        and: 'the owners once for each row of the members, and of the tags when the alias joins them, and a count that fails'
        withoutAlias == hibernate5Observation('none')
        withOneTagNamed(actual) == hibernate5Observation(aliasMode)
        // Hibernate 7: A and B once each with their members loaded, in the list and in every page of [A, B], and count 2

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

    /**
     * What Hibernate 5 returns: an owner once for each row of the join of its members, and of its tags when the alias
     * joins them, with the members that a list fetched read from those rows; the pages go through the rows; the count
     * keeps the order of the criteria, which H2 refuses.
     */
    private static Map hibernate5Observation(String aliasMode) {
        Map a = row('A', true, ['a1', 'a2'], ['alpha', 'beta'])
        Map aLazy = row('A', false, ['a1', 'a2'], ['alpha', 'beta'])
        Map b = row('B', true, ['b1'], [])
        Map bLazy = row('B', false, ['b1'], [])
        Map countFailure = [exception: 'org.hibernate.exception.SQLGrammarException', message: 'could not extract ResultSet']
        if (aliasMode == 'none') {
            return [list: [a, a, b],
                    pages: pagesOf([[rows: [aLazy, a, bLazy], total: 3], [rows: [aLazy], total: 3], [rows: [aLazy], total: 3],
                                    [rows: [bLazy], total: 3], [rows: [], total: 3]]),
                    count: countFailure]
        }
        Map aOncePerTag = row('A', true, ['a1', 'a1', 'a2', 'a2'], ['alpha', 'beta'])
        if (aliasMode == 'left') {
            Map aFirstTag = row('A', false, ['a1', 'a2'], ONE_TAG)
            return [list: [aOncePerTag, aOncePerTag, aOncePerTag, aOncePerTag, b],
                    pages: pagesOf([[rows: [aLazy, a, a, a, bLazy], total: 5], [rows: [aFirstTag], total: 5], [rows: [aFirstTag], total: 5],
                                    [rows: [aFirstTag], total: 5], [rows: [aFirstTag], total: 5]]),
                    count: countFailure]
        }
        [list: [aOncePerTag, aOncePerTag, aOncePerTag, aOncePerTag],
         pages: pagesOf([[rows: [aLazy, a, a, a], total: 4], [rows: [aLazy], total: 4], [rows: [aLazy], total: 4],
                         [rows: [aLazy], total: 4], [rows: [aLazy], total: 4]]),
         count: countFailure]
    }

    /**
     * Gives the tags of an owner that holds one of its two tags as {@link #ONE_TAG}: a page of one row of a left alias
     * of the tags holds the tag of that row, and the order of the tags of a member is not given, so two runs read
     * {@code alpha} and {@code beta} at different offsets.
     */
    private static Object withOneTagNamed(Object value) {
        if (value instanceof Map) {
            return ((Map) value).collectEntries { key, entry -> [(key): key == 'tags' && entry in [['alpha'], ['beta']] ? ONE_TAG : withOneTagNamed(entry)] }
        }
        if (value instanceof List) {
            return ((List) value).collect { withOneTagNamed(it) }
        }
        value
    }

    private static Map row(String name, boolean membersInitialized, List<String> members, List<String> tags) {
        [name: name, membersInitialized: membersInitialized, members: members, tags: tags]
    }

    private static List<Map> pagesOf(List<Map> results) {
        [pageArguments(), results].transpose().collect { List pair -> [arguments: pair[0], result: pair[1]] }
    }

    private static List<Map> pageArguments() {
        [[max: 10, offset: 0]] + (0..3).collect { int offset -> [max: 1, offset: offset] }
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
