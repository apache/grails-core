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
import java.util.List;
import java.util.function.Supplier;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.query.Query;

/**
 * Keeps what a criterion requires of an association that is left-joined so that another branch of its {@code or} can
 * match an entity without it: the associated entity has to exist, as a missing association is a null that a null test
 * would otherwise match. It follows the junctions being converted, so that below a {@code not} the requirement goes
 * outside the {@code not} and the {@code or} returns nothing that none of its branches returns.
 */
class OrBranchRequirements {

    private final HibernateCriteriaBuilder criteriaBuilder;
    /** How many {@code or} junctions with more than one branch the criteria being converted are in. */
    private int alternativesDepth;
    /**
     * What the {@code not} being converted requires outside itself, or {@code null} when there is none inside the
     * nearest {@code or}.
     */
    private List<Predicate> negationRequirements;

    OrBranchRequirements(HibernateCriteriaBuilder criteriaBuilder) {
        this.criteriaBuilder = criteriaBuilder;
    }

    /**
     * Converts a junction, and adds to a {@code not} the requirements of the criteria inside it.
     */
    Predicate inJunction(Query.Junction junction, Supplier<Predicate> conversion) {
        boolean alternatives = junction instanceof Query.Disjunction && junction.getCriteria().size() > 1;
        // the outermost not below the nearest or: what the criteria inside it require is not negated
        boolean outermostNegation = junction instanceof Query.Negation && alternativesDepth > 0 && negationRequirements == null;
        List<Predicate> enclosingRequirements = negationRequirements;
        List<Predicate> required = new ArrayList<>();
        if (alternatives) {
            alternativesDepth++;
            negationRequirements = null;
        } else if (outermostNegation) {
            negationRequirements = required;
        }
        Predicate converted;
        try {
            converted = conversion.get();
        } finally {
            if (alternatives) {
                alternativesDepth--;
            }
            negationRequirements = enclosingRequirements;
        }
        if (required.isEmpty()) {
            return converted;
        }
        required.add(converted);
        return criteriaBuilder.and(required.toArray(new Predicate[0]));
    }

    /**
     * The predicate of a block or of a dotted property, with the requirement that the associated entity exists when it is
     * in an {@code or} with more than one branch, whether it is a branch or is nested in one. An entity with a composite
     * id is present when its first id property is.
     */
    Predicate require(JpaQueryContext context, String path, From<?, ?> joined, PersistentEntity associated, Predicate predicate) {
        if (alternativesDepth > 0 && context.isLeftForAlternatives(path) &&
                joined instanceof Join<?, ?> join && join.getJoinType() == JoinType.LEFT) {
            Predicate exists = present(joined, associated);
            if (exists != null) {
                if (negationRequirements == null) {
                    return criteriaBuilder.and(exists, predicate);
                }
                negationRequirements.add(exists);
            }
        }
        return predicate;
    }

    /**
     * That the join found a row, or {@code null} when the associated entity has no identifier to tell it by. The join of
     * a collection of basic values, which has no associated entity, is its element.
     */
    private Predicate present(From<?, ?> joined, PersistentEntity associated) {
        if (associated == null) {
            return criteriaBuilder.isNotNull((Expression<?>) joined);
        }
        PersistentProperty<?> identity = PredicateGenerator.firstIdentifierProperty(associated);
        return identity == null ? null : criteriaBuilder.isNotNull(joined.get(identity.getName()));
    }

    /**
     * The predicate of a criterion on a property, with the requirement of each association that its dotted name, and that
     * of the property it is compared with, goes through.
     */
    Predicate requireFor(JpaQueryContext context, PersistentEntity entity, Query.PropertyNameCriterion criterion,
            Predicate predicate) {
        // a criterion on a property that cannot be resolved has no predicate and is left out
        if (alternativesDepth == 0 || predicate == null) {
            return predicate;
        }
        Predicate required = requireThrough(context, entity, criterion.getProperty(), predicate);
        if (criterion instanceof Query.PropertyComparisonCriterion comparison) {
            required = requireThrough(context, entity, comparison.getOtherProperty(), required);
        }
        return required;
    }

    private Predicate requireThrough(JpaQueryContext context, PersistentEntity entity, String property, Predicate predicate) {
        boolean rootQualified = property.startsWith("root.");
        String[] names = (rootQualified ? property.substring("root.".length()) : property).split("\\.");
        // an explicit alias with the name of an association is not that association
        if (context.isExplicitAlias(names[0])) {
            return predicate;
        }
        PersistentEntity owner = entity;
        String path = null;
        Predicate required = predicate;
        for (int i = 0; i < names.length - 1; i++) {
            if (!(owner.getPropertyByName(names[i]) instanceof Association<?> association) ||
                    association instanceof Embedded || association.getAssociatedEntity() == null) {
                break;
            }
            owner = association.getAssociatedEntity();
            path = path == null ? names[i] : path + "." + names[i];
            // a root. identifier of an association is a test of the foreign key, which holds with no associated row
            boolean foreignKey = rootQualified && i == names.length - 2 &&
                    HqlListQueryBuilder.isForeignKey(association, names[i + 1]);
            if (!foreignKey && context.isLeftForAlternatives(path)) {
                required = require(context, path, context.resolveAssociation(path), owner, required);
            }
        }
        return required;
    }
}
