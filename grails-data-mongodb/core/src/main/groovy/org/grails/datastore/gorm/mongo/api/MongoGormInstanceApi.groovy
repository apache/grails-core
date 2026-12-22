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

package org.grails.datastore.gorm.mongo.api

import com.mongodb.ReadPreference
import com.mongodb.client.model.CountOptions
import groovy.transform.CompileStatic
import groovy.transform.Internal
import org.bson.Document

import grails.gorm.multitenancy.Tenants
import org.grails.datastore.gorm.GormInstanceApi
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.core.SessionCallback
import org.grails.datastore.mapping.engine.internal.MappingUtils
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.mongo.AbstractMongoSession
import org.grails.datastore.mapping.mongo.MongoConstants
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.engine.AssignedIdVersion
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings

/**
 * {@code merge} of an instance with an assigned identifier updates the row when it is stored, and inserts it when it is
 * not. The row is looked up when {@code merge} is called.
 *
 * @since 7.0.19
 */
@Internal
@CompileStatic
class MongoGormInstanceApi<D> extends GormInstanceApi<D> {

    MongoGormInstanceApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore)
    }

    @Override
    D merge(D instance) {
        merge(instance, Collections.emptyMap())
    }

    @Override
    D merge(D instance, Map params) {
        execute({ Session session ->
            boolean attached = attachWhenStored(instance, (AbstractMongoSession) session)
            D merged = null
            try {
                merged = save(instance, params)
            }
            finally {
                // an instance that fails validation or the write does not stay in the session
                if (attached && merged == null) {
                    session.clear(instance)
                }
            }
            merged
        } as SessionCallback<D>)
    }

    private boolean attachWhenStored(D instance, AbstractMongoSession session) {
        PersistentEntity entity = session.mappingContext.getPersistentEntity(session.mappingContext.proxyHandler.unwrap(instance).getClass().name)
        if (entity == null || !AssignedIdVersion.isAssigned(entity) || session.isStateless(entity) || session.contains(instance)) {
            return false
        }
        // a new versioned instance is left to be inserted: it has no version to update the stored row with
        if (AssignedIdVersion.tellsWhetherStored(entity) &&
                session.createEntityAccess(entity, instance).getProperty(entity.version.name) == null) {
            return false
        }
        Serializable id = (Serializable) session.getObjectIdentifier(instance)
        if (id != null && session.getCollection(entity)
                .withReadPreference(ReadPreference.primary())
                .countDocuments(rowQuery(entity, id), new CountOptions().limit(1)) > 0) {
            session.attach(instance)
            return true
        }
        false
    }

    private Document rowQuery(PersistentEntity entity, Serializable id) {
        Document query = new Document(MongoConstants.MONGO_ID_FIELD, id)
        MongoDatastore mongoDatastore = (MongoDatastore) datastore
        // the row of another tenant is not the stored row of this instance
        if (entity.isMultiTenant() && mongoDatastore.multiTenancyMode == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            query.put(MappingUtils.getTargetKey((PersistentProperty) entity.tenantId), Tenants.currentId((Class<Datastore>) mongoDatastore.getClass()))
        }
        query
    }
}
