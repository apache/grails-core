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

import groovy.transform.CompileStatic

import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSourcesProvider

/**
 * Not public API. The connection that the save or validation running on this thread names, such as
 * {@code book.third.save()}, for the {@code unique} constraint, which has to check the connection that the instance is saved on.
 */
@CompileStatic
final class ValidationConnection {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>()

    // the connection of each instance that a check at a flush or a commit is validating
    private static final ThreadLocal<IdentityHashMap<Object, String>> PINNED = new ThreadLocal<>()

    private ValidationConnection() {
    }

    /**
     * @return the connection the save or validation running on this thread names, or {@code null} when it names none
     */
    static String current() {
        return CURRENT.get()
    }

    /**
     * Runs the callable with the connection of this datastore as that of the validation of the instance, so that the
     * {@code unique} constraint checks the connection a save or a validation names and not the default connection. The
     * datastore of the default connection names none: a save through it, made while a save on another connection runs, is
     * checked on the default connection and not on the one the outer save named.
     */
    static <T> T call(Datastore datastore, Object instance, Closure<T> callable) {
        String name = nameOf(datastore)
        return callNamed(name == ConnectionSource.DEFAULT ? null : name, instance, callable)
    }

    /**
     * Runs the callable with the named connection as that of the validation of the instance. Used where only the name is
     * known, such as the connection of the session of a persistence event. Unlike {@link #call}, naming the default
     * connection here does name it: a flush of the default session inside a connection block checks the default connection
     * and not that of the block. An instance that {@link #callPinned} is validating keeps its connection, whatever this call
     * names.
     */
    static <T> T callNamed(String connection, Object instance, Closure<T> callable) {
        String pinned = PINNED.get()?.get(instance)
        String named = pinned ?: connection
        String previous = CURRENT.get()
        if (named == previous) {
            return callable.call()
        }
        if (named == null) {
            CURRENT.remove()
        } else {
            CURRENT.set(named)
        }
        try {
            return callable.call()
        } finally {
            if (previous == null) {
                CURRENT.remove()
            } else {
                CURRENT.set(previous)
            }
        }
    }

    private static String nameOf(Datastore datastore) {
        if (datastore instanceof ConnectionSourcesProvider) {
            return ((ConnectionSourcesProvider) datastore).getConnectionSources()?.getDefaultConnectionSource()?.getName()
        }
        return null
    }

    /**
     * Runs the callable, a validation of an instance that Hibernate starts at a flush or at a commit, on the named connection
     * and keeps that connection for every {@link #call} made for that instance, whichever connection the validate API that
     * the instance reaches belongs to. A validation of another instance names its own connection.
     */
    static <T> T callPinned(String connection, Object instance, Closure<T> callable) {
        if (connection == null) {
            return callable.call()
        }
        return callNamed(connection, instance) {
            IdentityHashMap<Object, String> pins = PINNED.get()
            if (pins == null) {
                pins = new IdentityHashMap<Object, String>()
                PINNED.set(pins)
            }
            // a pinned call for an instance that is already pinned leaves the pin as it found it
            boolean added = !pins.containsKey(instance)
            if (added) {
                pins.put(instance, CURRENT.get())
            }
            try {
                return callable.call()
            } finally {
                if (added) {
                    pins.remove(instance)
                    if (pins.isEmpty()) {
                        PINNED.remove()
                    }
                }
            }
        }
    }
}
