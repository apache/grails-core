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
package grails.converters

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.LongAdder

import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper

import org.apache.catalina.Context
import org.apache.catalina.connector.Connector
import org.apache.catalina.startup.Tomcat
import org.apache.coyote.http11.Http11NioProtocol
import org.apache.tomcat.util.net.NioChannel
import org.apache.tomcat.util.net.NioEndpoint
import org.apache.tomcat.util.net.SocketBufferHandler

import org.springframework.mock.web.MockHttpServletResponse

import grails.core.DefaultGrailsApplication
import org.grails.buffer.FastStringWriter
import org.grails.web.converters.configuration.ConvertersConfigurationHolder
import org.grails.web.converters.configuration.ConvertersConfigurationInitializer
import org.grails.web.converters.exceptions.ConverterException

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * Verifies {@link JSON#render(Writer)} and {@link JSON#render(HttpServletResponse)} writer lifecycle
 * and HTTP/1.1 response framing against both standard writers and an embedded Tomcat container.
 */
class JsonResponseRenderingSpec extends Specification {

    @Shared
    Tomcat tomcat

    @Shared
    CountingNioEndpoint countingEndpoint

    @Shared
    CustomJsonServlet customJsonServlet

    @Shared
    int port

    @Shared
    @TempDir
    Path baseDir

    @Shared
    @TempDir
    Path docBase

    @Shared
    HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

    @Shared
    Map<String, Object> smallPayload = [id: 1, name: 'Grails', status: 'ACTIVE', tags: ['web', 'json']]

    @Shared
    List<Map<String, Object>> mediumPayload = (1..20).collect { int i ->
        [id: i, name: "Item-${i}", label: "caf\u00e9 \u65e5 ${i}", active: (i % 2) == 0]
    }

    @Shared
    List<Map<String, Object>> largePayload = (1..200).collect { int i ->
        [id: i, name: "Entry-${i}", description: "Streaming payload entry ${i} exceeding Tomcat 8KB response buffer"]
    }

    void setupSpec() {
        countingEndpoint = new CountingNioEndpoint()
        Http11NioProtocol protocol = new Http11NioProtocol(countingEndpoint)
        protocol.setTcpNoDelay(true)
        Connector connector = new Connector(protocol)
        connector.setPort(0)

        tomcat = new Tomcat()
        tomcat.baseDir = baseDir.toString()
        tomcat.setConnector(connector)
        Context context = tomcat.addContext('', docBase.toString())

        Tomcat.addServlet(context, 'small', new JsonServlet(smallPayload))
        context.addServletMappingDecoded('/small', 'small')
        Tomcat.addServlet(context, 'medium', new JsonServlet(mediumPayload))
        context.addServletMappingDecoded('/medium', 'medium')
        Tomcat.addServlet(context, 'large', new JsonServlet(largePayload))
        context.addServletMappingDecoded('/large', 'large')
        Tomcat.addServlet(context, 'failing', new FailingJsonServlet())
        context.addServletMappingDecoded('/failing', 'failing')
        customJsonServlet = new CustomJsonServlet(smallPayload)
        Tomcat.addServlet(context, 'subclass', customJsonServlet)
        context.addServletMappingDecoded('/subclass', 'subclass')

        tomcat.start()
        port = tomcat.connector.localPort
    }

    void cleanupSpec() {
        try {
            if (tomcat != null) {
                try {
                    tomcat.stop()
                }
                finally {
                    tomcat.destroy()
                }
            }
        }
        finally {
            client?.close()
        }
    }

    void setup() {
        initializeConverters(true)
    }

    void cleanup() {
        ConvertersConfigurationHolder.clear()
    }

    private static void initializeConverters(boolean legacy) {
        ConvertersConfigurationHolder.clear()
        def app = new DefaultGrailsApplication()
        app.config.setAt('grails.converters.json.legacy', legacy)
        app.initialise()
        def initializer = new ConvertersConfigurationInitializer()
        initializer.grailsApplication = app
        initializer.initialize()
    }

    private HttpResponse<byte[]> get(String path) {
        client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:${port}${path}")).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray()
        )
    }

    @Unroll
    void 'small and medium JSON responses use Content-Length and a single socket write (path=#path, legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        String expectedJson = new JSON(payload).toString()
        int expectedBytes = expectedJson.getBytes(StandardCharsets.UTF_8).length
        // Warm up connection
        get(path)

        when:
        countingEndpoint.reset()
        HttpResponse<byte[]> response = get(path)

        then:
        response.statusCode() == 200
        response.headers().firstValue('content-type').orElse('') == 'application/json;charset=UTF-8'
        response.headers().firstValue('content-length').orElse(null) == String.valueOf(expectedBytes)
        response.headers().firstValue('transfer-encoding').isEmpty()
        countingEndpoint.writeCalls.sum() == 1L
        new String(response.body(), StandardCharsets.UTF_8) == expectedJson

        where:
        path      | payload       | legacy
        '/small'  | smallPayload  | true
        '/small'  | smallPayload  | false
        '/medium' | mediumPayload | true
        '/medium' | mediumPayload | false
    }

    @Unroll
    void 'large JSON responses exceeding the container buffer stream cleanly as chunked (legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        String expectedJson = new JSON(largePayload).toString()
        assert expectedJson.getBytes(StandardCharsets.UTF_8).length > 8192

        when:
        HttpResponse<byte[]> response = get('/large')

        then:
        response.statusCode() == 200
        response.headers().firstValue('content-type').orElse('') == 'application/json;charset=UTF-8'
        response.headers().firstValue('transfer-encoding').orElse(null) == 'chunked'
        response.headers().firstValue('content-length').isEmpty()
        new String(response.body(), StandardCharsets.UTF_8) == expectedJson

        where:
        legacy << [true, false]
    }

    void 'repeated HTTP/1.1 keep-alive requests each commit in a single socket write with Content-Length'() {
        given:
        String expectedJson = new JSON(smallPayload).toString()
        String expectedLength = String.valueOf(expectedJson.getBytes(StandardCharsets.UTF_8).length)
        get('/small')

        when:
        countingEndpoint.reset()
        List<HttpResponse<byte[]>> responses = (1..10).collect { get('/small') }

        then:
        responses.every { it.statusCode() == 200 }
        responses.every { it.headers().firstValue('content-length').orElse(null) == expectedLength }
        responses.every { it.headers().firstValue('transfer-encoding').isEmpty() }
        responses.every { new String(it.body(), StandardCharsets.UTF_8) == expectedJson }
        countingEndpoint.writeCalls.sum() == 10L
    }

    void 'marshalling failure leaves the Tomcat response uncommitted so an error response can be sent'() {
        given:
        JSON.registerObjectMarshaller(FailingValue) { FailingValue v ->
            throw new ConverterException('boom')
        }

        when:
        HttpResponse<byte[]> response = get('/failing')

        then:
        response.statusCode() == 500
        response.headers().firstValue('X-Uncommitted-On-Failure').orElse(null) == 'true'
        new String(response.body(), StandardCharsets.UTF_8) == 'handled-error'
    }

    @Unroll
    void 'render(Writer) flushes and then closes the target writer (legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        List<String> lifecycleCalls = []
        StringWriter backing = new StringWriter()
        Writer recording = new FilterWriter(backing) {
            @Override
            void flush() throws IOException {
                lifecycleCalls << 'flush'
                super.flush()
            }

            @Override
            void close() throws IOException {
                lifecycleCalls << 'close'
                super.close()
            }
        }

        when:
        new JSON([title: 'Grails']).render(recording)

        then:
        backing.toString() == '{"title":"Grails"}'
        lifecycleCalls == ['flush', 'close']

        where:
        legacy << [true, false]
    }

    @Unroll
    void 'render(HttpServletResponse) closes the response writer without flushing beforehand (legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        List<String> lifecycleCalls = []
        StringWriter backing = new StringWriter()
        Writer recording = new FilterWriter(backing) {
            @Override
            void flush() throws IOException {
                lifecycleCalls << 'flush'
                super.flush()
            }

            @Override
            void close() throws IOException {
                lifecycleCalls << 'close'
                super.close()
            }
        }
        PrintWriter responseWriter = new PrintWriter(recording, false)
        MockHttpServletResponse mockResponse = new MockHttpServletResponse()
        HttpServletResponse response = new HttpServletResponseWrapper(mockResponse) {
            @Override
            PrintWriter getWriter() {
                return responseWriter
            }
        }

        when:
        new JSON([title: 'Grails']).render(response)

        then:
        mockResponse.contentType == 'application/json;charset=UTF-8'
        backing.toString() == '{"title":"Grails"}'
        lifecycleCalls == ['close']

        where:
        legacy << [true, false]
    }

    @Unroll
    void 'render(Writer) flushes buffered output for a non-closing writer wrapper (legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        StringWriter backing = new StringWriter()
        BufferedWriter buffered = new BufferedWriter(backing)
        Writer nonClosingWriter = new FilterWriter(buffered) {
            @Override
            void close() {
                // Intentionally no-op, like CloseShieldWriter
            }
        }

        when:
        new JSON([title: 'Grails', count: 2]).render(nonClosingWriter)

        then:
        backing.toString() == '{"title":"Grails","count":2}'

        where:
        legacy << [true, false]
    }

    @Unroll
    void 'render(Writer) flushes buffered output before close() throws #exceptionType.simpleName (legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        StringWriter backing = new StringWriter()
        BufferedWriter buffered = new BufferedWriter(backing)
        Writer throwingCloseWriter = new FilterWriter(buffered) {
            @Override
            void close() throws IOException {
                throw exceptionFactory.call()
            }
        }

        when:
        new JSON([ok: true]).render(throwingCloseWriter)

        then:
        noExceptionThrown()
        backing.toString() == '{"ok":true}'

        where:
        exceptionType                 | exceptionFactory                                                | legacy
        UnsupportedOperationException | { -> new UnsupportedOperationException('close not supported') } | true
        UnsupportedOperationException | { -> new UnsupportedOperationException('close not supported') } | false
        IOException                   | { -> new IOException('simulated close failure') }               | true
        IOException                   | { -> new IOException('simulated close failure') }               | false
    }

    void 'render(Writer) flushes buffered output through close() for standard and Grails writers'() {
        given:
        Map<String, Object> payload = [name: 'caf\u00e9', count: 3]
        String expected = '{"name":"caf\u00e9","count":3}'

        and: 'a BufferedWriter'
        StringWriter bufferedTarget = new StringWriter()
        BufferedWriter buffered = new BufferedWriter(bufferedTarget)

        and: 'an OutputStreamWriter'
        ByteArrayOutputStream bytesOut = new ByteArrayOutputStream()
        OutputStreamWriter streamWriter = new OutputStreamWriter(bytesOut, StandardCharsets.UTF_8)

        and: 'a FastStringWriter'
        FastStringWriter fastWriter = new FastStringWriter()

        when:
        new JSON(payload).render(buffered)
        new JSON(payload).render(streamWriter)
        new JSON(payload).render(fastWriter)

        then:
        bufferedTarget.toString() == expected
        bytesOut.toString(StandardCharsets.UTF_8) == expected
        fastWriter.toString() == expected
    }

    void 'render(HttpServletResponse) sets Content-Type, commits MockHttpServletResponse, and writes JSON'() {
        given:
        MockHttpServletResponse response = new MockHttpServletResponse()

        when:
        new JSON([title: 'Grails', version: 10]).render(response)

        then:
        response.contentType == 'application/json;charset=UTF-8'
        response.isCommitted()
        response.contentAsString == '{"title":"Grails","version":10}'
    }

    @Unroll
    void 'JSON subclass overriding render(Writer) is dispatched by render(HttpServletResponse) on MockHttpServletResponse (legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        String expectedPayload = new JSON(smallPayload).toString()
        CustomJson converter = new CustomJson(smallPayload)
        MockHttpServletResponse response = new MockHttpServletResponse()

        when:
        converter.render(response)

        then:
        converter.renderWriterInvoked
        response.contentType == 'application/json;charset=UTF-8'
        response.isCommitted()
        response.contentAsString == "{\"wrapped\":${expectedPayload}}"

        where:
        legacy << [true, false]
    }

    @Unroll
    void 'JSON subclass overriding render(Writer) is dispatched by render(HttpServletResponse) on Tomcat (legacy=#legacy)'() {
        given:
        initializeConverters(legacy)
        String expectedPayload = new JSON(smallPayload).toString()
        customJsonServlet.reset()

        when:
        HttpResponse<byte[]> response = get('/subclass')

        then:
        response.statusCode() == 200
        customJsonServlet.renderWriterInvocations.get() == 1
        response.headers().firstValue('content-type').orElse('') == 'application/json;charset=UTF-8'
        new String(response.body(), StandardCharsets.UTF_8) == "{\"wrapped\":${expectedPayload}}"

        where:
        legacy << [true, false]
    }

    void 'render(Writer) does not close the writer when marshalling throws ConverterException'() {
        given:
        JSON.registerObjectMarshaller(FailingValue) { FailingValue v ->
            throw new ConverterException('boom')
        }
        List<String> lifecycleCalls = []
        Writer recording = new FilterWriter(new StringWriter()) {
            @Override
            void flush() throws IOException {
                lifecycleCalls << 'flush'
                super.flush()
            }

            @Override
            void close() throws IOException {
                lifecycleCalls << 'close'
                super.close()
            }
        }

        when:
        new JSON(new FailingValue()).render(recording)

        then:
        thrown(ConverterException)
        lifecycleCalls.isEmpty()
    }

    private static final class FailingValue {
    }

    private static final class CustomJson extends JSON {

        private final AtomicInteger invocationCounter
        boolean renderWriterInvoked = false

        CustomJson(Object target, AtomicInteger invocationCounter = null) {
            super(target)
            this.invocationCounter = invocationCounter
        }

        @Override
        void render(Writer out) throws ConverterException {
            renderWriterInvoked = true
            invocationCounter?.incrementAndGet()
            try {
                StringWriter buffer = new StringWriter()
                super.render(buffer)
                out.write('{"wrapped":')
                out.write(buffer.toString())
                out.write('}')
                out.flush()
                out.close()
            }
            catch (IOException e) {
                throw new ConverterException(e)
            }
        }
    }

    private static final class CustomJsonServlet extends HttpServlet {

        private final Object payload
        final AtomicInteger renderWriterInvocations = new AtomicInteger()

        CustomJsonServlet(Object payload) {
            this.payload = payload
        }

        void reset() {
            renderWriterInvocations.set(0)
        }

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) {
            new CustomJson(payload, renderWriterInvocations).render(response)
        }
    }

    private static final class JsonServlet extends HttpServlet {

        private final Object payload

        JsonServlet(Object payload) {
            this.payload = payload
        }

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) {
            new JSON(payload).render(response)
        }
    }

    private static final class FailingJsonServlet extends HttpServlet {

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            try {
                new JSON(new FailingValue()).render(response)
            }
            catch (ConverterException ignored) {
                boolean uncommitted = !response.isCommitted()
                response.reset()
                response.status = 500
                response.setHeader('X-Uncommitted-On-Failure', String.valueOf(uncommitted))
                response.contentType = 'text/plain;charset=UTF-8'
                response.writer.write('handled-error')
            }
        }
    }

    private static final class CountingNioEndpoint extends NioEndpoint {

        final LongAdder writeCalls = new LongAdder()

        void reset() {
            writeCalls.reset()
        }

        @Override
        protected NioChannel createChannel(SocketBufferHandler bufhandler) {
            return new NioChannel(bufhandler) {
                @Override
                int write(ByteBuffer src) throws IOException {
                    if (src.hasRemaining()) {
                        writeCalls.increment()
                    }
                    return super.write(src)
                }

                @Override
                long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
                    for (int i = offset; i < offset + length; i++) {
                        if (srcs[i] != null && srcs[i].hasRemaining()) {
                            writeCalls.increment()
                            break
                        }
                    }
                    return super.write(srcs, offset, length)
                }
            }
        }
    }
}
