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
package org.grails.buffer

import spock.lang.Specification

import grails.io.IOUtils
import org.grails.encoder.impl.HTMLEncoder
import org.grails.encoder.impl.NoneEncoder

class StreamCharBufferContentMarkSpec extends Specification {

    void 'content appended after a mark is found when it is #description'() {
        given: 'a buffer that already has content'
        def buffer = new StreamCharBuffer(16)
        buffer.writer.write('before')
        def mark = buffer.markContent()

        expect:
        !buffer.hasContentSince(mark)

        when:
        append.call(buffer.writer)

        then:
        buffer.hasContentSince(mark)
        !buffer.hasContentSince(buffer.markContent())

        where:
        description                             | append
        'a character'                           | { Writer w -> w.write((int) 'x') }
        'a string'                              | { Writer w -> w.write('x') }
        'an array'                              | { Writer w -> w.write(['x'] as char[]) }
        'a string kept as a chunk of its own'   | { Writer w -> w.write('x' * 2000) }
        'a string that fills several chunks'    | { Writer w -> 20.times { w.write('0123456789') } }
        'a small buffer'                        | { Writer w -> bufferOf('x').writeTo(w) }
        'a buffer kept as a chunk of its own'   | { Writer w -> subBufferOf('x').writeTo(w) }
        'an empty buffer, then a full one'      | { Writer w -> subBufferOf('').writeTo(w); subBufferOf('x').writeTo(w) }
    }

    void 'nothing is found after a mark when #description is appended'() {
        given:
        def buffer = new StreamCharBuffer(16)
        buffer.writer.write(before)
        def mark = buffer.markContent()

        when:
        append.call(buffer.writer)

        then:
        !buffer.hasContentSince(mark)
        buffer.toString() == before

        where:
        description                           | before   | append
        'an empty string'                     | 'before' | { Writer w -> w.write('') }
        'an empty buffer'                     | 'before' | { Writer w -> bufferOf('').writeTo(w) }
        'an empty buffer kept as a chunk'     | 'before' | { Writer w -> subBufferOf('').writeTo(w) }
        'an empty buffer to an empty buffer'  | ''       | { Writer w -> subBufferOf('').writeTo(w) }
    }

    void 'the append target of a writer is the buffer it writes to unchanged'() {
        given:
        def buffer = new StreamCharBuffer()

        expect: 'the writer of the buffer, and one that applies no encoder'
        StreamCharBuffer.findAppendTarget(buffer.writer).is(buffer)
        StreamCharBuffer.findAppendTarget(buffer.getWriterForEncoder(null)).is(buffer)
        StreamCharBuffer.findAppendTarget(buffer.getWriterForEncoder(new NoneEncoder())).is(buffer)

        and: 'neither a writer that encodes nor one without a buffer'
        StreamCharBuffer.findAppendTarget(buffer.getWriterForEncoder(new HTMLEncoder())) == null
        StreamCharBuffer.findAppendTarget(new StringWriter()) == null
        StreamCharBuffer.findAppendTarget(null) == null

        when: 'the buffer passes its content on to another writer'
        buffer.connectTo(new StringWriter())

        then:
        StreamCharBuffer.findAppendTarget(buffer.writer) == null
        buffer.beginAppend() == null
    }

    void 'a writer with a previous reader is no longer a streaming target'() {
        given:
        def buffer = bufferOf('header')
        def reader = buffer.reader

        expect:
        StreamCharBuffer.findAppendTarget(buffer.writer) == null

        when:
        reader.close()

        then:
        StreamCharBuffer.findAppendTarget(buffer.getWriterForEncoder(new NoneEncoder())) == null
        buffer.beginAppend() == null
    }

    void 'materializing the buffer during an append does not invalidate rollback'() {
        given:
        def buffer = bufferOf('header')
        def mark = buffer.beginAppend()
        buffer.writer.write('partial')

        when:
        buffer.toCharArray()
        buffer.toString()
        buffer.truncateTo(mark)
        buffer.endAppend(mark)

        then:
        buffer.toString() == 'header'
    }

    void 'readers opened during nested appends see only the committed prefix'() {
        given:
        def buffer = new StreamCharBuffer(16)
        def prefix = 'h' * 2000 + 'header'
        buffer.writer.write('h' * 2000)
        buffer.writer.write('header')

        when:
        def outer = buffer.beginAppend()
        buffer.writer.write('partial')
        def inner = buffer.beginAppend()
        buffer.writer.write('x' * 2000)
        def reader = buffer.reader
        buffer.endAppend(inner)
        def another = buffer.reader
        buffer.truncateTo(outer)
        buffer.endAppend(outer)
        buffer.writer.write('fallback')

        then:
        IOUtils.toString(reader) == prefix
        IOUtils.toString(another) == prefix
        IOUtils.toString(buffer.reader) == prefix + 'fallback'
    }

    private static StreamCharBuffer bufferOf(String content) {
        def buffer = new StreamCharBuffer()
        buffer.writer.write(content)
        buffer
    }

    private static StreamCharBuffer subBufferOf(String content) {
        def buffer = bufferOf(content)
        buffer.preferSubChunkWhenWritingToOtherBuffer = true
        buffer
    }
}
