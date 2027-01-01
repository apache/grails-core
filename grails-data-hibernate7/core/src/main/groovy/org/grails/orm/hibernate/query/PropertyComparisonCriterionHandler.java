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

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.SingularAttribute;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.query.Query;

/**
 * Converts the comparison of two properties.
 */
class PropertyComparisonCriterionHandler implements InternalCriterionHandler<Query.PropertyComparisonCriterion> {

    private static final Logger LOG = LoggerFactory.getLogger(PropertyComparisonCriterionHandler.class);

    @Override
    @SuppressWarnings("unchecked")
    public Predicate handle(CriterionContext context, Query.PropertyComparisonCriterion c) {
        JpaQueryContext fromsByProvider = context.getQueryContext();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        Expression<?> propertyPath = fromsByProvider.getFullyQualifiedExpression(c.getProperty());
        Expression<?> otherPropertyPath = fromsByProvider.getFullyQualifiedExpression(c.getOtherProperty());

        // a comparison with a property of an enclosing query has always been left out; until #16884 it still is
        if (propertyPath == null && fromsByProvider.isEnclosingRootAliasPath(c.getProperty()) ||
                otherPropertyPath == null && fromsByProvider.isEnclosingRootAliasPath(c.getOtherProperty())) {
            LOG.warn("The comparison {}({}, {}) in a query of [{}] is ignored and the condition is not applied: a property " +
                    "of an enclosing query cannot be compared yet. See https://github.com/apache/grails-core/issues/16884",
                    c.getClass().getSimpleName(), c.getProperty(), c.getOtherProperty(),
                    context.getEntity().getJavaClass().getName());
            return null;
        }
        if (propertyPath == null) {
            throw new ConfigurationException("Cannot use property comparison criteria on non-existent property [" + c.getProperty() + "] of class [" +
                    context.getEntity().getJavaClass().getName() + "]");
        }
        if (otherPropertyPath == null) {
            throw new ConfigurationException("Cannot use property comparison criteria on non-existent property [" + c.getOtherProperty() + "] of class [" +
                    context.getEntity().getJavaClass().getName() + "]");
        }

        Expression<?> left = identifierIfCompared(propertyPath, otherPropertyPath);
        Expression<?> right = identifierIfCompared(otherPropertyPath, propertyPath);
        propertyPath = left;
        otherPropertyPath = right;

        if (c instanceof Query.EqualsProperty) {
            return criteriaBuilder.equal(propertyPath, otherPropertyPath);
        } else if (c instanceof Query.NotEqualsProperty) {
            return criteriaBuilder.notEqual(propertyPath, otherPropertyPath);
        } else if (c instanceof Query.GreaterThanProperty) {
            return criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        } else if (c instanceof Query.GreaterThanEqualsProperty) {
            return criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        } else if (c instanceof Query.LessThanProperty) {
            return criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        } else if (c instanceof Query.LessThanEqualsProperty) {
            return criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        }

        throw new UnsupportedOperationException("Unsupported property comparison criterion: " + c.getClass().getName());
    }

    /**
     * An association compared with a value that is not an instance of it, such as {@code id == team.club},
     * is compared by its identifier, as Hibernate 5 does. Two associations are compared as entities, whatever
     * their classes: an identifier cannot be taken out of both when it is composite.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Expression<?> identifierIfCompared(Expression<?> expression, Expression<?> other) {
        if (expression instanceof Path<?> path &&
                path.getModel() instanceof SingularAttribute<?, ?> attribute &&
                attribute.getType() instanceof EntityType<?> entityType &&
                !isEntityValued(other) &&
                !path.getJavaType().isAssignableFrom(other.getJavaType()) &&
                !other.getJavaType().isAssignableFrom(path.getJavaType())) {
            Class idType = entityType.getIdType().getJavaType();
            return path.get(entityType.getId(idType).getName());
        }
        return expression;
    }

    private static boolean isEntityValued(Expression<?> expression) {
        return expression instanceof Path<?> path && (path.getModel() instanceof EntityType<?> ||
                path.getModel() instanceof SingularAttribute<?, ?> attribute && attribute.getType() instanceof EntityType<?>);
    }

    private static EntityType<?> entityTypeOf(Expression<?> expression) {
        if (expression instanceof Path<?> path) {
            if (path.getModel() instanceof EntityType<?> entityType) {
                return entityType;
            }
            if (path.getModel() instanceof SingularAttribute<?, ?> attribute && attribute.getType() instanceof EntityType<?> entityType) {
                return entityType;
            }
        }
        return null;
    }
}
