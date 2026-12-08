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
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.grails.orm.hibernate.query.HibernateQuery
import org.hibernate.Hibernate
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import spock.lang.Shared

import jakarta.persistence.criteria.JoinType

/**
 * Only the entity graph hints name what a query fetches, so the text of another hint, such as a SQL comment, leaves
 * the pages of a list as they are, and an update or a delete with a requested join type writes the instances that
 * the database selected, whatever a listener of the queries makes of the result of that selection. An update with a
 * join table in its restriction is one statement, which selects nothing first, and a graph under the older name of
 * the hint is not handed to the query, so both are listed as they are.
 */
class RequestedJoinHintAndListenerSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    @Shared Object listenedTo
    @Shared boolean listening
    @Shared String listenerMode
    @Shared Long replacement
    @Shared List<String> announced = []

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinHintAndListenerSquad, RequestedJoinHintAndListenerMember,
                RequestedJoinHintAndListenerCoach, RequestedJoinHintAndListenerOwner)
    }

    void setup() {
        def publisher = manager.hibernateDatastore.applicationEventPublisher
        if (publisher.is(listenedTo)) {
            return
        }
        listenedTo = publisher
        ApplicationListener listener = { ApplicationEvent event ->
            if (!listening) {
                return
            }
            if (event instanceof PreQueryEvent) {
                announced << 'before ' + (event.query instanceof HibernateQuery ? 'selection' : 'write')
            }
            else if (event instanceof PostQueryEvent) {
                announced << 'after ' + (event.query instanceof HibernateQuery ? 'selection' : 'write')
                if (event.query instanceof HibernateQuery) {
                    if (listenerMode == 'drops the identifiers') {
                        event.results = []
                    }
                    else if (listenerMode == 'clears the identifiers in place') {
                        try {
                            event.results.clear()
                        }
                        catch (UnsupportedOperationException ignored) {
                            event.results = []
                        }
                    }
                    else if (listenerMode == 'replaces the identifiers') {
                        event.results = [replacement]
                    }
                }
            }
        } as ApplicationListener
        ((ConfigurableApplicationEventPublisher) publisher).addApplicationListener(listener)
    }

    void cleanup() {
        listening = false
        announced.clear()
    }

    void '#operation with a requested join writes the selected owners when a listener #mode'() {
        given: 'two owners that the inner join selects and one that it does not'
        new RequestedJoinHintAndListenerOwner(name: 'tagged one', state: 'original').addToTags('tag').save(failOnError: true)
        new RequestedJoinHintAndListenerOwner(name: 'tagged two', state: 'original').addToTags('tag').save(failOnError: true)
        replacement = new RequestedJoinHintAndListenerOwner(name: 'untagged', state: 'original').save(failOnError: true, flush: true).id
        manager.session.clear()
        DetachedCriteria query = new DetachedCriteria(RequestedJoinHintAndListenerOwner).join('tags', JoinType.INNER)

        when:
        listenerMode = mode
        listening = true
        Number changed = operation == 'updateAll' ? query.updateAll(state: 'changed') : query.deleteAll()
        listening = false
        List<String> events = new ArrayList<>(announced)
        manager.session.clear()
        Map actual = [changed: changed,
                      owners: RequestedJoinHintAndListenerOwner.list(sort: 'name').collectEntries { [(it.name): it.state] },
                      events: events]

        then:
        actual == expected

        where:
        operation   | mode                              || expected
        'updateAll' | 'is absent'                       || [changed: 2, owners: ['tagged one': 'changed', 'tagged two': 'changed', untagged: 'original'], events: WRITTEN]
        'updateAll' | 'observes'                        || [changed: 2, owners: ['tagged one': 'changed', 'tagged two': 'changed', untagged: 'original'], events: WRITTEN]
        'updateAll' | 'drops the identifiers'           || [changed: 2, owners: ['tagged one': 'changed', 'tagged two': 'changed', untagged: 'original'], events: WRITTEN]
        'updateAll' | 'clears the identifiers in place' || [changed: 2, owners: ['tagged one': 'changed', 'tagged two': 'changed', untagged: 'original'], events: WRITTEN]
        'updateAll' | 'replaces the identifiers'        || [changed: 2, owners: ['tagged one': 'changed', 'tagged two': 'changed', untagged: 'original'], events: WRITTEN]
        'deleteAll' | 'is absent'                       || [changed: 2, owners: [untagged: 'original'], events: SELECTED_THEN_WRITTEN]
        'deleteAll' | 'observes'                        || [changed: 2, owners: [untagged: 'original'], events: SELECTED_THEN_WRITTEN]
        'deleteAll' | 'drops the identifiers'           || [changed: 2, owners: [untagged: 'original'], events: SELECTED_THEN_WRITTEN]
        'deleteAll' | 'clears the identifiers in place' || [changed: 2, owners: [untagged: 'original'], events: SELECTED_THEN_WRITTEN]
        'deleteAll' | 'replaces the identifiers'        || [changed: 2, owners: [untagged: 'original'], events: SELECTED_THEN_WRITTEN]
    }

    /**
     * The squad first has the coaches coach-1 and coach-2, and the squad second has coach-3. Each offset of a page of
     * one squad lists first, second and none, also with an entity graph hint, which a sorted call does not apply, as
     * 8.0.x (847e06d5f92) applies none to a sorted call: so the graph changes neither the joins of the query nor its
     * pages, as on 8.0.x, where the pages were the same. At 8019e003ff0 the graph of the members made the query load
     * the coaches after it, so that the pages went through the rows of the sort, first, first and second. GORM for
     * Hibernate 5 pages through those rows with and without a hint (the specification of the same name of its module).
     */
    void 'offset #offset of a list that fetches and sorts by its coaches with #description lists #expected'() {
        given: 'a squad that has the first two coaches in the order of the sort, and a squad that has the third'
        squads()

        when:
        List<String> names = RequestedJoinHintAndListenerSquad.findAllWhere([active: true],
                [fetch: [coaches: JoinType.LEFT], sort: 'coaches.name', max: 1, offset: offset] + hints)*.name

        then:
        names == expected

        where:
        description                                  | hints                                              | offset || expected
        'no hint'                                    | [:]                                                | 0      || ['first']
        'no hint'                                    | [:]                                                | 1      || ['second']
        'no hint'                                    | [:]                                                | 2      || []
        'a comment in the form of a graph'           | ['org.hibernate.comment': GRAPH]                   | 0      || ['first']
        'a comment in the form of a graph'           | ['org.hibernate.comment': GRAPH]                   | 1      || ['second']
        'a comment in the form of a graph'           | ['org.hibernate.comment': GRAPH]                   | 2      || []
        'a comment that names the other collection'  | ['org.hibernate.comment': 'members']               | 0      || ['first']
        'a comment that names the other collection'  | ['org.hibernate.comment': 'members']               | 1      || ['second']
        'a comment that names the other collection'  | ['org.hibernate.comment': 'members']               | 2      || []
        'a comment with brackets around a word'      | ['org.hibernate.comment': 'page (members) of all'] | 0      || ['first']
        'a comment with brackets around a word'      | ['org.hibernate.comment': 'page (members) of all'] | 1      || ['second']
        'a comment with brackets around a word'      | ['org.hibernate.comment': 'page (members) of all'] | 2      || []
        'a cache region in the form of a graph'      | ['org.hibernate.cacheRegion': GRAPH]               | 0      || ['first']
        'a cache region in the form of a graph'      | ['org.hibernate.cacheRegion': GRAPH]               | 1      || ['second']
        'a cache region in the form of a graph'      | ['org.hibernate.cacheRegion': GRAPH]               | 2      || []
        'a load graph of the other collection'       | ['jakarta.persistence.loadgraph': GRAPH]           | 0      || ['first']
        'a load graph of the other collection'       | ['jakarta.persistence.loadgraph': GRAPH]           | 1      || ['second']
        'a load graph of the other collection'       | ['jakarta.persistence.loadgraph': GRAPH]           | 2      || []
        'a fetch graph of the other collection'      | ['jakarta.persistence.fetchgraph': GRAPH]          | 0      || ['first']
        'a fetch graph of the other collection'      | ['jakarta.persistence.fetchgraph': GRAPH]          | 1      || ['second']
        'a fetch graph of the other collection'      | ['jakarta.persistence.fetchgraph': GRAPH]          | 2      || []
        'a load graph under the older name'           | ['javax.persistence.loadgraph': GRAPH]           | 0      || ['first']
        'a load graph under the older name'           | ['javax.persistence.loadgraph': GRAPH]           | 1      || ['second']
        'a load graph under the older name'           | ['javax.persistence.loadgraph': GRAPH]           | 2      || []
        'a fetch graph under the older name'          | ['javax.persistence.fetchgraph': GRAPH]          | 0      || ['first']
        'a fetch graph under the older name'          | ['javax.persistence.fetchgraph': GRAPH]          | 1      || ['second']
        'a fetch graph under the older name'          | ['javax.persistence.fetchgraph': GRAPH]          | 2      || []
    }

    void 'offset #offset of a list that fetches and sorts by its coaches is the same page with and without a comment'() {
        given:
        squads()
        Map arguments = [fetch: [coaches: JoinType.LEFT], sort: 'coaches.name', max: 1, offset: offset]

        when:
        List<String> plain = RequestedJoinHintAndListenerSquad.findAllWhere([active: true], arguments)*.name
        manager.session.clear()
        List<String> commented = RequestedJoinHintAndListenerSquad.findAllWhere([active: true],
                arguments + ['org.hibernate.comment': GRAPH])*.name

        then:
        commented == plain

        where:
        offset << [0, 1, 2]
    }

    /**
     * The calls of the feature above with no hint and with the load and the fetch graph of the members, with what each
     * page loaded: the coaches of the squad of the page, and the members left to be read, as on 8.0.x (847e06d5f92),
     * with and without the graph, which a sorted call does not apply. GORM for Hibernate 5 pages through the rows of
     * the sort, and leaves the coaches to be read as well.
     */
    void 'offset #offset of a list that fetches and sorts by its coaches with #description reads #expected'() {
        given:
        squads()

        when:
        List<RequestedJoinHintAndListenerSquad> found = RequestedJoinHintAndListenerSquad.findAllWhere([active: true],
                [fetch: [coaches: JoinType.LEFT], sort: 'coaches.name', max: 1, offset: offset] + hints)

        then:
        found.collect { RequestedJoinHintAndListenerSquad squad -> "${squad.name}[m:${loaded(squad.members)}|c:${loaded(squad.coaches)}]".toString() } == expected

        where:
        description                              | hints                                     | offset || expected
        'no hint'                                | [:]                                       | 0      || ['first[m:lazy|c:coach-1,coach-2]']
        'no hint'                                | [:]                                       | 1      || ['second[m:lazy|c:coach-3]']
        'no hint'                                | [:]                                       | 2      || []
        'a load graph of the other collection'   | ['jakarta.persistence.loadgraph': GRAPH]  | 0      || ['first[m:lazy|c:coach-1,coach-2]']
        'a load graph of the other collection'   | ['jakarta.persistence.loadgraph': GRAPH]  | 1      || ['second[m:lazy|c:coach-3]']
        'a load graph of the other collection'   | ['jakarta.persistence.loadgraph': GRAPH]  | 2      || []
        'a fetch graph of the other collection'  | ['jakarta.persistence.fetchgraph': GRAPH] | 0      || ['first[m:lazy|c:coach-1,coach-2]']
        'a fetch graph of the other collection'  | ['jakarta.persistence.fetchgraph': GRAPH] | 1      || ['second[m:lazy|c:coach-3]']
        'a fetch graph of the other collection'  | ['jakarta.persistence.fetchgraph': GRAPH] | 2      || []
    }

    /**
     * The names of the elements of a collection that the query loaded, or {@code lazy}.
     */
    private static String loaded(Collection elements) {
        Hibernate.isInitialized(elements) ? elements*.name.sort().join(',') : 'lazy'
    }

    private void squads() {
        new RequestedJoinHintAndListenerSquad(name: 'first', active: true)
                .addToCoaches(name: 'coach-1')
                .addToCoaches(name: 'coach-2')
                .addToMembers(name: 'member-1')
                .addToMembers(name: 'member-2')
                .save(failOnError: true)
        new RequestedJoinHintAndListenerSquad(name: 'second', active: true)
                .addToCoaches(name: 'coach-3')
                .addToMembers(name: 'member-3')
                .save(failOnError: true, flush: true)
        manager.session.clear()
    }

    private static final String GRAPH = RequestedJoinHintAndListenerSquad.name + '(members)'

    private static final List<String> WRITTEN = ['before write', 'after write']

    private static final List<String> SELECTED_THEN_WRITTEN = ['before selection', 'after selection', 'before write', 'after write']
}

@Entity
class RequestedJoinHintAndListenerSquad {
    String name
    boolean active
    Collection<RequestedJoinHintAndListenerMember> members
    Collection<RequestedJoinHintAndListenerCoach> coaches
    static hasMany = [members: RequestedJoinHintAndListenerMember, coaches: RequestedJoinHintAndListenerCoach]
}

@Entity
class RequestedJoinHintAndListenerMember {
    String name
    static belongsTo = [squad: RequestedJoinHintAndListenerSquad]
}

@Entity
class RequestedJoinHintAndListenerCoach {
    String name
    static belongsTo = [squad: RequestedJoinHintAndListenerSquad]
}

@Entity
class RequestedJoinHintAndListenerOwner {
    String name
    String state
    static hasMany = [tags: String]
}
