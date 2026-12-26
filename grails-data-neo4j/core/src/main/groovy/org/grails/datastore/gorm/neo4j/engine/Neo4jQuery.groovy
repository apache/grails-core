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
import java.util.function.UnaryOperator

import jakarta.persistence.FetchType

import org.neo4j.driver.QueryRunner
import org.neo4j.driver.Result

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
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

    protected static Map<Class<? extends Query.Projection>, ProjectionHandler<? extends Projection>> PROJECT_HANDLERS = Neo4jProjectionHandlers.handlers()

    public static Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Criterion>> CRITERION_HANDLERS = criterionHandlers()

    private static Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Criterion>> criterionHandlers() {
        Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Criterion>> handlers = [:]
        handlers.putAll(Neo4jJunctionHandlers.handlers())
        handlers.putAll(Neo4jPropertyHandlers.handlers())
        handlers.putAll([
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

                (Query.SizeLessThanEquals): SizeCriterionHandler.LESS_THAN_EQUALS,
                (Query.SizeLessThan): SizeCriterionHandler.LESS_THAN,
                (Query.SizeEquals): SizeCriterionHandler.EQUALS,
                (Query.SizeNotEquals): SizeCriterionHandler.NOT_EQUALS,
                (Query.SizeGreaterThan): SizeCriterionHandler.GREATER_THAN,
                (Query.SizeGreaterThanEquals): SizeCriterionHandler.GREATER_THAN_EQUALS
        ] as Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Criterion>>)
        handlers
    }

    /**
     * Looks up and invokes the handler registered for the given criterion's runtime class.
     * The unchecked cast is safe because CRITERION_HANDLERS is constructed so that each key's
     * value only ever receives instances of that key's class - a property the wildcard map type
     * can't express statically.
     */
    private static <C extends Query.Criterion> CypherExpression dispatchCriterion(C criterion, GraphPersistentEntity entity, CypherBuilder builder, String prefix) {
        Neo4jCriterionTranslator.translate(criterion, entity, builder, prefix)
    }

    @Override
    protected List executeQuery(PersistentEntity persistentEntity, Query.Junction queryCriteria) {

        Query.Junction criteria = resolveSubqueries(queryCriteria)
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
        // the subqueries are run first, as for a read, so that deleteAll and updateAll select the rows a list of the same query finds
        buildBaseQuery(entity, resolveSubqueries(criteria))
    }

    private Query.Junction resolveSubqueries(Query.Junction queryCriteria) {
        new Neo4jSubqueries({ Object value -> resolveIdIfEntity(value) } as UnaryOperator<Object>).resolve(queryCriteria)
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

    @Deprecated
    static String matchForAssociation(Association association, String var = '', Map<String, String> attributes = Collections.emptyMap()) {
        RelationshipUtils.matchForAssociation(association, var, attributes)
    }

    private static int addBuildParameterForCriterion(CypherBuilder builder, PersistentEntity entity, Query.PropertyCriterion criterion) {
        Neo4jCriterionTranslator.addParameter(builder, entity, criterion)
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
