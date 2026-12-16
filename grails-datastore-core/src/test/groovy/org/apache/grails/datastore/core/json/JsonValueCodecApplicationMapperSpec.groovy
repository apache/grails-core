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
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.function.Supplier

import com.fasterxml.jackson.annotation.JsonInclude
import spock.lang.Issue
import spock.lang.Specification

import tools.jackson.databind.DefaultTyping
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator

import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.support.GenericApplicationContext

import org.grails.web.json.JSONArray
import org.grails.web.json.JSONObject

/**
 * The codec of an application writes and reads with the application's {@code JsonMapper}: the only or primary
 * {@code JsonMapper} bean, or else Spring Boot's bean {@code jacksonJsonMapper}, looked up when a value is first
 * written or read. Without one it uses a mapper of its own, with the defaults of Jackson 2.
 *
 * <p>The mappers of the beans are told apart by how they name the property {@code unitName}:</p>
 * <pre>
 * beans of the application context                          | mapper used         | member
 * ----------------------------------------------------------|---------------------|-----------
 * no bean factory, or one supplied as null                  | its own             | unitName
 * no JsonMapper bean                                        | its own             | unitName
 * one JsonMapper bean, whatever its name                    | that one            | unit_name
 * two, one of them primary                                  | the primary one     | unit_name
 * two, none primary, one of them named jacksonJsonMapper    | jacksonJsonMapper   | UnitName
 * two, none primary, none named jacksonJsonMapper           | its own             | unitName
 * </pre>
 */
@Issue('https://github.com/apache/grails-core/issues/14594')
class JsonValueCodecApplicationMapperSpec extends Specification {

    private static final Date AT = new Date(1_700_000_000_000L)

    private final List<GenericApplicationContext> contexts = []

    void cleanup() {
        contexts*.close()
    }

    private static Type typeOf(String name) {
        JsonCodecMapperHolder.getDeclaredField(name).genericType
    }

    private static JsonMapper named(Object strategy) {
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies."$strategy").build()
    }

    private GenericApplicationContext context(List<Map<String, Object>> beans) {
        GenericApplicationContext context = new GenericApplicationContext()
        beans.each { Map<String, Object> bean ->
            JsonMapper mapper = named(bean.strategy)
            context.registerBean((String) bean.name, JsonMapper, { -> mapper } as Supplier<JsonMapper>,
                    { BeanDefinition definition -> definition.primary = bean.primary == true } as BeanDefinitionCustomizer)
        }
        context.refresh()
        contexts << context
        context
    }

    private JsonValueCodec codecWith(JsonMapper mapper) {
        new JsonValueCodec({ -> context([]).tap { registerBean('jsonMapper', JsonMapper, { -> mapper } as Supplier<JsonMapper>) } } as Supplier<BeanFactory>)
    }

    void 'the codec of an application writes and reads with #description'() {
        given:
        Supplier<BeanFactory> beanFactory = beans == null ? (Supplier<BeanFactory>) null
                : beans == 'null' ? { -> null } as Supplier<BeanFactory>
                : { -> context(beans) } as Supplier<BeanFactory>
        JsonValueCodec codec = new JsonValueCodec(beanFactory)

        when:
        String json = codec.write(new JsonCodecMapperName(unitName: 'cm'), JsonCodecMapperName)

        then:
        json == "{\"${member}\":\"cm\"}".toString()
        ((JsonCodecMapperName) codec.read(json, JsonCodecMapperName)).unitName == 'cm'
        codec.tree(new JsonCodecMapperName(unitName: 'cm'), JsonCodecMapperName) == [(member): 'cm']

        where:
        description                                                                 | beans                                                                                                                    || member
        'its own mapper without a bean factory'                                     | null                                                                                                                     || 'unitName'
        'its own mapper when the bean factory is supplied as null'                  | 'null'                                                                                                                   || 'unitName'
        'its own mapper without a JsonMapper bean'                                  | []                                                                                                                       || 'unitName'
        'the only JsonMapper bean'                                                  | [[name: 'jsonMapper', strategy: 'SNAKE_CASE']]                                                                           || 'unit_name'
        'the only JsonMapper bean, named as Spring Boot names its own'              | [[name: 'jacksonJsonMapper', strategy: 'SNAKE_CASE']]                                                                    || 'unit_name'
        'the primary one of two JsonMapper beans'                                   | [[name: 'other', strategy: 'UPPER_CAMEL_CASE'], [name: 'jsonMapper', strategy: 'SNAKE_CASE', primary: true]]             || 'unit_name'
        'the primary one of two JsonMapper beans, rather than Spring Boot\'s'       | [[name: 'jacksonJsonMapper', strategy: 'UPPER_CAMEL_CASE'], [name: 'jsonMapper', strategy: 'SNAKE_CASE', primary: true]] || 'unit_name'
        'Spring Boot\'s of two JsonMapper beans of which none is primary'           | [[name: 'jacksonJsonMapper', strategy: 'UPPER_CAMEL_CASE'], [name: 'jsonMapper', strategy: 'SNAKE_CASE']]                || 'UnitName'
        'its own mapper with two JsonMapper beans, none primary nor Spring Boot\'s' | [[name: 'other', strategy: 'UPPER_CAMEL_CASE'], [name: 'jsonMapper', strategy: 'SNAKE_CASE']]                            || 'unitName'
    }

    void 'the application\'s JsonMapper is looked up when a value is first #action, and kept'() {
        given: 'an application context that has no JsonMapper bean yet, as one that is still starting'
        GenericApplicationContext context = context([])
        int lookups = 0
        JsonValueCodec codec = new JsonValueCodec({ -> lookups++; context } as Supplier<BeanFactory>)

        expect:
        lookups == 0

        when: 'the application defines its JsonMapper, and then the first value is written or read'
        JsonMapper snakeCase = named('SNAKE_CASE')
        context.registerBean('jsonMapper', JsonMapper, { -> snakeCase } as Supplier<JsonMapper>)
        first(codec)

        then:
        lookups == 1

        when: 'another JsonMapper bean becomes the primary one'
        JsonMapper upperCamelCase = named('UPPER_CAMEL_CASE')
        context.registerBean('other', JsonMapper, { -> upperCamelCase } as Supplier<JsonMapper>,
                { BeanDefinition definition -> definition.primary = true } as BeanDefinitionCustomizer)

        then: 'the codec keeps the mapper it found'
        codec.write(new JsonCodecMapperName(unitName: 'cm'), JsonCodecMapperName) == '{"unit_name":"cm"}'
        lookups == 1

        where:
        action    | first
        'written' | { JsonValueCodec target -> target.write(new JsonCodecMapperName(unitName: 'cm'), JsonCodecMapperName) }
        'read'    | { JsonValueCodec target -> target.read('{"unit_name":"cm"}', JsonCodecMapperName) }
        'copied'  | { JsonValueCodec target -> target.copy(new JsonCodecMapperName(unitName: 'cm'), JsonCodecMapperName) }
        'a tree'  | { JsonValueCodec target -> target.tree(new JsonCodecMapperName(unitName: 'cm'), JsonCodecMapperName) }
    }

    void 'a String, a JSON element and null are not written by the application\'s JsonMapper'() {
        given: 'a mapper that leaves out null members, renames properties and writes the type of every value'
        JsonValueCodec codec = codecWith(JsonMapper.builder()
                .changeDefaultPropertyInclusion { it.withValueInclusion(JsonInclude.Include.NON_NULL).withContentInclusion(JsonInclude.Include.NON_NULL) }
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .activateDefaultTyping(BasicPolymorphicTypeValidator.builder().allowIfBaseType(Object).build(), DefaultTyping.NON_FINAL)
                .build())
        JSONObject object = new JSONObject('{"aName":1,"none":null,"list":[1,{"b":2}]}')

        expect: 'a String is the document itself'
        codec.write('{"aName": 1, "none": null}', typeOf('raw')) == '{"aName": 1, "none": null}'
        codec.read('{"aName": 1, "none": null}', typeOf('raw')) == '{"aName": 1, "none": null}'
        codec.tree('{"aName": 1, "none": null}', typeOf('raw')) == [aName: 1, none: null]

        and: 'a JSON element writes itself and is read through its text'
        codec.write(object, JSONObject) == '{"aName":1,"none":null,"list":[1,{"b":2}]}'
        codec.read('{"aName":1,"none":null,"list":[1,{"b":2}]}', JSONObject) == object
        codec.read('[1,{"b":2}]', JSONArray) == new JSONArray('[1,{"b":2}]')

        and: 'null is null'
        codec.write(null, typeOf('item')) == null
        codec.read(null, typeOf('item')) == null
        codec.tree(null, typeOf('item')) == null
        codec.copy(null, typeOf('item')) == null
    }

    /**
     * What the settings of an application's mapper do to a value: the document written, the value read back from
     * it, whether the copy writes the same document (which is how a datastore tells that a value did not change),
     * and the tree a query reads a path from, which is the document as it is stored.
     */
    void 'with #setting, #name is written as #written'() {
        given:
        JsonValueCodec codec = setting == 'its own mapper' ? new JsonValueCodec() : codecWith(MAPPERS[setting]())
        Object value = VALUES[name]()

        when:
        String json = codec.write(value, typeOf(name))

        then:
        json == written
        comparable(codec.read(json, typeOf(name))) == readBack
        codec.write(codec.copy(value, typeOf(name)), typeOf(name)) == json
        codec.tree(value, typeOf(name)) == tree

        where:
        setting               | name         || written                                                                                                                                                                                                                                                                                                                                                                                                 | readBack                                                                                                                                                                                   | tree
        'its own mapper'      | 'attributes' || '{"text":"a","date":1700000000000,"localDate":[2020,1,2],"decimal":9.75,"kind":"LARGE","none":null,"set":["x"],"nested":{"camelKey":1,"b":2},"zeta":1,"alpha":2}'                                                                                                                                                                                                                                       | [text: 'a', date: 1700000000000, localDate: [2020, 1, 2], decimal: 9.75d, kind: 'LARGE', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]                           | [text: 'a', date: 1700000000000, localDate: [2020, 1, 2], decimal: 9.75d, kind: 'LARGE', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]
        'its own mapper'      | 'item'       || '{"unitName":"cm","unitWidth":1.5,"since":[2020,1,2],"at":1700000000000,"nothing":null,"kind":"LARGE"}'                                                                                                                                                                                                                                                                                                 | ITEM                                                                                                                                                                                       | [unitName: 'cm', unitWidth: 1.5d, since: [2020, 1, 2], at: 1700000000000, nothing: null, kind: 'LARGE']
        'its own mapper'      | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
        'Jackson\'s defaults' | 'attributes' || '{"text":"a","date":"2023-11-14T22:13:20.000Z","localDate":"2020-01-02","decimal":9.75,"kind":"large!","none":null,"set":["x"],"nested":{"camelKey":1,"b":2},"zeta":1,"alpha":2}'                                                                                                                                                                                                                       | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]             | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]
        'Jackson\'s defaults' | 'item'       || '{"at":"2023-11-14T22:13:20.000Z","kind":"large!","nothing":null,"since":"2020-01-02","unitName":"cm","unitWidth":1.5}'                                                                                                                                                                                                                                                                                 | ITEM                                                                                                                                                                                       | [at: '2023-11-14T22:13:20.000Z', kind: 'large!', nothing: null, since: '2020-01-02', unitName: 'cm', unitWidth: 1.5d]
        'Jackson\'s defaults' | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
        'non-null inclusion'  | 'attributes' || '{"text":"a","date":"2023-11-14T22:13:20.000Z","localDate":"2020-01-02","decimal":9.75,"kind":"large!","set":["x"],"nested":{"camelKey":1,"b":2},"zeta":1,"alpha":2}'                                                                                                                                                                                                                                   | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]                         | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]
        'non-null inclusion'  | 'item'       || '{"at":"2023-11-14T22:13:20.000Z","kind":"large!","since":"2020-01-02","unitName":"cm","unitWidth":1.5}'                                                                                                                                                                                                                                                                                                | ITEM                                                                                                                                                                                       | [at: '2023-11-14T22:13:20.000Z', kind: 'large!', since: '2020-01-02', unitName: 'cm', unitWidth: 1.5d]
        'non-null inclusion'  | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
        'a naming strategy'   | 'attributes' || '{"text":"a","date":"2023-11-14T22:13:20.000Z","localDate":"2020-01-02","decimal":9.75,"kind":"large!","none":null,"set":["x"],"nested":{"camelKey":1,"b":2},"zeta":1,"alpha":2}'                                                                                                                                                                                                                       | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]             | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]
        'a naming strategy'   | 'item'       || '{"at":"2023-11-14T22:13:20.000Z","kind":"large!","nothing":null,"since":"2020-01-02","unit_name":"cm","unit_width":1.5}'                                                                                                                                                                                                                                                                               | ITEM                                                                                                                                                                                       | [at: '2023-11-14T22:13:20.000Z', kind: 'large!', nothing: null, since: '2020-01-02', unit_name: 'cm', unit_width: 1.5d]
        'a naming strategy'   | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
        'a date format'       | 'attributes' || '{"text":"a","date":"2023-11-14","localDate":"2020-01-02","decimal":9.75,"kind":"large!","none":null,"set":["x"],"nested":{"camelKey":1,"b":2},"zeta":1,"alpha":2}'                                                                                                                                                                                                                                     | [text: 'a', date: '2023-11-14', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]                           | [text: 'a', date: '2023-11-14', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]
        'a date format'       | 'item'       || '{"at":"2023-11-14","kind":"large!","nothing":null,"since":"2020-01-02","unitName":"cm","unitWidth":1.5}'                                                                                                                                                                                                                                                                                               | ITEM + [at: MIDNIGHT]                                                                                                                                                                      | [at: '2023-11-14', kind: 'large!', nothing: null, since: '2020-01-02', unitName: 'cm', unitWidth: 1.5d]
        'a date format'       | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
        'sorted map keys'     | 'attributes' || '{"alpha":2,"date":"2023-11-14T22:13:20.000Z","decimal":9.75,"kind":"large!","localDate":"2020-01-02","nested":{"b":2,"camelKey":1},"none":null,"set":["x"],"text":"a","zeta":1}'                                                                                                                                                                                                                       | [alpha: 2, date: '2023-11-14T22:13:20.000Z', decimal: 9.75d, kind: 'large!', localDate: '2020-01-02', nested: [b: 2, camelKey: 1], none: null, set: ['x'], text: 'a', zeta: 1]             | [alpha: 2, date: '2023-11-14T22:13:20.000Z', decimal: 9.75d, kind: 'large!', localDate: '2020-01-02', nested: [b: 2, camelKey: 1], none: null, set: ['x'], text: 'a', zeta: 1]
        'sorted map keys'     | 'item'       || '{"at":"2023-11-14T22:13:20.000Z","kind":"large!","nothing":null,"since":"2020-01-02","unitName":"cm","unitWidth":1.5}'                                                                                                                                                                                                                                                                                 | ITEM                                                                                                                                                                                       | [at: '2023-11-14T22:13:20.000Z', kind: 'large!', nothing: null, since: '2020-01-02', unitName: 'cm', unitWidth: 1.5d]
        'sorted map keys'     | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
        'default typing'      | 'attributes' || '["java.util.LinkedHashMap",{"text":"a","date":["java.util.Date","2023-11-14T22:13:20.000Z"],"localDate":["java.time.LocalDate","2020-01-02"],"decimal":["java.math.BigDecimal",9.75],"kind":["org.apache.grails.datastore.core.json.JsonCodecMapperKind","large!"],"none":null,"set":["java.util.LinkedHashSet",["x"]],"nested":["java.util.LinkedHashMap",{"camelKey":1,"b":2}],"zeta":1,"alpha":2}]' | [text: 'a', date: AT, localDate: LocalDate.of(2020, 1, 2), decimal: 9.75G, kind: JsonCodecMapperKind.LARGE, none: null, set: ['x'] as Set, nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2] | ['java.util.LinkedHashMap', [text: 'a', date: ['java.util.Date', '2023-11-14T22:13:20.000Z'], localDate: ['java.time.LocalDate', '2020-01-02'], decimal: ['java.math.BigDecimal', 9.75d], kind: [JsonCodecMapperKind.name, 'large!'], none: null, set: ['java.util.LinkedHashSet', ['x']], nested: ['java.util.LinkedHashMap', [camelKey: 1, b: 2]], zeta: 1, alpha: 2]]
        'default typing'      | 'item'       || '["org.apache.grails.datastore.core.json.JsonCodecMapperItem",{"at":["java.util.Date","2023-11-14T22:13:20.000Z"],"kind":"large!","nothing":null,"since":"2020-01-02","unitName":"cm","unitWidth":["java.math.BigDecimal",1.5]}]'                                                                                                                                                                       | ITEM                                                                                                                                                                                       | [JsonCodecMapperItem.name, [at: ['java.util.Date', '2023-11-14T22:13:20.000Z'], kind: 'large!', nothing: null, since: '2020-01-02', unitName: 'cm', unitWidth: ['java.math.BigDecimal', 1.5d]]]
        'default typing'      | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
        'indented output'     | 'attributes' || INDENTED_ATTRIBUTES                                                                                                                                                                                                                                                                                                                                                                                     | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]             | [text: 'a', date: '2023-11-14T22:13:20.000Z', localDate: '2020-01-02', decimal: 9.75d, kind: 'large!', none: null, set: ['x'], nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]
        'indented output'     | 'item'       || INDENTED_ITEM                                                                                                                                                                                                                                                                                                                                                                                           | ITEM                                                                                                                                                                                       | [at: '2023-11-14T22:13:20.000Z', kind: 'large!', nothing: null, since: '2020-01-02', unitName: 'cm', unitWidth: 1.5d]
        'indented output'     | 'raw'        || RAW                                                                                                                                                                                                                                                                                                                                                                                                     | RAW                                                                                                                                                                                        | RAW_TREE
    }

    private static final Map<String, Closure<JsonMapper>> MAPPERS = [
            'Jackson\'s defaults': { -> JsonMapper.builder().build() },
            'non-null inclusion' : { ->
                JsonMapper.builder().changeDefaultPropertyInclusion {
                    it.withValueInclusion(JsonInclude.Include.NON_NULL).withContentInclusion(JsonInclude.Include.NON_NULL)
                }.build()
            },
            'a naming strategy'  : { -> named('SNAKE_CASE') },
            'a date format'      : { ->
                JsonMapper.builder().defaultDateFormat(new SimpleDateFormat('yyyy-MM-dd').tap { timeZone = TimeZone.getTimeZone('UTC') }).build()
            },
            'sorted map keys'    : { -> JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build() },
            'default typing'     : { ->
                JsonMapper.builder().activateDefaultTyping(BasicPolymorphicTypeValidator.builder().allowIfBaseType(Object).build(), DefaultTyping.NON_FINAL).build()
            },
            'indented output'    : { -> JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build() },
    ]

    private static final Map<String, Closure<Object>> VALUES = [
            attributes: { ->
                [text: 'a', date: AT, localDate: LocalDate.of(2020, 1, 2), decimal: 9.75G, kind: JsonCodecMapperKind.LARGE, none: null,
                 set: ['x'] as Set, nested: [camelKey: 1, b: 2], zeta: 1, alpha: 2]
            },
            item      : { -> new JsonCodecMapperItem(unitName: 'cm', unitWidth: 1.5G, since: LocalDate.of(2020, 1, 2), at: AT, kind: JsonCodecMapperKind.LARGE) },
            raw       : { -> RAW }
    ]

    private static final String RAW = '{"k":1,"n":{"m":[1,"a"]},"none":null}'

    private static final Map<String, Object> RAW_TREE = [k: 1, n: [m: [1, 'a']], none: null]

    private static final Map<String, Object> ITEM = [unitName: 'cm', unitWidth: 1.5G, since: LocalDate.of(2020, 1, 2), at: AT, nothing: null, kind: JsonCodecMapperKind.LARGE]

    private static final Date MIDNIGHT = Date.from(LocalDate.of(2023, 11, 14).atStartOfDay(ZoneOffset.UTC).toInstant())

    private static final String INDENTED_ATTRIBUTES = '''{
  "text" : "a",
  "date" : "2023-11-14T22:13:20.000Z",
  "localDate" : "2020-01-02",
  "decimal" : 9.75,
  "kind" : "large!",
  "none" : null,
  "set" : [ "x" ],
  "nested" : {
    "camelKey" : 1,
    "b" : 2
  },
  "zeta" : 1,
  "alpha" : 2
}'''

    private static final String INDENTED_ITEM = '''{
  "at" : "2023-11-14T22:13:20.000Z",
  "kind" : "large!",
  "nothing" : null,
  "since" : "2020-01-02",
  "unitName" : "cm",
  "unitWidth" : 1.5
}'''

    /**
     * An item compared by its properties, as its class has no equals method.
     */
    private static Object comparable(Object value) {
        value instanceof JsonCodecMapperItem ? [unitName: value.unitName, unitWidth: value.unitWidth, since: value.since, at: value.at,
                                                nothing: value.nothing, kind: value.kind] : value
    }
}

class JsonCodecMapperHolder {
    Map<String, Object> attributes
    JsonCodecMapperItem item
    String raw
}

class JsonCodecMapperName {
    String unitName
}

class JsonCodecMapperItem {
    String unitName
    BigDecimal unitWidth
    LocalDate since
    Date at
    String nothing
    JsonCodecMapperKind kind
}

enum JsonCodecMapperKind {
    LARGE

    @Override
    String toString() {
        'large!'
    }
}
