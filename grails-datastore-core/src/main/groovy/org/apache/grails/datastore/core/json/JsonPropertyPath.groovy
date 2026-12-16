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
package org.apache.grails.datastore.core.json

import java.util.regex.Pattern

import groovy.transform.CompileStatic

import org.grails.datastore.mapping.config.Property
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association

/**
 * The name a criterion gives a value inside a property stored as JSON: the property, then the members
 * that lead to the value, separated by dots, as in {@code attributes.dimensions.width}. An element of an
 * array is named by its index in brackets, as in {@code tags[0]} or {@code lines[1].code}. The property
 * may be reached through associations, as in {@code author.profile.city}.
 *
 * <p>A criterion compares the scalar at the path: a text, a number or a boolean. A path that leads to
 * nothing, to the JSON {@code null}, to an object or to an array has no scalar, so it only matches
 * {@code isNull}. Every datastore compares the scalar the same way, by the type of the value of the
 * criterion ({@link #comparisonValue(Object)}): with a number as a number, and with anything else as text.</p>
 *
 * @since 10.0.0
 */
@CompileStatic
final class JsonPropertyPath {

    /**
     * A text that holds a number: digits with an optional sign, fraction and exponent, between spaces, which the SQL
     * of a database can cast to a number. The other texts Java reads as a {@code double}, such as {@code NaN},
     * {@code Infinity} or {@code 1d}, hold no number.
     */
    private static final Pattern NUMBER_TEXT = ~/ *[-+]?([0-9]+[.]?[0-9]*|[.][0-9]+)([eE][-+]?[0-9]+)? */

    /**
     * The associations that lead to the entity of the property, separated by dots, or an empty text
     * when the queried entity declares the property itself.
     */
    final String associationPath

    /**
     * The property stored as JSON.
     */
    final PersistentProperty property

    /**
     * The steps from the document to the value: a {@code String} for a member of an object and an
     * {@code Integer} for an element of an array.
     */
    final List<Object> segments

    private JsonPropertyPath(String associationPath, PersistentProperty property, List<Object> segments) {
        this.associationPath = associationPath
        this.property = property
        this.segments = segments.asImmutable()
    }

    /**
     * @param entity the entity a query is for
     * @param path the name a criterion gives
     * @return the path into a property stored as JSON, or {@code null} when the name does not lead into one:
     * it names an ordinary property, the JSON property as a whole, or nothing the entity has
     */
    static JsonPropertyPath resolve(PersistentEntity entity, String path) {
        if (entity == null || path == null || (path.indexOf('.') < 0 && path.indexOf('[') < 0)) {
            return null
        }
        List<String> tokens = Arrays.asList(path.split('\\.', -1))
        PersistentEntity current = entity
        List<String> associations = []
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens[i]
            int bracket = token.indexOf('[')
            String name = bracket < 0 ? token : token.substring(0, bracket)
            PersistentProperty candidate = current.getPropertyByName(name)
            if (candidate == null) {
                return null
            }
            if (isJson(candidate)) {
                List<Object> segments = []
                if (bracket >= 0 && !addIndexes(token.substring(bracket), segments)) {
                    return null
                }
                for (String rest : tokens.subList(i + 1, tokens.size())) {
                    if (!addSegments(rest, segments)) {
                        return null
                    }
                }
                return segments.isEmpty() ? null : new JsonPropertyPath(associations.join('.'), candidate, segments)
            }
            if (bracket >= 0 || !(candidate instanceof Association) || ((Association) candidate).associatedEntity == null) {
                return null
            }
            associations << name
            current = ((Association) candidate).associatedEntity
        }
        null
    }

    private static boolean isJson(PersistentProperty property) {
        Property mappedForm = property.mapping?.mappedForm
        mappedForm != null && mappedForm.json
    }

    private static boolean addSegments(String token, List<Object> segments) {
        int bracket = token.indexOf('[')
        String member = bracket < 0 ? token : token.substring(0, bracket)
        if (member.isEmpty()) {
            return false
        }
        segments << member
        bracket < 0 || addIndexes(token.substring(bracket), segments)
    }

    private static boolean addIndexes(String brackets, List<Object> segments) {
        String remaining = brackets
        while (!remaining.isEmpty()) {
            int close = remaining.indexOf(']')
            if (!remaining.startsWith('[') || close < 2 || !remaining.substring(1, close).isInteger()) {
                return false
            }
            int index = remaining.substring(1, close).toInteger()
            if (index < 0) {
                return false
            }
            segments << index
            remaining = remaining.substring(close + 1)
        }
        true
    }

    /**
     * @return the path in the JSON path language of SQL, as in {@code $.dimensions.width} or
     * {@code $.lines[1]."unit price"}; a member that is not a plain name is quoted
     */
    String getJsonPath() {
        StringBuilder path = new StringBuilder('$')
        for (Object segment : segments) {
            if (segment instanceof Integer) {
                path.append('[').append(segment).append(']')
            } else {
                String member = (String) segment
                if (member ==~ /[A-Za-z_][A-Za-z0-9_]*/) {
                    path.append('.').append(member)
                } else {
                    path.append('."').append(member.replace('\\', '\\\\').replace('"', '\\"')).append('"')
                }
            }
        }
        path.toString()
    }

    /**
     * Reads the scalar at this path from a document held as maps, lists and scalars, as
     * {@link JsonValueCodec#tree(Object, java.lang.reflect.Type)} gives it.
     *
     * @param document the document, which may be {@code null}
     * @return the text, number or boolean at the path, or {@code null} when there is none
     */
    Object readScalar(Object document) {
        Object current = document
        for (Object segment : segments) {
            if (segment instanceof Integer) {
                int index = (Integer) segment
                current = current instanceof List && index < ((List) current).size() ? ((List) current).get(index) : null
            } else {
                current = current instanceof Map ? ((Map) current).get(segment) : null
            }
            if (current == null) {
                return null
            }
        }
        current instanceof CharSequence || current instanceof Number || current instanceof Boolean ? current : null
    }

    /**
     * The value a criterion is compared with: a number as a {@code Double}, so that {@code 3} equals the
     * JSON number {@code 3.0}, and anything else as text: a boolean as {@code true} or {@code false}, an
     * enum as its name, and any other object as its {@code toString()}.
     *
     * @param value the value of the criterion, which may be {@code null}
     * @return a {@code Double}, a {@code String} or {@code null}
     */
    static Object comparisonValue(Object value) {
        if (value == null) {
            return null
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue()
        }
        value instanceof Enum ? ((Enum) value).name() : value.toString()
    }

    /**
     * The scalar of a document in the form it is compared in with a criterion value of
     * {@link #comparisonValue(Object)}.
     *
     * @param scalar the scalar read from the document, which may be {@code null}
     * @param numeric whether the criterion value is a number
     * @return a {@code Double} for a numeric comparison, or {@code null} when the scalar is not a number
     * and is not a text that holds one; otherwise the scalar as text
     */
    static Object comparableScalar(Object scalar, boolean numeric) {
        if (scalar == null) {
            return null
        }
        if (!numeric) {
            return scalar.toString()
        }
        if (scalar instanceof Number) {
            return ((Number) scalar).doubleValue()
        }
        String text = scalar.toString()
        text ==~ NUMBER_TEXT ? text.trim().toDouble() : null
    }

    @Override
    String toString() {
        (associationPath ? "${associationPath}." : '') + property.name + ' ' + jsonPath
    }
}
