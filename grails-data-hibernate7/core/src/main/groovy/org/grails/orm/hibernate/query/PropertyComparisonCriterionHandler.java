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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.SingularAttribute;

import org.hibernate.query.SemanticException;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;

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
     * is compared by its identifier, as Hibernate 5 does. Two associations to related classes are compared
     * as entities; two to unrelated classes are compared by their identifiers, part by part, in {@code compareIdentifiers}.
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
     * identifier has one part for each of its properties. The parts are paired by name, so two identifiers whose parts have
     * other names are refused, and so are two with a different number of parts and two with a pair of parts that Hibernate
     * does not compare: each of them threw before, and throws now with a message that names the two classes, since no answer
     * holds on every database. {@code ==} is true when every pair of parts is equal and {@code !=} when any pair differs,
     * which is what the call asks for; Hibernate 5 is true for {@code !=} only when every pair differs. A row with a null
     * association is matched by neither, as it is when the identifiers can be compared.
     */
    private static Predicate compareIdentifiers(HibernateCriteriaBuilder criteriaBuilder, Path<?> left, Path<?> right, boolean negate) {
        EntityType<?> leftType = entityTypeOf(left);
        EntityType<?> rightType = entityTypeOf(right);
        Map<String, Expression<?>> leftParts = new LinkedHashMap<>();
        Map<String, Expression<?>> rightParts = new LinkedHashMap<>();
        identifierParts(left, leftType, "", leftParts);
        identifierParts(right, rightType, "", rightParts);
        if (!leftParts.keySet().equals(rightParts.keySet())) {
            throw cannotCompare(leftType, rightType, "their identifiers have parts of other names: " + leftParts.keySet() + " and " + rightParts.keySet(), null);
        }
        List<Predicate> parts = new ArrayList<>();
        for (Map.Entry<String, Expression<?>> part : leftParts.entrySet()) {
            Expression<?> other = rightParts.get(part.getKey());
            try {
                parts.add(negate ? criteriaBuilder.notEqual(part.getValue(), other) : criteriaBuilder.equal(part.getValue(), other));
            }
            catch (SemanticException e) {
                throw cannotCompare(leftType, rightType, "Hibernate does not compare the part [" + part.getKey() + "] of the two identifiers", e);
            }
        }
        Predicate[] predicates = parts.toArray(new Predicate[0]);
        return negate ? criteriaBuilder.or(predicates) : criteriaBuilder.and(predicates);
    }

    private static ConfigurationException cannotCompare(EntityType<?> left, EntityType<?> right, String reason, Throwable cause) {
        return new ConfigurationException("Cannot compare an association to [" + left.getJavaType().getName() + "] with an association to [" +
                right.getJavaType().getName() + "] by their identifiers: " + reason, cause);
    }

    /**
     * Adds the parts of the identifier of an entity to {@code parts}, by the name of each part: a part that is an association is
     * named by the parts of the identifier of the associated entity, in turn, and a part that is an embedded value by its properties.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void identifierParts(Path<?> path, EntityType<?> entityType, String prefix, Map<String, Expression<?>> parts) {
        if (entityType.hasSingleIdAttribute()) {
            SingularAttribute<?, ?> id = entityType.getId((Class) entityType.getIdType().getJavaType());
            Path<?> idPath = path.get(id.getName());
            if (id.getType() instanceof EmbeddableType<?> embeddable) {
                for (Attribute<?, ?> attribute : sorted(embeddable.getAttributes())) {
                    addPart(parts, prefix + attribute.getName(), idPath.get(attribute.getName()), attribute);
                }
            }
            else {
                addPart(parts, prefix + id.getName(), idPath, id);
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
            for (Attribute<?, ?> attribute : sorted(ids)) {
                addPart(parts, prefix + attribute.getName(), path.get(attribute.getName()), attribute);
            }
        }
    }

    private static List<Attribute<?, ?>> sorted(java.util.Collection<? extends Attribute<?, ?>> attributes) {
        List<Attribute<?, ?>> sorted = new ArrayList<>(attributes);
        sorted.sort(Comparator.comparing(Attribute::getName));
        return sorted;
    }

    private static void addPart(Map<String, Expression<?>> parts, String name, Path<?> part, Attribute<?, ?> attribute) {
        if (attribute instanceof SingularAttribute<?, ?> singular && singular.getType() instanceof EntityType<?> associated) {
            identifierParts(part, associated, name + ".", parts);
        }
        else if (attribute instanceof SingularAttribute<?, ?> singular && singular.getType() instanceof EmbeddableType<?> embeddable) {
            // an embedded part is the columns of its properties, so two of them are compared by those leaves, whatever the
            // classes of the embedded values are
            for (Attribute<?, ?> embedded : sorted(embeddable.getAttributes())) {
                addPart(parts, name + "." + embedded.getName(), part.get(embedded.getName()), embedded);
            }
        }
        else {
            if (parts.put(name, part) != null) {
                throw new ConfigurationException("The identifier has two parts named [" + name + "], so its parts cannot be paired by name");
            }
        }
    }
}
