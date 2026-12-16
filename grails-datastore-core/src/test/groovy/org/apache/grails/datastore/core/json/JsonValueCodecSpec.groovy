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

import java.lang.reflect.Type
import java.time.LocalDate

import grails.gorm.annotation.Entity
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.web.json.JSONArray
import org.grails.web.json.JSONElement
import org.grails.web.json.JSONObject

class JsonValueCodecSpec extends Specification {

    JsonValueCodec codec = new JsonValueCodec()

    private static PersistentEntity entity() {
        def context = new KeyValueMappingContext('test')
        def entity = context.addPersistentEntity(JsonCodecOrder)
        context.initialize()
        entity
    }

    private static Type typeOf(String name) {
        JsonValueCodec.typeOf(entity().getPropertyByName(name))
    }

    def "the type of a property keeps its type arguments"() {
        expect:
        typeOf('lines').typeName == "java.util.List<${JsonCodecLine.name}>"
        typeOf('byCode').typeName == "java.util.Map<java.lang.String, ${JsonCodecLine.name}>"
        typeOf('address') == JsonCodecAddress
    }

    @Unroll
    def "#name is written as #json"() {
        expect:
        codec.write(value, typeOf(name)) == json

        where:
        name         | value                                                     || json
        'attributes' | [color: 'red', size: 3, tags: ['a', 'b'], nested: [x: 1]] || '{"color":"red","size":3,"tags":["a","b"],"nested":{"x":1}}'
        'attributes' | [:]                                                       || '{}'
        'tags'       | ['a', 'b']                                                || '["a","b"]'
        'tags'       | []                                                        || '[]'
        'address'    | new JsonCodecAddress(street: 'Main', number: 4)           || '{"street":"Main","number":4,"since":null,"line":null}'
        'lines'      | [new JsonCodecLine(code: 'x', quantity: 2)]               || '[{"code":"x","quantity":2}]'
        'attributes' | null                                                      || null
    }

    def "a map reads back with the JSON types of its values"() {
        when:
        Map result = (Map) codec.read('{"color":"red","size":3,"price":1.5,"on":true,"none":null,"tags":["a"],"nested":{"x":1}}', typeOf('attributes'))

        then:
        result == [color: 'red', size: 3, price: 1.5d, on: true, none: null, tags: ['a'], nested: [x: 1]]
        result.size instanceof Integer
        result.price instanceof Double
        result.tags instanceof List
        result.nested instanceof Map
        result.keySet() as List == ['color', 'size', 'price', 'on', 'none', 'tags', 'nested']
    }

    def "a number too large for an int reads back as a long, and one too large for a long as a BigInteger"() {
        when:
        Map result = (Map) codec.read('{"a":3000000000,"b":30000000000000000000}', typeOf('attributes'))

        then:
        result.a == 3000000000L
        result.a instanceof Long
        result.b == 30000000000000000000G
        result.b instanceof BigInteger
    }

    def "the elements of a collection and the values of a map read back as the declared type"() {
        when:
        List lines = (List) codec.read('[{"code":"x","quantity":2}]', typeOf('lines'))
        Map byCode = (Map) codec.read('{"x":{"code":"x","quantity":2}}', typeOf('byCode'))
        Set labels = (Set) codec.read('["a","b","a"]', typeOf('labels'))

        then:
        lines[0] instanceof JsonCodecLine
        lines[0].code == 'x'
        lines[0].quantity == 2
        byCode.x instanceof JsonCodecLine
        labels == ['a', 'b'] as Set
    }

    def "a plain object reads back as its class, with its nested objects and dates"() {
        given:
        def address = new JsonCodecAddress(street: 'Main', number: 4, since: LocalDate.of(2020, 1, 2),
                line: new JsonCodecLine(code: 'x', quantity: 2))

        when:
        String json = codec.write(address, typeOf('address'))
        JsonCodecAddress result = (JsonCodecAddress) codec.read(json, typeOf('address'))

        then:
        result.street == 'Main'
        result.number == 4
        result.since == LocalDate.of(2020, 1, 2)
        result.line.code == 'x'
        result.line.quantity == 2
    }

    def "a String property holds the JSON document itself"() {
        expect:
        codec.write('{"a": 1}', typeOf('raw')) == '{"a": 1}'
        codec.read('{"a": 1}', typeOf('raw')) == '{"a": 1}'
        codec.copy('{"a": 1}', typeOf('raw')) == '{"a": 1}'
    }

    def "a JSON element of Grails is written by itself and read back as an element, with nested elements"() {
        given:
        JSONObject object = new JSONObject('{"a":1,"none":null,"list":[1,{"b":2}],"nested":{"c":"d"}}')

        when:
        String json = codec.write(object, JSONObject)
        JSONObject result = (JSONObject) codec.read(json, JSONObject)

        then:
        new JSONObject(json) == object
        result == object
        !result.is(object)
        result.a == 1
        result.isNull('none')
        result.list instanceof JSONArray
        result.list[1] instanceof JSONObject
        result.nested instanceof JSONObject
    }

    def "an array of Grails is read back as an array"() {
        expect:
        codec.write(new JSONArray('[1,"a",{"b":2}]'), JSONArray) == '[1,"a",{"b":2}]'
        codec.read('[1,"a",{"b":2}]', JSONArray) == new JSONArray('[1,"a",{"b":2}]')
        codec.read('[1,"a",{"b":2}]', JSONArray) instanceof JSONArray
    }

    @Unroll
    def "a property declared as JSONElement reads #json back as a #type.simpleName"() {
        expect:
        type.isInstance(codec.read(json, JSONElement))

        where:
        json        | type
        '{"a":1}'   | JSONObject
        ' [1,2]'    | JSONArray
    }

    def "an element parsed from text, with its null marker, is written although the property is declared as a map"() {
        given:
        Map parsed = new JSONObject('{"a":null,"b":[null]}')

        expect:
        codec.write(parsed, typeOf('attributes')) == '{"a":null,"b":[null]}'
        codec.read('{"a":null,"b":[null]}', typeOf('attributes')) == [a: null, b: [null]]
    }

    def "text that is not JSON is rejected for an element with the type in the message"() {
        when:
        codec.read('{"a":', JSONObject)

        then:
        IllegalArgumentException e = thrown()
        e.message.startsWith("Could not read JSON as [${JSONObject.name}]")
    }

    def "only the JSON types of Grails are JSON elements"() {
        expect:
        JsonValueCodec.isJsonElementType(type) == expected

        where:
        type          | expected
        JSONObject    | true
        JSONArray     | true
        JSONElement   | true
        Map           | false
        LinkedHashMap | false
        String        | false
        null          | false
    }

    def "a null document reads as null, and so does the JSON null"() {
        expect:
        codec.read(null, typeOf('attributes')) == null
        codec.read('null', typeOf('attributes')) == null
    }

    def "a copy is equal to the value and shares no state with it"() {
        given:
        Map value = [tags: ['a'], nested: [x: 1]]

        when:
        Map copy = (Map) codec.copy(value, typeOf('attributes'))
        copy.tags << 'b'
        copy.nested.x = 2

        then:
        value == [tags: ['a'], nested: [x: 1]]
        copy == [tags: ['a', 'b'], nested: [x: 2]]
        codec.copy(null, typeOf('attributes')) == null
    }

    def "a document that is not JSON, or not of the declared type, is rejected with the type in the message"() {
        when:
        codec.read(json, typeOf(name))

        then:
        IllegalArgumentException e = thrown()
        e.message.startsWith("Could not read JSON as [${typeName}]")

        where:
        name         | json        | typeName
        'attributes' | '{"a":'     | 'java.util.Map<java.lang.String, java.lang.Object>'
        'attributes' | '[1,2]'     | 'java.util.Map<java.lang.String, java.lang.Object>'
        'address'    | '"a text"'  | JsonCodecAddress.name
    }

    def "a value Jackson cannot write is rejected with its class in the message"() {
        when:
        codec.write([self: new JsonCodecCycle()], typeOf('attributes'))

        then:
        IllegalArgumentException e = thrown()
        e.message.startsWith('Could not write a value of type [java.util.LinkedHashMap] as JSON')
    }
}

@Entity
class JsonCodecOrder {
    Long id
    Map<String, Object> attributes
    List<String> tags
    Set<String> labels
    List<JsonCodecLine> lines
    Map<String, JsonCodecLine> byCode
    JsonCodecAddress address
    String raw

    static mapping = {
        raw type: 'json'
        attributes type: 'json'
        tags type: 'json'
        labels type: 'json'
        lines type: 'json'
        byCode type: 'json'
        address type: 'json'
    }
}

class JsonCodecLine {
    String code
    Integer quantity
}

class JsonCodecAddress {
    String street
    Integer number
    LocalDate since
    JsonCodecLine line
}

class JsonCodecCycle {
    JsonCodecCycle getSelf() {
        this
    }
}
