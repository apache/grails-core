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
package org.apache.grails.data.hibernate5.core.json

import groovy.transform.CompileStatic

import org.hibernate.Criteria
import org.hibernate.QueryException
import org.hibernate.criterion.CriteriaQuery
import org.hibernate.criterion.Criterion
import org.hibernate.criterion.DetachedCriteria
import org.hibernate.dialect.Dialect
import org.hibernate.dialect.H2Dialect
import org.hibernate.dialect.MySQLDialect
import org.hibernate.dialect.Oracle8iDialect
import org.hibernate.dialect.PostgreSQL81Dialect
import org.hibernate.dialect.SQLServerDialect
import org.hibernate.engine.spi.TypedValue
import org.hibernate.type.CustomType
import org.hibernate.type.StandardBasicTypes
import org.hibernate.type.Type

import org.apache.grails.datastore.core.json.JsonPropertyPath
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.api.QueryableCriteria

/**
 * A criterion on the scalar at a {@link JsonPropertyPath path} into a property stored as JSON, as in
 * {@code eq('attributes.color', 'red')}. Hibernate 5 has no JSON functions, so the SQL that reads the scalar
 * is written for each database: PostgreSQL, MySQL, MariaDB, H2, Oracle and SQL Server. On any other database
 * the query fails with a {@link QueryException}.
 *
 * <p>The scalar is read as text. A member that is missing, the JSON {@code null}, an object or an array is no
 * scalar and reads as SQL {@code NULL}, so it matches only {@code isNull}. A criterion with a number compares
 * the scalar as a number, and only a scalar that is a number, or a text that holds one, can match it; any other
 * value is compared as text ({@link JsonPropertyPath#comparisonValue(Object)}).</p>
 *
 * <p>The values of the criterion are always bound as parameters. So are the members of the path on PostgreSQL,
 * and the path itself on MySQL, MariaDB and SQL Server. H2 and Oracle only read a path written in the SQL: H2 as
 * quoted identifiers and Oracle as a text literal, each quoted from the validated members of the path.</p>
 *
 * @since 10.0.0
 */
@CompileStatic
class JsonPathCriterion implements Criterion {

    /**
     * What a criterion does with the scalar at its path.
     */
    static enum Operator {
        EQ('='), NE('<>'), GT('>'), GE('>='), LT('<'), LE('<='), BETWEEN(null), IN(null), LIKE(null), ILIKE(null),
        IS_NULL(null), IS_NOT_NULL(null)

        final String sql

        Operator(String sql) {
            this.sql = sql
        }
    }

    /**
     * A text that holds a number: digits with an optional sign, fraction and exponent, between spaces.
     */
    private static final String NUMBER_PATTERN = '^ *[-+]?([0-9]+[.]?[0-9]*|[.][0-9]+)([eE][-+]?[0-9]+)? *$'

    private static final String JSON_PATH_DIALECTS = 'PostgreSQL, MySQL, MariaDB, H2, Oracle and SQL Server'

    /**
     * The criteria of a query that compare the scalar at a path, by their exact class: a subclass, such as
     * {@link Query.RLike} of {@link Query.Like}, is another comparison.
     */
    private static final Map<Class<?>, Operator> OPERATORS = [
            (Query.Equals): Operator.EQ,
            (Query.NotEquals): Operator.NE,
            (Query.GreaterThan): Operator.GT,
            (Query.GreaterThanEquals): Operator.GE,
            (Query.LessThan): Operator.LT,
            (Query.LessThanEquals): Operator.LE,
            (Query.Between): Operator.BETWEEN,
            (Query.In): Operator.IN,
            (Query.Like): Operator.LIKE,
            (Query.ILike): Operator.ILIKE,
            (Query.IsNull): Operator.IS_NULL,
            (Query.IsNotNull): Operator.IS_NOT_NULL,
    ].asImmutable() as Map<Class<?>, Operator>

    private final String propertyName
    private final String name
    private final List<Object> segments
    private final String jsonPath
    private final Operator operator
    private final List<Object> values

    /**
     * @param propertyName the property stored as JSON as Hibernate names it in the query, with the alias and
     * the associations in front of it that an ordinary property in its place would have
     * @param name the name the criterion gave, for the messages of errors
     * @param path the path into the property
     * @param operator what the criterion does
     * @param values the values of the criterion
     */
    JsonPathCriterion(String propertyName, String name, JsonPropertyPath path, Operator operator, List<Object> values) {
        this.propertyName = propertyName
        this.name = name
        this.segments = new ArrayList<Object>(path.segments)
        this.jsonPath = path.jsonPath
        this.operator = operator
        this.values = values == null ? Collections.emptyList() : new ArrayList<Object>(values)
    }

    /**
     * The criterion on a JSON path for a criterion of a query, when its property name leads into a property
     * stored as JSON.
     *
     * @param entity the entity the property name starts from
     * @param criterion the criterion of a query
     * @param alias the alias that qualifies the property names of the entity in the query, or {@code null}
     * @return the criterion, or {@code null} when the criterion names no path into a property stored as JSON
     * @throws IllegalArgumentException when it does, but compares the value there in a way that has no meaning
     * for a scalar of a JSON document, such as with a subquery or the size of a collection
     */
    static JsonPathCriterion from(PersistentEntity entity, Query.Criterion criterion, String alias) {
        if (entity == null || !(criterion instanceof Query.PropertyNameCriterion)) {
            return null
        }
        String name = ((Query.PropertyNameCriterion) criterion).property
        JsonPropertyPath path = JsonPropertyPath.resolve(entity, name)
        if (path == null) {
            return null
        }
        StringBuilder propertyName = new StringBuilder()
        if (alias) {
            propertyName.append(alias).append('.')
        }
        if (path.associationPath) {
            propertyName.append(path.associationPath).append('.')
        }
        propertyName.append(path.property.name)
        Operator operator = operatorOf(criterion, name)
        List<Object> values = valuesOf(criterion, name)
        new JsonPathCriterion(propertyName.toString(), name, path, operator, values)
    }

    private static Operator operatorOf(Query.Criterion criterion, String name) {
        Operator operator = OPERATORS.get(criterion.getClass())
        if (operator == null) {
            throw new IllegalArgumentException("A criterion [${criterion.getClass().simpleName}] is not supported " +
                    "on the path [${name}] into a property stored as JSON")
        }
        operator
    }

    private static List<Object> valuesOf(Query.Criterion criterion, String name) {
        List<Object> values
        if (criterion instanceof Query.Between) {
            values = [((Query.Between) criterion).from, ((Query.Between) criterion).to]
        } else if (criterion instanceof Query.In) {
            Query.In in = (Query.In) criterion
            if (in.subquery != null) {
                throw new IllegalArgumentException("A subquery cannot be compared with the path [${name}] into a property stored as JSON")
            }
            values = in.values == null ? [] : new ArrayList<Object>(in.values)
        } else if (criterion instanceof Query.PropertyCriterion) {
            values = [((Query.PropertyCriterion) criterion).value]
        } else {
            values = []
        }
        for (Object value : values) {
            if (value instanceof QueryableCriteria || value instanceof DetachedCriteria || value instanceof Closure) {
                throw new IllegalArgumentException("A subquery cannot be compared with the path [${name}] into a property stored as JSON")
            }
        }
        values
    }

    @Override
    String toSqlString(Criteria criteria, CriteriaQuery criteriaQuery) throws QueryException {
        render(criteria, criteriaQuery).sql.toString()
    }

    @Override
    TypedValue[] getTypedValues(Criteria criteria, CriteriaQuery criteriaQuery) throws QueryException {
        render(criteria, criteriaQuery).values as TypedValue[]
    }

    @Override
    String toString() {
        "${name} ${operator} ${values}"
    }

    private Rendering render(Criteria criteria, CriteriaQuery criteriaQuery) {
        String[] columns = criteriaQuery.getColumnsUsingProjection(criteria, propertyName)
        Type type = criteriaQuery.getTypeUsingProjection(criteria, propertyName)
        if (columns.length != 1 || !(type instanceof CustomType) || !(((CustomType) type).userType instanceof JsonUserType)) {
            throw new QueryException("[${name}] does not lead into a property stored as JSON")
        }
        JsonUserType userType = (JsonUserType) ((CustomType) type).userType
        Dialect dialect = criteriaQuery.factory.jdbcServices.dialect
        Rendering rendering = new Rendering(familyOf(dialect), columns[0], userType.columnType, segments, jsonPath)
        switch (operator) {
            case Operator.IS_NULL:
                rendering.appendText().append(' is null')
                break
            case Operator.IS_NOT_NULL:
                rendering.appendText().append(' is not null')
                break
            case Operator.LIKE:
                rendering.appendText().append(' like ').appendValue(textOf(values[0]))
                break
            case Operator.ILIKE:
                rendering.append('lower(').appendText().append(') like ').appendValue(textOf(values[0])?.toLowerCase(Locale.ROOT))
                break
            case Operator.BETWEEN:
                rendering.append('(').appendScalar(values[0]).append(' >= ').appendValue(values[0])
                rendering.append(' and ').appendScalar(values[1]).append(' <= ').appendValue(values[1]).append(')')
                break
            case Operator.IN:
                appendIn(rendering)
                break
            default:
                rendering.appendScalar(values[0]).append(' ').append(operator.sql).append(' ').appendValue(values[0])
        }
        rendering
    }

    private void appendIn(Rendering rendering) {
        List<Object> numbers = values.findAll { it instanceof Number }
        List<Object> texts = values.findAll { it != null && !(it instanceof Number) }
        if (numbers.isEmpty() && texts.isEmpty()) {
            rendering.append('1=0')
            return
        }
        rendering.append('(')
        [numbers, texts].findAll { !it.isEmpty() }.eachWithIndex { List<Object> group, int index ->
            if (index > 0) {
                rendering.append(' or ')
            }
            rendering.appendScalar(group[0]).append(' in (')
            group.eachWithIndex { Object value, int position ->
                if (position > 0) {
                    rendering.append(', ')
                }
                rendering.appendValue(value)
            }
            rendering.append(')')
        }
        rendering.append(')')
    }

    private static String textOf(Object value) {
        value == null ? null : value.toString()
    }

    private Family familyOf(Dialect dialect) {
        if (dialect instanceof PostgreSQL81Dialect) {
            return Family.POSTGRESQL
        }
        if (dialect instanceof MySQLDialect) {
            return Family.MYSQL
        }
        if (dialect instanceof H2Dialect) {
            return Family.H2
        }
        if (dialect instanceof Oracle8iDialect) {
            return Family.ORACLE
        }
        if (dialect instanceof SQLServerDialect) {
            return Family.SQLSERVER
        }
        throw new QueryException("A criterion on the path [${name}] into a property stored as JSON is not supported " +
                "with the dialect [${dialect.getClass().name}]; it is supported on ${JSON_PATH_DIALECTS}")
    }

    private static enum Family {
        POSTGRESQL, MYSQL, H2, ORACLE, SQLSERVER
    }

    /**
     * The SQL of the criterion and the values bound to its parameters, in their order.
     */
    private static class Rendering {

        final StringBuilder sql = new StringBuilder()
        final List<TypedValue> values = []
        private final Family family
        private final String column
        private final String columnType
        private final List<Object> segments
        private final String jsonPath

        Rendering(Family family, String column, String columnType, List<Object> segments, String jsonPath) {
            this.family = family
            this.column = column
            this.columnType = columnType
            this.segments = segments
            this.jsonPath = jsonPath
        }

        Rendering append(String text) {
            sql.append(text)
            this
        }

        /**
         * Appends a parameter for a value of the criterion: a number as a double and anything else as text.
         */
        Rendering appendValue(Object value) {
            Object comparison = JsonPropertyPath.comparisonValue(value)
            sql.append('?')
            values << (comparison instanceof Double
                    ? new TypedValue(StandardBasicTypes.DOUBLE, comparison)
                    : new TypedValue(StandardBasicTypes.STRING, comparison))
            this
        }

        /**
         * Appends the scalar in the form it is compared in with a value: as a number with a number, and as
         * text with anything else.
         */
        Rendering appendScalar(Object value) {
            value instanceof Number ? appendNumber() : appendText()
        }

        /**
         * Appends the scalar at the path as text, or {@code NULL} where there is none.
         */
        Rendering appendText() {
            switch (family) {
                case Family.POSTGRESQL:
                    sql.append("case when jsonb_typeof(jsonb_extract_path(cast(${column} as jsonb)")
                    appendMemberParameters()
                    sql.append(")) in ('string', 'number', 'boolean') then jsonb_extract_path_text(cast(${column} as jsonb)")
                    appendMemberParameters()
                    // compared by code point, as the other databases compare it, and not by the collation of the database
                    sql.append(') end collate "C"')
                    break
                case Family.MYSQL:
                    sql.append("case when json_type(json_extract(${column}, ")
                    appendPathParameter()
                    sql.append(")) in ('STRING', 'INTEGER', 'UNSIGNED INTEGER', 'DOUBLE', 'DECIMAL', 'BOOLEAN') then json_unquote(json_extract(${column}, ")
                    appendPathParameter()
                    sql.append(')) end')
                    break
                case Family.H2:
                    String member = h2Member()
                    sql.append("case when ${member} is json scalar and ${member} <> JSON 'null' then ")
                    sql.append("stringdecode(regexp_replace(cast(${member} as varchar), '^\"(.*)\"\$', '\$1')) end")
                    break
                case Family.ORACLE:
                    sql.append("json_value(${column}, '${jsonPath.replace("'", "''")}' returning varchar2(4000) null on error)")
                    break
                case Family.SQLSERVER:
                    sql.append("json_value(${column}, ")
                    appendPathParameter()
                    sql.append(')')
                    break
            }
            this
        }

        /**
         * Appends the scalar at the path as a double, or {@code NULL} where there is none or it is no number.
         */
        Rendering appendNumber() {
            switch (family) {
                case Family.POSTGRESQL:
                    sql.append('case when ')
                    appendText()
                    sql.append(" ~ '${NUMBER_PATTERN}' then cast(")
                    appendText()
                    sql.append(' as double precision) end')
                    break
                case Family.MYSQL:
                    sql.append('case when ')
                    appendText()
                    sql.append(" regexp '${NUMBER_PATTERN}' then cast(")
                    appendText()
                    sql.append(' as double) end')
                    break
                case Family.H2:
                    sql.append('case when regexp_like(')
                    appendText()
                    sql.append(", '${NUMBER_PATTERN}') then cast(")
                    appendText()
                    sql.append(' as double precision) end')
                    break
                case Family.ORACLE:
                    sql.append('case when regexp_like(')
                    appendText()
                    sql.append(", '${NUMBER_PATTERN}') then cast(trim(")
                    appendText()
                    sql.append(') as binary_double) end')
                    break
                case Family.SQLSERVER:
                    sql.append('try_cast(')
                    appendText()
                    sql.append(' as float)')
                    break
            }
            this
        }

        private void appendMemberParameters() {
            for (Object segment : segments) {
                sql.append(', ?')
                values << new TypedValue(StandardBasicTypes.STRING, segment.toString())
            }
        }

        private void appendPathParameter() {
            sql.append('?')
            values << new TypedValue(StandardBasicTypes.STRING, jsonPath)
        }

        /**
         * The value at the path in H2, which reads a member of a JSON value as a field named by a quoted identifier
         * and an element of an array by its index from one. A column of another type than JSON is read as JSON text.
         */
        private String h2Member() {
            boolean jsonColumn = columnType != null && columnType.trim().toLowerCase(Locale.ENGLISH).startsWith('json')
            StringBuilder member = new StringBuilder('(').append(column).append(jsonColumn ? ')' : ' format json)')
            for (Object segment : segments) {
                if (segment instanceof Integer) {
                    member.append('[').append(((Integer) segment) + 1).append(']')
                } else {
                    member.append('."').append(segment.toString().replace('"', '""')).append('"')
                }
            }
            member.toString()
        }
    }
}
