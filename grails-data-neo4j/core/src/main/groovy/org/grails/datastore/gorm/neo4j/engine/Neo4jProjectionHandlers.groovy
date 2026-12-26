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
import org.grails.datastore.gorm.neo4j.RelationshipUtils
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery.ProjectionHandler
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.QueryException

/**
 * The handlers that write the return column of each projection of a query.
 */
@PackageScope
@CompileStatic
class Neo4jProjectionHandlers {

    static Map<Class<? extends Query.Projection>, ProjectionHandler<? extends Query.Projection>> handlers() {
        [
                (Query.CountProjection): new ProjectionHandler<Query.CountProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.CountProjection projection, CypherBuilder builder) {
                return ProjectionHandler.COUNT
            }
                },
                (Query.IdProjection): new ProjectionHandler<Query.IdProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.IdProjection projection, CypherBuilder builder) {
                GraphPersistentEntity graphEntity = (GraphPersistentEntity) entity

                if (graphEntity.isRelationshipEntity()) {
                    return graphEntity.formatId(CypherBuilder.REL_VAR)
                } else {
                    return graphEntity.formatId(CypherBuilder.NODE_VAR)
                }
            }
                },
                (Query.CountDistinctProjection): new ProjectionHandler<Query.CountDistinctProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.CountDistinctProjection projection, CypherBuilder builder) {
                GraphPersistentEntity graphEntity = (GraphPersistentEntity) entity
                String var = graphEntity.formatProperty(graphEntity.variableName, projection.propertyName)
                return "count( distinct ${var} )"
            }
                },
                (Query.MinProjection): new ProjectionHandler<Query.MinProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.MinProjection projection, CypherBuilder builder) {
                GraphPersistentEntity graphEntity = (GraphPersistentEntity) entity
                String var = graphEntity.formatProperty(graphEntity.variableName, projection.propertyName)

                return "min(${var})"
            }
                },
                (Query.MaxProjection): new ProjectionHandler<Query.MaxProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.MaxProjection projection, CypherBuilder builder) {
                GraphPersistentEntity graphEntity = (GraphPersistentEntity) entity
                String var = graphEntity.formatProperty(graphEntity.variableName, projection.propertyName)

                return "max(${var})"
            }
                },
                (Query.SumProjection): new ProjectionHandler<Query.SumProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.SumProjection projection, CypherBuilder builder) {
                GraphPersistentEntity graphEntity = (GraphPersistentEntity) entity
                String var = graphEntity.formatProperty(graphEntity.variableName, projection.propertyName)
                return "sum(${var})"
            }
                },
                (Query.AvgProjection): new ProjectionHandler<Query.AvgProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.AvgProjection projection, CypherBuilder builder) {
                GraphPersistentEntity graphEntity = (GraphPersistentEntity) entity
                String var = graphEntity.formatProperty(graphEntity.variableName, projection.propertyName)
                return "avg($var)"
            }
                },
                (Query.PropertyProjection): new ProjectionHandler<Query.PropertyProjection>() {

            @Override
            @CompileStatic
            String handle(PersistentEntity entity, Query.PropertyProjection projection, CypherBuilder builder) {
                String propertyName = ((Query.PropertyProjection) projection).propertyName
                PersistentProperty association = entity.getPropertyByName(propertyName)
                GraphPersistentEntity graphEntity = (GraphPersistentEntity) entity
                String var = graphEntity.variableName
                if (association instanceof Association && !(association instanceof Basic)) {
                    if (entity instanceof RelationshipPersistentEntity) {
                        throw new QueryException("Cannot apply projection on property [$propertyName] of class [$entity.name]. Associations on relationships are not allowed")
                    }
                    def targetNodeName = "${association.name}_${builder.getNextMatchNumber()}"
                    builder.addMatch("(n)${RelationshipUtils.matchForAssociation((Association) association)}(${targetNodeName})")
                    return targetNodeName
                } else {
                    return graphEntity.formatProperty(var, propertyName)
                }
            }
                }
        ] as Map<Class<? extends Query.Projection>, ProjectionHandler<? extends Query.Projection>>
    }
}
