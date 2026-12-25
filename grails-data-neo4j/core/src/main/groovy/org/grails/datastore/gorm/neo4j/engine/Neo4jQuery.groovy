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
import groovy.transform.EqualsAndHashCode
import groovy.util.logging.Slf4j

import java.lang.reflect.Constructor
import java.util.function.Function

import jakarta.persistence.FetchType

import org.neo4j.driver.QueryRunner
import org.neo4j.driver.Result

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.Neo4jSession
import org.grails.datastore.gorm.neo4j.RelationshipPersistentEntity
import org.grails.datastore.gorm.neo4j.RelationshipUtils
import org.grails.datastore.gorm.neo4j.collection.Neo4jResultList
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.model.types.Embedded
import org.grails.datastore.mapping.query.AssociationQuery
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.QueryException

/**
 * perform criteria queries on a Neo4j backend
 *
 * @author Stefan Armbruster <stefan@armbruster-it.de>
 * @author Graeme Rocher
 */
@CompileStatic
@Slf4j
class Neo4jQuery extends Query {

    final Neo4jEntityPersister neo4jEntityPersister
    final boolean isRelationshipEntity

    Neo4jQuery(Neo4jSession session, PersistentEntity entity, Neo4jEntityPersister neo4jEntityPersister) {
        super(session, entity)
        session.assertTransaction()
        this.neo4jEntityPersister = neo4jEntityPersister
        this.isRelationshipEntity = entity instanceof RelationshipPersistentEntity
    }

    private static Map<Class<? extends Query.PropertyComparisonCriterion>, String> COMPARISON_OPERATORS = [
            (Query.GreaterThanEqualsProperty): CriterionHandler.OPERATOR_GREATER_THAN_EQUALS,
            (Query.EqualsProperty): CriterionHandler.OPERATOR_EQUALS,
            (Query.NotEqualsProperty): CriterionHandler.OPERATOR_NOT_EQUALS,
            (Query.LessThanEqualsProperty): CriterionHandler.OPERATOR_LESS_THAN_EQUALS,
            (Query.LessThanProperty): CriterionHandler.OPERATOR_LESS_THAN,
            (Query.GreaterThanProperty): CriterionHandler.OPERATOR_GREATER_THAN
    ]

    protected static Map<Class<? extends Query.Projection>, ProjectionHandler<? extends Projection>> PROJECT_HANDLERS = [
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
    ] as Map<Class<? extends Query.Projection>, ProjectionHandler<? extends Projection>>

    public static Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Criterion>> CRITERION_HANDLERS = [
            (Query.Conjunction): new CriterionHandler<Query.Conjunction>() {

        @Override
        @CompileStatic
        CypherExpression handle(GraphPersistentEntity entity, Query.Conjunction criterion, CypherBuilder builder, String prefix) {
            def inner = ((Query.Junction) criterion).criteria
                    .collect { Query.Criterion it -> dispatchCriterion(it, entity, builder, prefix).toString() }
                    .join(CriterionHandler.OPERATOR_AND)
            return new CypherExpression(inner ? "( $inner )" : inner)
        }
            },
            (Query.Disjunction): new CriterionHandler<Query.Disjunction>() {

        @Override
        @CompileStatic
        CypherExpression handle(GraphPersistentEntity entity, Query.Disjunction criterion, CypherBuilder builder, String prefix) {
            def inner = ((Query.Junction) criterion).criteria
                    .collect { Query.Criterion it -> dispatchCriterion(it, entity, builder, prefix).toString() }
                    .join(CriterionHandler.OPERATOR_OR)
            return new CypherExpression(inner ? "( $inner )" : inner)
        }
            },
            (Query.Negation): new CriterionHandler<Query.Negation>() {

        @Override
        @CompileStatic
        CypherExpression handle(GraphPersistentEntity entity, Query.Negation criterion, CypherBuilder builder, String prefix) {
            List<Query.Criterion> criteria = criterion.criteria
            def disjunction = new Query.Disjunction(criteria)
            new CypherExpression("NOT (${dispatchCriterion(disjunction, entity, builder, prefix)})")
        }
            },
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
            int paramNumber = addBuildParameterForCriterion(builder, entity, criterion)
            return new CypherExpression(entity.formatId(prefix), "\$$paramNumber", CriterionHandler.OPERATOR_EQUALS)
        }
            },
            (Query.Like): new CriterionHandler<Query.Like>() {

        @Override
        @CompileStatic
        CypherExpression handle(GraphPersistentEntity entity, Query.Like criterion, CypherBuilder builder, String prefix) {
            int paramNumber = addBuildParameterForCriterion(builder, entity, criterion)
            String operator = handleLike(criterion, builder, paramNumber, false)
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
            int paramNumber = addBuildParameterForCriterion(builder, entity, criterion)
            String operator = handleLike(criterion, builder, paramNumber, true)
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
            int paramNumber = addBuildParameterForCriterion(builder, entity, criterion)
            return new CypherExpression(entity.formatProperty(prefix, criterion.property), "\$$paramNumber", CriterionHandler.OPERATOR_LIKE)
        }
            },
            (Query.In): new CriterionHandler<Query.In>() {

        @Override
        @CompileStatic
        CypherExpression handle(GraphPersistentEntity entity, Query.In criterion, CypherBuilder builder, String prefix) {
            int paramNumber = addBuildParameterForCriterion(builder, entity, criterion)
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
            (AssociationQuery): new AssociationQueryHandler(),
            (Query.GreaterThan): ComparisonCriterionHandler.GREATER_THAN,
            (Query.GreaterThanEquals): ComparisonCriterionHandler.GREATER_THAN_EQUALS,
            (Query.LessThan): ComparisonCriterionHandler.LESS_THAN,
            (Query.LessThanEquals): ComparisonCriterionHandler.LESS_THAN_EQUALS,
            (Query.NotEquals): ComparisonCriterionHandler.NOT_EQUALS,

            (Query.GreaterThanProperty): PropertyComparisonCriterionHandler.GREATER_THAN,
            (Query.GreaterThanEqualsProperty): PropertyComparisonCriterionHandler.GREATER_THAN_EQUALS,
            (Query.LessThanProperty): PropertyComparisonCriterionHandler.LESS_THAN,
            (Query.LessThanEqualsProperty): PropertyComparisonCriterionHandler.LESS_THAN_EQUALS,
            (Query.NotEqualsProperty): PropertyComparisonCriterionHandler.NOT_EQUALS,
            (Query.EqualsProperty): PropertyComparisonCriterionHandler.EQUALS,

            (Query.Between): new CriterionHandler<Query.Between>() {

        @Override
        @CompileStatic
        CypherExpression handle(GraphPersistentEntity entity, Query.Between criterion, CypherBuilder builder, String prefix) {
            int paramNumber = addBuildParameterForCriterion(builder, entity, criterion)
            Neo4jMappingContext mappingContext = (Neo4jMappingContext) entity.mappingContext
            int paramNumberFrom = builder.addParam(mappingContext.convertToNative(criterion.from))
            int parmaNumberTo = builder.addParam(mappingContext.convertToNative(criterion.to))
            new CypherExpression("\$$paramNumberFrom<=${prefix}.$criterion.property and ${prefix}.$criterion.property<=\$$parmaNumberTo")
        }
            },
            (Query.SizeLessThanEquals): SizeCriterionHandler.LESS_THAN_EQUALS,
            (Query.SizeLessThan): SizeCriterionHandler.LESS_THAN,
            (Query.SizeEquals): SizeCriterionHandler.EQUALS,
            (Query.SizeNotEquals): SizeCriterionHandler.NOT_EQUALS,
            (Query.SizeGreaterThan): SizeCriterionHandler.GREATER_THAN,
            (Query.SizeGreaterThanEquals): SizeCriterionHandler.GREATER_THAN_EQUALS

    ] as Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Criterion>>

    /**
     * Looks up and invokes the handler registered for the given criterion's runtime class.
     * The unchecked cast is safe because CRITERION_HANDLERS is constructed so that each key's
     * value only ever receives instances of that key's class - a property the wildcard map type
     * can't express statically.
     */
    private static <C extends Query.Criterion> CypherExpression dispatchCriterion(C criterion, GraphPersistentEntity entity, CypherBuilder builder, String prefix) {
        CriterionHandler<C> handler = (CriterionHandler<C>) CRITERION_HANDLERS.get(criterion.getClass())
        if (handler == null) {
            throw new UnsupportedOperationException("Criterion of type ${criterion.class.name} are not supported by GORM for Neo4j")
        }
        return handler.handle(entity, criterion, builder, prefix)
    }

    @Override
    protected List executeQuery(PersistentEntity persistentEntity, Query.Junction criteria) {

        CypherBuilder cypherBuilder = buildBaseQuery(persistentEntity, criteria)
        GraphPersistentEntity graphEntity = (GraphPersistentEntity) persistentEntity
        cypherBuilder.setOrderAndLimits(new Neo4jOrderAndLimits((GraphPersistentEntity) entity).build(orderBy, offset, max, cypherBuilder))
        def projectionList = projections.projectionList

        if (projectionList.isEmpty()) {
            if (isRelationshipEntity) {
                cypherBuilder.addReturnColumn(CypherBuilder.DEFAULT_REL_RETURN_STATEMENT)
            } else {
                new Neo4jAssociationFetch(graphEntity, { String name -> fetchStrategy(name) } as Function<String, FetchType>).addTo(cypherBuilder)
            }
        } else {
            for (projection in projectionList) {
                cypherBuilder.addReturnColumn(buildProjection(projection, cypherBuilder))
            }
        }

        String cypher = cypherBuilder.build()
        Map<String, Object> params = cypherBuilder.getParams()

        log.debug("QUERY Cypher [$cypher] for params [$params]")

        QueryRunner statementRunner = session.hasTransaction() ? session.getTransaction().getTransaction() : boltSession
        Result executionResult = params.isEmpty() ? statementRunner.run(cypher) : statementRunner.run(cypher, params)
        if (projectionList.empty) {
            return new Neo4jResultList(offset != null ? offset : 0, executionResult, neo4jEntityPersister, lockResult)
        }
        return new Neo4jProjectionResults(persistentEntity, session).read(executionResult, projectionList.size())
    }

    /**
     * Obtains the root query for this Neo4jQuery instance without any RETURN statements, projections or limits applied
     *
     * @return The base query containing only the conditions
     */
    CypherBuilder getBaseQuery() {
        buildBaseQuery(entity, criteria)
    }

    protected CypherBuilder buildBaseQuery(PersistentEntity persistentEntity, Query.Junction criteria) {
        GraphPersistentEntity graphEntity = (GraphPersistentEntity) persistentEntity

        CypherBuilder cypherBuilder
        if (isRelationshipEntity) {
            RelationshipPersistentEntity relEntity = (RelationshipPersistentEntity) graphEntity
            GraphPersistentEntity fromEntity = relEntity.getFromEntity()
            cypherBuilder = new CypherBuilder(fromEntity.labelsAsString)
            cypherBuilder.setStartNode(RelationshipPersistentEntity.FROM)
            cypherBuilder.addRelationshipMatch(relEntity.buildToMatch())
        } else {
            cypherBuilder = new CypherBuilder(graphEntity.labelsAsString)
        }

        def conditions = buildConditions(criteria, cypherBuilder, isRelationshipEntity ? CypherBuilder.REL_VAR : CypherBuilder.NODE_VAR)
        cypherBuilder.setConditions(conditions)
        cypherBuilder
    }

    String buildProjection(Query.Projection projection, CypherBuilder cypherBuilder) {
        return dispatchProjection(projection, entity, cypherBuilder)
    }

    /**
     * Looks up and invokes the handler registered for the given projection's runtime class.
     * The unchecked cast is safe because PROJECT_HANDLERS is constructed so that each key's
     * value only ever receives instances of that key's class - a property the wildcard map type
     * can't express statically.
     */
    private static <P extends Query.Projection> String dispatchProjection(P projection, PersistentEntity entity, CypherBuilder builder) {
        ProjectionHandler<P> handler = (ProjectionHandler<P>) PROJECT_HANDLERS.get(projection.getClass())
        if (handler == null) {
            throw new UnsupportedOperationException("projection ${projection.class} not supported by GORM for Neo4j")
        }
        return handler.handle(entity, projection, builder)
    }

    String buildConditions(Query.Criterion criterion, CypherBuilder builder, String prefix) {
        return dispatchCriterion(criterion, (GraphPersistentEntity) entity, builder, prefix).toString()
    }

    private static Collection convertEnumsInList(Collection collection) {
        collection.collect {
            it.getClass().isEnum() ? it.toString() : it
        }
    }

    @Deprecated
    static String matchForAssociation(Association association, String var = '', Map<String, String> attributes = Collections.emptyMap()) {
        RelationshipUtils.matchForAssociation(association, var, attributes)
    }

    private static int addBuildParameterForCriterion(CypherBuilder builder, PersistentEntity entity, Query.PropertyCriterion criterion) {
        Neo4jMappingContext mappingContext = (Neo4jMappingContext) entity.mappingContext
        return builder.addParam(mappingContext.convertToNative(criterion.value))
    }

    @Override
    Neo4jSession getSession() {
        return (Neo4jSession) super.getSession()
    }

    org.neo4j.driver.Session getBoltSession() {
        return (org.neo4j.driver.Session) getSession().getNativeInterface()
    }

    protected static String handleLike(Query.PropertyCriterion criterion, CypherBuilder builder, int paramNumber, boolean caseSensitive) {
        Neo4jLikeOperator.resolve(criterion, builder, paramNumber, caseSensitive)
    }

    /**
     * Interface for handling projections when building Cypher queries
     *
     * @param < T > The projection type
     */
    static interface ProjectionHandler<T extends Query.Projection> {

        String COUNT = 'count(*)'

        String handle(PersistentEntity entity, T projection, CypherBuilder builder)
    }

    /**
     * Interface for handling criterion when building Cypher queries
     *
     * @param < T > The criterion type
     */
    static interface CriterionHandler<T extends Query.Criterion> {

        char PATTERN_CHAR = '%'
        String COUNT = 'count'
        String OPERATOR_EQUALS = '='
        String OPERATOR_NOT_EQUALS = '<>'
        String OPERATOR_LIKE = '=~'
        String OPERATOR_CONTAINS = ' CONTAINS '
        String OPERATOR_STARTS_WITH = ' STARTS WITH '
        String OPERATOR_ENDS_WITH = ' ENDS WITH '
        String OPERATOR_IN = ' IN '
        String OPERATOR_AND = ' AND '
        String OPERATOR_OR = ' OR '
        String OPERATOR_GREATER_THAN = '>'
        String OPERATOR_LESS_THAN = '<'
        String OPERATOR_GREATER_THAN_EQUALS = '>='
        String OPERATOR_LESS_THAN_EQUALS = '<='

        CypherExpression handle(GraphPersistentEntity entity, T criterion, CypherBuilder builder, String prefix)
    }

    /**
     * Handles AssociationQuery instances
     */
    @CompileStatic
    static class AssociationQueryHandler implements CriterionHandler<AssociationQuery> {

        @Override
        CypherExpression handle(GraphPersistentEntity entity, AssociationQuery criterion, CypherBuilder builder, String prefix) {
            AssociationQuery aq = (AssociationQuery) criterion
            Association association = (Association) aq.association
            if (association instanceof Embedded) {
                // Embedded components are flattened onto the owning node's own properties at
                // write time (see Neo4jEntityPersister#persistAssociationsOfEntity's Basic/Embedded
                // skip), so there is no separate node to MATCH here - dispatch the nested criteria
                // against the same node/prefix, with property names rewritten to the flattened
                // "<embeddedName>_<property>" form used on write.
                Query.Criterion flattened = flattenEmbeddedCriterion(aq.criteria, association.name)
                return dispatchCriterion(flattened, entity, builder, prefix)
            }
            if (entity.isRelationshipEntity()) {
                return dispatchCriterion(aq.criteria, entity, builder, aq.association.name)
            } else {
                String targetNodeName = "m_${builder.getNextMatchNumber()}"
                String nextPrefix = targetNodeName
                String relationship = ''
                if (criterion.entity instanceof RelationshipPersistentEntity) {
                    String type = (criterion.entity as RelationshipPersistentEntity).type()
                    relationship = "$nextPrefix:$type"
                    targetNodeName = "m_${builder.getNextMatchNumber() + 1}"
                }
                builder.addMatch(
                        entity.formatAssociationPatternFromExisting(association, relationship, prefix, targetNodeName)
                )
                return dispatchCriterion(aq.criteria, entity, builder, nextPrefix)
            }

        }

        /**
         * Rewrites a criterion tree from an embedded association block so each leaf's property
         * name is qualified with the embedded property's own flattened prefix (e.g. "provider"
         * becomes "extRef1_provider"), producing new criterion instances rather than mutating the
         * originals (the same DetachedCriteria/AssociationQuery can be reused across executions).
         */
        private static Query.Criterion flattenEmbeddedCriterion(Query.Criterion criterion, String embeddedPropertyPrefix) {
            if (criterion instanceof Query.Junction) {
                Query.Junction original = (Query.Junction) criterion
                Query.Junction copy = (Query.Junction) criterion.getClass().getDeclaredConstructor().newInstance()
                for (Query.Criterion child : original.criteria) {
                    copy.add(flattenEmbeddedCriterion(child, embeddedPropertyPrefix))
                }
                return copy
            }
            if (criterion instanceof Query.PropertyNameCriterion) {
                String flattenedName = "${embeddedPropertyPrefix}_${((Query.PropertyNameCriterion) criterion).property}".toString()
                return rebuildPropertyCriterion((Query.PropertyNameCriterion) criterion, flattenedName)
            }
            throw new UnsupportedOperationException("Criterion of type ${criterion.class.name} is not supported inside an embedded association block")
        }

        private static Query.Criterion rebuildPropertyCriterion(Query.PropertyNameCriterion criterion, String newName) {
            if (criterion instanceof Query.In) {
                return new Query.In(newName, ((Query.In) criterion).values)
            }
            if (criterion instanceof Query.PropertyCriterion) {
                // Subclasses declare their 2nd constructor parameter as Object (Equals, NotEquals,
                // GreaterThan, ...) or narrower (Like/ILike/RLike take String) - getConstructor()
                // matches formal parameter types exactly, so a fixed (String, Object) lookup misses
                // the narrower ones. Find whichever public 2-arg (String, *) constructor is declared.
                Object value = ((Query.PropertyCriterion) criterion).value
                for (Constructor<?> ctor : criterion.getClass().getConstructors()) {
                    Class<?>[] paramTypes = ctor.getParameterTypes()
                    if (paramTypes.length == 2 && paramTypes[0] == String) {
                        return (Query.Criterion) ctor.newInstance(newName, value)
                    }
                }
                throw new IllegalStateException("No (String, *) constructor found on ${criterion.class.name}")
            }
            // IsNull / IsEmpty / IsNotEmpty take just (String)
            return (Query.Criterion) criterion.getClass().getConstructor(String).newInstance(newName)
        }
    }

    /**
     * A criterion handler for comparison criterion
     *
     * @param < T >
     */
    @CompileStatic
    static class ComparisonCriterionHandler<T extends Query.PropertyCriterion> implements CriterionHandler<T> {

        public static final ComparisonCriterionHandler<Query.GreaterThanEquals> GREATER_THAN_EQUALS = new ComparisonCriterionHandler<Query.GreaterThanEquals>(CriterionHandler.OPERATOR_GREATER_THAN_EQUALS)
        public static final ComparisonCriterionHandler<Query.GreaterThan> GREATER_THAN = new ComparisonCriterionHandler<Query.GreaterThan>(CriterionHandler.OPERATOR_GREATER_THAN)
        public static final ComparisonCriterionHandler<Query.LessThan> LESS_THAN = new ComparisonCriterionHandler<Query.LessThan>(CriterionHandler.OPERATOR_LESS_THAN)
        public static final ComparisonCriterionHandler<Query.LessThanEquals> LESS_THAN_EQUALS = new ComparisonCriterionHandler<Query.LessThanEquals>(CriterionHandler.OPERATOR_LESS_THAN_EQUALS)
        public static final ComparisonCriterionHandler<Query.NotEquals> NOT_EQUALS = new ComparisonCriterionHandler<Query.NotEquals>(CriterionHandler.OPERATOR_NOT_EQUALS)
        public static final ComparisonCriterionHandler<Query.Equals> EQUALS = new ComparisonCriterionHandler<Query.Equals>(CriterionHandler.OPERATOR_EQUALS)

        final String operator

        ComparisonCriterionHandler(String operator) {
            this.operator = operator
        }

        @Override
        CypherExpression handle(GraphPersistentEntity graphEntity, T criterion, CypherBuilder builder, String prefix) {
            int paramNumber = addBuildParameterForCriterion(builder, graphEntity, criterion)
            String lhs
            PersistentProperty association = graphEntity.getPropertyByName(criterion.property)
            if (association instanceof Association && !(association instanceof Basic)) {
                GraphPersistentEntity associatedGraphEntity = (GraphPersistentEntity) ((Association) association).associatedEntity
                if (graphEntity.isRelationshipEntity() && RelationshipPersistentEntity.isRelationshipAssociation((Association) association)) {
                    lhs = associatedGraphEntity.formatId(association.name)
                } else {
                    String targetNodeName = "m_${builder.getNextMatchNumber()}"
                    builder.addMatch(
                            graphEntity.formatAssociationPatternFromExisting((Association) association, '', prefix, targetNodeName)
                    )

                    lhs = graphEntity.formatId(targetNodeName)
                }
            } else {
                if (graphEntity.isRelationshipEntity() && criterion.property == RelationshipPersistentEntity.TYPE) {
                    builder.replaceFirstRelationshipMatch(((RelationshipPersistentEntity) graphEntity).buildRelationshipMatchTo(null, CypherBuilder.REL_VAR))
                    lhs = 'TYPE(r)'
                } else {
                    lhs = graphEntity.formatProperty(prefix, criterion.property)
                }

            }
            if (operator == CriterionHandler.OPERATOR_EQUALS && criterion.value == null) {
                // Cypher's = follows SQL null semantics (n.prop = null is always NULL, matching no
                // row), but GORM's findWhere/findAllWhere(prop: null) are expected to match rows
                // where the property is unset - so an equals-null comparison means IS NULL.
                return new CypherExpression("$lhs IS NULL")
            }
            CypherExpression expression = new CypherExpression(lhs, "\$$paramNumber", operator)
            if (operator == CriterionHandler.OPERATOR_NOT_EQUALS) {
                // Cypher's <> follows SQL null semantics (NULL <> x evaluates to NULL, excluding the
                // row), but GORM's countByXNotEqual/findAllByXNotEqual etc. are expected to also match
                // rows where the property is unset - so a not-equals comparison must also accept null.
                return new CypherExpression("($expression OR $lhs IS NULL)")
            }
            return expression
        }
    }

    /**
     * A criterion handler for comparison criterion
     *
     * @param < T >
     */
    @CompileStatic
    static class PropertyComparisonCriterionHandler<T extends Query.PropertyComparisonCriterion> implements CriterionHandler<T> {

        public static final PropertyComparisonCriterionHandler<Query.GreaterThanEqualsProperty> GREATER_THAN_EQUALS = new PropertyComparisonCriterionHandler<Query.GreaterThanEqualsProperty>(CriterionHandler.OPERATOR_GREATER_THAN_EQUALS)
        public static final PropertyComparisonCriterionHandler<Query.GreaterThanProperty> GREATER_THAN = new PropertyComparisonCriterionHandler<Query.GreaterThanProperty>(CriterionHandler.OPERATOR_GREATER_THAN)
        public static final PropertyComparisonCriterionHandler<Query.LessThanProperty> LESS_THAN = new PropertyComparisonCriterionHandler<Query.LessThanProperty>(CriterionHandler.OPERATOR_LESS_THAN)
        public static final PropertyComparisonCriterionHandler<Query.LessThanEqualsProperty> LESS_THAN_EQUALS = new PropertyComparisonCriterionHandler<Query.LessThanEqualsProperty>(CriterionHandler.OPERATOR_LESS_THAN_EQUALS)
        public static final PropertyComparisonCriterionHandler<Query.NotEqualsProperty> NOT_EQUALS = new PropertyComparisonCriterionHandler<Query.NotEqualsProperty>(CriterionHandler.OPERATOR_NOT_EQUALS)
        public static final PropertyComparisonCriterionHandler<Query.EqualsProperty> EQUALS = new PropertyComparisonCriterionHandler<Query.EqualsProperty>(CriterionHandler.OPERATOR_EQUALS)

        final String operator

        PropertyComparisonCriterionHandler(String operator) {
            this.operator = operator
        }

        @Override
        CypherExpression handle(GraphPersistentEntity entity, T criterion, CypherBuilder builder, String prefix) {
            def operator = COMPARISON_OPERATORS.get(criterion.getClass())
            if (operator == null) {
                throw new UnsupportedOperationException("Unsupported Neo4j property comparison: ${criterion}")
            }
            return new CypherExpression("$prefix.${criterion.property}${operator}n.${criterion.otherProperty}")
        }
    }
    /**
     * A citerion handler for size related queries
     *
     * @param < T >
     */
    @CompileStatic
    static class SizeCriterionHandler<T extends Query.PropertyCriterion> implements CriterionHandler<T> {

        public static final SizeCriterionHandler<Query.SizeEquals> EQUALS = new SizeCriterionHandler<Query.SizeEquals>(CriterionHandler.OPERATOR_EQUALS)
        public static final SizeCriterionHandler<Query.SizeNotEquals> NOT_EQUALS = new SizeCriterionHandler<Query.SizeNotEquals>(CriterionHandler.OPERATOR_NOT_EQUALS)
        public static final SizeCriterionHandler<Query.SizeGreaterThan> GREATER_THAN = new SizeCriterionHandler<Query.SizeGreaterThan>(CriterionHandler.OPERATOR_GREATER_THAN)
        public static final SizeCriterionHandler<Query.SizeGreaterThanEquals> GREATER_THAN_EQUALS = new SizeCriterionHandler<Query.SizeGreaterThanEquals>(CriterionHandler.OPERATOR_GREATER_THAN_EQUALS)
        public static final SizeCriterionHandler<Query.SizeLessThan> LESS_THAN = new SizeCriterionHandler<Query.SizeLessThan>(CriterionHandler.OPERATOR_LESS_THAN)
        public static final SizeCriterionHandler<Query.SizeLessThanEquals> LESS_THAN_EQUALS = new SizeCriterionHandler<Query.SizeLessThanEquals>(CriterionHandler.OPERATOR_LESS_THAN_EQUALS)

        final String operator

        SizeCriterionHandler(String operator) {
            this.operator = operator
        }

        @Override
        CypherExpression handle(GraphPersistentEntity entity, T criterion, CypherBuilder builder, String prefix) {
            int paramNumber = addBuildParameterForCriterion(builder, entity, criterion)
            Association association = entity.getPropertyByName(criterion.property) as Association
            builder.addMatch("(${prefix})${RelationshipUtils.matchForAssociation(association)}() WITH ${prefix},count(*) as count")
            return new CypherExpression(CriterionHandler.COUNT, "\$$paramNumber", operator)
        }
    }

    @CompileStatic
    @EqualsAndHashCode
    static class CypherExpression {

        @Delegate
        final CharSequence expression

        CypherExpression(String lhs, String rhs, String operator) {
            this.expression = "$lhs$operator$rhs".toString()
        }

        CypherExpression(CharSequence expression) {
            this.expression = expression
        }

        @Override
        String toString() {
            this.expression
        }
    }
}
