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
package org.grails.datastore.mapping.mongo.engine

import java.lang.ref.Reference
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

import groovy.transform.CompileStatic
import groovy.transform.Internal

/**
 * The instances whose version no write has confirmed: an unacknowledged flush took their writes as made. Their version
 * does not tell whether their row is theirs, so they are not updated as detached instances. Held by identity and weakly.
 *
 * @since 7.0.19
 */
@Internal
@CompileStatic
final class UnconfirmedInstances {

    private static final ReferenceQueue<Object> COLLECTED = new ReferenceQueue<>()
    private static final Set<IdentityReference> INSTANCES = ConcurrentHashMap.<IdentityReference> newKeySet()

    private UnconfirmedInstances() {
    }

    static void add(Object instance) {
        expunge()
        INSTANCES.add(new IdentityReference(instance, COLLECTED))
    }

    static void remove(Object instance) {
        if (!INSTANCES.isEmpty()) {
            INSTANCES.remove(new IdentityReference(instance, null))
        }
    }

    static boolean contains(Object instance) {
        !INSTANCES.isEmpty() && INSTANCES.contains(new IdentityReference(instance, null))
    }

    private static void expunge() {
        Reference<?> collected
        while ((collected = COLLECTED.poll()) != null) {
            INSTANCES.remove(collected)
        }
    }

    // equal by the identity of the instance, so that the equals and hashCode of a domain class play no part
    private static final class IdentityReference extends WeakReference<Object> {

        private final int hash

        IdentityReference(Object instance, ReferenceQueue<Object> queue) {
            super(instance, queue)
            hash = System.identityHashCode(instance)
        }

        @Override
        int hashCode() {
            hash
        }

        @Override
        boolean equals(Object other) {
            if (this.is(other)) {
                return true
            }
            if (!(other instanceof IdentityReference)) {
                return false
            }
            Object instance = get()
            instance != null && instance.is(((IdentityReference) other).get())
        }
    }
}
