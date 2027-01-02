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
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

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
import org.grails.datastore.mapping.model.types.ToOne;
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
        JpaQueryContext fromsByProvider = context.getQueryContext();
        GrailsHibernatePersistentEntity entity = context.getEntity();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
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
            if (pc.getValue() instanceof QueryableCriteria<?> qc && runsSubquery(context, propertyPath, pc, qc)) {
                return criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath,
                        (Expression) buildSubquery(context, propertyPath, qc, propertyName));
            }
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.GreaterThanEquals) {
            if (pc.getValue() instanceof QueryableCriteria<?> qc && runsSubquery(context, propertyPath, pc, qc)) {
                return criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath,
                        (Expression) buildSubquery(context, propertyPath, qc, propertyName));
            }
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.LessThan) {
            if (pc.getValue() instanceof QueryableCriteria<?> qc && runsSubquery(context, propertyPath, pc, qc)) {
                return criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath,
                        (Expression) buildSubquery(context, propertyPath, qc, propertyName));
            }
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.LessThanEquals) {
            if (pc.getValue() instanceof QueryableCriteria<?> qc && runsSubquery(context, propertyPath, pc, qc)) {
                return criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath,
                        (Expression) buildSubquery(context, propertyPath, qc, propertyName));
            }
            Object value = context.convertComparisonValue(propertyName, pc.getValue(), propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) context.asExpression(value, propertyPath));
        } else if (pc instanceof Query.In) {
            return handleIn(context, pc, propertyPath, propertyName);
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

    /**
     * Whether a property compared by order is compared with the results of a subquery. A text property, and a subquery
     * without a projection, have always been compared with the criteria object itself, which is kept and logged.
     */
    private static boolean runsSubquery(CriterionContext context, Expression<?> propertyPath, Query.PropertyCriterion pc,
            QueryableCriteria<?> criteria) {
        if (propertyPath.getJavaType() != String.class && !criteria.getProjections().isEmpty()) {
            return true;
        }
        LOG.warn("The subquery that [{}] is compared with in {} is not run: a text property, and a subquery without a " +
                "projection, are compared with the criteria object as before, not with the results of the subquery",
                pc.getProperty(), pc.getClass().getSimpleName());
        return false;
    }

    private static Predicate handleEquals(CriterionContext context, Query.PropertyCriterion pc, Expression<?> propertyPath) {
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        if (pc.getValue() instanceof QueryableCriteria<?> qc) {
            return criteriaBuilder.equal(propertyPath, buildEqualitySubquery(context, propertyPath, qc, pc.getProperty()));
        }
        return criteriaBuilder.equal(propertyPath, context.convertComparisonValue(pc.getProperty(), pc.getValue(), propertyPath));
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

    private static Predicate handleNotEquals(CriterionContext context, Query.PropertyCriterion pc, Expression<?> propertyPath) {
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        boolean comparedAsStatement = context.isComparedAsStatement();
        Object value = pc.getValue();
        if (value == null) {
            // the statement of an update or a delete binds the null, and the comparison with it is unknown, so that it
            // matches no row, also where the criteria negate it
            return comparedAsStatement ? criteriaBuilder.notEqual(propertyPath, (Object) null) : criteriaBuilder.isNotNull(propertyPath);
        }
        if (value instanceof QueryableCriteria<?> qc) {
            Subquery<?> subquery = buildEqualitySubquery(context, propertyPath, qc, pc.getProperty());
            return criteriaBuilder.or(criteriaBuilder.notEqual(propertyPath, subquery), criteriaBuilder.isNull(propertyPath));
        }
        Predicate notEqual = criteriaBuilder.notEqual(propertyPath, context.convertComparisonValue(pc.getProperty(), value, propertyPath));
        return comparedAsStatement ? notEqual : criteriaBuilder.or(notEqual, criteriaBuilder.isNull(propertyPath));
    }

    @SuppressWarnings("unchecked")
    private static Predicate handleIn(CriterionContext context, Query.PropertyCriterion pc, Expression<?> propertyPath,
            String propertyName) {
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        Object value = pc.getValue();
        if (value instanceof QueryableCriteria<?> qc) {
            return propertyPath.in(buildSubquery(context, propertyPath, qc, propertyName));
        }

        Collection<?> collection = value instanceof Collection ? (Collection<?>) value : Collections.singletonList(value);
        if (collection.isEmpty()) {
            return criteriaBuilder.disjunction();
        }

        if (context.isCollectionPath(propertyPath)) {
            // a null is no member of a collection. The statement of an update or a delete leaves it out, and a query
            // rejects it, as both did before
            Predicate[] memberOfPredicates = collection.stream()
                    .filter(v -> v != null || !context.isComparedAsStatement())
                    .map(v -> context.convertValue(propertyName, v, propertyPath))
                    .map(v -> criteriaBuilder.isMember((Object) v, (Expression) context.resolveCollectionPath(propertyPath)))
                    .toArray(Predicate[]::new);
            return memberOfPredicates.length == 0 ? criteriaBuilder.disjunction() : criteriaBuilder.or(memberOfPredicates);
        }

        // a null stays in the list, as it does on Hibernate 5 and in the bulk statements: SQL decides what it matches,
        // so a negated list that holds a null matches no row
        List<Object> converted = collection.stream()
                .map(v -> v == null ? null : context.convertValue(propertyName, v, propertyPath))
                .collect(Collectors.toList());
        return propertyPath.in(converted);
    }

    /**
     * Creates the subquery of an equality comparison. An association that targets the entity of the subquery, a subclass
     * or a superclass of it is
     * compared with the instances of the subquery, not with the same property of them.
     */
    private static Subquery<?> buildEqualitySubquery(CriterionContext context, Expression<?> propertyPath,
            QueryableCriteria<?> criteria, String propertyName) {
        Class<?> compared = propertyPath.getJavaType();
        Class<?> selected = criteria.getPersistentEntity().getJavaClass();
        // an association can target a subclass or a superclass of the entity of the subquery
        boolean sameHierarchy = compared.isAssignableFrom(selected) || selected.isAssignableFrom(compared);
        if (sameHierarchy && criteria.getProjections().isEmpty()) {
            return buildSubquery(context, propertyPath, criteria, propertyName, context.isComparedAsStatement(), false);
        }
        // a query has always compared an association with the instances of the subquery, whatever it projects
        if (criteria.getPersistentEntity().getMappingContext().getPersistentEntity(compared.getName()) != null) {
            if (!sameHierarchy) {
                LOG.warn("[{}] is compared with a subquery of [{}], so a query compares its identifier with theirs, whatever " +
                        "the subquery projects. To compare with the projected values use inList", propertyName,
                        selected.getName());
            }
            Subquery<?> subquery = context.getCriteriaQuery().subquery(compared);
            var creator = context.subqueryCreator(new Query.ProjectionList(), criteria);
            creator.setParentContext(context.getQueryContext());
            creator.populateSubquery((JpaSubQuery) subquery);
            return subquery;
        }
        return buildSubquery(context, propertyPath, criteria, propertyName);
    }

    /**
     * Creates the subquery that a property is compared with, which selects the compared property when it has no
     * projection. The statement of an update or a delete compares with its instances instead.
     */
    static Subquery<?> buildSubquery(CriterionContext context, Expression<?> propertyPath, QueryableCriteria<?> criteria,
            String propertyName) {
        boolean selectsInstances = context.isComparedAsStatement() && criteria.getProjections().isEmpty();
        return buildSubquery(context, propertyPath, criteria, propertyName, selectsInstances, !selectsInstances);
    }

    /**
     * Creates a subquery that selects the compared property when it has no projection, also in the statement of an
     * update or a delete, as the result of a function is never compared with instances.
     */
    static Subquery<?> buildValueSubquery(CriterionContext context, Expression<?> left, QueryableCriteria<?> criteria,
            String propertyName) {
        return buildSubquery(context, left, criteria, propertyName, false, true);
    }

    @SuppressWarnings("unchecked")
    private static Subquery<?> buildSubquery(CriterionContext context, Expression<?> propertyPath,
            QueryableCriteria<?> criteria, String propertyName, boolean selectsInstances, boolean selectsProperty) {
        Query.ProjectionList projections = new Query.ProjectionList();
        for (Query.Projection projection : criteria.getProjections()) {
            projections.add(projection);
        }
        if (projections.isEmpty() && selectsProperty) {
            String name = propertyName.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR) ?
                    propertyName.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)[1] : propertyName;
            if (criteria.getPersistentEntity().getPropertyByName(name) != null) {
                projections.add(Projections.property(name));
            }
        }

        Subquery<?> subquery = context.getCriteriaQuery().subquery(selectedType(context, propertyPath, criteria, projections));
        var creator = context.subqueryCreator(projections, criteria);
        creator.setParentContext(context.getQueryContext());
        creator.populateSubquery((JpaSubQuery) subquery);
        if (selectsInstances) {
            CriterionContext.selectInstances(subquery);
        }
        return subquery;
    }

    /**
     * The type that a subquery is given. A query has always given it the type of the compared expression, which is kept,
     * except where the expression is a number and the subquery selects a number of another type, as a count does.
     */
    private static Class<?> selectedType(CriterionContext context, Expression<?> compared, QueryableCriteria<?> criteria,
            Query.ProjectionList projections) {
        Class<?> expected = compared.getJavaType();
        Class<?> selected = projectedType(context, expected, criteria, projections);
        Class<?> expectedClass = ClassUtils.resolvePrimitiveIfNecessary(expected);
        Class<?> selectedClass = ClassUtils.resolvePrimitiveIfNecessary(selected);
        // a Date and a Timestamp, or a boolean and a Boolean, need no conversion
        if (expectedClass.isAssignableFrom(selectedClass) || selectedClass.isAssignableFrom(expectedClass)) {
            return expected;
        }
        if (isNumber(selected) && isNumber(expected)) {
            return selected;
        }
        LOG.warn("A [{}] is compared with a subquery of [{}] that selects a [{}], so the database converts one of them. " +
                "Select a value of the type that is compared", expected.getSimpleName(),
                criteria.getPersistentEntity().getName(), selected.getSimpleName());
        return expected;
    }

    private static boolean isNumber(Class<?> type) {
        return Number.class.isAssignableFrom(ClassUtils.resolvePrimitiveIfNecessary(type));
    }

    private static Class<?> projectedType(CriterionContext context, Class<?> expected, QueryableCriteria<?> criteria,
            Query.ProjectionList projections) {
        // an association is compared with whatever identifies the instance, which the type of the property stands for
        boolean association = criteria.getPersistentEntity().getMappingContext()
                .getPersistentEntity(expected.getName()) != null;
        if (!association && !projections.isEmpty()) {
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
                if (property instanceof ToOne<?> toOne && toOne.getAssociatedEntity() != null &&
                        toOne.getAssociatedEntity().getIdentity() != null) {
                    // the foreign key is compared, which has the type of the associated identifier
                    return toOne.getAssociatedEntity().getIdentity().getType();
                }
                if (property != null) {
                    return property.getType();
                }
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
