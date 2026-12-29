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
package org.apache.grails.benchmarks.gorm;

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

/**
 * Hydrates a fixed H2 table after clearing Hibernate's first-level cache on every operation.
 */
@State(Scope.Benchmark)
@Threads(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms1g", "-Xmx1g", "-XX:+UseG1GC"})
public class GormHydrationBenchmark {

    @Param({"1", "25", "100"})
    public int rows;

    private GormFixture fixture;

    @Setup
    public void setup() {
        fixture = new GormFixture();
        fixture.seed(rows);
        verify(get(), false);
        verify(list(), false);
        verify(executeQuery(), false);
        verify(readOnlyQuery(), true);
    }

    private void verify(List<BenchmarkBook> books, boolean readOnly) {
        if (books.size() != rows || books.stream().mapToInt(BenchmarkBook::getPages).sum() != rows * (rows + 1) / 2 ||
                books.stream().anyMatch(book -> !"Grails".equals(book.getTitle()) ||
                        fixture.getSession().isReadOnly(book) != readOnly)) {
            throw new IllegalStateException("Unexpected hydrated books or session read-only state");
        }
    }

    @TearDown
    public void tearDown() {
        fixture.close();
    }

    @Benchmark
    public List<BenchmarkBook> get() {
        fixture.getSession().clear();
        return fixture.getById();
    }

    @Benchmark
    public List<BenchmarkBook> list() {
        fixture.getSession().clear();
        return GormFixture.list();
    }

    @Benchmark
    public List<BenchmarkBook> executeQuery() {
        fixture.getSession().clear();
        return GormFixture.hql();
    }

    @Benchmark
    public List<BenchmarkBook> readOnlyQuery() {
        var session = fixture.getSession();
        session.clear();
        session.setDefaultReadOnly(true);
        try {
            return GormFixture.hql();
        } finally {
            session.setDefaultReadOnly(false);
        }
    }
}
