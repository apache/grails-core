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
package org.apache.grails.benchmarks.dispatch;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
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
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

import org.springframework.validation.Errors;

import org.apache.grails.benchmarks.gorm.BenchmarkBook;
import org.grails.datastore.gorm.GormValidateable;
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable;

/**
 * Exercises GORM traits on an enhanced entity and compares adapted and exact handles to the same getter.
 */
@State(Scope.Benchmark)
@Threads(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms1g", "-Xmx1g", "-XX:+UseG1GC"})
public class GroovyTraitDispatchBenchmark {

    private DirtyCheckable dirty;
    private GormValidateable validateable;
    private BenchmarkBook book;
    private MethodHandle getter;

    @Setup
    public void setup() throws Throwable {
        book = new BenchmarkBook();
        book.setTitle("Grails");
        dirty = book;
        validateable = book;
        getter = MethodHandles.lookup().findVirtual(BenchmarkBook.class, "getTitle", MethodType.methodType(String.class));
        trackChanges();
        if (hasChanged() || !markDirty().listDirtyPropertyNames().contains("title") || !hasChanged()) {
            throw new IllegalStateException("Expected a tracked change to title");
        }
        getErrors().reject("invalid");
        if (!hasErrors() || clearErrors().hasErrors() || hasErrors()) {
            throw new IllegalStateException("Expected validation errors to be cleared");
        }
        if (!"Grails".equals(invoke()) || !"Grails".equals(invokeExact())) {
            throw new IllegalStateException("Getter returned the wrong title");
        }
    }

    @Benchmark
    public DirtyCheckable trackChanges() {
        dirty.trackChanges();
        return dirty;
    }

    @Benchmark
    public DirtyCheckable markDirty() {
        // Start clean so every invocation records the original value.
        dirty.trackChanges();
        dirty.markDirty("title");
        return dirty;
    }

    @Benchmark
    public boolean hasChanged() {
        return dirty.hasChanged();
    }

    @Benchmark
    public Errors getErrors() {
        return validateable.getErrors();
    }

    @Benchmark
    public GormValidateable clearErrors() {
        validateable.clearErrors();
        return validateable;
    }

    @Benchmark
    public boolean hasErrors() {
        return validateable.hasErrors();
    }

    @Benchmark
    public Object invoke() throws Throwable {
        return getter.invoke((Object) book);
    }

    @Benchmark
    public String invokeExact() throws Throwable {
        return (String) getter.invokeExact(book);
    }
}
