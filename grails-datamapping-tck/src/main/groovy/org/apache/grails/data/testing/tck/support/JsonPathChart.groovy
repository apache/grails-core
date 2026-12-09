/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.grails.data.testing.tck.support

import grails.gorm.DetachedCriteria
import org.apache.grails.data.testing.tck.domains.JsonPathChartItem
import org.apache.grails.data.testing.tck.domains.JsonPathChartSize

/**
 * The behaviour chart of criteria on a path into a property stored as JSON, which every datastore that stores a
 * property as JSON replays: the documents, each holding one kind of value at {@code attributes.v}, and for each
 * criterion the names of the documents it matches.
 *
 * <p>A criterion compares the scalar at the path, with a number as a number and with anything else as text, and a
 * path without a scalar (the JSON {@code null}, a missing member, an object, an array or no document) matches only
 * {@code isNull}. A row names the documents every datastore matches; where a datastore or a database answers
 * otherwise, the row lists what it matches under its name in {@code differences}.</p>
 *
 * <p>Each row gives its criterion three ways: as a criteria closure for {@code withCriteria} and
 * {@code DetachedCriteria}, and as a where query in the syntax the compiler transforms.</p>
 *
 * <p>The datastores answer differently where:</p>
 * <ul>
 * <li>{@code eq} and {@code ne} with {@code null} match nothing on Hibernate 5, as they do for an ordinary property
 * there, and are {@code isNull} and {@code isNotNull} elsewhere, as {@code == null} and {@code != null} of a where query
 * are on every datastore;</li>
 * <li>Hibernate 7 compares both bounds of a {@code between} as text when one of them is not a number, where the other
 * datastores compare each bound by its own type;</li>
 * <li>Hibernate 7 on H2 reads a text written as an object or an array, such as {@code '{x}'}, as no scalar, because
 * Hibernate's emulation of {@code json_query} on H2 gives a text without its quotes;</li>
 * <li>Hibernate 7 on PostgreSQL compares texts by the collation of the database, where Hibernate 5 compares them by
 * code point on every database, and H2, MySQL and the in-memory datastore compare them by code point.</li>
 * </ul>
 *
 * @since 10.0.0
 */
class JsonPathChart {

    static final String IN_MEMORY = 'in-memory'
    static final String HIBERNATE5_H2 = 'hibernate5-h2'
    static final String HIBERNATE7_H2 = 'hibernate7-h2'
    static final String HIBERNATE7_POSTGRESQL = 'hibernate7-postgresql'
    static final String HIBERNATE7_MYSQL = 'hibernate7-mysql'

    /**
     * The documents of the chart, each named after what it holds at {@code attributes.v}.
     */
    static final List<Map<String, Object>> DOCUMENTS = [
            [name: 'text', attributes: [v: 'red']],
            [name: 'capitalized text', attributes: [v: 'Red']],
            [name: 'numeric text', attributes: [v: '3']],
            [name: 'integer', attributes: [v: 3]],
            [name: 'integral decimal', attributes: [v: 3.0]],
            [name: 'decimal', attributes: [v: 3.5]],
            [name: 'boolean', attributes: [v: true]],
            [name: 'enum name', attributes: [v: 'LARGE']],
            [name: 'json null', attributes: [v: null]],
            [name: 'missing', attributes: [other: 1]],
            [name: 'object', attributes: [v: [x: 1]]],
            [name: 'array', attributes: [v: [1, 2]]],
            [name: 'no document', attributes: null],
            [name: 'object text', attributes: [v: '{x}']],
            [name: 'array text', attributes: [v: '[1]']],
            [name: 'spaced number', attributes: [v: ' 3 ']],
            [name: 'NaN text', attributes: [v: 'NaN']],
            [name: 'suffixed number', attributes: [v: '1d']],
    ].asImmutable()

    static final List<String> NO_SCALAR = ['array', 'json null', 'missing', 'no document', 'object'].asImmutable()
    static final List<String> SCALAR = (DOCUMENTS*.name - NO_SCALAR).sort().asImmutable()
    static final List<String> THREE = ['integer', 'integral decimal', 'numeric text', 'spaced number'].asImmutable()
    static final List<String> NUMBERS = (THREE + ['decimal']).sort().asImmutable()

    /**
     * The criteria of the chart and the documents each matches.
     */
    static final List<Map<String, Object>> ROWS = [
            row("eq 'red'", { eq 'attributes.v', 'red' }, { JsonPathChartItem.where { attributes.v == 'red' } },
                    ['text']),
            row("eq 'Red'", { eq 'attributes.v', 'Red' }, { JsonPathChartItem.where { attributes.v == 'Red' } },
                    ['capitalized text']),
            row("eq 'RED'", { eq 'attributes.v', 'RED' }, { JsonPathChartItem.where { attributes.v == 'RED' } },
                    []),
            row('eq 3', { eq 'attributes.v', 3 }, { JsonPathChartItem.where { attributes.v == 3 } },
                    THREE),
            row('eq 3L', { eq 'attributes.v', 3L }, { JsonPathChartItem.where { attributes.v == 3L } },
                    THREE),
            row('eq 3.0', { eq 'attributes.v', 3.0 }, { JsonPathChartItem.where { attributes.v == 3.0 } },
                    THREE),
            row('eq 3.0d', { eq 'attributes.v', 3.0d }, { JsonPathChartItem.where { attributes.v == 3.0d } },
                    THREE),
            row('eq 3.5', { eq 'attributes.v', 3.5 }, { JsonPathChartItem.where { attributes.v == 3.5 } },
                    ['decimal']),
            row('eq 3.5f', { eq 'attributes.v', 3.5f }, { JsonPathChartItem.where { attributes.v == 3.5f } },
                    ['decimal']),
            row("eq '3'", { eq 'attributes.v', '3' }, { JsonPathChartItem.where { attributes.v == '3' } },
                    ['integer', 'numeric text']),
            row("eq '3.0'", { eq 'attributes.v', '3.0' }, { JsonPathChartItem.where { attributes.v == '3.0' } },
                    ['integral decimal']),
            row("eq '3.5'", { eq 'attributes.v', '3.5' }, { JsonPathChartItem.where { attributes.v == '3.5' } },
                    ['decimal']),
            row('eq true', { eq 'attributes.v', true }, { JsonPathChartItem.where { attributes.v == true } },
                    ['boolean']),
            row("eq 'true'", { eq 'attributes.v', 'true' }, { JsonPathChartItem.where { attributes.v == 'true' } },
                    ['boolean']),
            row('eq false', { eq 'attributes.v', false }, { JsonPathChartItem.where { attributes.v == false } },
                    []),
            row('eq 0', { eq 'attributes.v', 0 }, { JsonPathChartItem.where { attributes.v == 0 } },
                    []),
            row('eq 1', { eq 'attributes.v', 1 }, { JsonPathChartItem.where { attributes.v == 1 } },
                    []),
            row('eq an enum', { eq 'attributes.v', JsonPathChartSize.LARGE }, { JsonPathChartItem.where { attributes.v == JsonPathChartSize.LARGE } },
                    ['enum name']),
            row("eq 'LARGE'", { eq 'attributes.v', 'LARGE' }, { JsonPathChartItem.where { attributes.v == 'LARGE' } },
                    ['enum name']),
            row("eq '{x}'", { eq 'attributes.v', '{x}' }, { JsonPathChartItem.where { attributes.v == '{x}' } },
                    ['object text'],
                    [(HIBERNATE7_H2): []]),
            row("eq '[1]'", { eq 'attributes.v', '[1]' }, { JsonPathChartItem.where { attributes.v == '[1]' } },
                    ['array text'],
                    [(HIBERNATE7_H2): []]),
            row("eq '{\"x\":1}'", { eq 'attributes.v', '{"x":1}' }, { JsonPathChartItem.where { attributes.v == '{"x":1}' } },
                    []),
            row("eq '[1,2]'", { eq 'attributes.v', '[1,2]' }, { JsonPathChartItem.where { attributes.v == '[1,2]' } },
                    []),
            row("eq ' 3 '", { eq 'attributes.v', ' 3 ' }, { JsonPathChartItem.where { attributes.v == ' 3 ' } },
                    ['spaced number']),
            row("eq 'NaN'", { eq 'attributes.v', 'NaN' }, { JsonPathChartItem.where { attributes.v == 'NaN' } },
                    ['NaN text']),
            row('eq null', { eq 'attributes.v', null }, null,
                    NO_SCALAR,
                    [(HIBERNATE5_H2): [],
                     (HIBERNATE7_H2): NO_SCALAR + ['array text', 'object text']]),
            row("ne 'red'", { ne 'attributes.v', 'red' }, { JsonPathChartItem.where { attributes.v != 'red' } },
                    SCALAR - ['text'],
                    [(HIBERNATE7_H2): (SCALAR - ['text']) - ['array text', 'object text']]),
            row('ne 3', { ne 'attributes.v', 3 }, { JsonPathChartItem.where { attributes.v != 3 } },
                    ['decimal']),
            row('ne null', { ne 'attributes.v', null }, null,
                    SCALAR,
                    [(HIBERNATE5_H2): [],
                     (HIBERNATE7_H2): SCALAR - ['array text', 'object text']]),
            row('gt 3', { gt 'attributes.v', 3 }, { JsonPathChartItem.where { attributes.v > 3 } },
                    ['decimal']),
            row('ge 3', { ge 'attributes.v', 3 }, { JsonPathChartItem.where { attributes.v >= 3 } },
                    NUMBERS),
            row('lt 3.5', { lt 'attributes.v', 3.5 }, { JsonPathChartItem.where { attributes.v < 3.5 } },
                    THREE),
            row('le 3', { le 'attributes.v', 3 }, { JsonPathChartItem.where { attributes.v <= 3 } },
                    THREE),
            row('le 3.5', { le 'attributes.v', 3.5 }, { JsonPathChartItem.where { attributes.v <= 3.5 } },
                    NUMBERS),
            row('gt -1', { gt 'attributes.v', -1 }, { JsonPathChartItem.where { attributes.v > -1 } },
                    NUMBERS),
            row('lt 1000', { lt 'attributes.v', 1000 }, { JsonPathChartItem.where { attributes.v < 1000 } },
                    NUMBERS),
            row("gt 'q'", { gt 'attributes.v', 'q' }, { JsonPathChartItem.where { attributes.v > 'q' } },
                    ['boolean', 'object text', 'text'],
                    [(HIBERNATE7_H2): ['boolean', 'object text', 'text'] - ['object text'],
                     (HIBERNATE7_POSTGRESQL): ['boolean', 'object text', 'text'] + ['capitalized text']]),
            row("gt 'm'", { gt 'attributes.v', 'm' }, { JsonPathChartItem.where { attributes.v > 'm' } },
                    ['boolean', 'object text', 'text'],
                    [(HIBERNATE7_H2): ['boolean', 'object text', 'text'] - ['object text'],
                     (HIBERNATE7_POSTGRESQL): ['boolean', 'object text', 'text'] + ['NaN text', 'capitalized text']]),
            row("lt 'S'", { lt 'attributes.v', 'S' }, { JsonPathChartItem.where { attributes.v < 'S' } },
                    ['NaN text', 'capitalized text', 'enum name', 'spaced number', 'suffixed number'] + NUMBERS,
                    [(HIBERNATE7_POSTGRESQL): (['NaN text', 'capitalized text', 'enum name', 'spaced number', 'suffixed number'] + NUMBERS) + ['array text', 'text']]),
            row("lt 'A'", { lt 'attributes.v', 'A' }, { JsonPathChartItem.where { attributes.v < 'A' } },
                    ['spaced number', 'suffixed number'] + NUMBERS,
                    [(HIBERNATE7_POSTGRESQL): (['spaced number', 'suffixed number'] + NUMBERS) + ['array text']]),
            row('between 3 and 3.5', { between 'attributes.v', 3, 3.5 }, { JsonPathChartItem.where { attributes.v in 3..3.5 } },
                    NUMBERS),
            row('between 1 and 3', { between 'attributes.v', 1, 3 }, { JsonPathChartItem.where { attributes.v in 1..3 } },
                    THREE),
            row('between 3 and 4', { between 'attributes.v', 3, 4 }, { JsonPathChartItem.where { attributes.v in 3..4 } },
                    NUMBERS),
            row('between 3.1 and 3.9', { between 'attributes.v', 3.1, 3.9 }, { JsonPathChartItem.where { attributes.v in 3.1..3.9 } },
                    ['decimal']),
            row("between 'r' and 'u'", { between 'attributes.v', 'r', 'u' }, { JsonPathChartItem.where { attributes.v in 'r'..'u' } },
                    ['boolean', 'text'],
                    [(HIBERNATE7_POSTGRESQL): ['boolean', 'text'] + ['capitalized text']]),
            row("between 'n' and 'z'", { between 'attributes.v', 'n', 'z' }, { JsonPathChartItem.where { attributes.v in 'n'..'z' } },
                    ['boolean', 'text'],
                    [(HIBERNATE7_POSTGRESQL): ['boolean', 'text'] + ['NaN text', 'capitalized text', 'object text']]),
            row("between 'a' and 's'", { between 'attributes.v', 'a', 's' }, { JsonPathChartItem.where { attributes.v in 'a'..'s' } },
                    ['text'],
                    [(HIBERNATE7_POSTGRESQL): ['text'] + ['NaN text', 'capitalized text', 'enum name']]),
            row("between 1 and 'z'", { between 'attributes.v', 1, 'z' }, { JsonPathChartItem.where { attributes.v in 1..'z' } },
                    NUMBERS,
                    [(HIBERNATE7_H2): ['NaN text', 'boolean', 'capitalized text', 'decimal', 'enum name', 'integer', 'integral decimal', 'numeric text', 'suffixed number', 'text'],
                     (HIBERNATE7_POSTGRESQL): NUMBERS + ['NaN text', 'boolean', 'capitalized text', 'enum name', 'object text', 'suffixed number', 'text'],
                     (HIBERNATE7_MYSQL): ['NaN text', 'array text', 'boolean', 'capitalized text', 'decimal', 'enum name', 'integer', 'integral decimal', 'numeric text', 'suffixed number', 'text']]),
            row("like 're%'", { like 'attributes.v', 're%' }, { JsonPathChartItem.where { attributes.v ==~ 're%' } },
                    ['text']),
            row("like 'R%'", { like 'attributes.v', 'R%' }, { JsonPathChartItem.where { attributes.v ==~ 'R%' } },
                    ['capitalized text']),
            row("like '3%'", { like 'attributes.v', '3%' }, { JsonPathChartItem.where { attributes.v ==~ '3%' } },
                    NUMBERS - ['spaced number']),
            row("like '3._'", { like 'attributes.v', '3._' }, { JsonPathChartItem.where { attributes.v ==~ '3._' } },
                    ['decimal', 'integral decimal']),
            row("like 'RE%'", { like 'attributes.v', 'RE%' }, { JsonPathChartItem.where { attributes.v ==~ 'RE%' } },
                    []),
            row("like '_'", { like 'attributes.v', '_' }, { JsonPathChartItem.where { attributes.v ==~ '_' } },
                    ['integer', 'numeric text']),
            row("like '%e%'", { like 'attributes.v', '%e%' }, { JsonPathChartItem.where { attributes.v ==~ '%e%' } },
                    ['boolean', 'capitalized text', 'text']),
            row("like '%'", { like 'attributes.v', '%' }, { JsonPathChartItem.where { attributes.v ==~ '%' } },
                    SCALAR,
                    [(HIBERNATE7_H2): SCALAR - ['array text', 'object text']]),
            row("ilike 'RE%'", { ilike 'attributes.v', 'RE%' }, { JsonPathChartItem.where { attributes.v =~ 'RE%' } },
                    ['capitalized text', 'text']),
            row("ilike '%rg%'", { ilike 'attributes.v', '%rg%' }, { JsonPathChartItem.where { attributes.v =~ '%rg%' } },
                    ['enum name']),
            row("in [3, 'red']", { inList 'attributes.v', [3, 'red'] }, { JsonPathChartItem.where { attributes.v in [3, 'red'] } },
                    THREE + ['text']),
            row("in ['Red', true]", { inList 'attributes.v', ['Red', true] }, { JsonPathChartItem.where { attributes.v in ['Red', true] } },
                    ['boolean', 'capitalized text']),
            row("in [3.5, 'true']", { inList 'attributes.v', [3.5, 'true'] }, { JsonPathChartItem.where { attributes.v in [3.5, 'true'] } },
                    ['boolean', 'decimal']),
            row("in ['red', null]", { inList 'attributes.v', ['red', null] }, { JsonPathChartItem.where { attributes.v in ['red', null] } },
                    ['text']),
            row('in an enum', { inList 'attributes.v', [JsonPathChartSize.LARGE] }, { JsonPathChartItem.where { attributes.v in [JsonPathChartSize.LARGE] } },
                    ['enum name']),
            row('in []', { inList 'attributes.v', [] }, { JsonPathChartItem.where { attributes.v in [] } },
                    []),
            row('isNull', { isNull 'attributes.v' }, { JsonPathChartItem.where { attributes.v == null } },
                    NO_SCALAR,
                    [(HIBERNATE7_H2): NO_SCALAR + ['array text', 'object text']]),
            row('isNotNull', { isNotNull 'attributes.v' }, { JsonPathChartItem.where { attributes.v != null } },
                    SCALAR,
                    [(HIBERNATE7_H2): SCALAR - ['array text', 'object text']]),
            row("not { eq 'red' }", { not { eq 'attributes.v', 'red' } }, { JsonPathChartItem.where { !(attributes.v == 'red') } },
                    SCALAR - ['text'],
                    [(HIBERNATE7_H2): (SCALAR - ['text']) - ['array text', 'object text']]),
            row('not { eq 3 }', { not { eq 'attributes.v', 3 } }, { JsonPathChartItem.where { !(attributes.v == 3) } },
                    ['decimal']),
            row('not { ne 3 }', { not { ne 'attributes.v', 3 } }, { JsonPathChartItem.where { !(attributes.v != 3) } },
                    THREE),
            row('not { gt 3 }', { not { gt 'attributes.v', 3 } }, { JsonPathChartItem.where { !(attributes.v > 3) } },
                    THREE),
            row('not { isNull }', { not { isNull 'attributes.v' } }, { JsonPathChartItem.where { !(attributes.v == null) } },
                    SCALAR,
                    [(HIBERNATE7_H2): SCALAR - ['array text', 'object text']]),
            row('not { isNotNull }', { not { isNotNull 'attributes.v' } }, { JsonPathChartItem.where { !(attributes.v != null) } },
                    NO_SCALAR,
                    [(HIBERNATE7_H2): NO_SCALAR + ['array text', 'object text']]),
            row("or { eq 'red'; eq 3.5 }", { or { eq 'attributes.v', 'red'; eq 'attributes.v', 3.5 } },
                    { JsonPathChartItem.where { attributes.v == 'red' || attributes.v == 3.5 } },
                    ['decimal', 'text']),
            row("or { eq 'red'; isNull }", { or { eq 'attributes.v', 'red'; isNull 'attributes.v' } },
                    { JsonPathChartItem.where { attributes.v == 'red' || attributes.v == null } },
                    NO_SCALAR + ['text'],
                    [(HIBERNATE7_H2): (NO_SCALAR + ['text']) + ['array text', 'object text']]),
            row('and { ge 3; lt 3.5 }', { and { ge 'attributes.v', 3; lt 'attributes.v', 3.5 } },
                    { JsonPathChartItem.where { attributes.v >= 3 && attributes.v < 3.5 } },
                    THREE),
            row("not { or { eq 3; eq 'red' } }", { not { or { eq 'attributes.v', 3; eq 'attributes.v', 'red' } } },
                    { JsonPathChartItem.where { !(attributes.v == 3 || attributes.v == 'red') } },
                    ['decimal']),
            row('or { and { ge 3; le 3 }; not { isNotNull } }', { or { and { ge 'attributes.v', 3; le 'attributes.v', 3 }; not { isNotNull 'attributes.v' } } },
                    { JsonPathChartItem.where { (attributes.v >= 3 && attributes.v <= 3) || !(attributes.v != null) } },
                    NO_SCALAR + THREE,
                    [(HIBERNATE7_H2): (NO_SCALAR + THREE) + ['array text', 'object text']]),
            row("and { isNotNull; not { like '%e%' } }", { and { isNotNull 'attributes.v'; not { like 'attributes.v', '%e%' } } },
                    { JsonPathChartItem.where { attributes.v != null && !(attributes.v ==~ '%e%') } },
                    SCALAR - ['boolean', 'capitalized text', 'text'],
                    [(HIBERNATE7_H2): (SCALAR - ['boolean', 'capitalized text', 'text']) - ['array text', 'object text']]),
            row("or { eq 'red'; eq name 'decimal' }", { or { eq 'attributes.v', 'red'; eq 'name', 'decimal' } },
                    { JsonPathChartItem.where { attributes.v == 'red' || name == 'decimal' } },
                    ['decimal', 'text']),
            row("ge 3 and ne name 'integral decimal'", { ge 'attributes.v', 3; ne 'name', 'integral decimal' },
                    { JsonPathChartItem.where { attributes.v >= 3 && name != 'integral decimal' } },
                    ['decimal', 'integer', 'numeric text', 'spaced number']),
    ].asImmutable()

    /**
     * @return the name of the datastore the tests of a module run on, from the system property its test suite sets,
     * with the database Hibernate runs on there, or {@code null} for a datastore that stores no property as JSON
     */
    static String datastore() {
        if (Boolean.getBoolean('hibernate5.gorm.suite')) {
            return HIBERNATE5_H2
        }
        if (Boolean.getBoolean('hibernate7.gorm.suite')) {
            return HIBERNATE7_H2
        }
        Boolean.getBoolean('simple.gorm.suite') ? IN_MEMORY : null
    }

    /**
     * Saves the documents of the chart.
     */
    static void save() {
        DOCUMENTS.each { Map<String, Object> document ->
            new JsonPathChartItem(document).save(flush: true, failOnError: true)
        }
    }

    /**
     * @param row a row of the chart
     * @param datastore the name of a datastore and a database, such as {@link #HIBERNATE7_POSTGRESQL}
     * @return the names of the documents the criterion of the row matches there
     */
    static List<String> expected(Map<String, Object> row, String datastore) {
        Map<String, List<String>> differences = (Map<String, List<String>>) row.differences
        ((differences?.containsKey(datastore) ? differences[datastore] : row.matches) as List<String>).sort(false)
    }

    /**
     * @return the names of the documents a criteria query of the row lists
     */
    static List<String> withCriteria(Map<String, Object> row) {
        names(JsonPathChartItem.withCriteria((Closure) row.criteria))
    }

    /**
     * @return the number of documents a criteria query of the row counts
     */
    static Number countWithCriteria(Map<String, Object> row) {
        (Number) JsonPathChartItem.createCriteria().count((Closure) row.criteria)
    }

    /**
     * @return the names of the documents a detached criteria of the row lists
     */
    static List<String> detached(Map<String, Object> row) {
        names(new DetachedCriteria(JsonPathChartItem).build((Closure) row.criteria).list())
    }

    /**
     * @return the number of documents a detached criteria of the row counts
     */
    static Number countDetached(Map<String, Object> row) {
        new DetachedCriteria(JsonPathChartItem).build((Closure) row.criteria).count()
    }

    /**
     * @return the names of the documents the where query of the row lists, or {@code null} when the row has none
     */
    static List<String> where(Map<String, Object> row) {
        Closure<DetachedCriteria> query = (Closure<DetachedCriteria>) row.where
        query == null ? null : names(query.call().list())
    }

    static List<String> names(List<?> results) {
        (results*.getAt('name') as List<String>).sort()
    }

    private static Map<String, Object> row(String criterion, Closure criteria, Closure where, List<String> matches,
                                           Map<String, List<String>> differences = [:]) {
        [criterion: criterion, criteria: criteria, where: where, matches: matches.unique(false).sort(false).asImmutable(),
         differences: differences.collectEntries { String datastore, List<String> names -> [(datastore): names.unique(false).sort(false)] }
                 .asImmutable()].asImmutable()
    }
}
