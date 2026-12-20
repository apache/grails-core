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

    private ValidationConnection() {
    }

    /**
     * @return the connection the save or validation running on this thread names, or {@code null} when it names none
     */
    static String current() {
        return CURRENT.get()
    }

    /**
     * Runs the callable with the connection of this datastore as that of the validation, so that the {@code unique}
     * constraint checks the connection a save or a validation names and not the default connection. The datastore of the
     * default connection names none: a save through it, made while a save on another connection runs, is checked on the
     * default connection and not on the one the outer save named.
     */
    static <T> T call(Datastore datastore, Closure<T> callable) {
        String connection = nameOf(datastore)
        String previous = enter(ConnectionSource.DEFAULT == connection ? null : connection)
        try {
            return callable.call()
        } finally {
            leave(previous)
        }
    }

    /**
     * Makes the connection the one the validation on this thread names, until {@link #leave} is called with the result, for a
     * caller that cannot pass a closure. Null, which is the default connection, names none.
     *
     * @return the connection that was named before, to hand to {@link #leave}
     */
    static String enter(String connection) {
        String previous = CURRENT.get()
        if (connection == null) {
            CURRENT.remove()
        } else {
            CURRENT.set(connection)
        }
        return previous
    }

    static void leave(String previous) {
        if (previous == null) {
            CURRENT.remove()
        } else {
            CURRENT.set(previous)
        }
    }

    private static String nameOf(Datastore datastore) {
        if (datastore instanceof ConnectionSourcesProvider) {
            return ((ConnectionSourcesProvider) datastore).getConnectionSources()?.getDefaultConnectionSource()?.getName()
        }
        return null
    }
}
