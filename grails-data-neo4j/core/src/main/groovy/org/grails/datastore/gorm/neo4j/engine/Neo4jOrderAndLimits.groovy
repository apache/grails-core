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

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.RelationshipPersistentEntity
import org.grails.datastore.mapping.query.Query

/**
 * Writes the {@code ORDER BY}, {@code SKIP} and {@code LIMIT} part of the Cypher of a query.
 */
@PackageScope
@CompileStatic
class Neo4jOrderAndLimits {

    private static final String ORDER_BY_CLAUSE = ' ORDER BY '

    private final GraphPersistentEntity entity

    Neo4jOrderAndLimits(GraphPersistentEntity entity) {
        this.entity = entity
    }

    /**
     * @param orderBy the orders of the query
     * @param offset the number of rows to skip, null or 0 for none
     * @param max the most rows to return, null or -1 for no limit
     * @param builder the query being built, which receives the offset and the limit as parameters
     * @return the clause, empty when the query has no order, offset or limit
     */
    String build(List<Query.Order> orderBy, Integer offset, Integer max, CypherBuilder builder) {
        StringBuilder cypher = new StringBuilder()
        if (!orderBy.empty) {
            String identityName = entity.identity?.name
            String variable = entity instanceof RelationshipPersistentEntity ? RelationshipPersistentEntity.FROM : CypherBuilder.NODE_VAR
            cypher << ORDER_BY_CLAUSE
            cypher << orderBy.collect { Query.Order order ->
                // The identity property isn't necessarily a stored node property (e.g. the default
                // NATIVE id generator exposes it only via Neo4j's ID(n) function), so ordering by it
                // must go through formatId() rather than a literal <variable>.<property> reference.
                String propertyRef = order.property == identityName ? entity.formatId(variable) : "${variable}.${order.property}"
                "$propertyRef $order.direction"
            }.join(', ')
        }

        // offset/max are boxed Integer on Query and default to null (unset), not 0/-1
        if (offset != null && offset != 0) {
            int skipParam = builder.addParam(offset)
            cypher << " SKIP \$$skipParam"
        }

        if (max != null && max != -1) {
            int limitParam = builder.addParam(max)
            cypher << " LIMIT \$$limitParam"
        }
        cypher.toString()
    }
}
