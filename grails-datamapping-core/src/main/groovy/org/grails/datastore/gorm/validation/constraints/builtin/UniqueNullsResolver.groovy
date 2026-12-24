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
import groovy.transform.TupleConstructor

import grails.gorm.MultiTenant
import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.mapping.config.Entity
import org.grails.datastore.mapping.config.NullKeyStrategy
import org.grails.datastore.mapping.config.UniqueNulls
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException

/**
 * Says what a {@code unique} constraint does with the nulls of an object's key: what the constraint's own option
 * names, else what the mapping of the object's class names, else {@link UniqueNulls#WILDCARD}.
 */
@CompileStatic
@PackageScope
class UniqueNullsResolver {

    private final Class<?> owningClass
    private final UniqueNulls declared

    UniqueNullsResolver(Class<?> owningClass, UniqueNulls declared) {
        this.owningClass = owningClass
        this.declared = declared
    }

    /** Keep the database reading and its lookup on the same connection for this validation only. */
    @TupleConstructor
    static class Reading {
        final NullKeyStrategy strategy
        final String connection
    }

    Reading resolve(Object target) {
        if (declared != null && declared != UniqueNulls.DATABASE) {
            return new Reading(NullKeyStrategy.of(declared), null)
        }
        Datastore datastore = datastoreOf(owningClass)
        UniqueNulls selected = declared ?: mappedNulls(datastore, target) ?: UniqueNulls.WILDCARD
        if (selected != UniqueNulls.DATABASE) {
            return new Reading(NullKeyStrategy.of(selected), null)
        }
        // A tenant qualifier need not be a data source. Leave tenant routing to the tenant context.
        if (datastore != null && GormRegistry.insideConnectionScope() && !MultiTenant.isAssignableFrom(owningClass)) {
            String connection = GormRegistry.findStaticApi(owningClass)?.qualifier
            if (connection && connection != ConnectionSource.DEFAULT) {
                Datastore scoped = GormRegistry.findDatastore(owningClass, connection)
                return new Reading(scoped.databaseNullKeyStrategy, connection)
            }
        }
        new Reading(datastore?.databaseNullKeyStrategy ?: NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL, null)
    }

    /**
     * The class is that of the object rather than the one that owns the constraint, since validation that cascades to
     * an association uses the constraints of the declared type while a subclass can map another reading. A constraint
     * that names its option does not look a datastore up.
     */
    private UniqueNulls mappedNulls(Datastore datastore, Object target) {
        if (datastore == null) {
            return null
        }
        def handler = datastore.mappingContext.proxyHandler
        if (handler.isProxy(target) && handler.isInitialized(target)) {
            target = handler.unwrap(target)
        }
        Class<?> targetClass = handler.getProxiedClass(target)
        PersistentEntity entity = datastoreOf(targetClass)?.mappingContext?.getPersistentEntity(targetClass.name)
        Object mappedForm = entity?.mapping?.mappedForm
        return mappedForm instanceof Entity ? ((Entity) mappedForm).uniqueNulls : null
    }

    /**
     * {@code null} when none is registered for the class, as for a validator used before GORM is started or for a class
     * that is not an entity, or when it takes a tenant to find one and there is none.
     */
    private Datastore datastoreOf(Class<?> entityClass) {
        try {
            return GormRegistry.findDatastore(entityClass)
        }
        catch (IllegalStateException | IllegalArgumentException | TenantNotFoundException ignored) {
            return null
        }
    }
}
