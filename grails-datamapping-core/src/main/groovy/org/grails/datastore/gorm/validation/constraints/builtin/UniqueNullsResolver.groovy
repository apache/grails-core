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

import java.util.function.Function

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.mapping.config.Entity
import org.grails.datastore.mapping.config.NullKeyStrategy
import org.grails.datastore.mapping.config.UniqueNulls
import org.grails.datastore.mapping.core.Datastore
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
    private final Function<Class<?>, Datastore> datastores

    UniqueNullsResolver(Class<?> owningClass, UniqueNulls declared) {
        this(owningClass, declared, { Class<?> type -> GormRegistry.findDatastore(type) } as Function<Class<?>, Datastore>)
    }

    UniqueNullsResolver(Class<?> owningClass, UniqueNulls declared, Function<Class<?>, Datastore> datastores) {
        this.owningClass = owningClass
        this.declared = declared
        this.datastores = datastores
    }

    /**
     * @param target The object being validated
     * @return What to do with the nulls of its key. {@link UniqueNulls#DATABASE} is answered by the datastore of the
     *         owning class.
     */
    NullKeyStrategy strategyFor(Object target) {
        UniqueNulls selected = selectedFor(target)
        if (selected != UniqueNulls.DATABASE) {
            return NullKeyStrategy.of(selected)
        }
        Datastore datastore = datastoreOf(owningClass)
        datastore != null ? datastore.databaseNullKeyStrategy : NullKeyStrategy.VALUE_UNLESS_ENTIRELY_NULL
    }

    /**
     * The class is that of the object rather than the one that owns the constraint, since validation that cascades to
     * an association uses the constraints of the declared type while a subclass can map another reading. A constraint
     * that names its option does not look a datastore up.
     */
    private UniqueNulls selectedFor(Object target) {
        if (declared != null) {
            return declared
        }
        Datastore datastore = datastoreOf(owningClass)
        if (datastore == null) {
            return UniqueNulls.WILDCARD
        }
        Class<?> targetClass = datastore.mappingContext.proxyHandler.getProxiedClass(target)
        mappedNulls(datastoreOf(targetClass), targetClass) ?: UniqueNulls.WILDCARD
    }

    private static UniqueNulls mappedNulls(Datastore datastore, Class<?> entityClass) {
        PersistentEntity entity = datastore?.mappingContext?.getPersistentEntity(entityClass.name)
        Object mappedForm = entity?.mapping?.mappedForm
        return mappedForm instanceof Entity ? ((Entity) mappedForm).uniqueNulls : null
    }

    /**
     * {@code null} when none is registered for the class, as for a validator used before GORM is started or for a class
     * that is not an entity, or when it takes a tenant to find one and there is none.
     */
    private Datastore datastoreOf(Class<?> entityClass) {
        try {
            return datastores.apply(entityClass)
        }
        catch (IllegalStateException | IllegalArgumentException | TenantNotFoundException ignored) {
            return null
        }
    }
}
