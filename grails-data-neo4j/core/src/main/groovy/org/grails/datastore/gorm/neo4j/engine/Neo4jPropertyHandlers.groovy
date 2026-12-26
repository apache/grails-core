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
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.RelationshipPersistentEntity
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery.CriterionHandler
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery.CypherExpression
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.query.Query

/**
 * The handlers that compare a property with a value: equality, the identifier, the pattern matches, {@code in},
 * the null and empty checks and {@code between}.
 */
@PackageScope
@CompileStatic
class Neo4jPropertyHandlers {

    static Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Query.Criterion>> handlers() {
        [
                (Query.Equals): new CriterionHandler<Query.Equals>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity graphEntity, Query.Equals criterion, CypherBuilder builder, String prefix) {
                Neo4jMappingContext mappingContext = (Neo4jMappingContext) graphEntity.mappingContext
                int paramNumber = builder.addParam(mappingContext.convertToNative(criterion.value))
                PersistentProperty association = graphEntity.getPropertyByName(criterion.property)
                boolean isRelationshipEntity = graphEntity.isRelationshipEntity()

                String lhs
                if (association instanceof Association && !(association instanceof Basic)) {

                    if (isRelationshipEntity && RelationshipPersistentEntity.isRelationshipAssociation((Association) association)) {
                        lhs = graphEntity.formatId(association.name)
                    } else {
                        String targetNodeName = "m_${builder.getNextMatchNumber()}"
                        builder.addMatch(
                                graphEntity.formatAssociationPatternFromExisting((Association) association, '', prefix, targetNodeName)
                        )
                        lhs = graphEntity.formatId(targetNodeName)
                    }

                } else {
                    if (isRelationshipEntity && criterion.property == RelationshipPersistentEntity.TYPE) {
                        builder.replaceFirstRelationshipMatch(((RelationshipPersistentEntity) graphEntity).buildRelationshipMatchTo(null, CypherBuilder.REL_VAR))
                        lhs = "TYPE($CypherBuilder.REL_VAR)"
                    } else {
                        lhs = graphEntity.formatProperty(prefix, criterion.property)
                    }
                }

                return new CypherExpression(lhs, "\$$paramNumber", CriterionHandler.OPERATOR_EQUALS)
            }

                },
                (Query.IdEquals): new CriterionHandler<Query.IdEquals>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.IdEquals criterion, CypherBuilder builder, String prefix) {
                int paramNumber = Neo4jCriterionTranslator.addParameter(builder, entity, criterion)
                return new CypherExpression(entity.formatId(prefix), "\$$paramNumber", CriterionHandler.OPERATOR_EQUALS)
            }
                },
                (Query.Like): new CriterionHandler<Query.Like>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.Like criterion, CypherBuilder builder, String prefix) {
                int paramNumber = Neo4jCriterionTranslator.addParameter(builder, entity, criterion)
                String operator = Neo4jLikeOperator.resolve(criterion, builder, paramNumber, false)
                String propertyRef = entity.formatProperty(prefix, criterion.property)
                CypherExpression expression = new CypherExpression(propertyRef, "\$$paramNumber", operator)
                if (operator == CriterionHandler.OPERATOR_CONTAINS || operator == CriterionHandler.OPERATOR_ENDS_WITH) {
                    // When Neo4j 3.5 answers these from an index without reading the value of the property, it misses
                    // what the current transaction created or changed. The comparison makes it read the value and
                    // excludes nothing, since the text that is searched for is never empty here.
                    return new CypherExpression("($expression AND $propertyRef <> '')")
                }
                return expression
            }
                },
                (Query.ILike): new CriterionHandler<Query.ILike>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.ILike criterion, CypherBuilder builder, String prefix) {
                int paramNumber = Neo4jCriterionTranslator.addParameter(builder, entity, criterion)
                String operator = Neo4jLikeOperator.resolve(criterion, builder, paramNumber, true)
                String propertyRef = entity.formatProperty(prefix, criterion.property)
                String parameterRef = "\$$paramNumber"
                if (operator != CriterionHandler.OPERATOR_LIKE) {
                    propertyRef = "lower($propertyRef)"
                    parameterRef = "lower($parameterRef)"
                }
                return new CypherExpression(propertyRef, parameterRef, operator)
            }
                },
                (Query.RLike): new CriterionHandler<Query.RLike>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.RLike criterion, CypherBuilder builder, String prefix) {
                int paramNumber = Neo4jCriterionTranslator.addParameter(builder, entity, criterion)
                return new CypherExpression(entity.formatProperty(prefix, criterion.property), "\$$paramNumber", CriterionHandler.OPERATOR_LIKE)
            }
                },
                (Query.In): new CriterionHandler<Query.In>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.In criterion, CypherBuilder builder, String prefix) {
                int paramNumber = Neo4jCriterionTranslator.addParameter(builder, entity, criterion)
                GraphPersistentEntity graphPersistentEntity = (GraphPersistentEntity) entity
                String lhs
                Collection values = ((Query.In) criterion).values
                if (graphPersistentEntity.isRelationshipEntity()) {
                    PersistentProperty persistentProperty = entity.getPropertyByName(criterion.property)
                    if (RelationshipPersistentEntity.isRelationshipAssociation(persistentProperty)) {
                        GraphPersistentEntity associatedEntity = (GraphPersistentEntity) ((Association) persistentProperty).associatedEntity
                        lhs = associatedEntity.formatId(criterion.property)
                        def associatedReflector = associatedEntity.reflector
                        values = values?.collect {
                            associatedReflector.getIdentifier(it)
                        }
                    } else {
                        lhs = graphPersistentEntity.formatProperty(prefix, criterion.property)
                    }
                } else {
                    lhs = graphPersistentEntity.formatProperty(prefix, criterion.property)
                }
                builder.replaceParamAt(paramNumber, convertEnumsInList(values))
                PersistentProperty inProperty = entity.getPropertyByName(criterion.property)
                if (inProperty instanceof Basic) {
                    // A Basic collection is stored as a native array property on the node (e.g. n.schools),
                    // so "in" here means "does that array overlap the given values" - Cypher's plain
                    // `x IN list` would instead compare the whole array against each scalar in the list.
                    return new CypherExpression("ANY(x IN $lhs WHERE x IN \$$paramNumber)")
                }
                return new CypherExpression(lhs, "\$$paramNumber", CriterionHandler.OPERATOR_IN)
            }
                },
                (Query.IsNull): new CriterionHandler<Query.IsNull>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.IsNull criterion, CypherBuilder builder, String prefix) {
                return new CypherExpression("${entity.formatProperty(prefix, criterion.property)} IS NULL")
            }
                },
                (Query.IsEmpty): new CriterionHandler<Query.IsEmpty>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.IsEmpty criterion, CypherBuilder builder, String prefix) {
                return new CypherExpression("length(${entity.formatProperty(prefix, criterion.property)}) = 0")
            }
                },
                (Query.IsNotEmpty): new CriterionHandler<Query.IsNotEmpty>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.IsNotEmpty criterion, CypherBuilder builder, String prefix) {
                return new CypherExpression("length(${entity.formatProperty(prefix, criterion.property)}) > 0")
            }
                },
                (Query.IsNotNull): new CriterionHandler<Query.IsNotNull>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.IsNotNull criterion, CypherBuilder builder, String prefix) {
                return new CypherExpression("${entity.formatProperty(prefix, criterion.property)} IS NOT NULL")
            }
                },
                (Query.Between): new CriterionHandler<Query.Between>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.Between criterion, CypherBuilder builder, String prefix) {
                int paramNumber = Neo4jCriterionTranslator.addParameter(builder, entity, criterion)
                Neo4jMappingContext mappingContext = (Neo4jMappingContext) entity.mappingContext
                int paramNumberFrom = builder.addParam(mappingContext.convertToNative(criterion.from))
                int parmaNumberTo = builder.addParam(mappingContext.convertToNative(criterion.to))
                new CypherExpression("\$$paramNumberFrom<=${prefix}.$criterion.property and ${prefix}.$criterion.property<=\$$parmaNumberTo")
            }
                }
        ] as Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Query.Criterion>>
    }

    private static Collection convertEnumsInList(Collection collection) {
        collection.collect {
            it != null && it.getClass().isEnum() ? it.toString() : it
        }
    }
}
