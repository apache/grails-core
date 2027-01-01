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
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect
import org.hibernate.resource.jdbc.spi.StatementInspector
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * A listener of the query events can add criteria on an association to a query, also to one that GORM
 * runs without executing the query itself, such as a query by example.
 */
class PreQueryListenerAssociationCriteriaSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore
    @Shared ClubCriteriaListener listener = new ClubCriteriaListener()
    @Shared List<String> statements = []

    void setupSpec() {
        Map config = [
                'dataSource.url'        : 'jdbc:h2:mem:preQueryListenerAssociationCriteria;LOCK_TIMEOUT=10000',
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create',
                'hibernate.session_factory.statement_inspector': { String sql -> statements.add(sql); sql } as StatementInspector,
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), ListenerClub, ListenerTeam)
        ((ConfigurableApplicationEventPublisher) datastore.applicationEventPublisher).addApplicationListener(listener)
        ListenerTeam.withTransaction {
            new ListenerTeam(name: 'Arsenal First Team', club: new ListenerClub(name: 'Arsenal').save(failOnError: true)).save(failOnError: true)
            new ListenerTeam(name: 'Chelsea First Team', club: new ListenerClub(name: 'Chelsea').save(failOnError: true)).save(failOnError: true)
            new ListenerTeam(name: 'Unattached First Team').save(failOnError: true, flush: true)
        }
    }

    void cleanup() {
        listener.active = false
        listener.sortProperty = null
        listener.projectedQueries = null
        listener.paginate = null
    }

    void 'listener pagination affects the grouped page but not its total: #kind'() {
        given:
        listener.paginate = paginate

        expect:
        ListenerTeam.withTransaction {
            def page = ListenerTeam.where { league == 'Premier' }.projections { groupProperty('name') }.list(max: 2, sort: 'name')
            [page.toList(), page.totalCount]
        } == [names, 3]

        where:
        kind     | paginate         | names
        'offset' | { it.offset(1) } | ['Chelsea First Team', 'Unattached First Team']
        'max'    | { it.max(1) }    | ['Arsenal First Team']
    }

    void 'the #kind page and its unordered total expose projections to the listener'() {
        given:
        listener.sortProperty = 'name'
        listener.projectedQueries = []

        when:
        def result = ListenerTeam.withTransaction {
            def page = ListenerTeam.where { league == 'Premier' }.projections(projection).list(max: 1)
            statements.clear()
            [page.first(), page.totalCount]
        }

        then:
        result == [first, total]
        listener.projectedQueries == [true, true]
        statements.size() == 1
        !statements.first().toLowerCase(Locale.ROOT).contains('order by')

        where:
        kind        | projection                | first               | total
        'grouped'   | { groupProperty('name') } | 'Arsenal First Team' | 3
        'distinct'  | { distinct('name') }      | 'Arsenal First Team' | 3
        'aggregate' | { rowCount() }            | 3L                  | 1
    }

    void 'a count removes the order a listener adds by #property but keeps its joins for #api'() {
        given:
        listener.sortProperty = property

        expect:
        ListenerTeam.withTransaction {
            final criteria = ListenerTeam.where { league == 'Premier' }.sort('name')
            query.call(criteria)
        } == expected

        where:
        api                | property    | query                                                  | expected
        'count'            | 'name'      | { criteria -> criteria.count() }                       | 3
        'count projection' | 'name'      | { criteria -> criteria.projections { count() }.list() } | [3]
        'count'            | 'club.name' | { criteria -> criteria.count() }                       | 2
        'count projection' | 'club.name' | { criteria -> criteria.projections { count() }.list() } | [2]
    }

    void '#api applies criteria on an association that a listener adds to the query'() {
        when:
        listener.active = true
        final List<String> names = ListenerTeam.withTransaction { query.call() }

        then:
        names == ['Arsenal First Team']

        where:
        api                  | query
        'findAll by example' | { ListenerTeam.findAll(new ListenerTeam())*.name }
        'find by example'    | { [ListenerTeam.find(new ListenerTeam(), [sort: 'name', order: 'desc'])?.name] }
        'findAllWhere'       | { ListenerTeam.findAllWhere([league: 'Premier'])*.name }
        'findWhere'          | { [ListenerTeam.findWhere([league: 'Premier'], [sort: 'name', order: 'desc'])?.name] }
        'a where query'      | { ListenerTeam.where { league == 'Premier' }.list()*.name }
    }

    static class ClubCriteriaListener implements ApplicationListener<ApplicationEvent> {

        volatile boolean active
        volatile String sortProperty
        List<Boolean> projectedQueries
        Closure paginate

        @Override
        void onApplicationEvent(ApplicationEvent event) {
            if (paginate != null && event instanceof PreQueryEvent && event.query.entity.javaClass == ListenerTeam) {
                paginate.call(event.query)
            }
            if (projectedQueries != null && event instanceof PreQueryEvent && event.query.entity.javaClass == ListenerTeam) {
                boolean projected = !event.query.projections().isEmpty()
                projectedQueries.add(projected)
                if (!projected) {
                    event.query.eq('name', 'Arsenal First Team')
                }
            }
            if (sortProperty != null && event instanceof PreQueryEvent && ((PreQueryEvent) event).query.entity.javaClass == ListenerTeam) {
                ((PreQueryEvent) event).query.order(Query.Order.asc(sortProperty))
            }
            if (active && event instanceof PreQueryEvent && ((PreQueryEvent) event).query.entity.javaClass == ListenerTeam) {
                new DetachedCriteria(ListenerTeam).build {
                    club {
                        eq('name', 'Arsenal')
                    }
                }.criteria.each { ((PreQueryEvent) event).query.add(it) }
            }
        }
    }
}

@Entity
class ListenerClub {
    String name
}

@Entity
class ListenerTeam {
    String name
    String league = 'Premier'
    ListenerClub club

    static constraints = {
        club nullable: true
    }
}
