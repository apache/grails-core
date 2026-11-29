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
package org.grails.datastore.mapping.query.jpa;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import jakarta.persistence.criteria.JoinType;

import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.dao.InvalidDataAccessResourceUsageException;

import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.model.AbstractPersistentEntity;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.model.types.ToOne;
import org.grails.datastore.mapping.query.AssociationQuery;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.AssociationCriteria;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.datastore.mapping.query.criteria.FunctionCallingCriterion;
import org.grails.datastore.mapping.query.criteria.FunctionComparison;

/**
 * Builds JPA 1.0 String-based queries from the Query model
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class JpaQueryBuilder {
    /**
     * What membership in an empty list is. An empty IN list is not valid SQL on most databases, so it is written as this
     * condition, which matches nothing; a negation of it, written as NOT (...), matches everything.
     */
    private static final String NO_ROWS = "1 = 0";
    private static final String DISTINCT_CLAUSE = "DISTINCT ";
    private static final String SELECT_CLAUSE = "SELECT ";
    private static final String AS_CLAUSE = " AS ";
    private static final String FROM_CLAUSE = " FROM ";
    private static final String ORDER_BY_CLAUSE = " ORDER BY ";
    private static final String WHERE_CLAUSE = " WHERE ";
    private static final char COMMA = ',';
    private static final char CLOSE_BRACKET = ')';
    private static final char OPEN_BRACKET = '(';
    private static final char SPACE = ' ';
    private static final char QUESTIONMARK = '?';
    private static final char DOT = '.';
    public static final String NOT_CLAUSE = " NOT";
    public static final String LOGICAL_AND = " AND ";
    public static final String UPDATE_CLAUSE = "UPDATE ";
    public static final String DELETE_CLAUSE = "DELETE FROM ";

    public static final String LOGICAL_OR = " OR ";
    private static final Map<Class, QueryHandler> queryHandlers = new HashMap<>();
    private static final Map<Class<? extends Query.Criterion>, HqlCriterionRenderer> HQL_RENDERERS = new ConcurrentHashMap<>();
    public static final String PARAMETER_NAME_PREFIX = "p";
    private static final String PARAMETER_PREFIX = ":p";
    private PersistentEntity entity;
    private Query.Junction criteria;
    private Query.ProjectionList projectionList = new Query.ProjectionList();
    private List<Query.Order> orders = Collections.emptyList();
    private String logicalName;
    private ConversionService conversionService = new GenericConversionService();
    private boolean hibernateCompatible;
    private Map<String, JoinType> joinTypes = Collections.emptyMap();

    public JpaQueryBuilder(QueryableCriteria criteria) {
        this(criteria.getPersistentEntity(), criteria.materializeLazyCriteria());
    }

    private JpaQueryBuilder(PersistentEntity entity, QueryableCriteria materialized) {
        this(entity, new Query.Conjunction(materialized.getCriteria()));
        Map<String, JoinType> requested = materialized.getJoinTypes();
        if (requested != null) {
            this.joinTypes = requested;
        }
    }

    public JpaQueryBuilder(PersistentEntity entity, List<Query.Criterion> criteria) {
        this(entity, new Query.Conjunction(criteria));
    }

    public JpaQueryBuilder(PersistentEntity entity, List<Query.Criterion> criteria, Query.ProjectionList projectionList) {
        this(entity, new Query.Conjunction(criteria), projectionList);
    }

    public JpaQueryBuilder(PersistentEntity entity, List<Query.Criterion> criteria, Query.ProjectionList projectionList, List<Query.Order> orders) {
        this(entity, new Query.Conjunction(criteria), projectionList, orders);
    }

    public JpaQueryBuilder(PersistentEntity entity, Query.Junction criteria) {
        if (entity == null) {
            throw new ConfigurationException("No persistent entity specified for JPA query builder");
        }
        this.entity = entity;
        this.criteria = criteria;
        this.logicalName = entity.getDecapitalizedName();
    }

    public JpaQueryBuilder(PersistentEntity entity, Query.Junction criteria, Query.ProjectionList projectionList) {
        this(entity, criteria);
        this.projectionList = projectionList;
    }

    public JpaQueryBuilder(PersistentEntity entity, Query.Junction criteria, Query.ProjectionList projectionList, List<Query.Order> orders) {
        this(entity, criteria, projectionList);
        this.orders = orders;
    }

    /**
     * Teaches the builder to write a criterion it does not know into the HQL of a DELETE or UPDATE statement, for
     * a criterion type a datastore adds. A renderer registered again for the same type replaces the earlier one.
     *
     * @param type the criterion type
     * @param renderer writes the criterion
     * @since 8.0.1
     */
    public static void registerHqlRenderer(Class<? extends Query.Criterion> type, HqlCriterionRenderer renderer) {
        HQL_RENDERERS.put(type, renderer);
    }

    /**
     * Writes one criterion into the where clause of an HQL statement.
     *
     * @since 8.0.1
     */
    @FunctionalInterface
    public interface HqlCriterionRenderer {

        /**
         * @param criterion the criterion to write
         * @param entity the entity the statement is on
         * @param logicalName the alias of that entity in the statement
         * @param whereClause the where clause to append the condition to
         * @param position the number of the last named parameter used so far
         * @param parameters the values of the named parameters; each value added is bound to the next number
         * @return the number of the last named parameter used
         */
        int render(Query.Criterion criterion, PersistentEntity entity, String logicalName, StringBuilder whereClause,
                   int position, List parameters);
    }

    public void setHibernateCompatible(boolean hibernateCompatible) {
        this.hibernateCompatible = hibernateCompatible;
    }

    public void setConversionService(ConversionService conversionService) {
        this.conversionService = conversionService;
    }

    /**
     * Builds an UPDATE statement.
     *
     * @param propertiesToUpdate THe properties to update
     * @return The JpaQueryInfo object
     */
    public JpaQueryInfo buildUpdate(Map<String, Object> propertiesToUpdate) {
        if (propertiesToUpdate.isEmpty()) {
            throw new InvalidDataAccessResourceUsageException("No properties specified to update");
        }
        StringBuilder queryString = new StringBuilder(UPDATE_CLAUSE).append(entity.getName()).append(SPACE).append(logicalName);

        List parameters = new ArrayList();
        buildUpdateStatement(queryString, propertiesToUpdate, parameters, hibernateCompatible);
        StringBuilder whereClause = new StringBuilder();
        buildWhereClause(entity, criteria, queryString, whereClause, logicalName, false, parameters);
        return new JpaQueryInfo(queryString.toString(), parameters);
    }

    /**
     * Builds a DELETE statement
     *
     * @return The JpaQueryInfo
     */
    public JpaQueryInfo buildDelete() {
        StringBuilder queryString = new StringBuilder(DELETE_CLAUSE).append(entity.getName()).append(SPACE).append(logicalName);
        StringBuilder whereClause = new StringBuilder();
        List parameters = buildWhereClause(entity, criteria, queryString, whereClause, logicalName, false);
        return new JpaQueryInfo(queryString.toString(), parameters);
    }

    /**
     * Builds  SELECT statement
     *
     * @return The JpaQueryInfo
     */
    public JpaQueryInfo buildSelect() {
        StringBuilder queryString = new StringBuilder(SELECT_CLAUSE);

        buildSelectClause(queryString);

        StringBuilder whereClause = new StringBuilder();
        List parameters = null;
        if (!criteria.isEmpty()) {
            parameters = buildWhereClause(entity, criteria, queryString, whereClause, logicalName, true);
        }

        appendOrder(queryString, logicalName);
        return new JpaQueryInfo(queryString.toString(), parameters);
    }

    private void buildSelectClause(StringBuilder queryString) {
        Query.ProjectionList projectionList = this.projectionList;
        String logicalName = this.logicalName;
        PersistentEntity entity = this.entity;
        buildSelect(queryString, projectionList.getProjectionList(), logicalName, entity);

        queryString.append(FROM_CLAUSE)
                .append(entity.getName())
                .append(AS_CLAUSE)
                .append(logicalName);
    }

    private static void buildSelect(StringBuilder queryString, List<Query.Projection> projectionList, String logicalName, PersistentEntity entity) {
        if (projectionList.isEmpty()) {
            queryString.append(DISTINCT_CLAUSE)
                    .append(logicalName);
        }
        else {
            for (Iterator i = projectionList.iterator(); i.hasNext();) {
                Query.Projection projection = (Query.Projection) i.next();
                if (projection instanceof Query.CountProjection) {
                    queryString.append("COUNT(")
                            .append(logicalName)
                            .append(CLOSE_BRACKET);
                }
                else if (projection instanceof Query.IdProjection) {
                    queryString.append(logicalName)
                            .append(DOT)
                            .append(entity.getIdentity().getName());
                }
                else if (projection instanceof Query.PropertyProjection) {
                    Query.PropertyProjection pp = (Query.PropertyProjection) projection;
                    if (projection instanceof Query.AvgProjection) {
                        queryString.append("AVG(")
                                .append(logicalName)
                                .append(DOT)
                                .append(pp.getPropertyName())
                                .append(CLOSE_BRACKET);
                    }
                    else if (projection instanceof Query.SumProjection) {
                        queryString.append("SUM(")
                                .append(logicalName)
                                .append(DOT)
                                .append(pp.getPropertyName())
                                .append(CLOSE_BRACKET);
                    }
                    else if (projection instanceof Query.MinProjection) {
                        queryString.append("MIN(")
                                .append(logicalName)
                                .append(DOT)
                                .append(pp.getPropertyName())
                                .append(CLOSE_BRACKET);
                    }
                    else if (projection instanceof Query.MaxProjection) {
                        queryString.append("MAX(")
                                .append(logicalName)
                                .append(DOT)
                                .append(pp.getPropertyName())
                                .append(CLOSE_BRACKET);
                    }
                    else if (projection instanceof Query.CountDistinctProjection) {
                        queryString.append("COUNT(DISTINCT ")
                                .append(logicalName)
                                .append(DOT)
                                .append(pp.getPropertyName())
                                .append(CLOSE_BRACKET);
                    }
                    else {
                        queryString.append(logicalName)
                                .append(DOT)
                                .append(pp.getPropertyName());
                    }
                }

                if (i.hasNext()) {
                    queryString.append(COMMA);
                }
            }
        }
    }

    static public int appendCriteriaForOperator(StringBuilder q,
                                                String logicalName, final String name, int position, String operator, boolean hibernateCompatible) {
        q.append(logicalName)
            .append(DOT)
            .append(name)
            .append(operator)
            .append(PARAMETER_PREFIX)
            .append(++position);
        return position;
    }

    static {

        queryHandlers.put(AssociationQuery.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion,
                              StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters,
                              ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {

                AssociationQuery aq = (AssociationQuery) criterion;
                final Association<?> association = aq.getAssociation();
                Query.Junction associationCriteria = aq.getCriteria();
                List<Query.Criterion> associationCriteriaList = associationCriteria.getCriteria();
                if (!allowJoins) {
                    throw joinsNotSupported();
                }

                return handleAssociationCriteria(q, whereClause, logicalName, position, parameters, conversionService, allowJoins, association, associationCriteria, associationCriteriaList, hibernateCompatible);
            }
        });

        queryHandlers.put(Query.Negation.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion,
                              StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters,
                              ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {

                whereClause.append(NOT_CLAUSE)
                           .append(OPEN_BRACKET);

                final Query.Negation negation = (Query.Negation) criterion;
                position = buildWhereClauseForCriterion(entity, negation, q, whereClause, logicalName, negation.getCriteria(), position, parameters, conversionService, allowJoins, hibernateCompatible);
                whereClause.append(CLOSE_BRACKET);

                return position;
            }
        });

        queryHandlers.put(Query.Conjunction.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion,
                              StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters,
                              ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                whereClause.append(OPEN_BRACKET);

                final Query.Conjunction conjunction = (Query.Conjunction) criterion;
                position = buildWhereClauseForCriterion(entity, conjunction, q, whereClause, logicalName, conjunction.getCriteria(), position, parameters, conversionService, allowJoins, hibernateCompatible);
                whereClause.append(CLOSE_BRACKET);

                return position;
            }
        });

        queryHandlers.put(Query.Disjunction.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion,
                              StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters,
                              ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                whereClause.append(OPEN_BRACKET);

                final Query.Disjunction disjunction = (Query.Disjunction) criterion;
                position = buildWhereClauseForCriterion(entity, disjunction, q, whereClause, logicalName, disjunction.getCriteria(), position, parameters, conversionService, allowJoins, hibernateCompatible);
                whereClause.append(CLOSE_BRACKET);

                return position;
            }
        });

        queryHandlers.put(Query.Equals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.Equals eq = (Query.Equals) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.Equals.class);
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, name, position, "=", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.EqualsProperty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.EqualsProperty eq = (Query.EqualsProperty) criterion;
                final String propertyName = eq.getProperty();
                String otherProperty = eq.getOtherProperty();

                validateProperty(entity, propertyName, Query.EqualsProperty.class);
                validateProperty(entity, otherProperty, Query.EqualsProperty.class);
                appendPropertyComparison(whereClause, logicalName, propertyName, otherProperty, "=");
                return position;
            }
        });

        queryHandlers.put(Query.NotEqualsProperty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.PropertyComparisonCriterion eq = (Query.PropertyComparisonCriterion) criterion;
                final String propertyName = eq.getProperty();
                String otherProperty = eq.getOtherProperty();

                validateProperty(entity, propertyName, Query.NotEqualsProperty.class);
                validateProperty(entity, otherProperty, Query.NotEqualsProperty.class);
                appendPropertyComparison(whereClause, logicalName, propertyName, otherProperty, "!=");
                return position;
            }
        });

        queryHandlers.put(Query.GreaterThanProperty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.PropertyComparisonCriterion eq = (Query.PropertyComparisonCriterion) criterion;
                final String propertyName = eq.getProperty();
                String otherProperty = eq.getOtherProperty();

                validateProperty(entity, propertyName, Query.GreaterThanProperty.class);
                validateProperty(entity, otherProperty, Query.GreaterThanProperty.class);
                appendPropertyComparison(whereClause, logicalName, propertyName, otherProperty, ">");
                return position;
            }
        });

        queryHandlers.put(Query.GreaterThanEqualsProperty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.PropertyComparisonCriterion eq = (Query.PropertyComparisonCriterion) criterion;
                final String propertyName = eq.getProperty();
                String otherProperty = eq.getOtherProperty();

                validateProperty(entity, propertyName, Query.GreaterThanEqualsProperty.class);
                validateProperty(entity, otherProperty, Query.GreaterThanEqualsProperty.class);
                appendPropertyComparison(whereClause, logicalName, propertyName, otherProperty, ">=");
                return position;
            }
        });

        queryHandlers.put(Query.LessThanProperty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.PropertyComparisonCriterion eq = (Query.PropertyComparisonCriterion) criterion;
                final String propertyName = eq.getProperty();
                String otherProperty = eq.getOtherProperty();

                validateProperty(entity, propertyName, Query.LessThanProperty.class);
                validateProperty(entity, otherProperty, Query.LessThanProperty.class);
                appendPropertyComparison(whereClause, logicalName, propertyName, otherProperty, "<");
                return position;
            }
        });

        queryHandlers.put(Query.LessThanEqualsProperty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.PropertyComparisonCriterion eq = (Query.PropertyComparisonCriterion) criterion;
                final String propertyName = eq.getProperty();
                String otherProperty = eq.getOtherProperty();

                validateProperty(entity, propertyName, Query.LessThanEqualsProperty.class);
                validateProperty(entity, otherProperty, Query.LessThanEqualsProperty.class);
                appendPropertyComparison(whereClause, logicalName, propertyName, otherProperty, "<=");
                return position;
            }
        });

        queryHandlers.put(Query.IsNull.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.IsNull isNull = (Query.IsNull) criterion;
                final String name = isNull.getProperty();
                validateProperty(entity, name, Query.IsNull.class);
                whereClause.append(logicalName)
                           .append(DOT)
                           .append(name)
                           .append(" IS NULL ");

                return position;
            }
        });

        queryHandlers.put(Query.IsNotNull.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.IsNotNull isNotNull = (Query.IsNotNull) criterion;
                final String name = isNotNull.getProperty();
                validateProperty(entity, name, Query.IsNotNull.class);
                whereClause.append(logicalName)
                           .append(DOT)
                           .append(name)
                           .append(" IS NOT NULL ");

                return position;
            }
        });

        queryHandlers.put(Query.IsEmpty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.IsEmpty isEmpty = (Query.IsEmpty) criterion;
                final String name = isEmpty.getProperty();
                validateProperty(entity, name, Query.IsEmpty.class);
                whereClause.append(logicalName)
                           .append(DOT)
                           .append(name)
                           .append(" IS EMPTY ");

                return position;
            }
        });

        queryHandlers.put(Query.IsNotEmpty.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.IsNotEmpty isNotEmpty = (Query.IsNotEmpty) criterion;
                final String name = isNotEmpty.getProperty();
                validateProperty(entity, name, Query.IsNotEmpty.class);
                whereClause.append(logicalName)
                           .append(DOT)
                           .append(name)
                           .append(" IS NOT EMPTY ");

                return position;
            }
        });

        queryHandlers.put(Query.IdEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.IdEquals eq = (Query.IdEquals) criterion;
                PersistentProperty prop = entity.getIdentity();
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, prop.getName(), position, "=", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.NotEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.NotEquals eq = (Query.NotEquals) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.NotEquals.class);
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, name, position, " != ", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.GreaterThan.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.GreaterThan eq = (Query.GreaterThan) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.GreaterThan.class);
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, name, position, " > ", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.LessThanEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.LessThanEquals eq = (Query.LessThanEquals) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.LessThanEquals.class);
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, name, position, " <= ", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.GreaterThanEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.GreaterThanEquals eq = (Query.GreaterThanEquals) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.GreaterThanEquals.class);
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, name, position, " >= ", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.Between.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.Between between = (Query.Between) criterion;
                final Object from = between.getFrom();
                final Object to = between.getTo();

                final String name = between.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.Between.class);
                Class propType = prop.getType();
                final String qualifiedName = logicalName + DOT + name;
                whereClause.append(OPEN_BRACKET)
                           .append(qualifiedName)
                           .append(" >= ")
                           .append(PARAMETER_PREFIX)
                           .append(++position);
                whereClause.append(" AND ")
                           .append(qualifiedName)
                           .append(" <= ")
                           .append(PARAMETER_PREFIX)
                           .append(++position)
                           .append(CLOSE_BRACKET);

                parameters.add(conversionService.convert(from, propType));
                parameters.add(conversionService.convert(to, propType));
                return position;
            }
        });

        queryHandlers.put(Query.LessThan.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.LessThan eq = (Query.LessThan) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.LessThan.class);
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, name, position, " < ", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.Like.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.Like eq = (Query.Like) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.Like.class);
                Class propType = prop.getType();
                position = appendCriteriaForOperator(whereClause, logicalName, name, position, " like ", hibernateCompatible);
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(Query.ILike.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.ILike eq = (Query.ILike) criterion;
                final String name = eq.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.ILike.class);
                Class propType = prop.getType();
                whereClause.append("lower(")
                    .append(logicalName)
                    .append(DOT)
                    .append(name)
                    .append(")")
                    .append(" like lower(")
                    .append(PARAMETER_PREFIX)
                    .append(++position)
                    .append(")");
                parameters.add(conversionService.convert(eq.getValue(), propType));
                return position;
            }
        });

        queryHandlers.put(FunctionCallingCriterion.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                FunctionCallingCriterion functionCriterion = (FunctionCallingCriterion) criterion;
                validateProperty(entity, functionCriterion.getProperty(), FunctionCallingCriterion.class);
                FunctionComparison comparison = FunctionComparison.of(functionCriterion, conversionService);
                String function = comparison.getFunctionName() + OPEN_BRACKET + logicalName + DOT + comparison.getProperty() + CLOSE_BRACKET;
                switch (comparison.getKind()) {
                    case ILIKE:
                        whereClause.append("lower(").append(function).append(") like lower(").append(PARAMETER_PREFIX).append(++position).append(CLOSE_BRACKET);
                        parameters.add(comparison.getOperand());
                        return position;
                    case RLIKE:
                        // a regular expression is not LIKE, and a bulk statement has no regular expression operator
                        throw new InvalidDataAccessResourceUsageException("Unsupported criterion in a function call: RLike");
                    case IS_NULL:
                        whereClause.append(function).append(" IS NULL");
                        return position;
                    case IS_NOT_NULL:
                        whereClause.append(function).append(" IS NOT NULL");
                        return position;
                    case IN_SUBQUERY:
                        whereClause.append(function).append(" IN (");
                        buildSubQuery(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, (QueryableCriteria) comparison.getSubquery(), comparison.getProperty());
                        whereClause.append(CLOSE_BRACKET);
                        return parameters.size();
                    case IN_VALUES:
                        if (comparison.getValues().isEmpty()) {
                            whereClause.append(NO_ROWS);
                            return position;
                        }
                        whereClause.append(function).append(" IN (");
                        for (Iterator i = comparison.getValues().iterator(); i.hasNext();) {
                            Object val = i.next();
                            position = appendOperand(whereClause, parameters, position, val);
                            if (i.hasNext()) {
                                whereClause.append(COMMA);
                            }
                        }
                        whereClause.append(CLOSE_BRACKET);
                        return position;
                    case COMPARE_SUBQUERY:
                        whereClause.append(function).append(comparison.getOperator().jpql()).append(OPEN_BRACKET);
                        buildSubQuery(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, (QueryableCriteria) comparison.getSubquery(), comparison.getProperty());
                        whereClause.append(CLOSE_BRACKET);
                        return parameters.size();
                    default:
                        whereClause.append(function).append(comparison.getOperator().jpql());
                        return appendOperand(whereClause, parameters, position, comparison.getOperand());
                }
            }

            /**
             * A parameter takes the type of the function, an int, which would not hold a fraction, so a fraction is
             * written as a literal of its own type.
             */
            private int appendOperand(StringBuilder whereClause, List parameters, int position, Object value) {
                if (FunctionComparison.needsLiteral(value)) {
                    whereClause.append(numberLiteral((Number) value));
                    return position;
                }
                whereClause.append(PARAMETER_PREFIX).append(++position);
                parameters.add(value);
                return position;
            }
        });

        queryHandlers.put(Query.In.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.In inQuery = (Query.In) criterion;
                final String name = inQuery.getProperty();
                PersistentProperty prop = validateProperty(entity, name, Query.In.class);
                Class propType = prop.getType();
                QueryableCriteria subquery = inQuery.getSubquery();
                if (subquery == null && inQuery.getValues().isEmpty()) {
                    whereClause.append(NO_ROWS);
                    return position;
                }
                whereClause.append(logicalName)
                           .append(DOT)
                           .append(name)
                           .append(" IN (");
                if (subquery != null) {
                    buildSubQuery(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, subquery);
                    // the parameters of the subquery take the positions that the criteria after this one continue from
                    position = parameters.size();
                }
                else {
                    for (Iterator i = inQuery.getValues().iterator(); i.hasNext();) {
                        Object val = i.next();
                        whereClause.append(PARAMETER_PREFIX);
                        whereClause.append(++position);
                        if (i.hasNext()) {
                            whereClause.append(COMMA);
                        }
                        parameters.add(conversionService.convert(val, propType));
                    }
                }
                whereClause.append(CLOSE_BRACKET);

                return position;
            }
        });

        queryHandlers.put(Query.NotIn.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.NotIn notIn = (Query.NotIn) criterion;
                String comparisonExpression = " NOT IN (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, notIn, comparisonExpression);
            }
        });

        queryHandlers.put(Query.EqualsAll.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.EqualsAll equalsAll = (Query.EqualsAll) criterion;
                String comparisonExpression = " = ALL (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, equalsAll, comparisonExpression);
            }
        });

        queryHandlers.put(Query.NotEqualsAll.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion equalsAll = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " != ALL (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, equalsAll, comparisonExpression);
            }
        });

        queryHandlers.put(Query.GreaterThanAll.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion equalsAll = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " > ALL (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, equalsAll, comparisonExpression);
            }
        });

        queryHandlers.put(Query.GreaterThanSome.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion equalsAll = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " > SOME (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, equalsAll, comparisonExpression);
            }
        });

        queryHandlers.put(Query.GreaterThanEqualsAll.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion equalsAll = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " >= ALL (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, equalsAll, comparisonExpression);
            }
        });

        queryHandlers.put(Query.GreaterThanEqualsSome.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion equalsAll = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " >= SOME (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, equalsAll, comparisonExpression);
            }
        });

        queryHandlers.put(Query.LessThanAll.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion subqueryCriterion = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " < ALL (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, subqueryCriterion, comparisonExpression);
            }
        });

        queryHandlers.put(Query.LessThanSome.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion subqueryCriterion = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " < SOME (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, subqueryCriterion, comparisonExpression);
            }
        });

        queryHandlers.put(Query.LessThanEqualsAll.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion subqueryCriterion = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " <= ALL (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, subqueryCriterion, comparisonExpression);
            }
        });

        queryHandlers.put(Query.LessThanEqualsSome.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                Query.SubqueryCriterion subqueryCriterion = (Query.SubqueryCriterion) criterion;
                String comparisonExpression = " <= SOME (";
                return handleSubQuery(entity, q, whereClause, logicalName, position, parameters, conversionService, allowJoins, hibernateCompatible, subqueryCriterion, comparisonExpression);
            }
        });

        queryHandlers.put(Query.Exists.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleExists(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, ((Query.Exists) criterion).getSubquery(), "EXISTS (");
            }
        });

        queryHandlers.put(Query.NotExists.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleExists(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, ((Query.NotExists) criterion).getSubquery(), "NOT EXISTS (");
            }
        });

        queryHandlers.put(Query.SizeEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleSizeComparison(entity, (Query.PropertyCriterion) criterion, whereClause, logicalName, position, parameters, conversionService, "=", hibernateCompatible);
            }
        });

        queryHandlers.put(Query.SizeNotEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleSizeComparison(entity, (Query.PropertyCriterion) criterion, whereClause, logicalName, position, parameters, conversionService, "!=", hibernateCompatible);
            }
        });

        queryHandlers.put(Query.SizeGreaterThan.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleSizeComparison(entity, (Query.PropertyCriterion) criterion, whereClause, logicalName, position, parameters, conversionService, ">", hibernateCompatible);
            }
        });

        queryHandlers.put(Query.SizeGreaterThanEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleSizeComparison(entity, (Query.PropertyCriterion) criterion, whereClause, logicalName, position, parameters, conversionService, ">=", hibernateCompatible);
            }
        });

        queryHandlers.put(Query.SizeLessThan.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleSizeComparison(entity, (Query.PropertyCriterion) criterion, whereClause, logicalName, position, parameters, conversionService, "<", hibernateCompatible);
            }
        });

        queryHandlers.put(Query.SizeLessThanEquals.class, new QueryHandler() {
            public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
                return handleSizeComparison(entity, (Query.PropertyCriterion) criterion, whereClause, logicalName, position, parameters, conversionService, "<=", hibernateCompatible);
            }
        });

    }

    protected static int handleSubQuery(PersistentEntity entity, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible, Query.SubqueryCriterion equalsAll, String comparisonExpression) {
        final String name = equalsAll.getProperty();
        validateProperty(entity, name, Query.In.class);
        QueryableCriteria subquery = equalsAll.getValue();
        whereClause.append(logicalName)
                .append(DOT)
                .append(name)
                .append(comparisonExpression);
        buildSubQuery(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, subquery);
        position = parameters.size();
        whereClause.append(CLOSE_BRACKET);
        return parameters.size();
    }

    private static int handleExists(StringBuilder q, StringBuilder whereClause, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible, QueryableCriteria subquery, String prefix) {
        whereClause.append(prefix);
        buildSubQuery(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, subquery);
        whereClause.append(CLOSE_BRACKET);
        return parameters.size();
    }

    private static InvalidDataAccessResourceUsageException joinsNotSupported() {
        return new InvalidDataAccessResourceUsageException("Joins cannot be used in a DELETE or UPDATE operation");
    }

    /**
     * Reads the criteria of one query of a DELETE or UPDATE statement, which cannot join. Every use of a to-one
     * association, as a block, a dotted path or an alias, becomes a criterion that matches the association by its
     * identifier, and is recorded in {@link BulkContext#joined}, because the read of the same criteria joins it.
     */
    private static Query.Junction readJunction(PersistentEntity entity, Query.Junction junction, BulkContext context,
                                               Map<String, Association<?>> outerAliases) {
        List<Query.Criterion> criteria = junction.getCriteria();
        Query.Junction result;
        BulkContext inner;
        if (junction instanceof Query.Negation) {
            result = new Query.Negation();
            inner = context.negation();
        }
        else if (junction instanceof Query.Disjunction) {
            result = new Query.Disjunction();
            inner = criteria.size() > 1 ? context.alternative() : context;
        }
        else {
            result = new Query.Conjunction();
            inner = context;
        }
        Map<String, Association<?>> aliases = aliasesOf(entity, criteria, outerAliases);
        for (Query.Criterion criterion : criteria) {
            result.add(readCriterion(entity, criterion, inner, aliases));
        }
        return result;
    }

    private static Query.Criterion readCriterion(PersistentEntity entity, Query.Criterion criterion, BulkContext context,
                                                 Map<String, Association<?>> aliases) {
        if (criterion instanceof Query.Junction junction) {
            return readJunction(entity, junction, context, aliases);
        }
        if (criterion instanceof AssociationQuery query && isJoinable(query.getAssociation())) {
            return readAssociation(query.getAssociation(), query.getCriteria(), context);
        }
        if (criterion instanceof AssociationCriteria block && isJoinable(block.getAssociation())) {
            if (block.getAssociationPath().indexOf('.') >= 0) {
                throw new InvalidDataAccessResourceUsageException("An alias for a path through more than one association (" +
                        block.getAssociationPath() + ") cannot be used in a DELETE or UPDATE operation");
            }
            if (block instanceof QueryableCriteria<?> queryable && !queryable.getJoinTypes().isEmpty()) {
                throw new InvalidDataAccessResourceUsageException("A join type requested inside an association block (" +
                        block.getAssociationPath() + ") cannot be used in a DELETE or UPDATE operation");
            }
            return readAssociation(block.getAssociation(), new Query.Conjunction(block.getCriteria()), context);
        }
        if (context.outer && !needsValue(criterion)) {
            throw new InvalidDataAccessResourceUsageException("A " + criterion.getClass().getSimpleName() +
                    " criterion through an outer join cannot be used in a DELETE or UPDATE operation");
        }
        if (!context.path.isEmpty() && criterion instanceof Query.PropertyCriterion property && property.getValue() == null) {
            throw new InvalidDataAccessResourceUsageException("A comparison with null on a property of an association (" +
                    context.path + property.getProperty() + ") cannot be used in a DELETE or UPDATE operation; " +
                    "use isNull or isNotNull");
        }
        if (criterion instanceof Query.PropertyNameCriterion named) {
            return readPath(entity, named, context, aliases);
        }
        return criterion;
    }

    /**
     * Reads a dotted path through a to-one association as that association's own criterion, so {@code owner.name}
     * becomes {@code name} on the owner. A property comparison whose left side is such a path keeps its right side
     * where it was written.
     */
    private static Query.Criterion readPath(PersistentEntity entity, Query.PropertyNameCriterion criterion,
                                            BulkContext context, Map<String, Association<?>> aliases) {
        String path = criterion.getProperty();
        int dot = path == null ? -1 : path.indexOf('.');
        if (dot <= 0) {
            return criterion;
        }
        String head = path.substring(0, dot);
        Association<?> association = aliases.get(head);
        if (association == null && entity.getPropertyByName(head) instanceof Association<?> property) {
            association = property;
        }
        if (association == null || !isJoinable(association)) {
            return criterion;
        }
        Query.PropertyNameCriterion onAssociation = criterion.withProperty(path.substring(dot + 1));
        if (onAssociation instanceof Query.PropertyComparisonCriterion comparison) {
            context.join(association, false);
            return new ToOneComparison(association, head, comparison, context.negated);
        }
        return readAssociation(association, new Query.Conjunction(Collections.singletonList(onAssociation)), context);
    }

    private static ToOneCriterion readAssociation(Association<?> association, Query.Junction criteria, BulkContext context) {
        JoinedAssociation join = context.join(association, criteria.getCriteria().isEmpty());
        BulkContext inner = context.into(join, association);
        Query.Junction read = readJunction(association.getAssociatedEntity(), criteria, inner, Collections.emptyMap());
        return new ToOneCriterion(association, read, context.negated);
    }

    private static boolean isJoinable(Association<?> association) {
        return association instanceof ToOne && !(association instanceof Embedded) &&
                association.getAssociatedEntity() != null && association.getAssociatedEntity().getIdentity() != null;
    }

    /**
     * A criterion that a row without a value never matches. Only these are written for an association read through an
     * outer join, which keeps a row that has no associated row, and so no value to compare.
     */
    private static boolean needsValue(Query.Criterion criterion) {
        if (criterion instanceof Query.PropertyComparisonCriterion) {
            return true;
        }
        if (criterion instanceof Query.In in) {
            return in.getSubquery() == null && !in.getValues().isEmpty();
        }
        return (criterion instanceof Query.Equals || criterion instanceof Query.NotEquals ||
                criterion instanceof Query.GreaterThan || criterion instanceof Query.GreaterThanEquals ||
                criterion instanceof Query.LessThan || criterion instanceof Query.LessThanEquals ||
                criterion instanceof Query.Between || criterion instanceof Query.Like) &&
                ((Query.PropertyCriterion) criterion).getValue() != null;
    }

    /** The to-one associations that createAlias named in a criteria list, added to those named around it. */
    private static Map<String, Association<?>> aliasesOf(PersistentEntity entity, List<Query.Criterion> criterionList,
                                                         Map<String, Association<?>> outerAliases) {
        Map<String, Association<?>> aliases = new HashMap<>(outerAliases);
        for (Query.Criterion criterion : criterionList) {
            if (criterion instanceof AssociationCriteria block && criterion instanceof QueryableCriteria<?> queryable &&
                    queryable.getAlias() != null && isJoinable(block.getAssociation())) {
                aliases.put(queryable.getAlias(), block.getAssociation());
            }
        }
        return aliases;
    }

    /**
     * Writes a to-one association of a DELETE or UPDATE statement, which is matched by its identifier:
     * {@code pet.owner.id IN (SELECT person0.id FROM Person person0 WHERE ...)}. Under a negation it is written as
     * {@code NOT IN} the rows that do not match, so that a comparison with a null value stays unknown, and the row
     * stays out, as it does in the read.
     */
    private static int appendToOne(ToOneCriterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName,
                                   int position, List parameters, ConversionService conversionService, boolean hibernateCompatible) {
        List<Query.Criterion> criteria = criterion.criteria.getCriteria();
        if (criteria.isEmpty()) {
            // the association is only required, which the end of the where clause states
            whereClause.append("1=1");
            return position;
        }
        PersistentEntity associated = criterion.association.getAssociatedEntity();
        String alias = subqueryAlias(associated, position, q, whereClause);
        appendIdentifierSubquery(whereClause, logicalName, criterion.association, alias, criterion.negated);
        whereClause.append(WHERE_CLAUSE);
        if (criterion.negated) {
            whereClause.append(NOT_CLAUSE).append(OPEN_BRACKET);
        }
        position = buildWhereClauseForCriterion(associated, criterion.criteria, q, whereClause, alias,
                criteria, position, parameters, conversionService, false, hibernateCompatible);
        if (criterion.negated) {
            whereClause.append(CLOSE_BRACKET);
        }
        whereClause.append(CLOSE_BRACKET);
        return position;
    }

    /**
     * Writes a property comparison whose left side is a property of a to-one association, as {@code owner.age}. The
     * left side is read on the association and the right side where it was written: a property of the queried entity
     * stays that of the queried entity, and a property of the same association ({@code owner.height}) is read on the
     * association, so {@code pet.owner.id IN (SELECT person0.id FROM Person person0 WHERE person0.age=pet.age)}.
     */
    private static void appendToOneComparison(ToOneComparison criterion, PersistentEntity entity, StringBuilder q,
                                              StringBuilder whereClause, String logicalName, int position) {
        PersistentEntity associated = criterion.association.getAssociatedEntity();
        Query.PropertyComparisonCriterion comparison = criterion.comparison;
        String alias = subqueryAlias(associated, position, q, whereClause);
        String other = comparison.getOtherProperty();
        String right;
        if (other.startsWith(criterion.head + DOT)) {
            String onAssociation = other.substring(criterion.head.length() + 1);
            validateProperty(associated, onAssociation, comparison.getClass());
            right = alias + DOT + onAssociation;
        }
        else {
            validateProperty(entity, other, comparison.getClass());
            right = logicalName + DOT + other;
        }
        validateProperty(associated, comparison.getProperty(), comparison.getClass());
        String condition = alias + DOT + comparison.getProperty() + propertyComparisonOperator(comparison) + right;
        appendIdentifierSubquery(whereClause, logicalName, criterion.association, alias, criterion.negated);
        whereClause.append(WHERE_CLAUSE)
                .append(criterion.negated ? NOT_CLAUSE + OPEN_BRACKET + condition + CLOSE_BRACKET : condition)
                .append(CLOSE_BRACKET);
    }

    private static void appendIdentifierSubquery(StringBuilder target, String logicalName, Association<?> association,
                                                 String alias, boolean negated) {
        PersistentEntity associated = association.getAssociatedEntity();
        String identity = associated.getIdentity().getName();
        target.append(logicalName).append(DOT).append(association.getName()).append(DOT).append(identity)
                .append(negated ? " NOT IN (" : " IN (")
                .append(SELECT_CLAUSE).append(alias).append(DOT).append(identity)
                .append(FROM_CLAUSE).append(associated.getName()).append(SPACE).append(alias);
    }

    /**
     * Requires the associations that the read of a query joins and that its where clause does not require by itself:
     * a row without the associated row is not in the result of the read, whichever branch of an {@code or} or
     * {@code not} it would match.
     */
    private static void appendJoinConditions(StringBuilder target, CharSequence statement, String logicalName,
                                             Collection<JoinedAssociation> joined, String first) {
        String operator = first;
        for (JoinedAssociation join : joined) {
            if (join.needsCondition()) {
                String alias = subqueryAlias(join.association.getAssociatedEntity(), 0, statement, target);
                target.append(operator);
                appendIdentifierSubquery(target, logicalName, join.association, alias, false);
                appendJoinConditions(target, statement, alias, join.joined.values(), WHERE_CLAUSE);
                target.append(CLOSE_BRACKET);
                operator = LOGICAL_AND;
            }
        }
    }

    /**
     * A name for a subquery that the statement does not use yet, so that a subquery never hides the name of a query
     * around it.
     */
    private static String subqueryAlias(PersistentEntity entity, int position, CharSequence... statement) {
        String name = entity.getDecapitalizedName() + position;
        String alias = name;
        for (int next = 1; isUsed(alias, statement); next++) {
            alias = name + '_' + next;
        }
        return alias;
    }

    private static boolean isUsed(String alias, CharSequence... statement) {
        Pattern word = Pattern.compile("\\b" + Pattern.quote(alias) + "\\b");
        for (CharSequence part : statement) {
            if (word.matcher(part).find()) {
                return true;
            }
        }
        return false;
    }

    private static String propertyComparisonOperator(Query.PropertyComparisonCriterion comparison) {
        if (comparison instanceof Query.EqualsProperty) {
            return "=";
        }
        if (comparison instanceof Query.NotEqualsProperty) {
            return "!=";
        }
        if (comparison instanceof Query.GreaterThanProperty) {
            return ">";
        }
        if (comparison instanceof Query.GreaterThanEqualsProperty) {
            return ">=";
        }
        if (comparison instanceof Query.LessThanProperty) {
            return "<";
        }
        if (comparison instanceof Query.LessThanEqualsProperty) {
            return "<=";
        }
        throw new InvalidDataAccessResourceUsageException("Queries of type " + comparison.getClass().getSimpleName() + " are not supported by this implementation");
    }

    /** Where a criterion of a DELETE or UPDATE statement stands in the criteria of its query. */
    private static final class BulkContext {
        /** The associations the read joins from the entity the criterion is on, by name. */
        private final Map<String, JoinedAssociation> joined;
        /** The join types requested on the query, by the path from its root. */
        private final Map<String, JoinType> joinTypes;
        private final String path;
        /** Whether a row must match the criterion to match the query. */
        private final boolean required;
        private final boolean negated;
        /** Whether the criterion is read through an outer join. */
        private final boolean outer;

        private BulkContext(Map<String, JoinedAssociation> joined, Map<String, JoinType> joinTypes,
                            String path, boolean required, boolean negated, boolean outer) {
            this.joined = joined;
            this.joinTypes = joinTypes;
            this.path = path;
            this.required = required;
            this.negated = negated;
            this.outer = outer;
        }

        private static BulkContext root(Map<String, JoinType> joinTypes) {
            if (joinTypes.containsValue(JoinType.RIGHT)) {
                throw new InvalidDataAccessResourceUsageException("A right join cannot be used in a DELETE or UPDATE operation");
            }
            return new BulkContext(new LinkedHashMap<>(), joinTypes, "", true, false, false);
        }

        private BulkContext negation() {
            return new BulkContext(joined, joinTypes, path, false, !negated, outer);
        }

        private BulkContext alternative() {
            return new BulkContext(joined, joinTypes, path, false, negated, outer);
        }

        private BulkContext into(JoinedAssociation join, Association<?> association) {
            return new BulkContext(join.joined, joinTypes, path + association.getName() + DOT,
                    required, negated, outer || isOuter(association));
        }

        private boolean isOuter(Association<?> association) {
            if (joinTypes.get(path + association.getName()) != JoinType.LEFT) {
                return false;
            }
            if (!path.isEmpty()) {
                throw new InvalidDataAccessResourceUsageException("A left join requested for a path through more than one " +
                        "association (" + path + association.getName() + ") cannot be used in a DELETE or UPDATE operation");
            }
            return true;
        }

        /** Records a use of an association, which holds no criteria when it is an alias or an empty block. */
        private JoinedAssociation join(Association<?> association, boolean empty) {
            if (empty && !required) {
                throw new InvalidDataAccessResourceUsageException("An association block without criteria (" +
                        path + association.getName() + ") cannot be used in an or, or in a not, of a DELETE or UPDATE operation");
            }
            JoinedAssociation join = joined.computeIfAbsent(association.getName(), name -> new JoinedAssociation(association));
            if (required && !empty) {
                join.implied = true;
            }
            else if (!isOuter(association)) {
                join.inner = true;
            }
            return join;
        }
    }

    /** An association that the read of a query joins. */
    private static final class JoinedAssociation {
        private final Association<?> association;
        private final Map<String, JoinedAssociation> joined = new LinkedHashMap<>();
        /** A use through an inner join that does not require the association by itself. */
        private boolean inner;
        /** A use that the where clause cannot match without the association. */
        private boolean implied;

        private JoinedAssociation(Association<?> association) {
            this.association = association;
        }

        private boolean needsCondition() {
            return (inner && !implied) || joined.values().stream().anyMatch(JoinedAssociation::needsCondition);
        }
    }

    /** The criteria on a to-one association of a DELETE or UPDATE statement. */
    private static final class ToOneCriterion implements Query.Criterion {
        private final Association<?> association;
        private final Query.Junction criteria;
        private final boolean negated;

        private ToOneCriterion(Association<?> association, Query.Junction criteria, boolean negated) {
            this.association = association;
            this.criteria = criteria;
            this.negated = negated;
        }
    }

    /** A property comparison whose left side is a property of a to-one association. */
    private static final class ToOneComparison implements Query.Criterion {
        private final Association<?> association;
        private final String head;
        private final Query.PropertyComparisonCriterion comparison;
        private final boolean negated;

        private ToOneComparison(Association<?> association, String head, Query.PropertyComparisonCriterion comparison,
                                boolean negated) {
            this.association = association;
            this.head = head;
            this.comparison = comparison;
            this.negated = negated;
        }
    }

    protected static int handleSizeComparison(PersistentEntity entity, Query.PropertyCriterion criterion, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, String operator, boolean hibernateCompatible) {
        final String name = criterion.getProperty();
        validateProperty(entity, name, criterion.getClass());
        Object value = criterion.getValue();
        int size = value instanceof Number ? ((Number) value).intValue() : Integer.parseInt(value.toString());
        whereClause.append("SIZE(")
                   .append(logicalName)
                   .append(DOT)
                   .append(name)
                   .append(") ")
                   .append(operator)
                   .append(PARAMETER_PREFIX)
                   .append(++position);
        parameters.add(size);
        return position;
    }

    protected static void buildSubQuery(StringBuilder q, StringBuilder whereClause, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible, QueryableCriteria subquery) {
        buildSubQuery(q, whereClause, position, parameters, conversionService, allowJoins, hibernateCompatible, subquery, null);
    }

    /**
     * Builds a subquery. A subquery without a projection selects its entity, unless the property it is compared with is
     * given: it then selects that property, as the read of the same query does.
     *
     * @param comparedProperty the property the subquery is compared with, or {@code null} to select the entity
     */
    private static void buildSubQuery(StringBuilder q, StringBuilder whereClause, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible, QueryableCriteria subquery, String comparedProperty) {
        subquery = subquery.materializeLazyCriteria();
        PersistentEntity associatedEntity = subquery.getPersistentEntity();
        String associatedEntityName = associatedEntity.getName();
        String associatedEntityLogicalName = subqueryAlias(associatedEntity, position, q, whereClause);
        whereClause.append("SELECT ");
        if (comparedProperty != null && subquery.getProjections().isEmpty()) {
            whereClause.append(associatedEntityLogicalName).append(DOT).append(comparedProperty);
        }
        else {
            buildSelect(whereClause, subquery.getProjections(), associatedEntityLogicalName, associatedEntity);
        }
        whereClause.append(" FROM ")
                .append(associatedEntityName)
                .append(' ')
                .append(associatedEntityLogicalName);
        List<Query.Criterion> criteria = subquery.getCriteria();
        if (!criteria.isEmpty()) {
            // the criteria of a subquery are all required, as they are of the query, and a subquery without criteria
            // has no WHERE
            whereClause.append(WHERE_CLAUSE);
            Query.Junction conjunction = new Query.Conjunction(criteria);
            BulkContext context = BulkContext.root(subquery.getJoinTypes());
            if (!allowJoins) {
                conjunction = readJunction(associatedEntity, conjunction, context, Collections.emptyMap());
            }
            buildWhereClauseForCriterion(associatedEntity, conjunction, q, whereClause, associatedEntityLogicalName,
                    conjunction.getCriteria(), position, parameters, conversionService, allowJoins, hibernateCompatible);
            appendJoinConditions(whereClause, q, associatedEntityLogicalName, context.joined.values(), LOGICAL_AND);
        }
    }

    private static int handleAssociationCriteria(StringBuilder query, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, Association<?> association, Query.Junction associationCriteria, List<Query.Criterion> associationCriteriaList, boolean hibernateCompatible) {
        if (association instanceof ToOne) {
            final String associationName = association.getName();
            logicalName = logicalName + DOT + associationName;
            return buildWhereClauseForCriterion(association.getAssociatedEntity(), associationCriteria, query, whereClause, logicalName, associationCriteriaList, position, parameters, conversionService, allowJoins, hibernateCompatible);
        }

        if (association != null) {
            final String associationName = association.getName();
            // TODO: Allow customization of join strategy!
            String joinType = " INNER JOIN ";
            query.append(joinType)
                .append(logicalName)
                .append(DOT)
                .append(associationName)
                .append(SPACE)
                .append(associationName);

            return buildWhereClauseForCriterion(association.getAssociatedEntity(), associationCriteria, query, whereClause, associationName, associationCriteriaList, position, parameters, conversionService, allowJoins, hibernateCompatible);
        }

        return position;
    }

    private void buildUpdateStatement(StringBuilder queryString, Map<String, Object> propertiesToUpdate, List parameters, boolean hibernateCompatible) {
        queryString.append(SPACE).append("SET");

        // keys need to be sorted before query is built
        Set<String> keys = new TreeSet<>(propertiesToUpdate.keySet());

        Iterator<String> iterator = keys.iterator();
        while (iterator.hasNext()) {
            String propertyName = iterator.next();
            PersistentProperty prop = entity.getPropertyByName(propertyName);
            if (prop == null) throw new InvalidDataAccessResourceUsageException("Property '" + propertyName + "' of class '" + entity.getName() + "' specified in update does not exist");

            parameters.add(propertiesToUpdate.get(propertyName));
            queryString.append(SPACE).append(logicalName).append(DOT).append(propertyName).append('=');
            queryString.append(PARAMETER_PREFIX).append(parameters.size());
            if (iterator.hasNext()) {
                queryString.append(COMMA);
            }
        }
    }

    private static void appendPropertyComparison(StringBuilder q, String logicalName, String propertyName, String otherProperty, String operator) {
        q.append(logicalName)
            .append(DOT)
            .append(propertyName)
            .append(operator)
            .append(logicalName)
            .append(DOT)
            .append(otherProperty);
    }

    private static PersistentProperty validateProperty(PersistentEntity entity, String name, Class criterionType) {
        PersistentProperty identity = entity.getIdentity();
        if (identity != null && identity.getName().equals(name)) {
            return identity;
        }
        PersistentProperty[] compositeIdentity = ((AbstractPersistentEntity) entity).getCompositeIdentity();
        if (compositeIdentity != null) {
            for (PersistentProperty property : compositeIdentity) {
                if (property.getName().equals(name)) {
                    return property;
                }
            }
        }
        PersistentProperty prop = entity.getPropertyByName(name);
        if (prop == null) {
            throw new InvalidDataAccessResourceUsageException("Cannot use [" +
                  criterionType.getSimpleName() + "] criterion on non-existent property: " + name);
        }
        return prop;
    }

    private static interface QueryHandler {
        public int handle(PersistentEntity entity, Query.Criterion criterion, StringBuilder q, StringBuilder whereClause, String logicalName, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible);
    }

    private List buildWhereClause(PersistentEntity entity, Query.Junction criteria, StringBuilder q, StringBuilder whereClause, String logicalName, boolean allowJoins) {
        List parameters = new ArrayList();
        return buildWhereClause(entity, criteria, q, whereClause, logicalName, allowJoins, parameters);
    }

    private List buildWhereClause(PersistentEntity entity, Query.Junction criteria, StringBuilder q, StringBuilder whereClause, String logicalName, boolean allowJoins, List parameters) {
        if (!criteria.isEmpty()) {
            int position = parameters.size();
            BulkContext context = BulkContext.root(joinTypes);
            if (!allowJoins) {
                criteria = readJunction(entity, criteria, context, Collections.emptyMap());
            }
            final List<Query.Criterion> criterionList = criteria.getCriteria();
            whereClause.append(WHERE_CLAUSE);
            if (criteria instanceof Query.Negation) {
                whereClause.append(NOT_CLAUSE);
            }
            whereClause.append(OPEN_BRACKET);
            position = buildWhereClauseForCriterion(entity, criteria, q, whereClause, logicalName,
                    criterionList, position, parameters,
                    conversionService, allowJoins, this.hibernateCompatible);
            q.append(whereClause.toString());
            q.append(CLOSE_BRACKET);
            StringBuilder joinConditions = new StringBuilder();
            appendJoinConditions(joinConditions, q, logicalName, context.joined.values(), LOGICAL_AND);
            q.append(joinConditions);
        }
        return parameters;
    }

    protected void appendOrder(StringBuilder queryString, String logicalName) {
        if (!orders.isEmpty()) {
            queryString.append(ORDER_BY_CLAUSE);
            for (Query.Order order : orders) {
                queryString.append(logicalName)
                           .append(DOT)
                           .append(order.getProperty())
                           .append(SPACE)
                           .append(order.getDirection().toString())
                           .append(SPACE);
            }
        }
    }

    static int buildWhereClauseForCriterion(PersistentEntity entity,
                                            Query.Junction criteria, StringBuilder q, StringBuilder whereClause, String logicalName,
                                            final List<Query.Criterion> criterionList, int position, List parameters, ConversionService conversionService, boolean allowJoins, boolean hibernateCompatible) {
        for (Iterator<Query.Criterion> iterator = criterionList.iterator(); iterator.hasNext();) {
            Query.Criterion criterion = iterator.next();

            final String operator = criteria instanceof Query.Conjunction ? LOGICAL_AND : LOGICAL_OR;
            QueryHandler qh = queryHandlers.get(criterion.getClass());
            if (criterion instanceof ToOneComparison comparison) {
                appendToOneComparison(comparison, entity, q, whereClause, logicalName, position);
            }
            else if (criterion instanceof ToOneCriterion toOne) {
                position = appendToOne(toOne, q, whereClause, logicalName, position, parameters, conversionService, hibernateCompatible);
            }
            else if (qh != null) {

                position = qh.handle(entity, criterion, q, whereClause, logicalName,
                        position, parameters, conversionService, allowJoins, hibernateCompatible);
            }
            else if (criterion instanceof AssociationCriteria) {
                AssociationCriteria ac = (AssociationCriteria) criterion;
                Association association = ac.getAssociation();
                List<Query.Criterion> associationCriteriaList = ac.getCriteria();
                if (!allowJoins) {
                    throw joinsNotSupported();
                }
                position = handleAssociationCriteria(q, whereClause, logicalName, position, parameters, conversionService, allowJoins, association, new Query.Conjunction(), associationCriteriaList, hibernateCompatible);
            }
            else if (HQL_RENDERERS.containsKey(criterion.getClass())) {
                position = HQL_RENDERERS.get(criterion.getClass()).render(criterion, entity, logicalName, whereClause, position, parameters);
            }
            else {
                throw new InvalidDataAccessResourceUsageException("Queries of type " + criterion.getClass().getSimpleName() + " are not supported by this implementation");
            }

            if (iterator.hasNext()) {
                whereClause.append(operator);
            }
        }

        return position;
    }

    /**
     * A number written into the query as a big decimal literal, which keeps the number as it is.
     */
    private static String numberLiteral(Number number) {
        BigDecimal decimal;
        if (number instanceof BigDecimal) {
            decimal = (BigDecimal) number;
        }
        else if (number instanceof BigInteger) {
            decimal = new BigDecimal((BigInteger) number);
        }
        else if (number instanceof Double || number instanceof Float) {
            double value = number.doubleValue();
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                throw new InvalidDataAccessResourceUsageException("A function cannot be compared with [" + number + "]");
            }
            decimal = number instanceof Float ? new BigDecimal(number.toString()) : BigDecimal.valueOf(value);
        }
        else {
            decimal = BigDecimal.valueOf(number.longValue());
        }
        return decimal.toPlainString() + "bd";
    }
}
