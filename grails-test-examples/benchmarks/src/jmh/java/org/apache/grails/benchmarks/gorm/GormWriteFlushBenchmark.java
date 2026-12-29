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
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Compares flushes of managed books and single-row queries with a warm persistence context.
 */
@State(Scope.Benchmark)
@Threads(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms1g", "-Xmx1g", "-XX:+UseG1GC"})
public class GormWriteFlushBenchmark {

    private GormFixture fixture;
    private BenchmarkBook book;
    private int inserts;

    @Setup
    public void setup() {
        fixture = new GormFixture();
        fixture.seed(1);
        book = fixture.getById().getFirst();
        if (flushClean().hasChanged() || list().getFirst() != book || executeQuery().getFirst() != book) {
            throw new IllegalStateException("Expected a clean, managed book");
        }
        updateAndFlush();
        fixture.getSession().clear();
        book = fixture.getById().getFirst();
        if (book.getPages() != 2 || book.hasChanged()) {
            throw new IllegalStateException("Update did not persist");
        }
        var inserted = saveAndFlush();
        fixture.getSession().clear();
        if (inserted.getId() == null || list().size() != 2) {
            throw new IllegalStateException("Insert did not persist");
        }
        fixture.rollback();
        fixture.begin();
        book = fixture.getById().getFirst();
        inserts = 0;
    }

    @TearDown
    public void tearDown() {
        fixture.close();
    }

    @Benchmark
    public BenchmarkBook saveAndFlush() {
        // Bound the H2 undo log and keep previous inserts out of subsequent dirty checks.
        if (inserts == 256) {
            fixture.rollback();
            fixture.begin();
            inserts = 0;
        }
        fixture.getSession().clear();
        inserts++;
        var inserted = GormFixture.insert(1);
        fixture.getSession().flush();
        return inserted;
    }

    @Benchmark
    public BenchmarkBook updateAndFlush() {
        book.setPages(book.getPages() + 1);
        fixture.getSession().flush();
        return book;
    }

    @Benchmark
    public BenchmarkBook flushClean() {
        fixture.getSession().flush();
        return book;
    }

    @Benchmark
    public List<BenchmarkBook> executeQuery() {
        return GormFixture.hql();
    }

    @Benchmark
    public List<BenchmarkBook> list() {
        return GormFixture.list();
    }
}
