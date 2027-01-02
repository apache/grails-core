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
package org.apache.grails.core.testing.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingStream;

/**
 * The throwables constructed on the calling thread while a block of code ran, whether they were thrown and
 * caught or only created, as the JDK Flight Recorder reports them through its {@code jdk.JavaExceptionThrow}
 * event.
 *
 * <p>Framework code that finds out whether something exists by catching the exception a lookup throws pays
 * for constructing that exception each time, and at startup that adds up to hundreds of thousands of them.
 * A test pins such a path by counting the throwables the path constructs:</p>
 * <pre>
 * when:
 *     ConstructedThrowables thrown = ConstructedThrowables.during { parser.parse(changeLog) }
 *
 * then:
 *     thrown.count == 0
 * </pre>
 *
 * <p>Only the calling thread is counted, so work other threads do at the same time is left out, and work the
 * block hands to another thread is too.</p>
 */
public final class ConstructedThrowables {

    private static final String THROW_EVENT = "jdk.JavaExceptionThrow";

    private static final int FRAMES_SHOWN = 12;

    private final List<Constructed> constructed;

    private ConstructedThrowables(List<Constructed> constructed) {
        this.constructed = Collections.unmodifiableList(constructed);
    }

    /**
     * Runs the block on the calling thread and records the throwables it constructs.
     *
     * @param block the code to run
     * @return the throwables the block constructed
     * @throws Throwable whatever the block throws
     */
    public static ConstructedThrowables during(ThrowingRunnable block) throws Throwable {
        long threadId = Thread.currentThread().threadId();
        List<Constructed> events = Collections.synchronizedList(new ArrayList<>());
        Instant[] window = new Instant[2];
        try (RecordingStream stream = new RecordingStream()) {
            stream.enable(THROW_EVENT).withStackTrace();
            stream.enable(Boundary.class);
            // what an event says is copied as it arrives, since the stream reuses its event objects
            stream.onEvent(THROW_EVENT, event -> {
                if (event.getThread() != null && event.getThread().getJavaThreadId() == threadId) {
                    events.add(new Constructed(event.getStartTime(), event.getClass("thrownClass").getName(), event.getString("message"), frames(event)));
                }
            });
            stream.onEvent(Boundary.NAME, event -> {
                if (event.getThread() != null && event.getThread().getJavaThreadId() == threadId) {
                    window[event.getBoolean("end") ? 1 : 0] = event.getStartTime();
                }
            });
            stream.startAsync();
            Boundary begin = new Boundary();
            begin.commit();
            try {
                block.run();
            }
            finally {
                Boundary end = new Boundary();
                end.end = true;
                end.commit();
                stream.stop();
            }
        }
        if (window[0] == null || window[1] == null) {
            throw new IllegalStateException("The flight recorder did not report the bounds of the block");
        }
        List<Constructed> inWindow = new ArrayList<>();
        synchronized (events) {
            for (Constructed event : events) {
                if (!event.at().isBefore(window[0]) && !event.at().isAfter(window[1])) {
                    inWindow.add(event);
                }
            }
        }
        return new ConstructedThrowables(inWindow);
    }

    /**
     * @return how many throwables the block constructed
     */
    public int getCount() {
        return constructed.size();
    }

    /**
     * @param type a throwable type
     * @return how many throwables of the type, or of a subtype of it, the block constructed
     */
    public int count(Class<? extends Throwable> type) {
        return (int) constructed.stream().filter(it -> isA(it.type, type)).count();
    }

    /**
     * @return how many throwables of each type the block constructed, by class name, the most frequent first
     */
    public Map<String, Long> getCountsByType() {
        return constructed.stream()
                .collect(Collectors.groupingBy(it -> it.type, Collectors.counting()))
                .entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }

    /**
     * @return the type, message and top frames of each throwable the block constructed, in the order constructed
     */
    public List<String> getDescriptions() {
        return constructed.stream().map(Constructed::toString).collect(Collectors.toList());
    }

    @Override
    public String toString() {
        if (constructed.isEmpty()) {
            return "no throwables constructed";
        }
        return constructed.size() + " throwables constructed " + getCountsByType() + "\n" + String.join("\n", getDescriptions());
    }

    private static boolean isA(String className, Class<? extends Throwable> type) {
        if (type.getName().equals(className)) {
            return true;
        }
        try {
            ClassLoader loader = type.getClassLoader() != null ? type.getClassLoader() : ClassLoader.getSystemClassLoader();
            return type.isAssignableFrom(Class.forName(className, false, loader));
        }
        catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static List<String> frames(RecordedEvent event) {
        RecordedStackTrace stackTrace = event.getStackTrace();
        if (stackTrace == null) {
            return Collections.emptyList();
        }
        List<String> frames = new ArrayList<>();
        boolean constructing = true;
        for (RecordedFrame frame : stackTrace.getFrames()) {
            String type = frame.getMethod().getType().getName();
            String method = frame.getMethod().getName();
            if (type.startsWith("jdk.jfr.") || type.startsWith("jdk.internal.event.")) {
                continue;
            }
            if (constructing && ("<init>".equals(method) || "fillInStackTrace".equals(method))) {
                continue;
            }
            constructing = false;
            frames.add(type + "." + method + ":" + frame.getLineNumber());
            if (frames.size() == FRAMES_SHOWN) {
                break;
            }
        }
        return frames;
    }

    /**
     * A block of code that may throw anything.
     */
    @FunctionalInterface
    public interface ThrowingRunnable {

        void run() throws Throwable;
    }

    private record Constructed(Instant at, String type, String message, List<String> frames) {

        @Override
        public String toString() {
            return type + (message != null ? ": " + message : "") + frames.stream().map(it -> "\n    at " + it).collect(Collectors.joining());
        }
    }

    @Name(Boundary.NAME)
    @Label("Constructed Throwables Boundary")
    @StackTrace(false)
    static final class Boundary extends Event {

        static final String NAME = "org.apache.grails.testing.ConstructedThrowablesBoundary";

        @Label("End")
        boolean end;
    }
}
