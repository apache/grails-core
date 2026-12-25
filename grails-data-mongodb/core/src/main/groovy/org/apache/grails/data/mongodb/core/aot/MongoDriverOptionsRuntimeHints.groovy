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
package org.apache.grails.data.mongodb.core.aot

import groovy.transform.CompileStatic

import com.mongodb.client.model.CountOptions
import com.mongodb.client.model.CreateCollectionOptions
import com.mongodb.client.model.DeleteOptions
import com.mongodb.client.model.DropIndexOptions
import com.mongodb.client.model.FindOneAndDeleteOptions
import com.mongodb.client.model.FindOneAndReplaceOptions
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.UpdateOptions

import org.springframework.aot.hint.MemberCategory
import org.springframework.aot.hint.RuntimeHints
import org.springframework.aot.hint.RuntimeHintsRegistrar

/**
 * Registers the reflection a native image needs to turn a map into one of the MongoDB driver's options objects.
 *
 * <p>{@link org.grails.datastore.mapping.mongo.MongoConstants#mapToObject} creates the options through their
 * constructor, asks them which of the map's names they respond to, and calls the methods of those names. That is
 * how the options of an index a domain class declares reach the driver as the datastore starts, and how the
 * methods GORM adds to the driver's collections and databases take their options as a map. The options are the
 * driver's classes, so no scan of the framework's packages finds them.</p>
 *
 * <p>The declared methods are registered as well as the public ones, inherited ones included, because Groovy
 * reads the declared methods of a class and of each of its superclasses to answer what it responds to.</p>
 *
 * @since 9.0
 */
@CompileStatic
class MongoDriverOptionsRuntimeHints implements RuntimeHintsRegistrar {

    /** Every type {@code mapToObject} is called with, in this module and in the extensions of the driver. */
    private static final Class<?>[] OPTIONS = [
            CountOptions,
            CreateCollectionOptions,
            DeleteOptions,
            DropIndexOptions,
            FindOneAndDeleteOptions,
            FindOneAndReplaceOptions,
            FindOneAndUpdateOptions,
            IndexOptions,
            ReplaceOptions,
            UpdateOptions
    ]

    @Override
    void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        for (Class<?> type in OPTIONS) {
            hints.reflection().registerType(type,
                    MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INVOKE_DECLARED_METHODS)
        }
    }
}
