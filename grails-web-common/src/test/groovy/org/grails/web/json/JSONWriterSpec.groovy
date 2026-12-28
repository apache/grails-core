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
package org.grails.web.json

import java.util.function.Predicate

import groovy.transform.CompileStatic

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonPropertyOrder
import spock.lang.Issue
import spock.lang.Specification
import tools.jackson.core.JsonGenerator
import tools.jackson.core.json.JsonWriteFeature
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.cfg.DateTimeFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.ser.std.StdSerializer

import org.grails.buffer.StreamCharBuffer

class JSONWriterSpec extends Specification {

    StringWriter out = new StringWriter()

    JsonMapperSupport jsonMapper = new JsonMapperSupport(JsonMapper.builder().build())

    JSONWriter writer = new JSONWriter(out, jsonMapper, false)

    JsonMapperSupport boxes = new JsonMapperSupport(JsonMapper.builder()
            .addModule(new SimpleModule().addSerializer(Box, new BoxSerializer())).build())

    @Issue('GRAILS-10823')
    void 'Test rendering a forward slash'() {
        when:
        writer.object().key('namespace').value('alpha/beta').endObject()

        then:
        '{"namespace":"alpha/beta"}' == out.toString()
    }

    void 'should handle nulls'() {
        when:
        writer.array()
        writeNumber(writer, null)
        writeObject(writer, null)
        writer.endArray()

        then:
        '[{"key":null},{"key":null}]' == out.toString()
    }

    @CompileStatic
    private writeNumber(JSONWriter jsonWriter, Number n) {
        jsonWriter.object().key('key').value(n).endObject()
    }

    @CompileStatic
    private writeObject(JSONWriter jsonWriter, Object o) {
        jsonWriter.object().key('key').value(o).endObject()
    }

    void "writes objects, arrays and values"() {
        when:
        writer.object()
                .key('a').value(1L)
                .key('b').array().value(true).value(2.5d).value('x').valueNull().endArray()
                .key('c').object().key('d').value(new JsonMapperValue(new Date(0L), jsonMapper)).endObject()
                .endObject()

        then: 'the complete text is flushed'
        out.toString() == '{"a":1,"b":[true,2.5,"x",null],"c":{"d":"1970-01-01T00:00:00.000Z"}}'
    }

    void "rejects #description"() {
        when:
        calls.call(writer)

        then:
        def e = thrown(JSONException)
        e.message.startsWith(message)

        where:
        description               | calls                                             || message
        'a key outside an object' | { JSONWriter w -> w.array().key('a') }            || 'Misplaced key'
        'a value without a key'   | { JSONWriter w -> w.object().value('a') }         || 'Value out of sequence'
        'a null key'              | { JSONWriter w -> w.object().key(null) }          || 'Null key.'
        'an unbalanced end'       | { JSONWriter w -> w.object().endArray() }         || 'Misplaced endArray.'
    }

    void "a PathCapturingJSONWriterWrapper can wrap it"() {
        given:
        def wrapper = new PathCapturingJSONWriterWrapper(writer)

        when:
        wrapper.object().key('list').array().object().key('a')
        def path = wrapper.currentStackReference
        wrapper.value(1L).endObject().endArray().endObject()

        then:
        path == '.list[0].a'
        out.toString() == '{"list":[{"a":1}]}'
    }

    void 'a writer with the default mapper writes values nested deeper than Jackson limits a mapper to, as Grails 8 did'() {
        given:
        def out = new StringWriter()
        def writer = new JSONWriter(out)

        when:
        600.times { writer.array() }
        600.times { writer.endArray() }

        then:
        out.toString() == '[' * 600 + ']' * 600
    }

    void 'a Writable is written as the text it writes, whatever its toString() gives'() {
        given:
        def out = new StringWriter()
        Writable writable = { Writer w -> w << 'written</' } as Writable

        when:
        new JSONWriter(out).array().value(writable).endArray()

        then:
        writable.toString() != 'written</'
        out.toString() == '["written<\\u002f"]'
    }

    void "a GString and a StreamCharBuffer are escaped as a String is, for an HTML script element"() {
        given:
        def buffer = new StreamCharBuffer()
        buffer.writer.write('</b> ')

        when:
        writer.array().value("</a>${1} ").value(buffer).value('</c> ').endArray()

        then: 'by the generator, also without the JSON encoder of grails-converters, which wrote </ as <\\/'
        out.toString() == '["<\\u002fa>1\\u2028","<\\u002fb>\\u2028","<\\u002fc>\\u2028"]'
    }

    void "a GString, a StreamCharBuffer and any other value are escaped as #description escapes a String"() {
        given:
        def buffer = new StreamCharBuffer()
        buffer.writer.write('\u001B\u00e9')
        def out = new StringWriter()

        when:
        new JSONWriter(out, support, false).array()
                .value('\u001B\u00e9')
                .value("\u001B${'\u00e9'}")
                .value(buffer)
                .value(new StringBuilder('\u001B\u00e9'))
                .value(new TextOf('\u001B\u00e9'))
                .endArray()

        then:
        out.toString() == '[' + ([element] * 5).join(',') + ']'

        where:
        description                                    | support                                                                                         || element
        'a mapper that escapes non-ASCII characters'   | new JsonMapperSupport(JsonMapper.builder().enable(JsonWriteFeature.ESCAPE_NON_ASCII).build()) || '"\\u001B\\u00E9"'
        'the default mapper, as Grails 8 escaped them' | JsonMapperSupport.DEFAULT                                                                       || '"\\u001b\u00e9"'
    }

    void 'a scalar root is a complete JSON document with #writerType.simpleName'() {
        given:
        def output = new StringWriter()
        def writer = writerType.getConstructor(Writer).newInstance(output)

        when:
        writer.value(value)

        then:
        output.toString() == expected

        when: 'a second root is refused and leaves the text as it was'
        writer.value('another root')

        then:
        thrown(JSONException)
        output.toString() == expected

        where:
        [writerType, value, expected] << [JSONWriter, PrettyPrintJSONWriter].collectMany { type ->
            [
                [type, 'ok', '"ok"'],
                [type, 'a"b\nc', '"a\\"b\\nc"'],
                [type, "Hi ${'Ada'}", '"Hi Ada"'],
                [type, 42L, '42'],
                [type, 1.5d, '1.5'],
                [type, true, 'true'],
                [type, null, 'null'],
            ]
        }
    }

    void "a JsonMapperSupport with an attribute writes with it, and the one it derives from does not"() {
        given: 'a serializer that writes the attribute of the write'
        def mapper = JsonMapper.builder().addModule(new SimpleModule()
                .addSerializer(Box, new AttributeSerializer())).build()
        def support = new JsonMapperSupport(mapper)
        def attributes = [who: 'the writer', other: 'another value']
        def original = support.withAttribute('who', 'original')
        def derived = original.withAttributes(attributes)
        def single = new StringWriter()
        attributes.who = 'changed'
        def plain = new StringWriter()
        def attributed = new StringWriter()

        when:
        new JSONWriter(plain, support, false).value(new JsonMapperValue(new Box(content: 'x'), support))
        new JSONWriter(single, original, pretty).value(new JsonMapperValue(new Box(content: 'x'), original))
        new JSONWriter(attributed, derived, pretty).value(new JsonMapperValue(new Box(content: 'x'), derived))

        then:
        plain.toString() == '"none"'
        single.toString() == '"original"'
        attributed.toString() == '"the writer"'

        where:
        pretty << [true, false]
    }

    void "a single value is a JSON text, written without a flush"() {
        when:
        new JSONWriter(out).value('x')

        then:
        out.toString() == '"x"'
    }

    void "flush() writes an incomplete text so far"() {
        when:
        writer.object().key('a')

        then:
        out.toString() == ''

        when:
        writer.flush()

        then:
        out.toString() == '{"a"'
    }

    void "the Writer is neither flushed nor closed"() {
        given:
        def calls = []
        def target = new StringWriter() {
            void flush() { calls << 'flush'; super.flush() }
            void close() { calls << 'close'; super.close() }
        }

        when:
        def jsonWriter = new JSONWriter(target, jsonMapper, false)
        jsonWriter.object().key('a').value(1L).endObject()
        jsonWriter.flush()

        then:
        target.toString() == '{"a":1}'
        calls == []
    }

    void "a JsonMapperValue is written by its own mapper"() {
        given:
        def timestamps = new JsonMapperSupport(JsonMapper.builder().enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build())

        when:
        writer.array()
                .value(new JsonMapperValue(new Date(0L), jsonMapper))
                .value(new JsonMapperValue(new Date(0L), timestamps))
                .endArray()

        then:
        out.toString() == '["1970-01-01T00:00:00.000Z",0]'
    }

    void "a PrettyPrintJSONWriter indents as Grails 8 did"() {
        given:
        def writer = new PrettyPrintJSONWriter(out)
        def newline = PrettyPrintJSONWriter.NEWLINE

        when:
        writer.object()
                .key('a').value(1)
                .key('b').array().value(1).object().key('c').value('d').endObject().endArray()
                .key('e').object().endObject()
                .endObject()

        then: 'an array that is not an element on a line of its own, and "key": value'
        out.toString() == ['{', '  "a": 1,', '  "b": ', '  [', '    1,', '    {', '      "c": "d"', '    }', '  ],',
                           '  "e": {', '  }', '}'].join(newline)
    }

    void "a PathCapturingJSONWriterWrapper passes flush() on"() {
        given:
        def wrapper = new PathCapturingJSONWriterWrapper(writer)

        when:
        wrapper.object().key('a')
        wrapper.flush()

        then:
        out.toString() == '{"a"'
    }

    void "a JsonMapperValue is the JSON text the mapper writes"() {
        expect:
        new JsonMapperValue(new Date(0L), jsonMapper).toString() == '"1970-01-01T00:00:00.000Z"'
    }

    void "a JSONElement is written as the JSON text it writes, and other objects as their quoted text"() {
        when:
        writer.array().value(new JSONObject([a: 1])).value(new URI('http://x/y')).endArray()

        then:
        out.toString() == '[{"a":1},"http://x/y"]'
    }

    void "a generator failure is reported as a JSONException"() {
        given:
        def failing = new JSONWriter(new Writer() {
            void write(char[] cbuf, int off, int len) { throw new IOException('closed') }
            void flush() { throw new IOException('closed') }
            void close() {}
        }, jsonMapper, false)

        when:
        failing.object().key('a').value('x' * 10000).endObject()

        then:
        thrown(JSONException)
    }

    void "a value nested in a JsonMapperValue is written by its nested value writer, and the writer then carries on"() {
        given: 'a nested value writer for maps'
        def writer = new JSONWriter(out, boxes, false)
        def nested = { Object value ->
            if (value instanceof Map) {
                writer.writeNested { writer.object().key('size').value(value.size()).endObject() }
                return true
            }
            false
        } as Predicate<Object>

        when:
        writer.object()
                .key('map').value(new JsonMapperValue(new Box(content: [a: 1, b: 2]), boxes, nested))
                .key('date').value(new JsonMapperValue(new Box(content: new Date(0L)), boxes, nested))
                .key('after').value(1)
                .endObject()

        then: 'the map is written by the nested value writer, and the date by the mapper'
        out.toString() == '{"map":{"content":{"size":2}},"date":{"content":"1970-01-01T00:00:00.000Z"},"after":1}'
    }

    void "a nested value writer that writes nothing leaves the value out of a list, and writes null for a property, also of a bean written as an array"() {
        given: 'a nested value writer that writes nothing for a map, as the converter writes a value IGNORE leaves out'
        def writer = new JSONWriter(out, boxes, false)
        def nested = { Object value ->
            if (value instanceof Map) {
                writer.writeNested { }
                return true
            }
            false
        } as Predicate<Object>

        when:
        writer.object()
                .key('property').value(new JsonMapperValue(new Box(content: [a: 1]), boxes, nested))
                .key('elements').value(new JsonMapperValue(new Box(content: [[a: 1], 2]), boxes, nested))
                .key('row').value(new JsonMapperValue(new Box(content: new PositionalRow(first: [a: 1], second: 2)), boxes, nested))
                .endObject()

        then: 'as the mapper writes them'
        out.toString() == '{"property":{"content":null},"elements":{"content":[2]},"row":{"content":[null,2]}}'
    }

    void "a nested value writer that starts a value must complete it"() {
        given:
        def writer = new JSONWriter(out, boxes, false)
        def nested = { Object value ->
            writer.writeNested { writer.object().key('a') }
            true
        } as Predicate<Object>

        when:
        writer.object().key('box').value(new JsonMapperValue(new Box(content: [a: 1]), boxes, nested))

        then:
        thrown(JSONException)
    }

    void "a JsonMapperValue of another mapper is written without its nested value writer"() {
        given:
        def nested = { Object value -> throw new AssertionError("offered $value") } as Predicate<Object>

        when:
        writer.array().value(new JsonMapperValue(new Box(content: [a: 1]), boxes, nested)).endArray()

        then:
        out.toString() == '[{"content":{"a":1}}]'
    }

    void "a PathCapturingJSONWriterWrapper tracks the path of a nested value through the mapper's output"() {
        given:
        def wrapper = new PathCapturingJSONWriterWrapper(new JSONWriter(out, boxes, false))
        String path = null
        def nested = { Object value ->
            wrapper.writeNested {
                wrapper.object().key('x')
                path = wrapper.currentStackReference
                wrapper.value(1).endObject()
            }
            true
        } as Predicate<Object>

        when:
        wrapper.object().key('list').array()
                .value(1)
                .value(new JsonMapperValue(new Box(content: [a: 1]), boxes, nested))
                .endArray()
                .endObject()

        then:
        path == '.list[1].content.x'
        out.toString() == '{"list":[1,{"content":{"x":1}}]}'
    }
}

class Box {
    Object content
}

@JsonFormat(shape = JsonFormat.Shape.ARRAY)
@JsonPropertyOrder(['first', 'second'])
class PositionalRow {
    Object first
    Object second
}

class BoxSerializer extends StdSerializer<Box> {

    BoxSerializer() {
        super(Box)
    }

    @Override
    void serialize(Box box, JsonGenerator generator, SerializationContext context) {
        generator.writeStartObject()
        generator.writeName('content')
        generator.writePOJO(box.content)
        generator.writeEndObject()
    }
}

class AttributeSerializer extends StdSerializer<Box> {

    AttributeSerializer() {
        super(Box)
    }

    @Override
    void serialize(Box box, JsonGenerator generator, SerializationContext context) {
        generator.writeString((context.getAttribute('who') ?: 'none') as String)
    }
}

class TextOf {

    private final String text

    TextOf(String text) {
        this.text = text
    }

    @Override
    String toString() {
        text
    }
}
