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
package org.apache.grails.data.hibernate7.core.json

import groovy.transform.CompileStatic

import jakarta.persistence.criteria.Expression
import jakarta.persistence.criteria.Predicate

import org.hibernate.query.criteria.HibernateCriteriaBuilder

import org.apache.grails.datastore.core.json.JsonPropertyPath
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.api.QueryableCriteria
import org.grails.orm.hibernate.query.EqualsIgnoreCase
import org.grails.orm.hibernate.query.GrailsRLikeFunctionContributor

/**
 * Translates a criterion on a value inside a property stored as JSON, named by a {@link JsonPropertyPath}, into a
 * predicate on the scalar at the path, which Hibernate's {@code json_value} function reads from the document.
 *
 * <p>The path reaches the SQL only as the JSON path argument of {@code json_value}, which Hibernate binds as a
 * parameter or writes as a quoted literal; the values of a criterion are bound as parameters.</p>
 *
 * <p>A criterion compares the scalar as {@link JsonPropertyPath#comparisonValue(Object)} says: with a number as a
 * number, and with anything else as text. A text that holds a number is that number in a numeric comparison, and any
 * other scalar has no number there. A path without a scalar, as one that leads to nothing, to the JSON {@code null}, to
 * an object or to an array, is {@code null}, so it matches no comparison but {@code isNull}.</p>
 *
 * @since 10.0.0
 */
@CompileStatic
class JsonPathPredicates {

    /**
     * The text of a number, between spaces as {@link JsonPropertyPath#comparableScalar(Object, boolean)} reads it: every
     * database here reads it with its regular expression operator alike, and it holds no backslash, which MySQL would
     * read as an escape in a literal.
     */
    private static final String NUMBER_PATTERN = '^ *[-+]?([0-9]+[.]?[0-9]*|[.][0-9]+)([eE][-+]?[0-9]+)? *$'

    private final HibernateCriteriaBuilder criteriaBuilder

    JsonPathPredicates(HibernateCriteriaBuilder criteriaBuilder) {
        this.criteriaBuilder = criteriaBuilder
    }

    /**
     * @param path the path into a property stored as JSON
     * @return the name of the property, after the associations that lead to it, as a query resolves a property
     */
    static String documentPath(JsonPropertyPath path) {
        path.associationPath ? "${path.associationPath}.${path.property.name}".toString() : path.property.name
    }

    /**
     * The scalar at a path as text, which a query also sorts by. On some databases, as H2 and MySQL, Hibernate's
     * {@code json_value} returns the JSON text of an object or an array, which is not a scalar: a value whose text starts
     * and ends with the braces of an object or the brackets of an array is therefore read as {@code null}, on every
     * database alike, when {@code json_query} also finds an object or an array there. A text scalar is a JSON string for
     * {@code json_query}, which starts with a quote, so a text written as an object or an array is still a text, except
     * on H2, where Hibernate's emulation of {@code json_query} gives the text without its quotes.
     *
     * @param document the property stored as JSON
     * @param path the path into it
     * @return the scalar at the path as text, or {@code null} when there is none
     */
    Expression<String> text(Expression<?> document, JsonPropertyPath path) {
        Expression<String> value = criteriaBuilder.jsonValue(document, path.jsonPath)
        Predicate objectText = criteriaBuilder.like(criteriaBuilder.jsonValue(document, path.jsonPath), '{%}')
        Predicate arrayText = criteriaBuilder.and(
                criteriaBuilder.equal(criteriaBuilder.substring(criteriaBuilder.jsonValue(document, path.jsonPath), 1, 1), '['),
                criteriaBuilder.like(criteriaBuilder.jsonValue(document, path.jsonPath), '%]'))
        Expression<String> fragment = criteriaBuilder.jsonQuery(document, path.jsonPath).cast(String)
        Predicate objectOrArray = criteriaBuilder.substring(fragment, 1, 1).in('{', '[')
        criteriaBuilder.<String> selectCase()
                .when(criteriaBuilder.and(criteriaBuilder.or(objectText, arrayText), objectOrArray), criteriaBuilder.nullLiteral(String))
                .otherwise(value)
    }

    /**
     * The scalar at a path as a number. Only a value that holds a number is cast, as the cast of any other text fails
     * the query on H2 and PostgreSQL and is {@code 0} on MySQL.
     *
     * @param document the property stored as JSON
     * @param path the path into it
     * @return the scalar at the path as a number, or {@code null} when it is neither a number nor a text that holds one
     */
    private Expression<Double> number(Expression<?> document, JsonPropertyPath path) {
        Expression<Boolean> holdsNumber = criteriaBuilder.function(GrailsRLikeFunctionContributor.RLIKE, Boolean,
                criteriaBuilder.jsonValue(document, path.jsonPath), criteriaBuilder.literal(NUMBER_PATTERN))
        criteriaBuilder.<Double> selectCase()
                .when(criteriaBuilder.isTrue(holdsNumber), criteriaBuilder.jsonValue(document, path.jsonPath, Double))
                .otherwise(criteriaBuilder.nullLiteral(Double))
    }

    /**
     * @param document the property stored as JSON
     * @param path the path into it
     * @param criterion a criterion whose property is the path
     * @return the predicate
     * @throws UnsupportedOperationException for a criterion that has no meaning for a scalar, as one on the size of a
     * collection, or that compares with a subquery
     */
    Predicate predicate(Expression<?> document, JsonPropertyPath path, Query.Criterion criterion) {
        if (criterion instanceof Query.IsNull) {
            return criteriaBuilder.isNull(text(document, path))
        }
        if (criterion instanceof Query.IsNotNull) {
            return criteriaBuilder.isNotNull(text(document, path))
        }
        if (!(criterion instanceof Query.PropertyCriterion) || criterion instanceof Query.SubqueryCriterion ||
                criterion instanceof Query.IdEquals || ((Query.PropertyCriterion) criterion).value instanceof QueryableCriteria) {
            throw unsupported(path, criterion)
        }
        Object value = ((Query.PropertyCriterion) criterion).value
        if (criterion instanceof Query.In) {
            return in(document, path, value instanceof Collection ? (Collection<?>) value : [value])
        }
        if (criterion instanceof Query.Between) {
            Query.Between range = (Query.Between) criterion
            return between(document, path, range.from, range.to)
        }
        if (criterion instanceof Query.RLike) {
            String pattern = String.valueOf(value).replaceAll('^/|/$', '')
            return criteriaBuilder.isTrue(criteriaBuilder.function(GrailsRLikeFunctionContributor.RLIKE, Boolean,
                    text(document, path), criteriaBuilder.literal(pattern)))
        }
        if (criterion instanceof Query.ILike) {
            return criteriaBuilder.ilike(text(document, path), textOf(path, value))
        }
        if (criterion instanceof Query.Like) {
            return criteriaBuilder.like(text(document, path), textOf(path, value))
        }
        if (value == null && (criterion instanceof Query.Equals || criterion instanceof EqualsIgnoreCase)) {
            return criteriaBuilder.isNull(text(document, path))
        }
        if (value == null && criterion instanceof Query.NotEquals) {
            return criteriaBuilder.isNotNull(text(document, path))
        }
        if (criterion instanceof EqualsIgnoreCase && value instanceof CharSequence) {
            return criteriaBuilder.equal(criteriaBuilder.lower(text(document, path)),
                    value.toString().toLowerCase(Locale.ROOT))
        }
        Object compared = JsonPropertyPath.comparisonValue(value)
        if (compared == null) {
            throw new ConfigurationException("Null value for property [${path}] is not allowed in comparison criteria.")
        }
        Expression<? extends Comparable> scalar = compared instanceof Double ? number(document, path) : text(document, path)
        Comparable comparable = (Comparable) compared
        switch (criterion) {
            case Query.Equals:
            case EqualsIgnoreCase:
                return criteriaBuilder.equal(scalar, comparable)
            case Query.NotEquals:
                return criteriaBuilder.notEqual(scalar, comparable)
            case Query.GreaterThan:
                return criteriaBuilder.greaterThan(scalar, comparable)
            case Query.GreaterThanEquals:
                return criteriaBuilder.greaterThanOrEqualTo(scalar, comparable)
            case Query.LessThan:
                return criteriaBuilder.lessThan(scalar, comparable)
            case Query.LessThanEquals:
                return criteriaBuilder.lessThanOrEqualTo(scalar, comparable)
            default:
                throw unsupported(path, criterion)
        }
    }

    private Predicate in(Expression<?> document, JsonPropertyPath path, Collection<?> values) {
        List<Object> numbers = []
        List<Object> texts = []
        for (Object value : values) {
            Object compared = JsonPropertyPath.comparisonValue(value)
            if (compared instanceof Double) {
                numbers << compared
            } else if (compared != null) {
                texts << compared
            }
        }
        List<Predicate> predicates = []
        if (numbers) {
            predicates << number(document, path).in(numbers)
        }
        if (texts) {
            predicates << text(document, path).in(texts)
        }
        predicates.size() == 1 ? predicates[0] : criteriaBuilder.or(predicates as Predicate[])
    }

    private Predicate between(Expression<?> document, JsonPropertyPath path, Object from, Object to) {
        Object lower = JsonPropertyPath.comparisonValue(from)
        Object upper = JsonPropertyPath.comparisonValue(to)
        if (lower == null || upper == null) {
            throw new ConfigurationException("Null value for property [${path}] is not allowed in comparison criteria.")
        }
        if (lower instanceof Double && upper instanceof Double) {
            return criteriaBuilder.between((Expression<? extends Comparable>) number(document, path), (Comparable) lower, (Comparable) upper)
        }
        // a range with a bound that is not a number compares as text
        criteriaBuilder.between((Expression<? extends Comparable>) text(document, path), (Comparable) textOf(path, from),
                (Comparable) textOf(path, to))
    }

    private static String textOf(JsonPropertyPath path, Object value) {
        if (value == null) {
            throw new ConfigurationException("Null value for property [${path}] is not allowed in comparison criteria.")
        }
        value instanceof Enum ? ((Enum) value).name() : value.toString()
    }

    private static UnsupportedOperationException unsupported(JsonPropertyPath path, Query.Criterion criterion) {
        new UnsupportedOperationException(
                "Criterion [${criterion.getClass().simpleName}] is not supported on the value inside a JSON property [${path}]")
    }
}
