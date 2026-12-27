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
package org.grails.orm.hibernate.query;

import java.util.Collection;
import java.util.List;

import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import org.springframework.core.convert.ConversionService;

import grails.gorm.DetachedCriteria;
import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateToManyProperty;

/**
 * What a handler needs to convert one criterion: the query, its level and the value conversion.
 */
class CriterionContext {

    private final AbstractQuery<?> criteriaQuery;
    private final From<?, ?> root;
    private final JpaQueryContext queryContext;
    private final GrailsHibernatePersistentEntity entity;
    private final PredicateGenerator generator;
    private final HibernateCriteriaBuilder criteriaBuilder;
    private final ConversionService conversionService;
    private final boolean comparedAsStatement;

    CriterionContext(
            AbstractQuery<?> criteriaQuery,
            From<?, ?> root,
            JpaQueryContext queryContext,
            GrailsHibernatePersistentEntity entity,
            PredicateGenerator generator,
            HibernateCriteriaBuilder criteriaBuilder,
            ConversionService conversionService,
            boolean comparedAsStatement) {
        this.criteriaQuery = criteriaQuery;
        this.root = root;
        this.queryContext = queryContext;
        this.entity = entity;
        this.generator = generator;
        this.criteriaBuilder = criteriaBuilder;
        this.conversionService = conversionService;
        this.comparedAsStatement = comparedAsStatement;
    }

    AbstractQuery<?> getCriteriaQuery() {
        return criteriaQuery;
    }

    From<?, ?> getRoot() {
        return root;
    }

    JpaQueryContext getQueryContext() {
        return queryContext;
    }

    GrailsHibernatePersistentEntity getEntity() {
        return entity;
    }

    HibernateCriteriaBuilder getCriteriaBuilder() {
        return criteriaBuilder;
    }

    /**
     * What the criteria of this query require of the associations that are left-joined for an {@code or}.
     */
    OrBranchRequirements getOrBranchRequirements() {
        return generator.getOrBranchRequirements();
    }

    boolean isComparedAsStatement() {
        return comparedAsStatement;
    }

    /**
     * Converts the criteria of the same query level.
     */
    Predicate[] getPredicates(List<? extends Query.QueryElement> criteria) {
        return getPredicates(root, criteria, queryContext, entity);
    }

    /**
     * Converts the criteria of a nested level, such as the block of an association.
     */
    Predicate[] getPredicates(From<?, ?> nestedRoot, List<? extends Query.QueryElement> criteria,
            JpaQueryContext nestedContext, GrailsHibernatePersistentEntity nestedEntity) {
        return generator.getPredicates(criteriaQuery, nestedRoot, criteria, nestedContext, nestedEntity);
    }

    /**
     * Creates the query of a subquery, which compares as the query that it belongs to does.
     */
    JpaCriteriaQueryCreator<?> subqueryCreator(Query.ProjectionList projections, QueryableCriteria<?> subquery) {
        var creator = new JpaCriteriaQueryCreator<>(projections, criteriaBuilder,
                (GrailsHibernatePersistentEntity) subquery.getPersistentEntity(), (DetachedCriteria<?>) subquery, conversionService);
        creator.setComparedAsStatement(comparedAsStatement);
        return creator;
    }

    boolean isCollectionPath(Expression<?> expression) {
        if (expression instanceof jakarta.persistence.criteria.Path<?> path) {
            return Collection.class.isAssignableFrom(path.getJavaType());
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    Expression<Collection<?>> resolveCollectionPath(Expression<?> expression) {
        if (expression instanceof Join<?, ?> join && join.getParent() != null && join.getAttribute() != null) {
            return (Expression<Collection<?>>) (Expression<?>) join.getParent().get(join.getAttribute().getName());
        }
        return (Expression<Collection<?>>) expression;
    }

    /**
     * Selects the instances of a subquery that has no projection, as the statement of an update or a delete does.
     */
    @SuppressWarnings("unchecked")
    static void selectInstances(Subquery<?> subquery) {
        Root<?> root = subquery.getRoots().iterator().next();
        ((Subquery<Object>) subquery).select((Expression<Object>) (Expression<?>) root);
    }

    Object convertValue(String propertyName, Object value, Expression<?> propertyPath) {
        if (value == null) {
            if (comparedAsStatement) {
                // the statement of an update or a delete binds the null, and the comparison with it is unknown, so that
                // it matches no row, also where the criteria negate it
                return null;
            }
            throw new ConfigurationException("Null value for property [" + propertyName + "] is not allowed in comparison criteria.");
        }

        Class<?> targetType = propertyPath != null ? propertyPath.getJavaType() : null;

        if (targetType == null && entity != null) {
            HibernatePersistentProperty prop = (HibernatePersistentProperty) entity.getPropertyByName(propertyName);
            if (prop != null) {
                targetType = prop.getType();
            }
        }

        if (targetType != null && Collection.class.isAssignableFrom(targetType) && entity != null) {
            HibernatePersistentProperty prop = (HibernatePersistentProperty) entity.getPropertyByName(propertyName);
            if (prop instanceof HibernateToManyProperty toMany) {
                targetType = toMany.getComponentType();
            }
        }

        if (targetType != null && conversionService.canConvert(value.getClass(), targetType)) {
            if (!Collection.class.isAssignableFrom(targetType) || Collection.class.isAssignableFrom(value.getClass())) {
                return conversionService.convert(value, targetType);
            }
        }
        return value;
    }

    /**
     * Returns an arithmetic expression for a {@link PropertyArithmetic}, otherwise the converted value itself.
     * A plain value is not wrapped in a literal, so the comparison overload that takes it infers its type from
     * the property path, as HQL does for a parameter. A literal is typed from the value's class instead, which a
     * property mapped with a custom {@code UserType} cannot be compared with when that class is
     * {@link java.io.Serializable}.
     */
    @SuppressWarnings("unchecked")
    Object convertComparisonValue(String propertyName, Object value, Expression<?> propertyPath) {
        if (value instanceof PropertyArithmetic pa) {
            Expression<Number> left = (Expression<Number>) queryContext.getFullyQualifiedExpression(pa.propertyName());
            Expression<Number> right = (Expression<Number>) criteriaBuilder.literal(pa.operand());

            return switch (pa.operator()) {
                case MULTIPLY -> criteriaBuilder.prod(left, right);
                case DIVIDE -> criteriaBuilder.quot(left, right);
                case ADD -> criteriaBuilder.sum(left, right);
                case SUBTRACT -> criteriaBuilder.diff(left, right);
            };
        }
        return convertValue(propertyName, value, propertyPath);
    }

    /**
     * Returns the value as an expression for a comparison overload that takes an expression, which the JPA ordering
     * overloads need for a value that is not {@link Comparable}. The value becomes a criteria parameter of the
     * property's Java type, bound once the query is created, so Hibernate types it from the property it is compared
     * with, as it does for an HQL parameter.
     */
    Expression<?> asExpression(Object value, Expression<?> propertyPath) {
        if (value instanceof Expression<?> expression) {
            return expression;
        }
        ParameterExpression<?> parameter = criteriaBuilder.parameter(propertyPath.getJavaType());
        queryContext.bindParameter(parameter, value);
        return parameter;
    }
}
