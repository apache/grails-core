/*
 * Copyright 2024-2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.grails.orm.hibernate.query;

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Selection;
import jakarta.persistence.criteria.Subquery;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import org.grails.datastore.mapping.query.Query;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;

/**
 * Adapts Grails datastore projections to JPA Selections.
 *
 * @since 8.0
 */
public class JpaProjectionAdapter {

    private final HibernateCriteriaBuilder criteriaBuilder;
    private final JpaQueryContext context;
    private final JpaProjectionTranslator translator;

    public JpaProjectionAdapter(HibernateCriteriaBuilder criteriaBuilder, JpaQueryContext context) {
        this(criteriaBuilder, context, null);
    }

    /**
     * @param entity the queried entity, whose table alias replaces {@code {alias}} in a SQL projection
     */
    public JpaProjectionAdapter(
            HibernateCriteriaBuilder criteriaBuilder, JpaQueryContext context, GrailsHibernatePersistentEntity entity) {
        this.criteriaBuilder = criteriaBuilder;
        this.context = context;
        this.translator = new JpaProjectionTranslator(criteriaBuilder, context, entity);
    }

    public void adapt(Query.ProjectionList projectionList, jakarta.persistence.criteria.AbstractQuery<?> query) {
        List<Query.Projection> projections = projectionList.getProjectionList();
        if (projections.isEmpty()) {
            selectRoot(context, query);
            return;
        }
        for (Query.Projection p : projections) {
            if (p instanceof Query.DistinctProjection || p instanceof Query.DistinctPropertyProjection) {
                query.distinct(true);
                break;
            }
        }

        List<Selection<?>> selections = new ArrayList<>(projections.size());
        int i = 0;
        for (Query.Projection p : projections) {
            Selection<?> selection = translator.translate(p);
            if (selection != null) {
                if (query instanceof Subquery && (selection.getAlias() == null || p instanceof SqlProjection)) {
                    // the column alias of a SQL projection may hold characters, such as a space, that the derived
                    // table a count selects over cannot carry unquoted in its column list, and nothing reads a
                    // subquery's selection by that alias, so a generated alias replaces it
                    selection.alias("col_" + (i++));
                }
                selections.add(selection);
            }
        }

        if (!selections.isEmpty()) {
            if (query instanceof Subquery subquery) {
                // JPA Subquery must return a single Expression, not a Tuple
                subquery.select((jakarta.persistence.criteria.Expression) selections.get(0));
            } else if (query instanceof CriteriaQuery criteriaQuery) {
                if (criteriaQuery.getResultType().equals(Tuple.class) && selections.size() > 1) {
                    criteriaQuery.select(criteriaBuilder.tuple(selections.toArray(new Selection<?>[0])));
                } else {
                    criteriaQuery.select((Selection) selections.get(0));
                }
            }
        } else {
            selectRoot(context, query);
        }
    }

    /**
     * Selects the root of the query, which a query or subquery without a selection of its own selects.
     */
    static void selectRoot(JpaQueryContext context, jakarta.persistence.criteria.AbstractQuery<?> query) {
        Selection<?> selection = (Selection<?>) context.getRoot();
        if (query instanceof Subquery subquery) {
            if (selection.getAlias() == null) {
                selection.alias("root_alias");
            }
            subquery.select((jakarta.persistence.criteria.Expression) selection);
        } else if (query instanceof CriteriaQuery criteriaQuery) {
            criteriaQuery.select((Selection) selection);
        }
    }
}
