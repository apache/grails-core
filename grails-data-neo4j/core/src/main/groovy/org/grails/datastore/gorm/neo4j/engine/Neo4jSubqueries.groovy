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
package org.grails.datastore.gorm.neo4j.engine

import java.util.function.UnaryOperator

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.springframework.dao.InvalidDataAccessResourceUsageException

import org.grails.datastore.mapping.query.AssociationQuery
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.api.QueryableCriteria

/**
 * Runs the subqueries inside the criteria of a query and returns a copy of the criteria that holds their results, as
 * Neo4j queries cannot evaluate a subquery themselves. The criteria passed in are never changed, so a query that is
 * executed twice runs its subqueries twice.
 *
 * <p>A comparison against a subquery takes the one value the subquery returns, and {@code in} and {@code notIn} take
 * all of them. A comparison against a subquery that returns no row matches no row, as in SQL, where the comparison is
 * unknown, and so is its negation. {@code exists}, {@code notExists}, the {@code all} and {@code some} forms, a
 * subquery that selects more than one value per row and a comparison with a subquery of several rows are rejected.</p>
 */
@PackageScope
@CompileStatic
class Neo4jSubqueries {

    private final UnaryOperator<Object> identifierOf

    Neo4jSubqueries(UnaryOperator<Object> identifierOf) {
        this.identifierOf = identifierOf
    }

    Query.Junction resolve(Query.Junction criteria) {
        (Query.Junction) resolve(criteria, false)
    }

    private Query.Criterion resolve(Query.Criterion criterion, boolean negated) {
        if (criterion instanceof Query.Junction) {
            return junction((Query.Junction) criterion, negated)
        }
        if (criterion instanceof Query.Exists || criterion instanceof Query.NotExists) {
            throw unsupported(criterion)
        }
        if (criterion instanceof Query.In && ((Query.In) criterion).subquery != null) {
            Query.In in = (Query.In) criterion
            return membership(in.property, values(in.subquery), negated)
        }
        if (criterion instanceof Query.NotIn) {
            Query.NotIn notIn = (Query.NotIn) criterion
            return negation(membership(notIn.property, values(notIn.subquery), !negated))
        }
        if (criterion instanceof Query.SubqueryCriterion) {
            throw unsupported(criterion)
        }
        if (criterion instanceof AssociationQuery) {
            AssociationQuery association = (AssociationQuery) criterion
            Query.Junction resolved = (Query.Junction) resolve(association.criteria, negated)
            return resolved.is(association.criteria) ? criterion : copyOf(association, resolved)
        }
        if (criterion instanceof Query.PropertyCriterion && ((Query.PropertyCriterion) criterion).value instanceof QueryableCriteria) {
            return comparison((Query.PropertyCriterion) criterion, negated)
        }
        criterion
    }

    private Query.Junction junction(Query.Junction junction, boolean negated) {
        boolean nestedNegated = junction instanceof Query.Negation ? !negated : negated
        boolean changed = false
        List<Query.Criterion> resolved = []
        for (Query.Criterion nested : junction.criteria) {
            Query.Criterion replacement = resolve(nested, nestedNegated)
            changed |= !replacement.is(nested)
            resolved.add(replacement)
        }
        if (!changed) {
            return junction
        }
        if (junction instanceof Query.Disjunction) {
            return new Query.Disjunction(resolved)
        }
        if (junction instanceof Query.Negation) {
            Query.Negation negation = new Query.Negation()
            for (Query.Criterion criterion : resolved) {
                negation.add(criterion)
            }
            return negation
        }
        new Query.Conjunction(resolved)
    }

    // the constructor and the criteria of an AssociationQuery are protected, and Neo4j finds the handler of a criterion
    // by its class, so a subclass cannot stand for the copy
    @CompileDynamic
    private static AssociationQuery copyOf(AssociationQuery source, Query.Junction criteria) {
        AssociationQuery copy = new AssociationQuery(source.session, source.entity, source.association)
        copy.@criteria = criteria
        copy
    }

    private Query.Criterion comparison(Query.PropertyCriterion criterion, boolean negated) {
        Class<?> form = criterion.getClass()
        if (!(form in [Query.Equals, Query.NotEquals, Query.GreaterThan, Query.GreaterThanEquals, Query.LessThan,
                       Query.LessThanEquals])) {
            throw unsupported(criterion)
        }
        List<?> rows = rows((QueryableCriteria<?>) criterion.value)
        if (rows.empty || (rows.size() == 1 && rows.get(0) == null)) {
            // unknown in SQL, and so is its negation: a criterion that matches no row stands for it, or one that
            // matches every row when an odd number of negations encloses it, so that the negation matches none
            Query.Criterion none = new Query.In(criterion.property, Collections.emptyList())
            return negated ? negation(none) : none
        }
        if (rows.size() > 1) {
            throw new InvalidDataAccessResourceUsageException("The subquery compared with property '${criterion.property}' " +
                    "returned ${rows.size()} rows, but a comparison needs exactly one value")
        }
        // an entity is compared by its identifier, as it is when it is given as the value of the comparison
        Object value = identifierOf.apply(rows.get(0))
        Query.PropertyCriterion resolved
        if (form == Query.Equals) {
            resolved = new Query.Equals(criterion.property, value)
        } else if (form == Query.NotEquals) {
            resolved = new Query.NotEquals(criterion.property, value)
        } else if (form == Query.GreaterThan) {
            resolved = new Query.GreaterThan(criterion.property, value)
        } else if (form == Query.GreaterThanEquals) {
            resolved = new Query.GreaterThanEquals(criterion.property, value)
        } else if (form == Query.LessThan) {
            resolved = new Query.LessThan(criterion.property, value)
        } else {
            resolved = new Query.LessThanEquals(criterion.property, value)
        }
        resolved
    }

    /**
     * The test that a value is one of the values a subquery selected. A null among them is never equal to a value, and
     * makes the test unknown for every value that is not in the list, so its negation too.
     */
    private static Query.Criterion membership(String property, Collection<?> values, boolean negated) {
        if (!values.any { it == null }) {
            return new Query.In(property, values)
        }
        if (!negated) {
            return new Query.In(property, values.findAll { it != null })
        }
        negation(new Query.In(property, Collections.emptyList()))
    }

    private static Query.Negation negation(Query.Criterion criterion) {
        Query.Negation negation = new Query.Negation()
        negation.add(criterion)
        negation
    }

    private static Collection<?> values(QueryableCriteria<?> subquery) {
        new ArrayList<>(rows(subquery))
    }

    private static List<?> rows(QueryableCriteria<?> subquery) {
        // Neo4j returns one row of several columns as a flat list, which would read as several values of one column
        int columns = subquery.projections?.size() ?: 0
        if (columns > 1) {
            throw new InvalidDataAccessResourceUsageException("The subquery selects ${columns} values per row, " +
                    'but a comparison or a membership needs exactly one')
        }
        List<?> rows = subquery.list()
        rows == null ? Collections.emptyList() : rows
    }

    private static InvalidDataAccessResourceUsageException unsupported(Query.Criterion criterion) {
        new InvalidDataAccessResourceUsageException("The ${criterion.getClass().simpleName} subquery form is not " +
                'supported by Neo4jQuery. Select the values first and query with them, or use a comparison or in against a subquery.')
    }
}
