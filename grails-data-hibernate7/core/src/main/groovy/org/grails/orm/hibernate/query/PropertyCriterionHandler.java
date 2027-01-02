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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaSubQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.util.ClassUtils;

import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.query.Projections;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;

/**
 * Converts the comparison of a property with a value, a list or a subquery.
 */
class PropertyCriterionHandler implements InternalCriterionHandler<Query.PropertyCriterion> {

    private static final Logger LOG = LoggerFactory.getLogger(PropertyCriterionHandler.class);

    @Override
    @SuppressWarnings("unchecked")
    public Predicate handle(CriterionContext context, Query.PropertyCriterion pc) {
        AbstractQuery<?> criteriaQuery = context.getCriteriaQuery();
        JpaQueryContext fromsByProvider = context.getQueryContext();
        GrailsHibernatePersistentEntity entity = context.getEntity();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        boolean comparedAsStatement = context.isComparedAsStatement();
        String propertyName = pc.getProperty();
        Expression<?> propertyPath = fromsByProvider.getFullyQualifiedExpression(propertyName);
        if (propertyPath == null) {
            throw new ConfigurationException("Cannot use comparison criteria on non-existent property [" + propertyName + "] of class [" + entity.getJavaClass().getName() + "]");
        }

        if (pc instanceof EqualsIgnoreCase) {
            return handleEqualsIgnoreCase(context, pc, propertyPath);
        } else if (pc instanceof Query.Equals) {
            return handleEquals(context, pc, propertyPath);
        } else if (pc instanceof Query.NotEquals) {
            return handleNotEquals(context, pc, propertyPath);
        } else if (pc instanceof Query.ILike) {
            return criteriaBuilder.ilike((Expression<String>) propertyPath, (String) context.convertValue(propertyName, pc.getValue(), propertyPath));
        } else if (pc instanceof Query.RLike rLike) {
            return handleRLike(context, (Expression<String>) propertyPath, rLike);
        } else if (pc instanceof Query.Like) {
            return criteriaBuilder.like((Expression<String>) propertyPath, (String) context.convertValue(propertyName, pc.getValue(), propertyPath));
        } else if (pc instanceof Query.GreaterThan) {
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.GreaterThanEquals) {
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.LessThan) {
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.LessThanEquals) {
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.In) {
            Object value = pc.getValue();
            if (value instanceof QueryableCriteria lazyCriteria) {
                QueryableCriteria qc = lazyCriteria.materializeLazyCriteria();
                Class<?> expectedType = propertyPath != null ? propertyPath.getJavaType() : qc.getPersistentEntity().getJavaClass();

                // the statement of an update or a delete compares with the instances of a subquery without a projection
                boolean selectsInstances = comparedAsStatement && qc.getProjections().isEmpty();
                // If the subquery has no projections, we default to projecting the SAME property name if available on the subquery entity
                if (qc.getProjections().isEmpty() && propertyPath != null && !selectsInstances) {
                    PersistentProperty prop = qc.getPersistentEntity().getPropertyByName(propertyName);
                    if (prop != null) {
                        ((QueryableCriteria) qc).getProjections().add(Projections.property(propertyName));
                    }
                }

                Query.ProjectionList projectionList = new Query.ProjectionList();
                for (Object p : qc.getProjections()) {
                    projectionList.add((Query.Projection) p);
                }

                Subquery<?> subquery = criteriaQuery.subquery(expectedType);
                var creator = context.subqueryCreator(projectionList, qc);
                creator.setParentContext(fromsByProvider);

                creator.populateSubquery((JpaSubQuery) subquery);
                if (selectsInstances) {
                    CriterionContext.selectInstances(subquery);
                }
                return propertyPath.in(subquery);
            }

            Collection<?> collection = value instanceof Collection ? (Collection<?>) value : Collections.singletonList(value);
            boolean comparedWithNull = comparedAsStatement && collection.stream().anyMatch(Objects::isNull);
            if (comparedWithNull) {
                // the statement of an update or a delete binds a null of the list as it is, which a conversion rejects
                collection = collection.stream().filter(Objects::nonNull).toList();
            }
            List<Object> converted = collection.stream()
                .map(v -> context.convertValue(propertyName, v, propertyPath))
                .collect(Collectors.toCollection(ArrayList::new));
            if (comparedWithNull && !context.isCollectionPath(propertyPath)) {
                // the comparison with the null is unknown, as in the statement, so that it matches no row, also where
                // the criteria negate the list
                converted.add(null);
            }

            if (context.isCollectionPath(propertyPath)) {
                // For collection properties, we use "member of" for each value joined with OR
                if (converted.isEmpty()) {
                    return criteriaBuilder.disjunction(); // Always false for empty IN on collection
                }
                Predicate[] memberOfPredicates = converted.stream()
                    .map(v -> criteriaBuilder.isMember((Object) v, (Expression) context.resolveCollectionPath(propertyPath)))
                    .toArray(Predicate[]::new);
                return criteriaBuilder.or(memberOfPredicates);
            }

            return propertyPath.in(converted);
        } else if (pc instanceof Query.Between between) {
            return criteriaBuilder.between((Expression<? extends Comparable>) propertyPath, (Comparable) context.convertValue(propertyName, between.getFrom(), propertyPath), (Comparable) context.convertValue(propertyName, between.getTo(), propertyPath));
        } else if (pc instanceof Query.SizeEquals) {
            return criteriaBuilder.equal(criteriaBuilder.size(context.resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeNotEquals) {
            return criteriaBuilder.notEqual(criteriaBuilder.size(context.resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeGreaterThan) {
            return criteriaBuilder.greaterThan(criteriaBuilder.size(context.resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeGreaterThanEquals) {
            return criteriaBuilder.greaterThanOrEqualTo(criteriaBuilder.size(context.resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeLessThan) {
            return criteriaBuilder.lessThan(criteriaBuilder.size(context.resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeLessThanEquals) {
            return criteriaBuilder.lessThanOrEqualTo(criteriaBuilder.size(context.resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        }

        throw new UnsupportedOperationException("Unsupported criterion: " + pc.getClass().getName());
    }

    @SuppressWarnings("unchecked")
    private static Predicate handleEquals(CriterionContext context, Query.PropertyCriterion pc, Expression<?> propertyPath) {
        AbstractQuery<?> criteriaQuery = context.getCriteriaQuery();
        JpaQueryContext fromsByProvider = context.getQueryContext();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        if (pc.getValue() instanceof QueryableCriteria lazyCriteria) {
            QueryableCriteria qc = lazyCriteria.materializeLazyCriteria();
            Class<?> expectedType = propertyPath != null ? propertyPath.getJavaType() : qc.getPersistentEntity().getJavaClass();
            Subquery<?> subquery = criteriaQuery.subquery(expectedType);
            var creator = context.subqueryCreator(new Query.ProjectionList(), qc);
            creator.setParentContext(fromsByProvider);

            if (qc.getProjections().isEmpty() && propertyPath != null) {
                String propertyName = pc.getProperty();
                if (propertyName.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
                    propertyName = propertyName.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)[1];
                }
                PersistentProperty prop = qc.getPersistentEntity().getPropertyByName(propertyName);
                if (prop != null) {
                    qc.getProjections().add(Projections.property(propertyName));
                }
            }

            creator.populateSubquery((JpaSubQuery) subquery);
            return criteriaBuilder.equal(propertyPath, subquery);
        } else {
            return criteriaBuilder.equal(propertyPath, context.convertComparisonValue(pc.getProperty(), pc.getValue(), propertyPath));
        }
    }

    /**
     * Compares a {@link String} property with the value in lower case, as Hibernate 5's
     * {@code Restrictions.eq(...).ignoreCase()} did. Any other property is compared with plain equality.
     */
    @SuppressWarnings("unchecked")
    private static Predicate handleEqualsIgnoreCase(CriterionContext context, Query.PropertyCriterion pc, Expression<?> propertyPath) {
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        Object value = pc.getValue();
        if (!String.class.equals(propertyPath.getJavaType()) || !(value instanceof CharSequence)) {
            return handleEquals(context, pc, propertyPath);
        }
        return criteriaBuilder.equal(
                criteriaBuilder.lower((Expression<String>) propertyPath),
                value.toString().toLowerCase(Locale.ROOT));
    }

    @SuppressWarnings("unchecked")
    private static Predicate handleNotEquals(CriterionContext context, Query.PropertyCriterion pc, Expression<?> propertyPath) {
        AbstractQuery<?> criteriaQuery = context.getCriteriaQuery();
        JpaQueryContext fromsByProvider = context.getQueryContext();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        boolean comparedAsStatement = context.isComparedAsStatement();
        Object value = pc.getValue();
        if (value == null) {
            // the statement of an update or a delete binds the null, and the comparison with it is unknown, so that it
            // matches no row, also where the criteria negate it
            return comparedAsStatement ? criteriaBuilder.notEqual(propertyPath, (Object) null) : criteriaBuilder.isNotNull(propertyPath);
        }
        if (value instanceof QueryableCriteria lazyCriteria) {
            QueryableCriteria qc = lazyCriteria.materializeLazyCriteria();
            Class<?> expectedType = propertyPath != null ? propertyPath.getJavaType() : qc.getPersistentEntity().getJavaClass();
            Subquery<?> subquery = criteriaQuery.subquery(expectedType);
            var creator = context.subqueryCreator(new Query.ProjectionList(), qc);
            creator.setParentContext(fromsByProvider);

            if (qc.getProjections().isEmpty() && propertyPath != null) {
                String propertyName = pc.getProperty();
                if (propertyName.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
                    propertyName = propertyName.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)[1];
                }
                PersistentProperty prop = qc.getPersistentEntity().getPropertyByName(propertyName);
                if (prop != null) {
                    qc.getProjections().add(Projections.property(propertyName));
                }
            }

            creator.populateSubquery((JpaSubQuery) subquery);
            return criteriaBuilder.or(criteriaBuilder.notEqual(propertyPath, subquery), criteriaBuilder.isNull(propertyPath));
        }
        Predicate notEqual = criteriaBuilder.notEqual(propertyPath, context.convertComparisonValue(pc.getProperty(), value, propertyPath));
        return comparedAsStatement ? notEqual : criteriaBuilder.or(notEqual, criteriaBuilder.isNull(propertyPath));
    }

    /**
     * Creates the subquery that the result of a function is compared with, which selects the compared property when it
     * has no projection. The criteria is not changed.
     */
    @SuppressWarnings("unchecked")
    static Subquery<?> buildValueSubquery(CriterionContext context, Expression<?> left, QueryableCriteria<?> lazyCriteria,
            String propertyName) {
        QueryableCriteria<?> criteria = lazyCriteria.materializeLazyCriteria();
        Query.ProjectionList projections = new Query.ProjectionList();
        for (Query.Projection projection : criteria.getProjections()) {
            projections.add(projection);
        }
        if (projections.isEmpty()) {
            String name = propertyName.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR) ?
                    propertyName.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)[1] : propertyName;
            if (criteria.getPersistentEntity().getPropertyByName(name) != null) {
                projections.add(Projections.property(name));
            }
        }

        Subquery<?> subquery = context.getCriteriaQuery().subquery(selectedType(left, criteria, projections));
        var creator = context.subqueryCreator(projections, criteria);
        creator.setParentContext(context.getQueryContext());
        creator.populateSubquery((JpaSubQuery) subquery);
        return subquery;
    }

    /**
     * The type of the compared expression, except where the subquery selects a number and the expression is a number or
     * text, as a count does.
     */
    private static Class<?> selectedType(Expression<?> compared, QueryableCriteria<?> criteria,
            Query.ProjectionList projections) {
        Class<?> expected = compared.getJavaType();
        Class<?> selected = projectedType(expected, criteria, projections);
        if (selected == expected) {
            return expected;
        }
        if (isNumber(selected) && (isNumber(expected) || expected == String.class)) {
            return selected;
        }
        LOG.warn("A function of type [{}] is compared with a subquery of [{}] that selects a [{}], so the database converts " +
                "one of them. Select a value of the type that is compared", expected.getSimpleName(),
                criteria.getPersistentEntity().getName(), selected.getSimpleName());
        return expected;
    }

    private static boolean isNumber(Class<?> type) {
        return Number.class.isAssignableFrom(ClassUtils.resolvePrimitiveIfNecessary(type));
    }

    private static Class<?> projectedType(Class<?> expected, QueryableCriteria<?> criteria, Query.ProjectionList projections) {
        if (projections.isEmpty()) {
            return expected;
        }
        Query.Projection first = projections.getProjectionList().get(0);
        if (first instanceof Query.CountProjection || first instanceof Query.CountDistinctProjection) {
            return Long.class;
        }
        if (first instanceof Query.AvgProjection) {
            return Double.class;
        }
        if (first instanceof Query.IdProjection && criteria.getPersistentEntity().getIdentity() != null) {
            return criteria.getPersistentEntity().getIdentity().getType();
        }
        if (first instanceof Query.PropertyProjection propertyProjection) {
            PersistentProperty<?> property = criteria.getPersistentEntity().getPropertyByName(propertyProjection.getPropertyName());
            if (property != null) {
                return property.getType();
            }
        }
        return expected;
    }

    static Predicate handleRLike(CriterionContext context, Expression<String> propertyPath, Query.RLike c) {
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        String pattern = c.getValue().toString().replaceAll("^/|/$", "");
        return criteriaBuilder.equal(
            criteriaBuilder.function(
                GrailsRLikeFunctionContributor.RLIKE,
                Boolean.class,
                propertyPath,
                criteriaBuilder.literal(pattern)),
            true);
    }
}
