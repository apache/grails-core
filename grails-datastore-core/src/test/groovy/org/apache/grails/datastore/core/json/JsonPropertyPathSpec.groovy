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
package org.apache.grails.datastore.core.json

import grails.gorm.annotation.Entity
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.PersistentEntity

class JsonPropertyPathSpec extends Specification {

    @Shared PersistentEntity book
    @Shared JsonValueCodec codec = new JsonValueCodec()

    void setupSpec() {
        def context = new KeyValueMappingContext('test')
        book = context.addPersistentEntity(JsonPathBook)
        context.addPersistentEntity(JsonPathAuthor)
        context.initialize()
    }

    @Unroll
    def "#path leads into #property as #jsonPath"() {
        when:
        JsonPropertyPath resolved = JsonPropertyPath.resolve(book, path)

        then:
        resolved.property.name == property
        resolved.associationPath == associations
        resolved.segments == segments
        resolved.jsonPath == jsonPath

        where:
        path                        | property     | associations | segments                 | jsonPath
        'attributes.color'          | 'attributes' | ''           | ['color']                | '$.color'
        'attributes.size.width'     | 'attributes' | ''           | ['size', 'width']        | '$.size.width'
        'tags[0]'                   | 'tags'       | ''           | [0]                      | '$[0]'
        'attributes.lines[1].code'  | 'attributes' | ''           | ['lines', 1, 'code']     | '$.lines[1].code'
        'attributes.grid[1][2]'     | 'attributes' | ''           | ['grid', 1, 2]           | '$.grid[1][2]'
        'attributes.unit-price'     | 'attributes' | ''           | ['unit-price']           | '$."unit-price"'
        'attributes.say "hi"'       | 'attributes' | ''           | ['say "hi"']             | '$."say \\"hi\\""'
        'author.profile.city'       | 'profile'    | 'author'     | ['city']                 | '$.city'
        'author.mentor.profile.a.b' | 'profile'    | 'author.mentor' | ['a', 'b']            | '$.a.b'
    }

    @Unroll
    def "#path does not lead into a json property"() {
        expect:
        JsonPropertyPath.resolve(book, path) == null

        where:
        path << ['attributes', 'title', 'author', 'author.name', 'author.profile', 'missing.color', 'title.length',
                 'attributes.', 'tags[x]', 'tags[-1]', 'tags[0', 'tags[]', 'attributes.lines[1]x', 'author[0].profile.city',
                 'attributes..color', null]
    }

    def "no entity gives no path"() {
        expect:
        JsonPropertyPath.resolve(null, 'attributes.color') == null
    }

    @Unroll
    def "the scalar at #path of the document is #expected"() {
        given:
        Object document = codec.tree([color: 'red', size: 3, price: 1.5, on: true, none: null, nested: [x: 1],
                                      lines: [[code: 'a'], [code: 'b']], grid: [[1, 2], [3, 4]]], Map)

        expect:
        JsonPropertyPath.resolve(book, "attributes.${path}").readScalar(document) == expected

        where:
        path            || expected
        'color'         || 'red'
        'size'          || 3
        'price'         || 1.5d
        'on'            || true
        'none'          || null
        'missing'       || null
        'nested'        || null
        'nested.x'      || 1
        'nested.x.y'    || null
        'lines'         || null
        'lines[1].code' || 'b'
        'lines[2].code' || null
        'grid[1][0]'    || 3
        'color[0]'      || null
        'lines.code'    || null
    }

    def "a null document has no scalar"() {
        expect:
        JsonPropertyPath.resolve(book, 'attributes.color').readScalar(null) == null
    }

    def "the tree of a value made of plain classes is maps, lists and scalars"() {
        expect:
        codec.tree(new JsonPathProfile(city: 'Oslo', visits: [1, 2]), JsonPathProfile) == [city: 'Oslo', visits: [1, 2]]
        codec.tree(null, JsonPathProfile) == null
        codec.tree('{"a":[1]}', String) == [a: [1]]
    }

    @Unroll
    def "a criterion value #value is compared as #expected"() {
        expect:
        JsonPropertyPath.comparisonValue(value) == expected
        JsonPropertyPath.comparisonValue(value)?.getClass() == type

        where:
        value            || expected | type
        'red'            || 'red'    | String
        "r${'ed'}"       || 'red'    | String
        3                || 3.0d     | Double
        3L               || 3.0d     | Double
        1.5              || 1.5d     | Double
        1.5f             || 1.5d     | Double
        true             || 'true'   | String
        false            || 'false'  | String
        JsonPathKind.NEW || 'NEW'    | String
        null             || null     | null
    }

    @Unroll
    def "the scalar #scalar is compared #mode as #expected"() {
        expect:
        JsonPropertyPath.comparableScalar(scalar, numeric) == expected

        where:
        scalar     | numeric || expected
        3          | true    || 3.0d
        3.0d       | true    || 3.0d
        '3'        | true    || 3.0d
        ' 3 '      | true    || 3.0d
        '-1.5e2'   | true    || -150.0d
        '.5'       | true    || 0.5d
        'NaN'      | true    || null
        'Infinity' | true    || null
        '1d'       | true    || null
        '0x10'     | true    || null
        '3 4'      | true    || null
        'abc'      | true    || null
        true       | true    || null
        null       | true    || null
        3          | false   || '3'
        1.5d       | false   || '1.5'
        true       | false   || 'true'
        'red'      | false   || 'red'
        null       | false   || null

        mode = numeric ? 'with a number' : 'with a text'
    }

    def "a path prints its property and its json path"() {
        expect:
        JsonPropertyPath.resolve(book, 'author.profile.city').toString() == 'author.profile $.city'
        JsonPropertyPath.resolve(book, 'tags[0]').toString() == 'tags $[0]'
    }
}

@Entity
class JsonPathBook {
    Long id
    String title
    Map<String, Object> attributes
    List<String> tags
    JsonPathAuthor author

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
    }
}

@Entity
class JsonPathAuthor {
    Long id
    String name
    JsonPathProfile profile
    JsonPathAuthor mentor

    static mapping = {
        profile type: 'json'
    }
}

class JsonPathProfile {
    String city
    List<Integer> visits
}

enum JsonPathKind {
    NEW
}
