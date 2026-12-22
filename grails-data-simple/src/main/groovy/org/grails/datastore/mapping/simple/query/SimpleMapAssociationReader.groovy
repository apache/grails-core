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
package org.grails.datastore.mapping.simple.query

import groovy.transform.PackageScope

import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValue
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Embedded
import org.grails.datastore.mapping.model.types.ToOne
import org.grails.datastore.mapping.query.AssociationQuery
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.simple.engine.SimpleMapEntityPersister

/**
 * Finds the owners whose associated entities satisfy the condition of a block on an association.
 */
@PackageScope
class SimpleMapAssociationReader {

    private final Session session
    private final SimpleMapEntityPersister entityPersister

    SimpleMapAssociationReader(Session session, SimpleMapEntityPersister entityPersister) {
        this.session = session
        this.entityPersister = entityPersister
    }

    /**
     * @param owners the stored entries of the queried family, by identifier
     * @param association the association the block is on
     * @param condition called with an associated entity
     * @return the identifiers of the owners that match
     */
    List findOwners(owners, Association association, Closure condition) {
        owners?.findAll { owner ->
            association instanceof ToOne ? matchesOne(owner, association, condition) : matchesAny(owner, association, condition)
        }?.keySet()?.toList()
    }

    /**
     * @param owners the stored entries of the queried family, by identifier
     * @param association the association the block is on
     * @param ids the identifiers of associated entities
     * @return the identifiers of the owners that refer to any of them
     */
    List findOwnersReferringTo(owners, Association association, Collection ids) {
        // compared as text: the stored keys and the identifiers of the entities can differ in type
        Set wanted = (ids ?: []).collect { String.valueOf(it) } as Set
        owners?.findAll { owner ->
            storedReferences(owner, association).any { wanted.contains(String.valueOf(it)) }
        }?.keySet()?.toList()
    }

    /**
     * Whether the owners store what they refer to. They do not on the other side of a hasOne or of a one-to-one.
     */
    boolean canFollow(owners, Association association) {
        if (!(association instanceof ToOne)) {
            return true
        }
        String key = storedKey(association)
        !((ToOne) association).isForeignKeyInChild() && (owners?.any { it.value.containsKey(key) } ?: false)
    }

    /** Whether the block, or a block nested in it, is on an association stored under a key other than its name. */
    static boolean usesMappedKey(Association association, Query.Junction criteria) {
        (!(association instanceof Embedded) && storedKey(association) != association.name) || hasMappedKeyBlock(criteria)
    }

    private static boolean hasMappedKeyBlock(Query.Junction criteria) {
        criteria.criteria.any { criterion ->
            if (criterion instanceof AssociationQuery) {
                AssociationQuery nested = (AssociationQuery) criterion
                return usesMappedKey(nested.association, (Query.Junction) nested.criteria)
            }
            criterion instanceof Query.Junction && hasMappedKeyBlock((Query.Junction) criterion)
        }
    }

    private Collection storedReferences(owner, Association association) {
        if (association instanceof ToOne) {
            return [owner.value[storedKey(association)]]
        }
        entityPersister.getAssociationIndexer(owner.value, association).query(owner.key) ?: []
    }

    private matchesOne(owner, Association association, Closure condition) {
        // a block on an embedded association is not read under a key: there is no persister to retrieve it from
        def id = owner.value[association instanceof Embedded ? association.name : storedKey(association)]

        // If the entity isn't mocked properly this will happen and can cause a NPE.
        PersistentEntity associatedEntity = association.associatedEntity
        if (associatedEntity == null) {
            throw new IllegalStateException("No associated entity found for ${association.owner}.${association.name}")
        }

        def associated = session.retrieve(associatedEntity.javaClass, id)
        associated ? condition.call(associated) : false
    }

    private matchesAny(owner, Association association, Closure condition) {
        def ids = entityPersister.getAssociationIndexer(owner.value, association).query(owner.key)
        ids ? session.retrieveAll(association.associatedEntity.javaClass, ids).any(condition) : false
    }

    /** The key a property is stored under: the key of its mapping, or its name when the mapping gives none. */
    private static String storedKey(PersistentProperty property) {
        KeyValue mapped = (KeyValue) property.getMapping()?.getMappedForm()
        mapped?.getKey() != null ? mapped.getKey() : property.name
    }
}
