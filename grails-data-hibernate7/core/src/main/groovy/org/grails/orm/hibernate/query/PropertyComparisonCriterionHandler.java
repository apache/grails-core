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
import jakarta.persistence.criteria.Predicate;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.dao.InvalidDataAccessResourceUsageException;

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

        // a comparison that cannot be resolved has always been left out, which can widen the query: keep that and say so
        if (propertyPath == null || otherPropertyPath == null) {
            String unresolved = propertyPath == null ? c.getProperty() : c.getOtherProperty();
            // an update or a delete has always been rejected, as leaving the comparison out would write more instances
            if (context.isComparedAsStatement()) {
                throw new InvalidDataAccessResourceUsageException("Cannot compare [" + c.getProperty() + "] with [" +
                        c.getOtherProperty() + "] in an update or a delete of [" + context.getEntity().getJavaClass().getName() +
                        "]: [" + unresolved + "] cannot be resolved");
            }
            LOG.warn("The comparison {}({}, {}) in a query of [{}] is ignored and the condition is not applied, so the query " +
                    "is not restricted by it: [{}] {}",
                    c.getClass().getSimpleName(), c.getProperty(), c.getOtherProperty(),
                    context.getEntity().getJavaClass().getName(), unresolved,
                    fromsByProvider.isEnclosingRootAliasPath(unresolved) ?
                            "is a property of an enclosing query, which cannot be compared yet. " +
                                    "See https://github.com/apache/grails-core/issues/16884" :
                            "is not a property that the query can resolve. Correct the name or the path, or remove the criterion");
            return null;
        }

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
}
