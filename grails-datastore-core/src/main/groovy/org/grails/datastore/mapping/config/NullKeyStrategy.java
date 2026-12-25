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

package org.grails.datastore.mapping.config;

/**
 * What the {@code unique} validation does with a key that has a {@code null} in it: the constrained property and the
 * properties of its group.
 *
 * @since 8.1
 */
public enum NullKeyStrategy {

    /** A {@code null} group property is left out of the lookup, and a {@code null} constrained value is not checked. */
    WILDCARD(false) {
        @Override
        public boolean looksUpNullKey(boolean entirelyNull) {
            return !entirelyNull;
        }
    },

    /** A key with a {@code null} in it is never a duplicate. */
    SKIP(false) {
        @Override
        public boolean looksUpNullKey(boolean entirelyNull) {
            return false;
        }
    },

    /** A {@code null} is a value, which only another {@code null} matches. */
    VALUE(true),

    /** As {@link #VALUE}, except that a key that is {@code null} in every property is never a duplicate. */
    VALUE_UNLESS_ENTIRELY_NULL(true) {
        @Override
        public boolean looksUpNullKey(boolean entirelyNull) {
            return !entirelyNull;
        }
    };

    private final boolean matchesNull;

    NullKeyStrategy(boolean matchesNull) {
        this.matchesNull = matchesNull;
    }

    /**
     * The strategy of a reading that names what to do with a {@code null}, which {@link UniqueNulls#DATABASE} leaves
     * to the datastore.
     *
     * @param reading {@link UniqueNulls#WILDCARD}, {@link UniqueNulls#SKIP} or {@link UniqueNulls#VALUE}, not {@code null}
     * @return The strategy
     */
    public static NullKeyStrategy of(UniqueNulls reading) {
        return switch (reading) {
            case WILDCARD -> WILDCARD;
            case SKIP -> SKIP;
            case VALUE -> VALUE;
            case DATABASE -> throw new IllegalArgumentException("The database reading is answered by the datastore");
        };
    }

    /**
     * Whether a {@code null} is compared with {@code null}. When it is not, a {@code null} constrained value is not
     * checked, and a key with a {@code null} group property is either looked up without that property or not at all,
     * as {@link #looksUpNullKey} answers.
     *
     * @return Whether nulls are compared
     */
    public boolean matchesNull() {
        return matchesNull;
    }

    /**
     * Whether a key that has a {@code null} in it is looked up. A key without one always is.
     *
     * @param entirelyNull Whether every property of the key is {@code null}
     * @return Whether to look for a duplicate
     */
    public boolean looksUpNullKey(boolean entirelyNull) {
        return true;
    }
}
