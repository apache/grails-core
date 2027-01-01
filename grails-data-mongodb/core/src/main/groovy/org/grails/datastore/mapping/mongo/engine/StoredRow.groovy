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

import com.mongodb.ReadPreference
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.CountOptions
import groovy.transform.CompileStatic
import groovy.transform.Internal
import org.bson.Document

import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.mongo.MongoConstants

/**
 * Whether the row of an instance is stored: one with its identifier and of its class. Read from the primary, so that a
 * row that was just written is found.
 *
 * @since 7.0.19
 */
@Internal
@CompileStatic
final class StoredRow {

    private StoredRow() {
    }

    static boolean exists(MongoCollection collection, PersistentEntity entity, Serializable id) {
        collection
                .withReadPreference(ReadPreference.primary())
                .countDocuments(query(entity, id), new CountOptions().limit(1)) > 0
    }

    static Document query(PersistentEntity entity, Serializable id) {
        // the identifier as the row holds it, which storedAs can make another type than the property's
        Document query = new Document(MongoConstants.MONGO_ID_FIELD, MongoIdCoercion.coerceIdToStoredType(id, entity))
        // the classes of a hierarchy share the collection, and only the subclasses write their name in the row
        query.put(MongoConstants.MONGO_CLASS_FIELD, entity.isRoot() ? new Document('$exists', false) : entity.discriminator)
        query
    }
}
