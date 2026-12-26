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
package org.grails.datastore.gorm.neo4j.engine

import java.util.function.Function

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import jakarta.persistence.FetchType

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.ToMany
import org.grails.datastore.mapping.model.types.ToOne

/**
 * Adds to a query that returns nodes the columns that carry their associations: the identifiers of the associated
 * nodes for a lazy association, the nodes themselves for an eager one.
 */
@PackageScope
@CompileStatic
class Neo4jAssociationFetch {

    private final GraphPersistentEntity entity
    private final Function<String, FetchType> fetchStrategy

    /**
     * @param entity the entity the query returns
     * @param fetchStrategy the fetch type the query asks for, by association name
     */
    Neo4jAssociationFetch(GraphPersistentEntity entity, Function<String, FetchType> fetchStrategy) {
        this.entity = entity
        this.fetchStrategy = fetchStrategy
    }

    /**
     * Adds the return columns and the optional matches of the associations of the entity and of its child entities.
     * An entity without associations adds nothing, and the query then keeps its default return statement.
     */
    void addTo(CypherBuilder cypherBuilder) {
        Set<Association> associations = new TreeSet<Association>((Comparator<Association>) { Association a1, Association a2 -> a1.name <=> a2.name })
        Collection<PersistentEntity> childEntities = entity.mappingContext.getChildEntities(entity)
        for (PersistentEntity childEntity : childEntities) {
            associations.addAll(childEntity.associations)
        }
        associations.addAll(entity.associations)
        if (associations.empty) {
            return
        }

        int i = 0
        List<String> previousAssociations = []
        cypherBuilder.addReturnColumn(CypherBuilder.DEFAULT_RETURN_TYPES)

        for (Association association in associations) {
            // Neither has a separate node/relationship to collect here - Basic values
            // and Embedded's flattened properties both come back with the default
            // "RETURN n" fetch already added above.
            if (association.isBasic() || association.isEmbedded()) continue

            FetchType fetchType = fetchStrategy.apply(association.name)
            boolean isEager = fetchType.is(FetchType.EAGER)

            String r = "r${i++}"

            String associationName = association.name
            GraphPersistentEntity associatedGraphEntity = (GraphPersistentEntity) association.associatedEntity
            boolean isToMany = association instanceof ToMany
            boolean isToOne = association instanceof ToOne

            // if there are associations, add a join to get them
            String withMatch = "WITH n, ${previousAssociations.size() > 0 ? previousAssociations.join(', ') + ', ' : ''}"
            String associationIdsRef = "${associationName}Ids"
            String associationNodeRef = "${associationName}Node"
            String associationNodesRef = "${associationName}Nodes"

            boolean addOptionalMatch = false
            // If it is a one-to-many and lazy=true
            // Or it is any non-eager to-one (regardless of nullability/laziness)
            // then just collect the identifiers and not the nodes.
            // A mandatory, lazy to-one (e.g. a required hasOne) must still have its id
            // collected here - otherwise the persister has no way to know the associated
            // entity's real identifier and falls back to an association-query-executor
            // proxy whose "key" is the *parent's* id, not the target's (see
            // AssociationQueryProxyHandler.getProxyKey()), corrupting things like
            // <property>Id lookups performed before the association is initialized.
            if ((isToMany && ((ToMany) association).lazy) || (isToOne && !isEager)) {
                withMatch += "collect(DISTINCT ${associatedGraphEntity.formatId(associationNodeRef)}) as ${associationIdsRef}"
                cypherBuilder.addReturnColumn(associationIdsRef)
                previousAssociations << associationIdsRef
                addOptionalMatch = true
            } else if (isEager) {
                withMatch += "collect(DISTINCT $associationNodeRef) as $associationNodesRef"
                cypherBuilder.addReturnColumn(associationNodesRef)
                if (associatedGraphEntity.isRelationshipEntity()) {
                    withMatch += ", collect($r) as ${associationName}Rels"
                    cypherBuilder.addReturnColumn("${associationName}Rels")
                }
                previousAssociations << associationNodesRef
                addOptionalMatch = true
            }

            if (addOptionalMatch) {
                String relationshipPattern = entity.formatAssociationPatternFromExisting(association, r, CypherBuilder.NODE_VAR, associationNodeRef)
                cypherBuilder.addOptionalMatch("$relationshipPattern $withMatch")
            }
        }
    }
}
