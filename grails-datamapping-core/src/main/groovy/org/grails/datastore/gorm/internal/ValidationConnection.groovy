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
package org.grails.datastore.gorm.internal

import java.util.function.Predicate

import groovy.transform.CompileStatic

import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSourcesProvider

/**
 * Not public API. Answers which connection the validation of an instance runs on.
 *
 * <p>A save or a validation that knows its connection runs inside {@link #call}. While it runs, the instance it validates
 * is on that connection, and so is an instance its validation cascades to when the class of that instance is mapped to the
 * connection. A validation of another instance that is started inside it makes its own call and so has its own answer.
 * A flush, which does not cascade, runs inside {@link #callForInstance} and answers for its own instance only.
 * Without a call there is no answer, and the caller uses the connection that GORM resolves for the class.</p>
 */
@CompileStatic
final class ValidationConnection {

    private static final ThreadLocal<Deque<Frame>> FRAMES = new ThreadLocal<>()

    private ValidationConnection() {
    }

    /**
     * Runs the work as the validation of the instance on the connection. The default connection is a connection like any
     * other here: a call that names it, or names none, hides the connection of a call around it.
     */
    static <T> T call(String connection, Object instance, Closure<T> work) {
        return run(new Frame(instance, named(connection), true), work)
    }

    /**
     * As {@link #call(String, Object, Closure)}, for work that validates the instance without cascading: a check of
     * another instance inside it, as by a validator that an event calls directly, gets no answer from it.
     */
    static <T> T callForInstance(String connection, Object instance, Closure<T> work) {
        return run(new Frame(instance, named(connection), false), work)
    }

    private static <T> T run(Frame frame, Closure<T> work) {
        Deque<Frame> frames = FRAMES.get()
        boolean first = frames == null
        if (first) {
            frames = new ArrayDeque<Frame>()
            FRAMES.set(frames)
        }
        frames.push(frame)
        try {
            return work.call()
        } finally {
            frames.pop()
            if (first) {
                FRAMES.remove()
            }
        }
    }

    /**
     * Runs the work as the validation of the instance on the connection of the datastore, which is the connection that the
     * API of that datastore names, as in {@code book.second.save()}.
     */
    static <T> T call(Datastore datastore, Object instance, Closure<T> work) {
        String connection = null
        if (datastore instanceof ConnectionSourcesProvider) {
            connection = ((ConnectionSourcesProvider) datastore).getConnectionSources()?.getDefaultConnectionSource()?.getName()
        }
        return call(connection, instance, work)
    }

    /**
     * @return the connection of the validation that is running for this very instance, or {@code null} when none is running
     * for it or the one that is running is on the default connection
     */
    static String ofInstance(Object instance) {
        Frame frame = FRAMES.get()?.peek()
        return frame != null && frame.instance.is(instance) ? frame.connection : null
    }

    /**
     * @param target the instance a constraint is checking
     * @param mappedTo whether the class of the target is mapped to the connection of the given name
     * @return the connection the check of the target runs on, or {@code null} for the connection GORM resolves for its class
     */
    static String ofCheck(Object target, Predicate<String> mappedTo) {
        Frame frame = FRAMES.get()?.peek()
        if (frame == null || frame.connection == null) {
            return null
        }
        return frame.instance.is(target) || (frame.cascades && mappedTo.test(frame.connection)) ? frame.connection : null
    }

    private static String named(String connection) {
        return connection == null || ConnectionSource.DEFAULT == connection ? null : connection
    }

    @CompileStatic
    private static final class Frame {

        final Object instance
        final String connection
        final boolean cascades

        Frame(Object instance, String connection, boolean cascades) {
            this.instance = instance
            this.connection = connection
            this.cascades = cascades
        }
    }
}
