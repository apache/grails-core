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

import grails.gorm.multitenancy.Tenants
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.engine.internal.MappingUtils
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.mongo.MongoConstants
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings

/**
 * Whether the row of an instance is stored: one with its identifier, of its class and, with discriminator
 * multi-tenancy, of the current tenant. Read from the primary, so that a row that was just written is found.
 *
 * @since 7.0.19
 */
@Internal
@CompileStatic
final class StoredRow {

    private StoredRow() {
    }

    static boolean exists(MongoDatastore datastore, MongoCollection collection, PersistentEntity entity, Serializable id) {
        collection
                .withReadPreference(ReadPreference.primary())
                .countDocuments(query(entity, id, currentTenant(datastore, entity)), new CountOptions().limit(1)) > 0
    }

    /**
     * @param tenantId The tenant the row has to belong to, or null for any row
     */
    static Document query(PersistentEntity entity, Serializable id, Serializable tenantId) {
        Document query = new Document(MongoConstants.MONGO_ID_FIELD, id)
        // the classes of a hierarchy share the collection, and only the subclasses write their name in the row
        query.put(MongoConstants.MONGO_CLASS_FIELD, entity.isRoot() ? new Document('$exists', false) : entity.discriminator)
        if (tenantId != null) {
            query.put(MappingUtils.getTargetKey((PersistentProperty) entity.tenantId), tenantId)
        }
        query
    }

    private static Serializable currentTenant(MongoDatastore datastore, PersistentEntity entity) {
        if (!entity.isMultiTenant() || datastore.multiTenancyMode != MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            return null
        }
        Serializable current = Tenants.currentId((Class<Datastore>) datastore.getClass())
        current == ConnectionSource.DEFAULT ? null : current
    }
}
