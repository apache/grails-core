/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.gorm.tests

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.Hibernate
import org.hibernate.exception.SQLGrammarException
import spock.lang.Issue

import jakarta.persistence.criteria.JoinType

/**
 * The pages of a list that fetches a collection name what its total counts: next to criteria on another collection,
 * next to a right join whose rows without an instance the list keeps as one {@code null}, for a cursor, and for a
 * finder that returns one instance. A list with criteria on an element of a collection, an inner join of an
 * association of the elements and a sort through that association lists, counts and pages as its HQL does. A right
 * join of a collection whose elements can have no owner lists, counts and pages the instances of an inner join.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is {@code GrailsDataTckSpec} with the Hibernate 5 TCK manager, which is given the default
 *     mapping {@code id generator: 'identity'} that the Hibernate 7 TCK manager configures; the
 *     {@code ByteBuddyGroovyProxyFactory} proxy factory of the Hibernate 7 TCK manager does not exist for Hibernate 5;</li>
 * <li>the feature of the aliased collection is not pending, as on Hibernate 7, and records the
 *     {@code SQLGrammarException} of its count, with the first line of the message of its cause, in place of the count,
 *     next to its pages;</li>
 * <li>the features with criteria on the trophies and with the pages sorted by the names of the members run their
 *     lists in the {@code observe} helper of the specification, which records the exception of a call that fails;</li>
 * <li>the cursor reads its instance with {@code get(0)}, as the {@code get()} of a Hibernate 5
 *     {@code ScrollableResults} returns the row as an array.</li>
 * </ul>
 */
class RequestedJoinPageTotalSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private static final Map TROPHIES_NAME_UNRESOLVED = [error: 'org.hibernate.QueryException',
                                                         message: 'could not resolve property: trophies.name of: grails.gorm.tests.RequestedJoinPageTotalTeam']

    private static final Map MEMBERS_NAME_UNRESOLVED = [error: 'org.hibernate.QueryException',
                                                        message: 'could not resolve property: members.name of: grails.gorm.tests.RequestedJoinPageTotalTeam']

    private static final Map CHILD_NAME_UNRESOLVED_FAILURE = [error: 'org.hibernate.QueryException',
                                                              message: 'could not resolve property: children.name of: grails.gorm.tests.RequestedJoinPageTotalParent']

    private static final Map CHILD_NAME_UNRESOLVED = [list: CHILD_NAME_UNRESOLVED_FAILURE, count: CHILD_NAME_UNRESOLVED_FAILURE,
                                                      page: CHILD_NAME_UNRESOLVED_FAILURE]

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinPageTotalTeam, RequestedJoinPageTotalMember, RequestedJoinPageTotalBadge,
                RequestedJoinPageTotalClub, RequestedJoinPageTotalTrophy, RequestedJoinPageTotalParent, RequestedJoinPageTotalChild,
                RequestedJoinPageTotalOrphanParent, RequestedJoinPageTotalOrphanChild)
    }

    void setup() {
        def firstClub = new RequestedJoinPageTotalClub(name: 'First').save(failOnError: true)
        def secondClub = new RequestedJoinPageTotalClub(name: 'Second').save(failOnError: true)
        def badges = ['a', 'b', 'c'].collect { new RequestedJoinPageTotalBadge(name: it).save(failOnError: true) }
        new RequestedJoinPageTotalTeam(name: 'A', active: true, club: firstClub)
                .addToMembers(name: 'a1', badge: badges[0])
                .addToMembers(name: 'a2', badge: badges[1])
                .addToTrophies(name: 't1')
                .addToTrophies(name: 't2')
                .save(failOnError: true)
        new RequestedJoinPageTotalTeam(name: 'B', active: true, club: secondClub)
                .addToMembers(name: 'b1', badge: badges[2])
                .addToTrophies(name: 't3')
                .save(failOnError: true, flush: true)
        manager.session.clear()
    }

    @Issue('https://github.com/apache/grails-core/issues/17329')
    void 'aliased collection pages agree with their total and direct count'() {
        when:
        def pages = (0..3).collect { int index ->
            manager.session.clear()
            def page = RequestedJoinPageTotalTeam.createCriteria().list(max: 1, offset: index) {
                join('members', JoinType.LEFT)
                createAlias('members', 'm', 1)
                order('m.badge.name', 'asc')
            }
            [names: page*.name, total: page.totalCount]
        }
        manager.session.clear()
        def count
        try {
            count = RequestedJoinPageTotalTeam.createCriteria().count {
                join('members', JoinType.LEFT)
                createAlias('members', 'm', 1)
                order('m.badge.name', 'asc')
            }
        }
        catch (SQLGrammarException e) {
            count = "${e.class.simpleName}: ${e.cause.message.readLines().first()}".toString()
        }

        then:
        // Hibernate 7: the same pages and totals, and count 3
        [pages: pages, count: count] == [pages: [
                [names: ['A'], total: 3], [names: ['A'], total: 3],
                [names: ['B'], total: 3], [names: [], total: 3]],
                count: 'SQLGrammarException: Column "BADGE_ALIA2_.NAME" must be in the GROUP BY list; SQL statement:']
    }

    void 'offset #offset of a list with criteria in a block of the collection that it sorts through lists #expected'() {
        when: 'the block joins the members, so the pages and the total go through the three members in the order of their badges'
        def page = RequestedJoinPageTotalTeam.createCriteria().list(max: 1, offset: offset) {
            members { like('name', '%') }
            order('members.badge.name', 'asc')
        }

        then:
        [names: page*.name, total: page.totalCount] == expected

        where:
        offset || expected
        0      || [names: ['A'], total: 3]
        1      || [names: ['A'], total: 3]
        2      || [names: ['B'], total: 3]
        3      || [names: [], total: 3]
    }

    void 'offset #offset of a list that fetches through the collection it sorts by, with criteria on another collection, lists #expected'() {
        when:
        def actual = observe {
            def page = RequestedJoinPageTotalTeam.createCriteria().list(max: 1, offset: offset,
                    sort: 'members.team.name', fetch: ['members.badge': JoinType.LEFT]) {
                like('trophies.name', '%')
            }
            [names: page*.name, total: page.totalCount]
        }

        then: 'the criterion on the trophies does not resolve'
        actual == expected

        where:
        offset || expected
        0      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: [names: ['A'], total: 2]
        1      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: [names: ['B'], total: 2]
        2      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: [names: [], total: 2]
        3      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: [names: [], total: 2]
        4      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: [names: [], total: 2]
        5      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: [names: [], total: 2]
    }

    void 'single result pages follow distinct roots for #api'() {
        when:
        def names = (0..2).collect { int index ->
            manager.session.clear()
            def result
            if (api == 'get') {
                result = RequestedJoinPageTotalTeam.createCriteria().get {
                    join('members', JoinType.LEFT)
                    order('members.badge.name', 'asc')
                    firstResult(index)
                    maxResults(1)
                }
            }
            else if (api == 'findWhere') {
                result = RequestedJoinPageTotalTeam.findWhere([active: true],
                        [fetch: [members: 'join'], sort: 'members.badge.name', offset: index])
            }
            else {
                result = RequestedJoinPageTotalTeam.find(new RequestedJoinPageTotalTeam(active: true),
                        [fetch: [members: 'join'], sort: 'members.badge.name', offset: index])
            }
            result?.name
        }

        then:
        names == ['A', 'A', 'B'] // Hibernate 7: ['A', 'B', null]

        where:
        api << ['get', 'findWhere', 'find']
    }

    void 'scroll keeps each fetched root once'() {
        when:
        def names = []
        def cursor = RequestedJoinPageTotalTeam.createCriteria().scroll {
            join('members', JoinType.LEFT)
            order('members.badge.name', 'asc')
        }
        try {
            while (cursor.next()) {
                names << cursor.get(0).name
            }
        }
        finally {
            cursor.close()
        }

        then:
        names == ['A', 'A', 'B'] // Hibernate 7: ['A', 'B']
    }

    /**
     * The paged criteria lists of borinquenkid's review 6200827267, sorted by the names of the members, over A with two
     * members, B with one and C without members. Hibernate 5 cannot resolve {@code like('members.name', '%')} next to
     * {@code join('members')} or to the fetch argument, nor {@code like('trophies.name', '%')}, without an alias
     * ({@code QueryException}); the block and the left join page through the rows of the members, so A comes twice,
     * and the left join counts those rows, C's included: 4. Hibernate 7 holds each team once in a page and counts 3,
     * or 2 next to the criterion on the trophies.
     */
    void 'a list sorted by the names of the members with #form and offset #offset, next to team C without members, reads #expected'() {
        given:
        new RequestedJoinPageTotalTeam(name: 'C', active: true, club: RequestedJoinPageTotalClub.findByName('First')).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        Map observed = observe { pageOf(form, offset) }

        then:
        observed == expected

        where:
        form                                                    | offset || expected
        "join('members'); like('members.name', '%')"            | 0      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['A'], 'total':3]
        "join('members'); like('members.name', '%')"            | 1      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['A', 'B'], 'total':3]
        "join('members'); like('members.name', '%')"            | 2      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['B'], 'total':3]
        "join('members'); like('members.name', '%')"            | 3      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':[], 'total':3]
        "join('members'); like('members.name', '%')"            | null   || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['A', 'B']]
        "fetch: [members: 'join'], like('members.name', '%')"   | 0      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['A'], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | 1      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['A', 'B'], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | 2      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['B'], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | 3      || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':[], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | null   || MEMBERS_NAME_UNRESOLVED // Hibernate 7: ['names':['A', 'B']]
        "members { like('name', '%') }"                         | 0      || ['names':['A', 'A'], 'total':3] // Hibernate 7: ['names':['A'], 'total':3]
        "members { like('name', '%') }"                         | 1      || ['names':['A', 'B'], 'total':3]
        "members { like('name', '%') }"                         | 2      || ['names':['B'], 'total':3]
        "members { like('name', '%') }"                         | 3      || ['names':[], 'total':3]
        "members { like('name', '%') }"                         | null   || ['names':['A', 'A', 'B']] // Hibernate 7: ['names':['A', 'B']]
        "join('members', LEFT)"                                 | 0      || ['names':['C', 'A'], 'total':4] // Hibernate 7: ['names':['C', 'A'], 'total':3]
        "join('members', LEFT)"                                 | 1      || ['names':['A', 'A'], 'total':4] // Hibernate 7: ['names':['A', 'B'], 'total':3]
        "join('members', LEFT)"                                 | 2      || ['names':['A', 'B'], 'total':4] // Hibernate 7: ['names':['B'], 'total':3]
        "join('members', LEFT)"                                 | 3      || ['names':['B'], 'total':4] // Hibernate 7: ['names':[], 'total':3]
        "join('members', LEFT)"                                 | null   || ['names':['C', 'A', 'A', 'B']] // Hibernate 7: ['names':['C', 'A', 'B']]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 0      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: ['names':['A', 'B'], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 1      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: ['names':['B'], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 2      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: ['names':[], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 3      || TROPHIES_NAME_UNRESOLVED // Hibernate 7: ['names':[], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | null   || TROPHIES_NAME_UNRESOLVED // Hibernate 7: ['names':['A', 'B']]
    }

    private static Map pageOf(String form, Integer offset) {
        Map arguments = offset == null ? [sort: 'members.name'] : [max: 2, offset: offset, sort: 'members.name']
        Closure criteria
        switch (form) {
            case "join('members'); like('members.name', '%')":
                criteria = { join('members'); like('members.name', '%') }
                break
            case "fetch: [members: 'join'], like('members.name', '%')":
                arguments.fetch = [members: 'join']
                criteria = { like('members.name', '%') }
                break
            case "members { like('name', '%') }":
                criteria = { members { like('name', '%') } }
                break
            case "join('members', LEFT)":
                criteria = { join('members', JoinType.LEFT) }
                break
            case "fetch: [members: 'join'], like('trophies.name', '%')":
                arguments.fetch = [members: 'join']
                criteria = { like('trophies.name', '%') }
                break
            default:
                throw new IllegalArgumentException("Unknown form: ${form}")
        }
        def page = RequestedJoinPageTotalTeam.createCriteria().list(arguments, criteria)
        offset == null ? [names: page*.name] : [names: page*.name, total: page.totalCount]
    }

    void 'large maximum does not overflow an in-memory page boundary'() {
        when:
        def page = RequestedJoinPageTotalTeam.list(max: Integer.MAX_VALUE, offset: 1,
                sort: 'members.badge.name', fetch: [members: JoinType.LEFT])

        then:
        page*.name == ['B']
    }

    void 'the list, count and page of criteria on a child, with #description, agree with the HQL'() {
        given: 'a parent whose selected child has a badge or not, and whose other child has one'
        def badge = new RequestedJoinPageTotalBadge(name: 'Badge').save(failOnError: true)
        new RequestedJoinPageTotalParent(name: 'Parent')
                .addToChildren(name: 'selected', badge: selectedHasBadge ? badge : null)
                .addToChildren(name: 'other', badge: badge)
                .save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        def actual = [
                requested: measureParents { parentCriteria(fetchBadges, sortByBadge) },
                hql: measureParentHql(fetchBadges, sortByBadge)
        ]

        then: 'the criterion and the sort read the selected child; the other child only makes the inner join of the fetch find a badge'
        def rows = sortByBadge && !selectedHasBadge ? [] : ['Parent']
        def expected = [list: rows, count: rows.size() as Long, page: [rows: rows, total: rows.size() as Long]]
        actual == [requested: CHILD_NAME_UNRESOLVED, hql: expected] // Hibernate 7: [requested: expected, hql: expected]

        where:
        description                                                  | fetchBadges | sortByBadge | selectedHasBadge
        'an inner join of the badges and a sort by the badge'        | true        | true        | false
        'an inner join of the badges without a sort'                 | true        | false       | false
        'a sort by the badge without a join'                         | false       | true        | false
        'neither a join nor a sort'                                  | false       | false       | false
        'an inner join and a sort, and a badge of the selected child' | true        | true        | true
    }

    private static DetachedCriteria<RequestedJoinPageTotalParent> parentCriteria(boolean fetchBadges, boolean sortByBadge) {
        DetachedCriteria<RequestedJoinPageTotalParent> query = new DetachedCriteria<RequestedJoinPageTotalParent>(RequestedJoinPageTotalParent).build {
            eq('children.name', 'selected')
        }
        if (fetchBadges) {
            query = query.join('children.badge', JoinType.INNER)
        }
        if (sortByBadge) {
            query = query.sort('children.badge.name')
        }
        query
    }

    private Map measureParents(Closure<DetachedCriteria<RequestedJoinPageTotalParent>> criteria) {
        def actual = [:]
        actual.list = observe { criteria.call().list()*.name.sort() }
        actual.count = observe { criteria.call().count() }
        actual.page = observe {
            def page = criteria.call().list(max: 10)
            [rows: page*.name.sort(), total: observe { page.totalCount as Long }]
        }
        actual
    }

    private Map measureParentHql(boolean fetchBadges, boolean sortByBadge) {
        String from = 'from RequestedJoinPageTotalParent p join p.children child'
        if (sortByBadge) {
            from += ' join child.badge badge'
        }
        from += ' where child.name = :selected'
        if (fetchBadges) {
            // any child of the parent with a badge satisfies the inner join of the fetch
            from += ' and exists (select 1 from RequestedJoinPageTotalParent other join other.children otherChild join otherChild.badge otherBadge where other = p)'
        }
        String orderBy = sortByBadge ? ' order by badge.name' : ''
        Map parameters = [selected: 'selected']
        def actual = [:]
        actual.list = observe { RequestedJoinPageTotalParent.executeQuery('select p ' + from + orderBy, parameters)*.name.sort() }
        actual.count = observe { RequestedJoinPageTotalParent.executeQuery('select count(*) ' + from, parameters).first() }
        actual.page = observe {
            def rows = RequestedJoinPageTotalParent.executeQuery('select p ' + from + orderBy, parameters, [max: 10])*.name.sort()
            [rows: rows, total: observe { RequestedJoinPageTotalParent.executeQuery('select count(*) ' + from, parameters).first() }]
        }
        actual
    }

    private Object observe(Closure operation) {
        try {
            manager.session.clear()
            return operation.call()
        }
        catch (Exception failure) {
            return [error: failure.class.name, message: failure.message]
        }
    }

    void 'distinct root count includes surviving unmatched right row'() {
        given:
        new RequestedJoinPageTotalClub(name: 'Unmatched one').save(failOnError: true)
        new RequestedJoinPageTotalClub(name: 'Unmatched two').save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        def page = RequestedJoinPageTotalTeam.list(max: 10, sort: 'members.team.id',
                fetch: [club: JoinType.RIGHT, members: JoinType.LEFT])
        def actual = [names: page.collect { it?.name }.sort(), total: page.totalCount]

        then:
        actual == [names: ['A', 'B'], total: 2] // Hibernate 7: [names: [null, 'A', 'B'], total: 3]
    }

    /**
     * A right join requested for a collection whose elements can have no owner: the children of a parent are mapped
     * by the {@code parent} of the child, which can be {@code null}. The parent Holder has the children c1 and c2, the
     * parent Alone has none, and the child Orphan has no parent. A right join of the children lists, counts and pages
     * the parents that an inner join does, Holder alone, without a {@code null} for Orphan, in a detached criteria, a
     * where query, a criteria query, the {@code fetch} argument of a detached criteria and of a where query, and the
     * {@code fetch} argument of a static {@code list}, as with Hibernate 7. Next to them are the rows of an inner and a
     * left join and of the HQL of the right join, which keeps a {@code null} for Orphan. A page leaves the children to
     * be read, the criteria query lists Holder once for each child, and the HQL of the right join lists Holder once
     * for each child; Hibernate 7 fetches the children of a page and lists Holder once, as the comments of the rows
     * say.
     */
    void 'a right join of a collection whose elements can have no owner: #call reads #expected'() {
        given: 'a parent without children, a parent with two children and a child without a parent'
        new RequestedJoinPageTotalOrphanParent(name: 'Alone').save(failOnError: true)
        def holder = new RequestedJoinPageTotalOrphanParent(name: 'Holder').save(failOnError: true)
        new RequestedJoinPageTotalOrphanChild(name: 'c1', parent: holder).save(failOnError: true)
        new RequestedJoinPageTotalOrphanChild(name: 'c2', parent: holder).save(failOnError: true)
        new RequestedJoinPageTotalOrphanChild(name: 'Orphan').save(failOnError: true, flush: true)
        manager.session.clear()

        expect:
        observe { query.call() } == expected

        where:
        call                                                               | query                                                                                                                                                            || expected
        'new DetachedCriteria(Parent).join(children, RIGHT).list()'        | { parents(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.RIGHT).list()) }                                                    || 'Holder[c1,c2]'
        'new DetachedCriteria(Parent).join(children, RIGHT).list(max: 10)' | { parentPage(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.RIGHT).list(max: 10)) }                                          || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'new DetachedCriteria(Parent).join(children, RIGHT).count()'       | { String.valueOf(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.RIGHT).count()) }                                            || '1'
        'Parent.where {}.join(children, RIGHT).list()'                     | { parents(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.RIGHT).list()) }                                                                 || 'Holder[c1,c2]'
        'Parent.where {}.join(children, RIGHT).list(max: 10)'              | { parentPage(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.RIGHT).list(max: 10)) }                                                       || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'Parent.where {}.join(children, RIGHT).count()'                    | { String.valueOf(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.RIGHT).count()) }                                                         || '1'
        'Parent.createCriteria().list { join(children, RIGHT) }'           | { parents(RequestedJoinPageTotalOrphanParent.createCriteria().list { join('children', JoinType.RIGHT) }) }                                                       || 'Holder[c1,c2]+Holder[c1,c2]' // Hibernate 7: Holder[c1,c2]
        'Parent.createCriteria().list(max: 10) { join(children, RIGHT) }'  | { parentPage(RequestedJoinPageTotalOrphanParent.createCriteria().list(max: 10) { join('children', JoinType.RIGHT) }) }                                           || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'Parent.createCriteria().count { join(children, RIGHT) }'          | { String.valueOf(RequestedJoinPageTotalOrphanParent.createCriteria().count { join('children', JoinType.RIGHT) }) }                                               || '1'
        'Parent.list(fetch: [children: RIGHT])'                            | { parents(RequestedJoinPageTotalOrphanParent.list(fetch: [children: JoinType.RIGHT])) }                                                                          || 'Holder[c1,c2]'
        'Parent.list(max: 10, fetch: [children: RIGHT])'                   | { parentPage(RequestedJoinPageTotalOrphanParent.list(max: 10, fetch: [children: JoinType.RIGHT])) }                                                              || 'Holder[c1,c2] T=1'
        'new DetachedCriteria(Parent).list(fetch: [children: RIGHT])' | { parents(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).list(fetch: [children: JoinType.RIGHT])) } || 'Holder[c1,c2]'
        'new DetachedCriteria(Parent).list(max: 10, fetch: [children: RIGHT])' | { parentPage(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).list(max: 10, fetch: [children: JoinType.RIGHT])) } || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'new DetachedCriteria(Parent).count(fetch: [children: RIGHT])' | { String.valueOf(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).count(fetch: [children: JoinType.RIGHT])) } || '1'
        'Parent.where {}.list(fetch: [children: RIGHT])' | { parents(RequestedJoinPageTotalOrphanParent.where {}.list(fetch: [children: JoinType.RIGHT])) } || 'Holder[c1,c2]'
        'Parent.where {}.list(max: 10, fetch: [children: RIGHT])' | { parentPage(RequestedJoinPageTotalOrphanParent.where {}.list(max: 10, fetch: [children: JoinType.RIGHT])) } || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'Parent.where {}.count(fetch: [children: RIGHT])' | { String.valueOf(RequestedJoinPageTotalOrphanParent.where {}.count(fetch: [children: JoinType.RIGHT])) } || '1'
        'new DetachedCriteria(Parent).join(children, INNER).list()'        | { parents(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.INNER).list()) }                                                    || 'Holder[c1,c2]'
        'new DetachedCriteria(Parent).join(children, INNER).list(max: 10)' | { parentPage(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.INNER).list(max: 10)) }                                          || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'new DetachedCriteria(Parent).join(children, INNER).count()'       | { String.valueOf(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.INNER).count()) }                                            || '1'
        'Parent.where {}.join(children, INNER).list()'                     | { parents(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.INNER).list()) }                                                                 || 'Holder[c1,c2]'
        'Parent.where {}.join(children, INNER).list(max: 10)'              | { parentPage(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.INNER).list(max: 10)) }                                                       || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'Parent.where {}.join(children, INNER).count()'                    | { String.valueOf(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.INNER).count()) }                                                         || '1'
        'Parent.createCriteria().list { join(children, INNER) }'           | { parents(RequestedJoinPageTotalOrphanParent.createCriteria().list { join('children', JoinType.INNER) }) }                                                       || 'Holder[c1,c2]+Holder[c1,c2]' // Hibernate 7: Holder[c1,c2]
        'Parent.createCriteria().list(max: 10) { join(children, INNER) }'  | { parentPage(RequestedJoinPageTotalOrphanParent.createCriteria().list(max: 10) { join('children', JoinType.INNER) }) }                                           || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'Parent.createCriteria().count { join(children, INNER) }'          | { String.valueOf(RequestedJoinPageTotalOrphanParent.createCriteria().count { join('children', JoinType.INNER) }) }                                               || '1'
        'Parent.list(fetch: [children: INNER])'                            | { parents(RequestedJoinPageTotalOrphanParent.list(fetch: [children: JoinType.INNER])) }                                                                          || 'Holder[c1,c2]'
        'Parent.list(max: 10, fetch: [children: INNER])'                   | { parentPage(RequestedJoinPageTotalOrphanParent.list(max: 10, fetch: [children: JoinType.INNER])) }                                                              || 'Holder[c1,c2] T=1'
        'new DetachedCriteria(Parent).list(fetch: [children: INNER])' | { parents(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).list(fetch: [children: JoinType.INNER])) } || 'Holder[c1,c2]'
        'new DetachedCriteria(Parent).list(max: 10, fetch: [children: INNER])' | { parentPage(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).list(max: 10, fetch: [children: JoinType.INNER])) } || 'Holder[lazy] T=1' // Hibernate 7: Holder[c1,c2] T=1
        'new DetachedCriteria(Parent).count(fetch: [children: INNER])' | { String.valueOf(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).count(fetch: [children: JoinType.INNER])) } || '1'
        'new DetachedCriteria(Parent).join(children, LEFT).list()'         | { parents(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.LEFT).list()) }                                                     || 'Alone[]+Holder[c1,c2]'
        'new DetachedCriteria(Parent).join(children, LEFT).list(max: 10)'  | { parentPage(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.LEFT).list(max: 10)) }                                           || 'Alone[lazy]+Holder[lazy] T=2' // Hibernate 7: Alone[]+Holder[c1,c2] T=2
        'new DetachedCriteria(Parent).join(children, LEFT).count()'        | { String.valueOf(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).join('children', JoinType.LEFT).count()) }                                             || '2'
        'Parent.where {}.join(children, LEFT).list()'                      | { parents(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.LEFT).list()) }                                                                  || 'Alone[]+Holder[c1,c2]'
        'Parent.where {}.join(children, LEFT).list(max: 10)'               | { parentPage(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.LEFT).list(max: 10)) }                                                        || 'Alone[lazy]+Holder[lazy] T=2' // Hibernate 7: Alone[]+Holder[c1,c2] T=2
        'Parent.where {}.join(children, LEFT).count()'                     | { String.valueOf(RequestedJoinPageTotalOrphanParent.where {}.join('children', JoinType.LEFT).count()) }                                                          || '2'
        'Parent.createCriteria().list { join(children, LEFT) }'            | { parents(RequestedJoinPageTotalOrphanParent.createCriteria().list { join('children', JoinType.LEFT) }) }                                                        || 'Alone[]+Holder[c1,c2]+Holder[c1,c2]' // Hibernate 7: Alone[]+Holder[c1,c2]
        'Parent.createCriteria().list(max: 10) { join(children, LEFT) }'   | { parentPage(RequestedJoinPageTotalOrphanParent.createCriteria().list(max: 10) { join('children', JoinType.LEFT) }) }                                            || 'Alone[lazy]+Holder[lazy] T=2' // Hibernate 7: Alone[]+Holder[c1,c2] T=2
        'Parent.createCriteria().count { join(children, LEFT) }'           | { String.valueOf(RequestedJoinPageTotalOrphanParent.createCriteria().count { join('children', JoinType.LEFT) }) }                                                || '2'
        'Parent.list(fetch: [children: LEFT])'                             | { parents(RequestedJoinPageTotalOrphanParent.list(fetch: [children: JoinType.LEFT])) }                                                                           || 'Alone[]+Holder[c1,c2]'
        'Parent.list(max: 10, fetch: [children: LEFT])'                    | { parentPage(RequestedJoinPageTotalOrphanParent.list(max: 10, fetch: [children: JoinType.LEFT])) }                                                               || 'Alone[]+Holder[c1,c2] T=2'
        'new DetachedCriteria(Parent).list(fetch: [children: LEFT])' | { parents(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).list(fetch: [children: JoinType.LEFT])) } || 'Alone[]+Holder[c1,c2]'
        'new DetachedCriteria(Parent).list(max: 10, fetch: [children: LEFT])' | { parentPage(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).list(max: 10, fetch: [children: JoinType.LEFT])) } || 'Alone[lazy]+Holder[lazy] T=2' // Hibernate 7: Alone[]+Holder[c1,c2] T=2
        'new DetachedCriteria(Parent).count(fetch: [children: LEFT])' | { String.valueOf(new DetachedCriteria(RequestedJoinPageTotalOrphanParent).count(fetch: [children: JoinType.LEFT])) } || '2'
        'HQL select p from Parent p right join p.children c'               | { parents(RequestedJoinPageTotalOrphanParent.executeQuery('select p from RequestedJoinPageTotalOrphanParent p right join p.children c')) }                       || 'Holder[lazy]+Holder[lazy]+null' // Hibernate 7: Holder[lazy]+null
        'HQL select count(*) from Parent p right join p.children c'        | { String.valueOf(RequestedJoinPageTotalOrphanParent.executeQuery('select count(*) from RequestedJoinPageTotalOrphanParent p right join p.children c').first()) } || '3'
    }

    private static String parents(Collection result) {
        result.collect {
            it == null ? 'null' : "${it.name}[${Hibernate.isInitialized(it.children) ? it.children*.name.sort().join(',') : 'lazy'}]"
        }.sort().join('+')
    }

    private static String parentPage(Collection result) {
        "${parents(result)} T=${result.totalCount}"
    }
}

@Entity
class RequestedJoinPageTotalTeam {
    String name
    boolean active
    RequestedJoinPageTotalClub club
    Set<RequestedJoinPageTotalMember> members
    Set<RequestedJoinPageTotalTrophy> trophies
    static hasMany = [members: RequestedJoinPageTotalMember, trophies: RequestedJoinPageTotalTrophy]
}

@Entity
class RequestedJoinPageTotalMember {
    String name
    RequestedJoinPageTotalBadge badge
    static belongsTo = [team: RequestedJoinPageTotalTeam]
}

@Entity
class RequestedJoinPageTotalBadge {
    String name
}

@Entity
class RequestedJoinPageTotalClub {
    String name
}

@Entity
class RequestedJoinPageTotalParent {
    String name
    Set<RequestedJoinPageTotalChild> children
    static hasMany = [children: RequestedJoinPageTotalChild]
}

@Entity
class RequestedJoinPageTotalChild {
    String name
    RequestedJoinPageTotalBadge badge
    static belongsTo = [parent: RequestedJoinPageTotalParent]
    static constraints = {
        badge nullable: true
    }
}

@Entity
class RequestedJoinPageTotalTrophy {
    String name
    static belongsTo = [team: RequestedJoinPageTotalTeam]
}

@Entity
class RequestedJoinPageTotalOrphanParent {
    String name
    Set<RequestedJoinPageTotalOrphanChild> children
    static hasMany = [children: RequestedJoinPageTotalOrphanChild]
}

@Entity
class RequestedJoinPageTotalOrphanChild {
    String name
    RequestedJoinPageTotalOrphanParent parent
    static constraints = {
        parent nullable: true
    }
}
