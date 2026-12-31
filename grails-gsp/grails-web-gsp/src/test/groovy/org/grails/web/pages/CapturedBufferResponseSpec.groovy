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
package org.grails.web.pages

import groovy.transform.CompileStatic
import org.grails.buffer.GrailsPrintWriter
import org.grails.buffer.StreamCharBuffer
import org.grails.encoder.EncodedAppenderWriter
import org.grails.encoder.WriterEncodedAppender
import org.grails.encoder.impl.HTMLEncoder
import org.springframework.mock.web.MockHttpServletResponse
import spock.lang.Specification

class CapturedBufferResponseSpec extends Specification {

    void 'appending a captured buffer does not commit the response'() {
        given:
        MockHttpServletResponse response = new MockHttpServletResponse()
        GrailsPrintWriter writer = new GrailsPrintWriter(
                new EncodedAppenderWriter(new WriterEncodedAppender(response.writer), new HTMLEncoder(), null))
        StreamCharBuffer part = new StreamCharBuffer()
        part.writer.write('A&B')
        part.preferSubChunkWhenWritingToOtherBuffer = true

        when:
        appendTo(writer, part)

        then:
        !response.committed

        when: 'the response can still be replaced, as an error page does'
        response.resetBuffer()
        appendTo(writer, part)

        then:
        !response.committed

        when:
        writer.flush()

        then:
        response.committed
        response.contentAsString == 'A&amp;B'
    }

    void 'appending a large captured buffer to a connected destination buffer does not commit the response'() {
        given:
        MockHttpServletResponse response = new MockHttpServletResponse()
        StreamCharBuffer destination = new StreamCharBuffer(4096)
        destination.connectTo(
                new EncodedAppenderWriter(new WriterEncodedAppender(response.writer), new HTMLEncoder(), null))
        GrailsPrintWriter writer = new GrailsPrintWriter(destination.writer)
        writer.write('P')

        String body = 'A' * 1024 + '&'
        StreamCharBuffer part = new StreamCharBuffer()
        part.writer.write(body)
        part.preferSubChunkWhenWritingToOtherBuffer = true

        when:
        appendTo(writer, part)

        then:
        !response.committed

        when: 'the response buffer can still be reset before flushing'
        response.resetBuffer()

        then:
        !response.committed

        when:
        writer.flush()

        then:
        response.committed
        response.contentAsString == 'P' + ('A' * 1024) + '&amp;'
    }

    /** Uses the Appendable contract like a layout engine, instead of the overload for buffers. */
    @CompileStatic
    private static void appendTo(Appendable target, CharSequence content) {
        target.append(content)
    }
}
