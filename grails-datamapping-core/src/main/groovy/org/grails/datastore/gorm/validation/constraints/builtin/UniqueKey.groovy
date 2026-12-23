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

package org.grails.datastore.gorm.validation.constraints.builtin

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.grails.datastore.mapping.config.NullKeyStrategy

/**
 * Decides what to look up for the key of a {@code unique} constraint: the constrained property and its group.
 */
@CompileStatic
@PackageScope
class UniqueKey {

    /**
     * Returns the conditions a duplicate of the key has to meet, in the order of the key, where a {@code null} value
     * stands for "is null", or {@code null} when the key is not looked up at all.
     *
     * @param strategy What to do with a {@code null}
     * @param constrained The name of the constrained property, the first property of the key
     * @param key The value of each property of the key
     * @return The conditions, or {@code null}
     */
    static Map<String, Object> conditions(NullKeyStrategy strategy, String constrained, Map<String, Object> key) {
        if (!key.containsValue(null)) {
            return key
        }
        if (key.get(constrained) == null && !strategy.matchesNull()) {
            return null
        }
        if (!strategy.looksUpNullKey(key.values().every { it == null })) {
            return null
        }
        if (strategy.matchesNull()) {
            return key
        }
        key.findAll { String name, Object value -> value != null } as Map<String, Object>
    }
}
