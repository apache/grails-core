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

import java.sql.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.SingularAttribute;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.sqm.tree.expression.SqmExpression;
import org.hibernate.type.BasicType;
import org.hibernate.type.descriptor.jdbc.JdbcType;

import org.springframework.util.ClassUtils;

import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.query.Query;

/**
 * Handles criteria comparing two properties against each other.
 *
 * @since 8.0.1
 */
class PropertyComparisonCriterionHandler implements InternalCriterionHandler<Query.PropertyComparisonCriterion> {

    @Override
    @SuppressWarnings("unchecked")
    public Predicate handle(CriterionContext context, Query.PropertyComparisonCriterion c) {
        Expression<?> propertyPath = context.resolvePath(c.getProperty());
        if (propertyPath == null) {
            String className = context.getEntity() != null ? context.getEntity().getJavaClass().getName() : "unknown";
            throw new ConfigurationException("Cannot use property comparison criteria on non-existent property [" + c.getProperty() + "] of class [" + className + "]");
        }
        Expression<?> otherPropertyPath = context.resolvePath(c.getOtherProperty());
        if (otherPropertyPath == null) {
            String className = context.getEntity() != null ? context.getEntity().getJavaClass().getName() : "unknown";
            throw new ConfigurationException("Cannot use property comparison criteria on non-existent property [" + c.getOtherProperty() + "] of class [" + className + "]");
        }

        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();

        if ((c instanceof Query.EqualsProperty || c instanceof Query.NotEqualsProperty) &&
                unrelatedEntities(propertyPath, otherPropertyPath)) {
            return compareIdentifiers(criteriaBuilder, (Path<?>) propertyPath, (Path<?>) otherPropertyPath,
                    c instanceof Query.NotEqualsProperty);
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

    private static boolean unrelatedEntities(Expression<?> left, Expression<?> right) {
        return entityTypeOf(left) != null && entityTypeOf(right) != null &&
                !left.getJavaType().isAssignableFrom(right.getJavaType()) &&
                !right.getJavaType().isAssignableFrom(left.getJavaType());
    }

    /**
     * Hibernate does not compare two entities of classes that are not related, so two associations to such classes
     * are compared by their identifiers, one part at a time: a generated identifier is one part, and a composite
     * identifier has one part for each of its properties, paired in the order of their names. This is what
     * Hibernate 5 does with the columns of the two foreign keys. Identifiers with a different number of parts, or with parts
     * of types that are never equal, are never equal, so such a comparison matches no row, and its negation matches the rows
     * that have both associations; a row with a null association is matched by neither, as it is when the identifiers can be compared.
     */
    private static Predicate compareIdentifiers(HibernateCriteriaBuilder criteriaBuilder, Path<?> left, Path<?> right, boolean negate) {
        List<Expression<?>> leftParts = identifierParts(left, entityTypeOf(left));
        List<Expression<?>> rightParts = identifierParts(right, entityTypeOf(right));
        if (!comparable(leftParts, rightParts)) {
            return neverEqual(criteriaBuilder, leftParts, rightParts, negate);
        }
        List<Predicate> parts = new ArrayList<>();
        for (int i = 0; i < leftParts.size(); i++) {
            parts.add(negate ? criteriaBuilder.notEqual(leftParts.get(i), rightParts.get(i)) :
                    criteriaBuilder.equal(leftParts.get(i), rightParts.get(i)));
        }
        Predicate[] predicates = parts.toArray(new Predicate[0]);
        return negate ? criteriaBuilder.or(predicates) : criteriaBuilder.and(predicates);
    }

    /**
     * The comparison of two identifiers that are never equal, which answers as SQL does for two columns that are compared: a
     * row with a null association is unknown, so it is matched by neither the comparison nor its negation, in any form that
     * negates it. The two sides are never equal when both associations are there, so {@code ==} is false and {@code !=} true
     * then. Each part of each side is compared with itself, which is unknown for a null and does not depend on the other side:
     * {@code p <> p or q <> q ...} is false when every part is there and unknown when one is not, and
     * {@code p = p and q = q ...} is true then and unknown too.
     */
    private static Predicate neverEqual(HibernateCriteriaBuilder criteriaBuilder, List<Expression<?>> leftParts,
            List<Expression<?>> rightParts, boolean negate) {
        List<Expression<?>> all = new ArrayList<>(leftParts);
        all.addAll(rightParts);
        List<Predicate> predicates = new ArrayList<>();
        for (Expression<?> part : all) {
            predicates.add(negate ? criteriaBuilder.equal(part, part) : criteriaBuilder.notEqual(part, part));
        }
        Predicate[] each = predicates.toArray(new Predicate[0]);
        return negate ? criteriaBuilder.and(each) : criteriaBuilder.or(each);
    }

    /**
     * Whether two identifiers have the same number of parts and, part by part, types that a database compares: numbers of
     * any width with each other, and otherwise a type with itself or with its subtype. A text part and a number part are
     * never equal, so identifiers that differ in a part's type are not compared at all, as a different number of parts is not.
     */
    private static boolean comparable(List<Expression<?>> leftParts, List<Expression<?>> rightParts) {
        if (leftParts.size() != rightParts.size()) {
            return false;
        }
        for (int i = 0; i < leftParts.size(); i++) {
            if (!comparableParts(leftParts.get(i), rightParts.get(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The families of the types that a database compares with each other: it compares text with text, a date with a timestamp, a
     * number with a number, so a {@code Character} and a {@code String}, or a {@code LocalDate} and a {@code java.sql.Date}, can be
     * equal, and does not compare text with a number or a time with a date. A floating point number is a family of its own, as
     * a database converts an exact number to it, which rounds a value that it cannot hold.
     */
    private enum Family { TEXT, EXACT_NUMBER, FLOATING_POINT, DATE_TIME, TIME, BOOLEAN, BINARY }

    /**
     * The family of the type that the mapping gives the part, or {@code null} when it has no basic JDBC type, as an enum or a UUID
     * may not have.
     */
    private static Family familyOf(Expression<?> part) {
        if (part instanceof SqmExpression<?> sqm && sqm.getNodeType() instanceof BasicType<?> basic) {
            JdbcType jdbcType = basic.getJdbcType();
            if (jdbcType.isStringLikeExcludingClob()) {
                return Family.TEXT;
            }
            if (jdbcType.isFloat()) {
                return Family.FLOATING_POINT;
            }
            if (jdbcType.isInteger() || jdbcType.isDecimal()) {
                return Family.EXACT_NUMBER;
            }
            if (jdbcType.isTemporal()) {
                int code = jdbcType.getJdbcTypeCode();
                return code == Types.TIME || code == Types.TIME_WITH_TIMEZONE ? Family.TIME : Family.DATE_TIME;
            }
            if (jdbcType.isBoolean()) {
                return Family.BOOLEAN;
            }
            if (jdbcType.isBinary()) {
                return Family.BINARY;
            }
        }
        return null;
    }

    /**
     * Whether a database compares the two parts: they are of the same family by their mapped types, or, when one has no basic JDBC
     * type, of types that Java relates, as before.
     */
    private static boolean comparableParts(Expression<?> left, Expression<?> right) {
        Family leftFamily = familyOf(left);
        Family rightFamily = familyOf(right);
        if (leftFamily != null && rightFamily != null) {
            return leftFamily == rightFamily;
        }
        return comparableTypes(left.getJavaType(), right.getJavaType());
    }

    private static boolean floatingPoint(Class<?> type) {
        Class<?> boxed = ClassUtils.resolvePrimitiveIfNecessary(type);
        return Float.class.equals(boxed) || Double.class.equals(boxed);
    }

    private static boolean comparableTypes(Class<?> left, Class<?> right) {
        Class<?> a = ClassUtils.resolvePrimitiveIfNecessary(left);
        Class<?> b = ClassUtils.resolvePrimitiveIfNecessary(right);
        if (Number.class.isAssignableFrom(a) && Number.class.isAssignableFrom(b)) {
            // an integral number and a floating point one are not compared: a database converts the integral one, which
            // rounds a value that a double cannot hold, so two parts that are not the same value could compare equal
            return floatingPoint(a) == floatingPoint(b);
        }
        return a.isAssignableFrom(b) || b.isAssignableFrom(a);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Expression<?>> identifierParts(Path<?> path, EntityType<?> entityType) {
        List<Expression<?>> parts = new ArrayList<>();
        if (entityType.hasSingleIdAttribute()) {
            SingularAttribute<?, ?> id = entityType.getId((Class) entityType.getIdType().getJavaType());
            Path<?> idPath = path.get(id.getName());
            if (id.getType() instanceof EmbeddableType<?> embeddable) {
                List<Attribute<?, ?>> attributes = new ArrayList<>(embeddable.getAttributes());
                attributes.sort(Comparator.comparing(Attribute::getName));
                for (Attribute<?, ?> attribute : attributes) {
                    addPart(parts, idPath.get(attribute.getName()), attribute);
                }
            }
            else {
                addPart(parts, idPath, id);
            }
        }
        else {
            // a composite identifier without an identifier class: its properties are the properties of the entity
            List<SingularAttribute<?, ?>> ids = new ArrayList<>();
            for (SingularAttribute<?, ?> attribute : entityType.getSingularAttributes()) {
                if (attribute.isId()) {
                    ids.add(attribute);
                }
            }
            ids.sort(Comparator.comparing(Attribute::getName));
            for (SingularAttribute<?, ?> attribute : ids) {
                addPart(parts, path.get(attribute.getName()), attribute);
            }
        }
        return parts;
    }

    /**
     * A part of an identifier that is an embedded value is compared by its properties, in the order of their names, and a
     * part that is an association is compared by the identifier of the associated entity, in turn
     * one part at a time, as the foreign key of it is: Hibernate does not compare two such entities of classes that are
     * not related, whatever their identifiers.
     */
    private static void addPart(List<Expression<?>> parts, Path<?> part, Attribute<?, ?> attribute) {
        if (attribute instanceof SingularAttribute<?, ?> singular && singular.getType() instanceof EntityType<?> associated) {
            parts.addAll(identifierParts(part, associated));
        }
        else if (attribute instanceof SingularAttribute<?, ?> singular && singular.getType() instanceof EmbeddableType<?> embeddable) {
            // an embedded part is the columns of its properties, so two of them are compared by those leaves, whatever the
            // classes of the embedded values are
            List<Attribute<?, ?>> attributes = new ArrayList<>(embeddable.getAttributes());
            attributes.sort(Comparator.comparing(Attribute::getName));
            for (Attribute<?, ?> embedded : attributes) {
                addPart(parts, part.get(embedded.getName()), embedded);
            }
        }
        else {
            parts.add(part);
        }
    }
}
