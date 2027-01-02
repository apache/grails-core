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

import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

class SortDirectionHibernateSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([SortedThing, MappedSortedThing, MappedDescThing])
    }

    void setup() {
        ['b', 'c', 'a'].each { new SortedThing(name: it, kind: 'k').save(flush: true, failOnError: true) }
        manager.session.clear()
    }

    @Unroll
    void '#entry reads the direction #direction as #expected'() {
        expect:
        SortedThing.withTransaction { query(direction)*.name.join('') } == expected

        where:
        [entry, direction, expected] << [
                QUERIES.keySet() as List,
                [['asc', 'abc'], ['ASC', 'abc'], ['desc', 'cba'], ['DESC', 'cba'], [null, 'abc'], ['', 'abc']]
        ].combinations().collect { [it[0], it[1][0], it[1][1]] }

        query = QUERIES[entry]
    }

    @Unroll
    void '#entry refuses the direction #direction'() {
        when:
        SortedThing.withTransaction { query(direction) }

        then:
        IllegalArgumentException e = thrown()
        e.message == "The direction of the sort on [name] must be 'asc' or 'desc', not [${direction}]"

        where:
        [entry, direction] << [QUERIES.keySet() as List, ['sideways', 1]].combinations()
                .findAll { !(it[0] in STRING_ONLY && !(it[1] instanceof String)) }

        query = QUERIES[entry]
    }

    @Unroll
    void 'a mapping default sort through #entry keeps reading anything but desc as ascending'() {
        given:
        ['b', 'c', 'a'].each {
            new MappedSortedThing(name: it, kind: 'k').save(flush: true, failOnError: true)
            new MappedDescThing(name: it, kind: 'k').save(flush: true, failOnError: true)
        }
        manager.session.clear()

        expect:
        MappedSortedThing.withTransaction { query(MappedSortedThing)*.name.join('') } == 'abc'
        MappedDescThing.withTransaction { query(MappedDescThing)*.name.join('') } == 'cba'

        where:
        entry       | query
        'list'      | { Class c -> c.list() }
        'findAllBy' | { Class c -> c.findAllByKind('k') }
        'where'     | { Class c -> c.where { kind == 'k' }.list() }
    }

    private static final List<String> STRING_ONLY = ['builder order()', 'detached order()', 'detached sort()']

    private static final Map<String, Closure> QUERIES = [
            'list with a sort map'        : { d -> SortedThing.list(sort: [name: d]) },
            'list with order'             : { d -> SortedThing.list(sort: 'name', order: d) },
            'paged list with a sort map'  : { d -> SortedThing.list(sort: [name: d], max: 10) },
            'findAll by example'          : { d -> SortedThing.findAll(new SortedThing(kind: 'k'), [sort: 'name', order: d]) },
            'findAllWhere'                : { d -> SortedThing.findAllWhere([kind: 'k'], [sort: [name: d]]) },
            'findAllBy with a sort map'   : { d -> SortedThing.findAllByKind('k', [sort: [name: d]]) },
            'findAllBy with order'        : { d -> SortedThing.findAllByKind('k', [sort: 'name', order: d]) },
            'listOrderBy'                 : { d -> SortedThing.listOrderByName(order: d) },
            'criteria list arguments'     : { d -> SortedThing.createCriteria().list(sort: 'name', order: d) { eq 'kind', 'k' } },
            'criteria list sort map'      : { d -> SortedThing.createCriteria().list(sort: [name: d], max: 10) { eq 'kind', 'k' } },
            'where list'                  : { d -> SortedThing.where { kind == 'k' }.list(sort: 'name', order: d) },
            'detached list'               : { d -> new DetachedCriteria(SortedThing).list(sort: [name: d]) },
            'builder order()'             : { d -> SortedThing.createCriteria().list { order('name', d) } },
            'detached order()'            : { d -> new DetachedCriteria(SortedThing).build { order('name', d) }.list() },
            'detached sort()'             : { d -> new DetachedCriteria(SortedThing).sort('name', d).list() },
    ]
}

@Entity
class SortedThing {
    String name
    String kind
}

@Entity
class MappedSortedThing {
    String name
    String kind

    static mapping = {
        sort name: 'descending'
    }
}

@Entity
class MappedDescThing {
    String name
    String kind

    static mapping = {
        sort name: 'DESC'
    }
}
