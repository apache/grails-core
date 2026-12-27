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
import java.util.Objects;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

/**
 * Converts {@link ElementsInAll}: the test that one element of a collection of basic values satisfies every restriction
 * of a block. It is a correlated subquery over the elements of the collection of the row, whose element is one of the
 * values of each restriction. The database compares the element, the column, with the values, so it applies the
 * collation of the column, as it does for a restriction of its own, and numbers are compared as the numbers they store.
 */
class ElementsInAllCriterionHandler implements InternalCriterionHandler<ElementsInAll> {

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Predicate handle(CriterionContext context, ElementsInAll all) {
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        String propertyName = all.getProperty();
        Expression<?> propertyPath = context.getQueryContext().getFullyQualifiedExpression(propertyName);
        List<List<Object>> restrictions = new ArrayList<>();
        for (List<Object> values : all.getRestrictions()) {
            List<Object> converted = new ArrayList<>();
            for (Object value : values) {
                // the statement of an update or a delete matches nothing with a null, which a conversion rejects
                if (context.isComparedAsStatement() && Objects.isNull(value)) {
                    continue;
                }
                converted.add(context.convertValue(propertyName, value, propertyPath));
            }
            if (converted.isEmpty()) {
                // no element is one of no values
                return criteriaBuilder.disjunction();
            }
            restrictions.add(converted);
        }
        Subquery<Integer> elements = context.getCriteriaQuery().subquery(Integer.class);
        From<?, ?> root = context.getRoot();
        From<?, ?> owner = root instanceof Root<?> rootOwner ? elements.correlate((Root) rootOwner) : elements.correlate((Join) root);
        Join<?, Object> element = owner.join(propertyName);
        List<Predicate> conditions = new ArrayList<>();
        for (List<Object> values : restrictions) {
            conditions.add(element.in(values));
        }
        elements.select(criteriaBuilder.literal(1)).where(conditions.toArray(new Predicate[0]));
        return criteriaBuilder.exists(elements);
    }
}
