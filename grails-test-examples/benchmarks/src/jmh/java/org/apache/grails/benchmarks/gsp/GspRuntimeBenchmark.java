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
package org.apache.grails.benchmarks.gsp;

import java.io.IOException;
import java.io.StringWriter;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import groovy.text.Template;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.View;

import org.grails.web.servlet.mvc.GrailsWebRequest;

/**
 * Renders compiled GSPs with a bound web request, including a SiteMesh layout and two tag dispatch paths.
 */
@State(Scope.Benchmark)
@Threads(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms1g", "-Xmx1g", "-XX:+UseG1GC"})
public class GspRuntimeBenchmark {

    private final Map<String, Object> model = Map.of("title", "Grails", "books", Collections.nCopies(25, "Grails"),
            "text", "<Grails & GSP>");
    private GspFixture fixture;
    private Template plain;
    private Template escaped;
    private Template closure;
    private Template method;
    private View decorated;

    @Setup
    public void setup() throws Exception {
        fixture = new GspFixture();
        fixture.initialize();
        plain = fixture.compile("<p>${title}</p>", "plain");
        escaped = fixture.compile("<%@ page expressionCodec=\"HTML\" %><p>${text}</p>", "escaped");
        String loop = "<g:each in=\"${books}\" var=\"book\"><g:%s value=\"${book}\"/></g:each>";
        closure = fixture.compile(loop.formatted("closureTag"), "closureLoop");
        method = fixture.compile(loop.formatted("methodTag"), "methodLoop");
        decorated = fixture.decoratedView();
        check(renderPage(), "<p>Grails</p>");
        check(escapeHtml(), "<p>&lt;Grails &amp; GSP&gt;</p>");
        check(closureTags(), "Grails".repeat(25));
        check(methodTags(), "Grails".repeat(25));
        check(decorate(), "<html><body><main><p>Grails</p></main></body></html>");
    }

    private static void check(String actual, String expected) {
        if (!expected.equals(actual)) {
            throw new IllegalStateException("Expected " + expected + " but rendered " + actual);
        }
    }

    @TearDown
    public void tearDown() {
        fixture.close();
    }

    private String render(Template template) throws IOException {
        StringWriter writer = new StringWriter();
        template.make(model).writeTo(writer);
        return writer.toString();
    }

    @Benchmark
    public String renderPage() throws IOException {
        return render(plain);
    }

    @Benchmark
    public String escapeHtml() throws IOException {
        return render(escaped);
    }

    @Benchmark
    public String closureTags() throws IOException {
        return render(closure);
    }

    @Benchmark
    public String methodTags() throws IOException {
        return render(method);
    }

    @Benchmark
    public String decorate() throws Exception {
        var response = new MockHttpServletResponse();
        decorated.render(model, GrailsWebRequest.lookup().getCurrentRequest(), response);
        return response.getContentAsString();
    }
}
