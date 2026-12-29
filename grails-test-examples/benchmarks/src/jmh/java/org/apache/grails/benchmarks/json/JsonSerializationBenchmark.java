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
package org.apache.grails.benchmarks.json;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import tools.jackson.databind.json.JsonMapper;

import org.apache.grails.benchmarks.gorm.BenchmarkBook;

/**
 * Measures the Grails as JSON conversion and rendering of prebuilt values in each converter mode.
 */
@State(Scope.Benchmark)
@Threads(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms1g", "-Xmx1g", "-XX:+UseG1GC"})
public class JsonSerializationBenchmark {

    @Param({"legacy", "jackson"})
    public String renderer;

    private JsonFixture fixture;
    private List<BenchmarkBook> books25;
    private List<BenchmarkBook> books100;
    private BenchmarkBook book;
    private JsonFixture.BookDto dto;

    @Setup
    public void setup() {
        fixture = new JsonFixture();
        fixture.initialize("legacy".equals(renderer));
        books100 = fixture.getBooks();
        books25 = books100.subList(0, 25);
        book = books100.getFirst();
        dto = fixture.getDto();
        var mapper = JsonMapper.builder().build();
        if (!"Grails".equals(mapper.readTree(serializeDto()).path("title").asString()) ||
                mapper.readTree(serializeDomain()).path("id").asInt() != 1) {
            throw new IllegalStateException("Missing DTO title or domain identifier");
        }
        verifyList(mapper, serializeList25(), 25);
        verifyList(mapper, serializeList100(), 100);
    }

    private static void verifyList(JsonMapper mapper, String result, int expected) {
        var values = mapper.readTree(result);
        if (!values.isArray() || values.size() != expected || values.get(expected - 1).path("pages").asInt() != expected) {
            throw new IllegalStateException("Incomplete domain list");
        }
    }

    @TearDown
    public void tearDown() {
        fixture.close();
    }

    @Benchmark
    public String serializeDto() {
        return JsonFixture.render(dto);
    }

    @Benchmark
    public String serializeDomain() {
        return JsonFixture.render(book);
    }

    @Benchmark
    public String serializeList25() {
        return JsonFixture.render(books25);
    }

    @Benchmark
    public String serializeList100() {
        return JsonFixture.render(books100);
    }
}
