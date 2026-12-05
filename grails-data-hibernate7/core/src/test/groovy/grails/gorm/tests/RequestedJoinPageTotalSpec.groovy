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
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

import jakarta.persistence.criteria.JoinType

/**
 * The pages of a list that fetches a collection name what its total counts: next to criteria on another collection,
 * next to a right join whose rows without an instance the list keeps as one {@code null}, for a cursor, and for a
 * finder that returns one instance. A list with criteria on an element of a collection, an inner join of an
 * association of the elements and a sort through that association lists, counts and pages as its HQL does.
 */
class RequestedJoinPageTotalSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinPageTotalTeam, RequestedJoinPageTotalMember, RequestedJoinPageTotalBadge,
                RequestedJoinPageTotalClub, RequestedJoinPageTotalTrophy, RequestedJoinPageTotalParent, RequestedJoinPageTotalChild)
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

    /**
     * The pages of a criteria query that joins the members, declares an alias of them and sorts through the alias go
     * through the three rows of the alias's join, so team A is on two pages, and their total and {@code count} count
     * those rows. The pages and the total are those of Hibernate 5 on 7.0.x (f3e134d2445), whose {@code count} of the
     * same criteria fails on H2 (the column of the order must be in the GROUP BY list); this {@code count} counts the
     * rows that the pages go through, as their total does. 8.0.x (847e06d5f92) paged the same way and counted 2 in the
     * total and in {@code count}, which did not cover the three pages.
     */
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
        def count = RequestedJoinPageTotalTeam.createCriteria().count {
            join('members', JoinType.LEFT)
            createAlias('members', 'm', 1)
            order('m.badge.name', 'asc')
        }

        then:
        [pages: pages, count: count] == [pages: [
                [names: ['A'], total: 3], [names: ['A'], total: 3],
                [names: ['B'], total: 3], [names: [], total: 3]], count: 3]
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
        def page = RequestedJoinPageTotalTeam.createCriteria().list(max: 1, offset: offset,
                sort: 'members.team.name', fetch: ['members.badge': JoinType.LEFT]) {
            like('trophies.name', '%')
        }

        then: 'the pages and the total go through the two teams'
        [names: page*.name, total: page.totalCount] == expected

        where:
        offset || expected
        0      || [names: ['A'], total: 2]
        1      || [names: ['B'], total: 2]
        2      || [names: [], total: 2]
        3      || [names: [], total: 2]
        4      || [names: [], total: 2]
        5      || [names: [], total: 2]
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
        names == ['A', 'B', null]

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
                names << cursor.get().name
            }
        }
        finally {
            cursor.close()
        }

        then:
        names == ['A', 'B']
    }

    /**
     * The paged criteria lists of borinquenkid's review 6200827267, sorted by the names of the members, over A with two
     * members, B with one and C without members: with {@code join('members')} and {@code like}, with the fetch argument,
     * with a block, with a left join and no restriction, and with a fetch next to a criterion on another collection.
     * The pages go through the rows of the members, and the total counts them: 3, and for the left join the rows of
     * the three teams, C first; next to the criterion on the trophies they go through the two teams, total 2. The
     * unpaged list returns the same teams. The reviewer measured these pages and totals at cd22c7447a9.
     */
    void 'a list sorted by the names of the members with #form and offset #offset, next to team C without members, reads #expected'() {
        given:
        new RequestedJoinPageTotalTeam(name: 'C', active: true, club: RequestedJoinPageTotalClub.findByName('First')).save(failOnError: true, flush: true)
        manager.session.clear()

        when:
        Map observed = pageOf(form, offset)

        then:
        observed == expected

        where:
        form                                                    | offset || expected
        "join('members'); like('members.name', '%')"            | 0      || ['names':['A'], 'total':3]
        "join('members'); like('members.name', '%')"            | 1      || ['names':['A', 'B'], 'total':3]
        "join('members'); like('members.name', '%')"            | 2      || ['names':['B'], 'total':3]
        "join('members'); like('members.name', '%')"            | 3      || ['names':[], 'total':3]
        "join('members'); like('members.name', '%')"            | null   || ['names':['A', 'B']]
        "fetch: [members: 'join'], like('members.name', '%')"   | 0      || ['names':['A'], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | 1      || ['names':['A', 'B'], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | 2      || ['names':['B'], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | 3      || ['names':[], 'total':3]
        "fetch: [members: 'join'], like('members.name', '%')"   | null   || ['names':['A', 'B']]
        "members { like('name', '%') }"                         | 0      || ['names':['A'], 'total':3]
        "members { like('name', '%') }"                         | 1      || ['names':['A', 'B'], 'total':3]
        "members { like('name', '%') }"                         | 2      || ['names':['B'], 'total':3]
        "members { like('name', '%') }"                         | 3      || ['names':[], 'total':3]
        "members { like('name', '%') }"                         | null   || ['names':['A', 'B']]
        "join('members', LEFT)"                                 | 0      || ['names':['C', 'A'], 'total':3]
        "join('members', LEFT)"                                 | 1      || ['names':['A', 'B'], 'total':3]
        "join('members', LEFT)"                                 | 2      || ['names':['B'], 'total':3]
        "join('members', LEFT)"                                 | 3      || ['names':[], 'total':3]
        "join('members', LEFT)"                                 | null   || ['names':['C', 'A', 'B']]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 0      || ['names':['A', 'B'], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 1      || ['names':['B'], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 2      || ['names':[], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | 3      || ['names':[], 'total':2]
        "fetch: [members: 'join'], like('trophies.name', '%')"  | null   || ['names':['A', 'B']]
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
        actual == [requested: expected, hql: expected]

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
        actual == [names: [null, 'A', 'B'], total: 3]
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
