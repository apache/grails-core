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

import java.util.List;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Predicate;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;

/**
 * Converts a restriction written in native SQL.
 */
class SqlRestrictionCriterionHandler implements InternalCriterionHandler<SqlRestriction> {

    @Override
    public Predicate handle(CriterionContext context, SqlRestriction restriction) {
        From<?, ?> root = context.getRoot();
        JpaQueryContext fromsByProvider = context.getQueryContext();
        GrailsHibernatePersistentEntity entity = context.getEntity();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        List<Expression<?>> arguments = PredicateGenerator.nativeSqlArguments(criteriaBuilder, restriction.sql(), root, entity);
        for (Object value : restriction.values()) {
            ParameterExpression<?> parameter = criteriaBuilder.parameter(value.getClass());
            fromsByProvider.bindParameter(parameter, value);
            arguments.add(parameter);
        }
        return criteriaBuilder.isTrue(criteriaBuilder.function(
                GrailsSqlRestrictionFunction.NAME, Boolean.class, arguments.toArray(new Expression<?>[0])));
    }
}
