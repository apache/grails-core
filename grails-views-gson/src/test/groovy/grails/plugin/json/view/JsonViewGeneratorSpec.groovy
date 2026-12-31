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
package grails.plugin.json.view

import java.sql.Timestamp
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

import groovy.json.JsonException
import groovy.json.JsonGenerator

import spock.lang.Specification

import grails.plugin.json.converters.InstantJsonConverter

/**
 * The generator of JSON views writes the same JSON as Groovy's own generator with the same options.
 */
class JsonViewGeneratorSpec extends Specification {

    void 'a value #value of type #value.class.simpleName is written as Groovy writes it'() {
        given:
        JsonGenerator.Options options = new JsonGenerator.Options()
        JsonGenerator expected = options.build()
        JsonGenerator generator = new JsonViewGenerator(options)

        expect: 'on its own, and nested in the objects and arrays that a map or a list becomes'
        generator.toJson(value) == expected.toJson(value)
        generator.toJson([a: value, b: [value, [c: value]]]) == expected.toJson([a: value, b: [value, [c: value]]])

        where:
        value << [
                0, 1, -1, 42, Integer.MIN_VALUE, Integer.MAX_VALUE,
                0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE,
                (short) -7, (byte) 127, (byte) -128,
                0.0d, -0.0d, 1.5d, 1e300d, Double.MIN_VALUE, 0.1f, 3e10f,
                1.10, 1.1, new BigDecimal('1E+20'), new BigDecimal('0E-10'), 12345678901234567890123G,
                true, false,
                '', 'Ada', ' ', '~', 'a "quoted" word', 'back\\slash', 'line\nbreak\ttab', '\u0001', '\u007f',
                'caf\u00e9', '\u65e5\u672c', '\ud83d\ude00', '</script>', "GString ${1 + 1}",
                new Date(1718461845123L), new Timestamp(1718461845123L), 'c' as char
        ]
    }

    void 'text is escaped as Groovy escapes it when unicode escaping is disabled'() {
        given:
        JsonGenerator.Options options = new JsonGenerator.Options().disableUnicodeEscaping()

        expect:
        new JsonViewGenerator(options).toJson(text) == options.build().toJson(text)

        where:
        text << ['Ada', '\u007f', 'caf\u00e9', '\u65e5\u672c \ud83d\ude00', 'a "b"', 'a\\b', 'a\nb', '\u0001']
    }

    void 'an array of #array.class.componentType is written as Groovy writes it'() {
        given:
        JsonGenerator.Options options = new JsonGenerator.Options()

        expect:
        new JsonViewGenerator(options).toJson(array) == options.build().toJson(array)

        where:
        array << [
                [1, 0, -5] as int[], [] as int[], [7L, -1L] as long[], [1.5d, -0.0d, Double.NaN] as double[],
                [0.1f, 2f] as float[], [1, 2] as short[], [3, -4] as byte[], [true, false] as boolean[],
                ['a', '"'] as char[], ['x', 1, null] as Object[], ['x', 'y'] as String[]
        ]
    }

    void '#value.class.simpleName #value is rejected on its own and in a list, since JSON cannot represent it'() {
        given:
        JsonGenerator generator = new JsonViewGenerator(new JsonGenerator.Options())

        when:
        generator.toJson(value)

        then:
        thrown(JsonException)

        when:
        generator.toJson([value])

        then:
        thrown(JsonException)

        where:
        value << [Double.NaN, Double.POSITIVE_INFINITY, Float.NaN, Float.NEGATIVE_INFINITY]
    }

    void 'a converter registered for #type.simpleName is applied'() {
        given:
        JsonGenerator.Options options = new JsonGenerator.Options().addConverter(type) { Object v -> "<$v>".toString() }
        JsonGenerator generator = new JsonViewGenerator(options)

        expect:
        generator.toJson(value) == "\"<$value>\""
        generator.toJson([a: value]) == "{\"a\":\"<$value>\"}"

        where:
        type       | value
        String     | 'Ada'
        Integer    | 42
        Long       | 42L
        BigDecimal | 1.5
        Boolean    | true
        Number     | 42
        Date       | new Date(0)
    }

    void 'a converter that starts to handle #type.simpleName after the generator is created is applied to it'() {
        given:
        ToggleableJsonConverter converter = new ToggleableJsonConverter(type: type)
        JsonGenerator.Options options = new JsonGenerator.Options()
                .addConverter(new InstantJsonConverter())
                .addConverter(converter)
        JsonGenerator expected = options.build()
        JsonGenerator generator = new JsonViewGenerator(options)
        Map nested = [a: value, b: [value, [c: value]]]

        expect:
        generator.toJson(value) == expected.toJson(value)
        generator.toJson(nested) == expected.toJson(nested)

        when:
        converter.enabled = true

        then:
        generator.toJson(value) == '"converted"'
        generator.toJson(value) == expected.toJson(value)
        generator.toJson(nested) == '{"a":"converted","b":["converted",{"c":"converted"}]}'
        generator.toJson(nested) == expected.toJson(nested)

        when:
        converter.enabled = false

        then:
        generator.toJson(value) == expected.toJson(value)
        generator.toJson(nested) == expected.toJson(nested)

        where:
        type    | value
        Date    | new Date(0)
        String  | 'Ada'
        Integer | 42
        Boolean | true
    }

    void 'the excluded types, names and nulls of the options are left out'() {
        given:
        JsonGenerator.Options options = new JsonGenerator.Options()
                .excludeNulls()
                .excludeFieldsByType(Integer)
                .excludeFieldsByName('secret')
        JsonGenerator expected = options.build()
        JsonGenerator generator = new JsonViewGenerator(options)
        Map value = [name: 'Ada', count: 42, total: 42L, secret: 's', nothing: null, list: [1, 2L, null]]

        expect:
        generator.toJson(value) == '{"name":"Ada","total":42,"list":[2]}'
        generator.toJson(value) == expected.toJson(value)
        generator.toJson(42) == expected.toJson(42)
        generator.toJson((Object) null) == expected.toJson((Object) null)
        generator.isExcludingValues(null)
        generator.isExcludingValues(42)
        !generator.isExcludingValues(42L)
    }

    void 'a subclass can look converters up in a field that it initializes'() {
        given:
        JsonGenerator generator = new CustomConverterGenerator(new JsonGenerator.Options())

        expect:
        generator.toJson([amount: 7]) == '{"amount":7}'
        generator.toJson(7) == '7'

        when:
        generator.custom[Integer] = new ToggleableJsonConverter(type: Integer, enabled: true)

        then:
        generator.toJson([amount: 7]) == '{"amount":"converted"}'
        generator.toJson(7) == '"converted"'
        generator.toJson([amount: 7L]) == '{"amount":7}'
    }

    void 'a subclass can exclude values, both on their own and nested'() {
        given:
        JsonGenerator generator = new HiddenValueGenerator(new JsonGenerator.Options())

        expect:
        generator.toJson('hidden') == ''
        generator.toJson([message: 'hidden']) == '{}'
        generator.toJson('visible') == '"visible"'
        generator.toJson([message: 'visible']) == '{"message":"visible"}'
    }

    void 'a subclass can exclude types, both on their own and nested'() {
        given:
        JsonGenerator generator = new HiddenTypeGenerator(new JsonGenerator.Options())

        expect:
        generator.toJson(7) == ''
        generator.toJson([amount: 7]) == '{}'
        generator.toJson(7L) == '7'
        generator.toJson([amount: 7L]) == '{"amount":7}'
    }

    void 'a method of a subclass that is named formatDate does not change how dates are written'() {
        given:
        JsonGenerator.Options options = new JsonGenerator.Options().dateFormat('yyyy-MM-dd')
        JsonViewGenerator generator = new DateFormattingGenerator(options)
        Date date = new Date(0)
        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone('UTC'))
        calendar.time = date

        expect:
        generator.formatDate(date) == 'custom'
        generator.toJson(date) == '"1970-01-01"'
        generator.toJson([at: date]) == '{"at":"1970-01-01"}'
        generator.toJson([(date): 1]) == '{"1970-01-01":1}'
        generator.toJson([(calendar): calendar]) == '{"1970-01-01":"1970-01-01"}'
        generator.formatMapKey(date) == '1970-01-01'
    }

    void 'dates are formatted correctly while several threads use the generator'() {
        given:
        JsonGenerator.Options options = new JsonGenerator.Options().dateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
        JsonGenerator generator = new JsonViewGenerator(options)
        def threads = Executors.newFixedThreadPool(4)

        when:
        List<Callable<Boolean>> tasks = (0..<4).collect { int thread ->
            { ->
                (0..<500).every { int i ->
                    Date date = new Date((thread * 500 + i) * 86_461_001L)
                    generator.toJson(date) == '"' + date.toInstant().toString().replaceFirst(/:(\d\d)Z$/, ':$1.000Z') + '"'
                }
            } as Callable<Boolean>
        }
        List<Future<Boolean>> results = threads.invokeAll(tasks)

        then:
        results.every { it.get() }

        cleanup:
        threads.shutdownNow()
    }
}

class ToggleableJsonConverter implements JsonGenerator.Converter {

    Class<?> type
    boolean enabled

    @Override
    boolean handles(Class<?> type) {
        enabled && this.type == type
    }

    @Override
    Object convert(Object value, String key) {
        'converted'
    }
}

class CustomConverterGenerator extends JsonViewGenerator {

    final Map<Class, JsonGenerator.Converter> custom = [:]

    CustomConverterGenerator(JsonGenerator.Options options) {
        super(options)
    }

    @Override
    JsonGenerator.Converter findConverter(Class<?> type) {
        custom.get(type) ?: super.findConverter(type)
    }
}

class DateFormattingGenerator extends JsonViewGenerator {

    DateFormattingGenerator(JsonGenerator.Options options) {
        super(options)
    }

    String formatDate(Date date) {
        'custom'
    }
}

class HiddenValueGenerator extends JsonViewGenerator {

    HiddenValueGenerator(JsonGenerator.Options options) {
        super(options)
    }

    @Override
    boolean isExcludingValues(Object value) {
        value == 'hidden' || super.isExcludingValues(value)
    }
}

class HiddenTypeGenerator extends JsonViewGenerator {

    HiddenTypeGenerator(JsonGenerator.Options options) {
        super(options)
    }

    @Override
    protected boolean shouldExcludeType(Class<?> type) {
        type == Integer || super.shouldExcludeType(type)
    }
}
