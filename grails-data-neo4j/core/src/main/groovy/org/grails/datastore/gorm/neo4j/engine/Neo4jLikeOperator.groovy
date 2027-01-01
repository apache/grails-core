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

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.mapping.query.Query

/**
 * Chooses the Cypher operator for the pattern of a {@code like} or {@code ilike} criterion and rewrites the parameter
 * that holds the pattern to the text that operator compares with.
 */
@PackageScope
@CompileStatic
class Neo4jLikeOperator {

    private static final char PATTERN_CHAR = '%'
    private static final String EQUALS = '='
    private static final String REGEX = '=~'
    private static final String CONTAINS = ' CONTAINS '
    private static final String STARTS_WITH = ' STARTS WITH '
    private static final String ENDS_WITH = ' ENDS WITH '

    /**
     * @param criterion the criterion whose value is the pattern
     * @param builder the query being built, which already holds the pattern as a parameter
     * @param paramNumber the number of that parameter
     * @param ignoreCase whether a pattern that becomes a regular expression is matched without regard to case
     * @return the operator to compare the property with the parameter
     */
    static String resolve(Query.PropertyCriterion criterion, CypherBuilder builder, int paramNumber, boolean ignoreCase) {
        String value = criterion.value?.toString()
        if (!value) {
            return EQUALS
        }
        int length = value.length()
        boolean left = value.charAt(0) == PATTERN_CHAR
        boolean right = value.charAt(length - 1) == PATTERN_CHAR
        if (left && right && length <= 2) {
            // only wildcards: every value starts with the empty string
            builder.replaceParamAt(paramNumber, '')
            return STARTS_WITH
        }
        if (left && right) {
            builder.replaceParamAt(paramNumber, value.substring(1, length - 1))
            return CONTAINS
        }
        if (right) {
            builder.replaceParamAt(paramNumber, value.substring(0, length - 1))
            return STARTS_WITH
        }
        if (left) {
            builder.replaceParamAt(paramNumber, value.substring(1, length))
            return ENDS_WITH
        }
        if (value.indexOf((int) PATTERN_CHAR) > -1) {
            String pattern = Query.patternToRegex(value)
            builder.replaceParamAt(paramNumber, ignoreCase ? "(?i)${pattern}".toString() : pattern)
            return REGEX
        }
        EQUALS
    }
}
