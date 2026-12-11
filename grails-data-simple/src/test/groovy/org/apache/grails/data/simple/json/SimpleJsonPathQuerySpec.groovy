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
package org.apache.grails.data.simple.json

import org.springframework.dao.InvalidDataAccessResourceUsageException
import spock.lang.AutoCleanup
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.web.json.JSONObject

/**
 * Criteria on a path into a property stored as JSON, such as {@code attributes.color} or {@code tags[0]}: a
 * criterion compares the scalar at the path, by the type of its value, and a path without a scalar only matches
 * isNull. The behaviour chart of the criteria, one document for each kind of value at a path and the documents each
 * criterion matches, is {@code JsonPathChart} of grails-datamapping-tck, which {@code JsonPathChartSpec} replays on this
 * datastore in grails-datamapping-core-test, as on Hibernate 5 and Hibernate 7.
 */
class SimpleJsonPathQuerySpec extends Specification {

    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(SimpleJsonPathDoc, SimpleJsonPathOwner)

    void 'a path to #description: #path'() {
        given:
        save(shapes())

        expect:
        names { SimpleJsonPathDoc.withCriteria(criteria) } == expected

        where:
        description                     | path                         | criteria                                                || expected
        'a nested member'               | 'attributes.size.width'      | { gt('attributes.size.width', 2) }                      || ['first']
        'a nested member'               | 'attributes.size.width'      | { le('attributes.size.width', 1) }                      || ['second']
        'a member some documents lack'  | 'attributes.size.height'     | { isNull('attributes.size.height') }                    || ['empty', 'second']
        'an object'                     | 'attributes.size'            | { isNull('attributes.size') }                           || ['empty', 'first', 'second']
        'a member of an array element'  | 'attributes.lines[1].code'   | { eq('attributes.lines[1].code', 'b') }                 || ['first']
        'a member of an array element'  | 'attributes.lines[0].code'   | { eq('attributes.lines[0].code', 'x') }                 || ['second']
        'an element past the end'       | 'attributes.lines[1].code'   | { isNull('attributes.lines[1].code') }                  || ['empty', 'second']
        'an element of a nested array'  | 'attributes.grid[1][0]'      | { eq('attributes.grid[1][0]', 3) }                      || ['first']
        'an element of a list'          | 'tags[0]'                    | { eq('tags[0]', 'a') }                                  || ['first']
        'an element of a list'          | 'tags[1]'                    | { eq('tags[1]', 'b') }                                  || ['first']
        'an element past the end'       | 'tags[1]'                    | { isNull('tags[1]') }                                   || ['empty', 'second']
        'a member with a dash'          | 'attributes.unit-price'      | { eq('attributes.unit-price', 9.5) }                    || ['first']
        'a member with a space'         | 'attributes.my key'          | { eq('attributes.my key', 'spaced') }                   || ['first']
        'a member with quotes'          | 'attributes.say "hi"'        | { eq('attributes.say "hi"', 'quoted') }                 || ['first']
        'a property of a plain class'   | 'dimensions.width'           | { gt('dimensions.width', 2) }                           || ['first']
        'a property of a plain class'   | 'dimensions.height'          | { eq('dimensions.height', 1) }                          || ['second']
        'a member of a JSONObject'      | 'doc.a'                      | { eq('doc.a', 2) }                                      || ['second']
        'an element nested in it'       | 'doc.n.b[1]'                 | { eq('doc.n.b[1]', 2) }                                 || ['first']
        'a member of JSON text'         | 'raw.r'                      | { eq('raw.r', 1) }                                      || ['first']
    }

    void 'a path criterion gives the same rows through #entryPoint'() {
        given:
        save(shapes())

        expect:
        SimpleJsonPathDoc.withNewSession { query.call() } == expected

        where:
        entryPoint                              | query                                                                                                     || expected
        'withCriteria'                          | { SimpleJsonPathDoc.withCriteria { gt('attributes.size.width', 0) }*.name.sort() }                       || ['first', 'second']
        'createCriteria().list'                 | { SimpleJsonPathDoc.createCriteria().list { gt('attributes.size.width', 0) }*.name.sort() }               || ['first', 'second']
        'createCriteria().count'                | { SimpleJsonPathDoc.createCriteria().count { gt('attributes.size.width', 0) } }                           || 2
        'createCriteria().get'                  | { SimpleJsonPathDoc.createCriteria().get { gt('attributes.size.width', 2) }.name }                        || 'first'
        'a DetachedCriteria list'               | { new DetachedCriteria(SimpleJsonPathDoc).build { gt('attributes.size.width', 0) }.list()*.name.sort() }  || ['first', 'second']
        'a DetachedCriteria count'              | { new DetachedCriteria(SimpleJsonPathDoc).build { gt('attributes.size.width', 0) }.count() }              || 2
        'a DetachedCriteria get'                | { new DetachedCriteria(SimpleJsonPathDoc).build { eq('tags[0]', 'c') }.get().name }                        || 'second'
        'a where block'                         | { SimpleJsonPathDoc.where { gt('attributes.size.width', 0) }.list()*.name.sort() }                       || ['first', 'second']
        'a where expression'                    | { SimpleJsonPathDoc.where { attributes.size.width > 0 }.list()*.name.sort() }                            || ['first', 'second']
        'a where expression with an index'      | { SimpleJsonPathDoc.where { attributes.lines[1].code == 'b' && tags[0] == 'a' }.list()*.name }           || ['first']
        'a where expression on a plain class'   | { SimpleJsonPathDoc.where { dimensions.width >= 1 && doc.a == 2 }.list()*.name }                         || ['second']
        'a where expression with in and a range' | { SimpleJsonPathDoc.where { attributes.size.width in 2..4 || raw.r in [2] }.list()*.name.sort() }       || ['first', 'second']
        'a negated where expression'            | { SimpleJsonPathDoc.where { !(attributes.size.width == 3) }.list()*.name }                               || ['second']
        'a where count'                         | { SimpleJsonPathDoc.where { attributes.size.width > 0 }.count() }                                        || 2
        'pagination'                            | { SimpleJsonPathDoc.withCriteria { gt('attributes.size.width', 0); order('name'); maxResults(1); firstResult(1) }*.name } || ['second']
        'a paged DetachedCriteria'              | { SimpleJsonPathDoc.where { attributes.size.width > 0 }.list(max: 1, offset: 0, sort: 'name')*.name }    || ['first']
        'ordering by a path'                    | { SimpleJsonPathDoc.withCriteria { order('attributes.size.width') }*.name }                               || ['empty', 'second', 'first']
        'ordering by a path descending'         | { SimpleJsonPathDoc.withCriteria { order('attributes.size.width', 'desc') }*.name }                       || ['first', 'second', 'empty']
        'ordering by a path as text'            | { SimpleJsonPathDoc.withCriteria { isNotNull('attributes.rank'); order('attributes.rank') }*.name }       || ['first', 'second']
    }

    void 'a path through an association: #description'() {
        given:
        save(shapes())
        SimpleJsonPathDoc.withNewSession {
            Map<String, SimpleJsonPathDoc> docs = SimpleJsonPathDoc.list().collectEntries { [(it.name): it] }
            new SimpleJsonPathOwner(label: 'owns first', item: docs.first).addToStock(docs.second).save(flush: true, failOnError: true)
            new SimpleJsonPathOwner(label: 'owns second', item: docs.second).addToStock(docs.first).addToStock(docs.second).save(flush: true, failOnError: true)
            new SimpleJsonPathOwner(label: 'owns nothing').save(flush: true, failOnError: true)
        }

        expect:
        SimpleJsonPathDoc.withNewSession { SimpleJsonPathOwner.withCriteria(criteria)*.label.sort() } == expected

        where:
        description                                               | criteria                                                              || expected
        'a dotted association prefix'                             | { eq('item.attributes.lines[1].code', 'b') }                          || ['owns first']
        'an association block'                                    | { item { eq('attributes.lines[1].code', 'b') } }                      || ['owns first']
        'an association block on a plain class'                   | { item { gt('dimensions.width', 0) } }                                || ['owns first', 'owns second']
        'isNull keeps no owner without the association'           | { isNull('item.attributes.size.height') }                             || ['owns second']
        'isNull in a block keeps no owner without the association' | { item { isNull('attributes.size.height') } }                         || ['owns second']
        'a negated prefixed path keeps no owner without it'       | { not { eq('item.attributes.size.width', 3) } }                       || ['owns second']
        'a negation in a block is not three-valued'               | { item { not { eq('attributes.size.width', 3) } } }                   || ['owns nothing', 'owns second']
        'a to-many prefix matches when one element matches'       | { eq('stock.attributes.size.width', 3) }                              || ['owns second']
        'a to-many prefix with ne'                                | { ne('stock.attributes.size.width', 3) }                              || ['owns first', 'owns second']
        'a negated to-many prefix keeps owners with an element that fails it'  | { not { eq('stock.attributes.size.width', 1) } }        || ['owns second']
        'a negated to-many prefix keeps owners with an element that fails it ' | { not { eq('stock.attributes.size.width', 3) } }        || ['owns first', 'owns second']
    }

    void '#criterion on a path is refused with the reason'() {
        given:
        save(shapes())

        when:
        SimpleJsonPathDoc.withNewSession { SimpleJsonPathOwner.withCriteria(query) }

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message == "Cannot query [${path}] of class [${entity.name}] with [${criterion}]: a path into a property stored as JSON is " +
                'compared with eq, ne, gt, ge, lt, le, between, like, ilike, in, isNull and isNotNull'

        where:
        criterion        | path                           | entity              | query
        'RLike'          | 'item.attributes.size.width'   | SimpleJsonPathOwner | { rlike('item.attributes.size.width', '3') }
        'SizeEquals'     | 'item.tags[0]'                 | SimpleJsonPathOwner | { sizeEq('item.tags[0]', 1) }
        'EqualsProperty' | 'item.attributes.size.width'   | SimpleJsonPathOwner | { eqProperty('item.attributes.size.width', 'label') }
        'EqualsProperty' | 'item.attributes.size.width'   | SimpleJsonPathOwner | { eqProperty('label', 'item.attributes.size.width') }
        'RLike'          | 'attributes.size.width'        | SimpleJsonPathDoc   | { item { rlike('attributes.size.width', '3') } }
    }

    void 'a name that does not lead into a JSON property is still refused by the criteria builder'() {
        when:
        SimpleJsonPathDoc.withNewSession { SimpleJsonPathDoc.withCriteria { eq('name.length', 3) } }

        then:
        IllegalArgumentException e = thrown()
        e.message == "Property [name.length] is not a valid property of class [${SimpleJsonPathDoc.name}]"
    }

    private static void save(List<Map<String, Object>> documents) {
        SimpleJsonPathDoc.withNewSession {
            documents.each { Map<String, Object> properties ->
                new SimpleJsonPathDoc(properties).save(flush: true, failOnError: true)
            }
        }
    }

    private static List<Map<String, Object>> shapes() {
        [
                [name      : 'first',
                 attributes: [size : [width: 3, height: 2], lines: [[code: 'a'], [code: 'b']], grid: [[1, 2], [3, 4]], rank: '10',
                              'unit-price': 9.5, 'my key': 'spaced', 'say "hi"': 'quoted'],
                 tags      : ['a', 'b'],
                 dimensions: new SimpleJsonDimensions(width: 3, height: 2),
                 doc       : new JSONObject('{"a":1,"n":{"b":[1,2]}}'),
                 raw       : '{"r":1}'],
                [name      : 'second',
                 attributes: [size: [width: 1], lines: [[code: 'x']], grid: [[9]], rank: '9'],
                 tags      : ['c'],
                 dimensions: new SimpleJsonDimensions(width: 1, height: 1),
                 doc       : new JSONObject('{"a":2}'),
                 raw       : '{"r":2}'],
                [name: 'empty']
        ]
    }

    private static List<String> names(Closure<List> query) {
        SimpleJsonPathDoc.withNewSession { query.call()*.name.sort() }
    }
}

@Entity
class SimpleJsonPathDoc {

    String name
    Map<String, Object> attributes
    List<String> tags
    SimpleJsonDimensions dimensions
    JSONObject doc
    String raw

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        dimensions type: 'json'
        raw type: 'json'
    }

    static constraints = {
        attributes nullable: true
        tags nullable: true
        dimensions nullable: true
        doc nullable: true
        raw nullable: true
    }
}

@Entity
class SimpleJsonPathOwner {

    String label
    SimpleJsonPathDoc item

    static hasMany = [stock: SimpleJsonPathDoc]

    static constraints = {
        item nullable: true
    }
}
