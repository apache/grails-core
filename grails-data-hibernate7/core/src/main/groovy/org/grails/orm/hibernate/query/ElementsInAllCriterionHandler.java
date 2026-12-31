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
import jakarta.persistence.criteria.Predicate;

/**
 * Converts {@link ElementsInAll}: the joined element of a collection of basic values is one of the values of every
 * restriction of the block. The database compares the element, the column, with the values, so it applies the collation
 * of the column, and numbers are compared as the numbers they store.
 */
class ElementsInAllCriterionHandler implements InternalCriterionHandler<ElementsInAll> {

    @Override
    public Predicate handle(CriterionContext context, ElementsInAll all) {
        Expression<?> element = context.getRoot();
        List<Predicate> conditions = new ArrayList<>();
        for (List<Object> values : all.getRestrictions()) {
            List<Object> converted = new ArrayList<>();
            for (Object value : values) {
                // the statement of an update or a delete matches nothing with a null, which a conversion rejects
                if (context.isComparedAsStatement() && Objects.isNull(value)) {
                    continue;
                }
                converted.add(context.convertValue(all.getProperty(), value, element));
            }
            if (converted.isEmpty()) {
                // no element is one of no values
                return context.getCriteriaBuilder().disjunction();
            }
            conditions.add(element.in(converted));
        }
        return context.getCriteriaBuilder().and(conditions.toArray(new Predicate[0]));
    }
}
