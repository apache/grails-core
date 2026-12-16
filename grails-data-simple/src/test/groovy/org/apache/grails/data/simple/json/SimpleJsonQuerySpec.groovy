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

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.web.json.JSONObject

/**
 * Queries of the in-memory datastore on a property stored as JSON: its entries hold the JSON document, which a
 * query compares as a whole, matches as text, or tests for null.
 */
class SimpleJsonQuerySpec extends Specification {

    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(SimpleJsonQueried, SimpleJsonQueriedOwner)

    void setup() {
        SimpleJsonQueried.withNewSession {
            new SimpleJsonQueried(name: 'one', attributes: [color: 'red', size: 3], tags: ['a', 'b'], raw: '{"r":1}',
                    dimensions: new SimpleJsonDimensions(width: 1, height: 2), doc: new JSONObject('{"a":1}')).save(flush: true, failOnError: true)
            new SimpleJsonQueried(name: 'two').save(flush: true, failOnError: true)
            new SimpleJsonQueried(name: 'three', attributes: [color: 'blue'], tags: [], raw: '{"r":2}',
                    dimensions: new SimpleJsonDimensions(width: 3, height: 4), doc: new JSONObject('{"a":2}')).save(flush: true, failOnError: true)
        }
    }

    void 'isNull and isNotNull on #property find the entities whose document is null or not'() {
        expect:
        names { SimpleJsonQueried.withCriteria { isNull(property) } } == ['two']
        names { SimpleJsonQueried.withCriteria { isNotNull(property) } } == ['one', 'three']
        names { SimpleJsonQueried."findAllBy${property.capitalize()}IsNull"() } == ['two']
        names { SimpleJsonQueried."findAllBy${property.capitalize()}IsNotNull"() } == ['one', 'three']
        SimpleJsonQueried.withNewSession { SimpleJsonQueried."countBy${property.capitalize()}IsNull"() } == 1

        where:
        property << ['attributes', 'tags', 'raw', 'dimensions', 'doc']
    }

    void '#description compares the whole document'() {
        expect:
        names(query) == expected

        where:
        description                               | query                                                                                       || expected
        'a finder on the JSON text'               | { SimpleJsonQueried.findAllByRaw('{"r":1}') }                                               || ['one']
        'a finder on a list'                      | { SimpleJsonQueried.findAllByTags(['a', 'b']) }                                             || ['one']
        'a finder on an empty list'               | { SimpleJsonQueried.findAllByTags([]) }                                                     || ['three']
        'a finder on a plain object'              | { SimpleJsonQueried.findAllByDimensions(new SimpleJsonDimensions(width: 3, height: 4)) }    || ['three']
        'eq on a map'                             | { SimpleJsonQueried.withCriteria { eq('attributes', [color: 'red', size: 3]) } }            || ['one']
        'eq on a map with its keys in other order' | { SimpleJsonQueried.withCriteria { eq('attributes', [size: 3, color: 'red']) } }           || []
        'eq on a map that is a part of the stored' | { SimpleJsonQueried.withCriteria { eq('attributes', [color: 'red']) } }                   || []
        'eq on a JSONObject'                      | { SimpleJsonQueried.withCriteria { eq('doc', new JSONObject('{"a":2}')) } }                 || ['three']
        'a where query on a list'                 | { SimpleJsonQueried.where { tags == ['a', 'b'] }.list() }                                   || ['one']
        'ne, which keeps the null documents'      | { SimpleJsonQueried.withCriteria { ne('tags', ['a', 'b']) } }                               || ['three', 'two']
        'in'                                      | { SimpleJsonQueried.withCriteria { 'in'('tags', [['a', 'b'], []]) } }                       || ['one', 'three']
    }

    void 'a document no longer matches once the entity is saved with another'() {
        when:
        SimpleJsonQueried.withNewSession {
            SimpleJsonQueried one = SimpleJsonQueried.findByName('one')
            one.tags << 'c'
            one.save(flush: true)
        }

        then:
        names { SimpleJsonQueried.findAllByTags(['a', 'b']) } == []
        names { SimpleJsonQueried.findAllByTags(['a', 'b', 'c']) } == ['one']
    }

    void '#description matches the text of the document'() {
        expect:
        names(query) == expected

        where:
        description | query                                                                                || expected
        'like'      | { SimpleJsonQueried.withCriteria { like('raw', '%"r":1%') } }                        || ['one']
        'ilike'     | { SimpleJsonQueried.withCriteria { ilike('attributes', '%"COLOR":"BLUE"%') } }       || ['three']
        'rlike'     | { SimpleJsonQueried.withCriteria { rlike('attributes', '.*"color":"(red|blue)".*') } } || ['one', 'three']
    }

    void 'a projection of a property stored as JSON gives the values read from the documents'() {
        when:
        List values = SimpleJsonQueried.withNewSession {
            SimpleJsonQueried.withCriteria {
                isNotNull('attributes')
                projections { property('attributes') }
            }
        }

        then:
        values.sort { it.color } == [[color: 'blue'], [color: 'red', size: 3]]
    }

    void 'ordering by a property stored as JSON orders by the values read from the documents'() {
        expect: 'JSON text orders as text, with the null document first'
        SimpleJsonQueried.withNewSession { SimpleJsonQueried.withCriteria { order('raw') }*.name } == ['two', 'one', 'three']

        when: 'the values read are maps'
        SimpleJsonQueried.withNewSession { SimpleJsonQueried.withCriteria { order('attributes') } }

        then: 'they cannot be ordered'
        thrown(IllegalArgumentException)
    }

    void '#criterion on a property stored as JSON is refused with the reason'() {
        when:
        SimpleJsonQueried.withNewSession { SimpleJsonQueried.withCriteria(query) }

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message == "Cannot query property [${property}] of class [${SimpleJsonQueried.name}] with [${criterion}]: it is stored as one JSON document, " +
                'which a query compares as a whole with eq, ne, in, isNull and isNotNull, or matches as text with like, ilike and rlike'

        where:
        criterion                   | property     | query
        'GreaterThan'               | 'attributes' | { gt('attributes', [color: 'a']) }
        'GreaterThanEquals'         | 'raw'        | { ge('raw', '{') }
        'LessThan'                  | 'tags'       | { lt('tags', ['z']) }
        'LessThanEquals'            | 'raw'        | { le('raw', '{') }
        'Between'                   | 'raw'        | { between('raw', 'a', 'z') }
        'SizeEquals'                | 'tags'       | { sizeEq('tags', 2) }
        'SizeGreaterThan'           | 'tags'       | { sizeGt('tags', 1) }
        'GreaterThanProperty'       | 'raw'        | { gtProperty('raw', 'name') }
        'EqualsProperty'            | 'raw'        | { eqProperty('raw', 'name') }
    }

    void '#description on a property stored as JSON of an associated entity compares the values read from the documents'() {
        given:
        SimpleJsonQueried.withNewSession {
            SimpleJsonQueried.list().each { SimpleJsonQueried item ->
                new SimpleJsonQueriedOwner(label: "owner of ${item.name}", item: item).save(flush: true, failOnError: true)
            }
        }

        expect:
        SimpleJsonQueried.withNewSession { SimpleJsonQueriedOwner.withCriteria(query)*.label.sort() } == expected

        where:
        description                       | query                                                             || expected
        'eq on a list'                    | { item { eq('tags', ['a', 'b']) } }                               || ['owner of one']
        'eq on a map'                     | { item { eq('attributes', [color: 'red', size: 3]) } }            || ['owner of one']
        'eq on a map in other key order'  | { item { eq('attributes', [size: 3, color: 'red']) } }            || ['owner of one']
        'isNull'                          | { item { isNull('attributes') } }                                 || ['owner of two']
        'isNotNull'                       | { item { isNotNull('attributes') } }                              || ['owner of one', 'owner of three']
        'like on the JSON text'           | { item { like('raw', '%"r":1%') } }                               || ['owner of one']
    }

    private static List<String> names(Closure<List> query) {
        SimpleJsonQueried.withNewSession { query.call()*.name.sort() }
    }
}

@Entity
class SimpleJsonQueried {

    String name
    Map<String, Object> attributes
    List<String> tags
    String raw
    SimpleJsonDimensions dimensions
    JSONObject doc

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        raw type: 'json'
        dimensions type: 'json'
    }

    static constraints = {
        attributes nullable: true
        tags nullable: true
        raw nullable: true
        dimensions nullable: true
        doc nullable: true
    }
}

@Entity
class SimpleJsonQueriedOwner {

    String label
    SimpleJsonQueried item
}
