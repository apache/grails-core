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
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

import jakarta.persistence.criteria.JoinType

/**
 * A hasMany property mapped as a serializable column is not a joinable collection.
 * These public queries preserve the unrestricted result for both an empty set and
 * a populated set, as they do without a requested join type. A projection of the sets
 * through an association to the item lists them, and {@code select} of that path is a
 * fetch mode that lists the owners.
 */
class RequestedJoinScalarCollectionSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinScalarCollectionItem, RequestedJoinScalarCollectionOwner)
    }

    void setup() {
        new RequestedJoinScalarCollectionItem(name: 'populated', tags: ['one', 'two'] as Set)
                .save(failOnError: true)
        new RequestedJoinScalarCollectionItem(name: 'empty', tags: [] as Set)
                .save(failOnError: true, flush: true)
        RequestedJoinScalarCollectionItem.withSession { it.clear() }
    }

    void 'control persists and reloads serializable sets without a requested join'() {
        expect:
        new DetachedCriteria(RequestedJoinScalarCollectionItem).count() == 2
        RequestedJoinScalarCollectionItem.findByName('populated').tags == (['one', 'two'] as Set)
        RequestedJoinScalarCollectionItem.findByName('empty').tags == ([] as Set)
    }

    void 'detached count with #joinType does not join a serializable collection column'() {
        when:
        Number count = new DetachedCriteria(RequestedJoinScalarCollectionItem)
                .join('tags', joinType)
                .count()

        then:
        count == 2

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'criteria rowCount with #joinType does not join a serializable collection column'() {
        when:
        List counts = RequestedJoinScalarCollectionItem.createCriteria().list {
            join('tags', joinType)
            projections {
                rowCount()
            }
        }

        then:
        counts == [2L]

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'bulk update with #joinType does not join a serializable collection column'() {
        when:
        Number updated = new DetachedCriteria(RequestedJoinScalarCollectionItem)
                .join('tags', joinType)
                .updateAll(name: 'changed')
        RequestedJoinScalarCollectionItem.withSession { it.clear() }

        then:
        updated == 2
        RequestedJoinScalarCollectionItem.list()*.name == ['changed', 'changed']
        RequestedJoinScalarCollectionItem.list().collect { it.tags.size() }.sort() == [0, 2]

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'control: the owners refer to items whose serializable sets are values of a column, not a collection'() {
        given:
        saveOwners()

        when:
        boolean collectionAttribute = RequestedJoinScalarCollectionItem.withSession { session ->
            session.sessionFactory.metamodel.entity(RequestedJoinScalarCollectionItem).getAttribute('tags').isCollection()
        }
        List rows = RequestedJoinScalarCollectionOwner.list(sort: 'name').collect { RequestedJoinScalarCollectionOwner owner ->
            [name: owner.name, item: owner.item.name, tags: owner.item.tags.toList().sort()]
        }

        then:
        !collectionAttribute
        rows == [[name: 'A', item: 'populated', tags: ['one', 'two']], [name: 'B', item: 'empty', tags: []]]
    }

    /**
     * {@code property('item.tags')} projects the serializable sets. {@code select('item.tags')} names a path of
     * associations, for which {@code select} is a fetch mode, so the query lists the owners, as with Hibernate 5,
     * where {@code select} sets {@code FetchMode.SELECT} on the association. 8.0.x projected the sets for
     * {@code select} as well:
     * <table>
     * <tr><th>api</th><th>selection</th><th>8.0.x</th><th>here and with Hibernate 5</th></tr>
     * <tr><td>criteria</td><td>select</td><td>the sets [one, two] and []</td><td>the owners A and B</td></tr>
     * <tr><td>detached</td><td>select</td><td>the sets [one, two] and []</td><td>the owners A and B</td></tr>
     * </table>
     */
    void 'the list and the pages of #api with #selection of the serializable sets of the items are #expectedKind'() {
        given:
        saveOwners()

        when:
        Map actual = [
                list: projectionRows(projectedList(api, selection, [:])),
                pages: pageArguments().collect { Map arguments ->
                    def page = projectedList(api, selection, arguments)
                    [arguments: arguments, result: [rows: projectionRows(page), total: page.totalCount]]
                }
        ]
        List<Map> expectedRows = expectedKind == 'sets' ?
                [[kind: 'set', values: ['one', 'two']], [kind: 'set', values: []]] :
                [[kind: 'owner', name: 'A', values: ['one', 'two']], [kind: 'owner', name: 'B', values: []]]

        then:
        actual == [list: expectedRows, pages: expectedPages(expectedRows)]

        where:
        api        | selection  || expectedKind
        'criteria' | 'property' || 'sets'
        'criteria' | 'select'   || 'owners'
        'detached' | 'property' || 'sets'
        'detached' | 'select'   || 'owners'
    }

    private static void saveOwners() {
        new RequestedJoinScalarCollectionOwner(name: 'A', item: RequestedJoinScalarCollectionItem.findByName('populated'))
                .save(failOnError: true)
        new RequestedJoinScalarCollectionOwner(name: 'B', item: RequestedJoinScalarCollectionItem.findByName('empty'))
                .save(failOnError: true, flush: true)
        RequestedJoinScalarCollectionOwner.withSession { it.clear() }
    }

    private static List projectedList(String api, String selection, Map arguments) {
        RequestedJoinScalarCollectionOwner.withSession { it.clear() }
        if (api == 'detached') {
            def query = new DetachedCriteria(RequestedJoinScalarCollectionOwner).sort('name', 'asc')
            query = selection == 'select' ? query.select('item.tags') : query.property('item.tags')
            return query.list(arguments)
        }
        Closure criteria = {
            if (selection == 'select') {
                select('item.tags')
            }
            else {
                projections {
                    property('item.tags')
                }
            }
            order('name', 'asc')
        }
        return arguments.isEmpty() ?
                RequestedJoinScalarCollectionOwner.createCriteria().list(criteria) :
                RequestedJoinScalarCollectionOwner.createCriteria().list(arguments, criteria)
    }

    private static List<Map> projectionRows(List rows) {
        rows.collect { Object row ->
            if (row instanceof Set) {
                return [kind: 'set', values: row.toList().sort()]
            }
            if (row instanceof RequestedJoinScalarCollectionOwner) {
                return [kind: 'owner', name: row.name, values: row.item.tags.toList().sort()]
            }
            return [kind: row == null ? 'null' : row.getClass().name, value: String.valueOf(row)]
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
}

@Entity
class RequestedJoinScalarCollectionOwner {
    String name
    RequestedJoinScalarCollectionItem item
}

@Entity
class RequestedJoinScalarCollectionItem {
    Long id
    String name
    Set<String> tags

    static hasMany = [tags: String]

    static mapping = {
        tags type: 'serializable'
    }
}
