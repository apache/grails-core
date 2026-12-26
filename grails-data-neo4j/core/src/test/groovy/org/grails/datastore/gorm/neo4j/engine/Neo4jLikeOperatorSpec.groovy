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

import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.mapping.query.Query

class Neo4jLikeOperatorSpec extends Specification {

    @Unroll
    void "the pattern #pattern compares with #operator against #parameter (ignoring case: #ignoreCase)"() {
        given:
        CypherBuilder builder = new CypherBuilder(':Book')
        int paramNumber = builder.addParam(pattern)

        expect:
        Neo4jLikeOperator.resolve(new Query.Like('title', pattern), builder, paramNumber, ignoreCase) == operator
        builder.params[paramNumber as String] == parameter
        builder.params.size() == 1

        where:
        pattern | ignoreCase || operator        | parameter
        null    | false      || '='             | null
        ''      | false      || '='             | ''
        'abc'   | false      || '='             | 'abc'
        'a_c'   | false      || '='             | 'a_c'
        '%'     | false      || ' STARTS WITH ' | ''
        '%%'    | false      || ' STARTS WITH ' | ''
        '%b%'   | false      || ' CONTAINS '    | 'b'
        '%a%b%' | false      || ' CONTAINS '    | 'a%b'
        'ab%'   | false      || ' STARTS WITH ' | 'ab'
        '%bc'   | false      || ' ENDS WITH '   | 'bc'
        'a%c'   | false      || '=~'            | Query.patternToRegex('a%c')
        'a%c'   | true       || '=~'            | '(?i)' + Query.patternToRegex('a%c')
        '%b%'   | true       || ' CONTAINS '    | 'b'
        'abc'   | true       || '='             | 'abc'
    }

    void "the regular expression of a pattern matches what the wildcard stands for"() {
        given:
        CypherBuilder builder = new CypherBuilder(':Book')
        int paramNumber = builder.addParam('a%c')

        when:
        Neo4jLikeOperator.resolve(new Query.Like('title', 'a%c'), builder, paramNumber, ignoreCase)
        String regex = builder.params[paramNumber as String]

        then:
        'abbc' ==~ regex
        !('abbd' ==~ regex)
        ('ABBC' ==~ regex) == ignoreCase

        where:
        ignoreCase << [false, true]
    }

    void "the value of the criterion is read as text"() {
        given:
        CypherBuilder builder = new CypherBuilder(':Book')
        int paramNumber = builder.addParam(12)

        expect:
        Neo4jLikeOperator.resolve(new Query.Equals('pages', 12), builder, paramNumber, false) == '='
        builder.params[paramNumber as String] == 12
    }
}
