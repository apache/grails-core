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

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.connections.Neo4jConnectionSourceSettings
import org.grails.datastore.mapping.query.Query

class Neo4jPropertyHandlersSpec extends Specification {

    @Shared
    Neo4jMappingContext mappingContext = new Neo4jMappingContext(new Neo4jConnectionSourceSettings(),
            HandledBook, HandledAuthor, HandledLoan, HandledReader)

    private GraphPersistentEntity entity(Class type) {
        (GraphPersistentEntity) mappingContext.getPersistentEntity(type.name)
    }

    private CypherBuilder builderOf(Class type) {
        new CypherBuilder(entity(type).labelsAsString)
    }

    private String cypher(Class type, Query.Criterion criterion, CypherBuilder builder, String prefix = 'n') {
        Neo4jPropertyHandlers.handlers()[criterion.getClass()].handle(entity(type), criterion, builder, prefix)
    }

    @Unroll
    void "#name is [#expected] with parameters #parameters"() {
        given:
        CypherBuilder builder = builderOf(HandledBook)

        expect:
        cypher(HandledBook, criterion, builder) == expected
        builder.params == parameters
        builder.build() == 'MATCH (n:HandledBook) RETURN n as data\n'

        where:
        name                         | criterion                                      || expected                                    | parameters
        'equals'                     | new Query.Equals('title', 'a')                 || 'n.title=$1'                                | ['1': 'a']
        'equals null'                | new Query.Equals('title', null)                || 'n.title=$1'                                | ['1': null]
        'equals an enum'             | new Query.Equals('status', HandledStatus.OUT)  || 'n.status=$1'                               | ['1': 'OUT']
        'the identifier'             | new Query.IdEquals(7L)                         || 'ID(n)=$1'                                  | ['1': 7L]
        'like, text inside'          | new Query.Like('title', '%a%')                 || "(n.title CONTAINS \$1 AND n.title <> '')"   | ['1': 'a']
        'like, text at the end'      | new Query.Like('title', '%a')                  || "(n.title ENDS WITH \$1 AND n.title <> '')"  | ['1': 'a']
        'like, text at the start'    | new Query.Like('title', 'a%')                  || 'n.title STARTS WITH $1'                    | ['1': 'a']
        'like, wildcard in between'  | new Query.Like('title', 'a%b')                 || 'n.title=~$1'                               | ['1': Query.patternToRegex('a%b')]
        'like without wildcard'      | new Query.Like('title', 'a')                   || 'n.title=$1'                                | ['1': 'a']
        'ilike, text inside'         | new Query.ILike('title', '%a%')                || 'lower(n.title) CONTAINS lower($1)'         | ['1': 'a']
        'ilike, text at the end'     | new Query.ILike('title', '%a')                 || 'lower(n.title) ENDS WITH lower($1)'        | ['1': 'a']
        'ilike, text at the start'   | new Query.ILike('title', 'a%')                 || 'lower(n.title) STARTS WITH lower($1)'      | ['1': 'a']
        'ilike, wildcard in between' | new Query.ILike('title', 'a%b')                || 'n.title=~$1'                               | ['1': '(?i)' + Query.patternToRegex('a%b')]
        'ilike without wildcard'     | new Query.ILike('title', 'a')                  || 'lower(n.title)=lower($1)'                  | ['1': 'a']
        'rlike'                      | new Query.RLike('title', 'a.*')                || 'n.title=~$1'                               | ['1': 'a.*']
        'in'                         | new Query.In('title', ['a', 'b'])              || 'n.title IN $1'                             | ['1': ['a', 'b']]
        'in an empty list'           | new Query.In('title', [])                      || 'n.title IN $1'                             | ['1': []]
        'in enums'                   | new Query.In('status', [HandledStatus.OUT, HandledStatus.IN]) || 'n.status IN $1'              | ['1': ['OUT', 'IN']]
        'in a stored collection'     | new Query.In('tags', ['x'])                    || 'ANY(x IN n.tags WHERE x IN $1)'            | ['1': ['x']]
        'is null'                    | new Query.IsNull('title')                      || 'n.title IS NULL'                           | [:]
        'is not null'                | new Query.IsNotNull('title')                   || 'n.title IS NOT NULL'                       | [:]
        'is empty'                   | new Query.IsEmpty('tags')                      || 'length(n.tags) = 0'                        | [:]
        'is not empty'               | new Query.IsNotEmpty('tags')                   || 'length(n.tags) > 0'                        | [:]
        'between'                    | new Query.Between('pages', 1, 9)               || '$2<=n.pages and n.pages<=$3'               | ['1': 1, '2': 1, '3': 9]
    }

    void "the enums of an in list are compared by name"() {
        given:
        CypherBuilder builder = builderOf(HandledBook)

        when:
        cypher(HandledBook, new Query.In('status', [HandledStatus.OUT]), builder)

        then:
        builder.params['1'] == ['OUT']
        ((List) builder.params['1'])[0] instanceof String
    }

    void "a null among the values of an in list is kept as a null"() {
        given:
        CypherBuilder builder = builderOf(HandledBook)

        expect:
        cypher(HandledBook, new Query.In('title', ['a', null]), builder) == 'n.title IN $1'
        builder.params == ['1': ['a', null]]
    }

    void "the comparison uses the prefix it is given"() {
        given:
        CypherBuilder builder = builderOf(HandledBook)

        expect:
        cypher(HandledBook, criterion, builder, 'm_0') == expected

        where:
        criterion                         || expected
        new Query.Equals('title', 'a')    || 'm_0.title=$1'
        new Query.IdEquals(7L)            || 'ID(m_0)=$1'
        new Query.Like('title', 'a%')     || 'm_0.title STARTS WITH $1'
        new Query.In('title', ['a'])      || 'm_0.title IN $1'
        new Query.IsNull('title')         || 'm_0.title IS NULL'
        new Query.Between('pages', 1, 9)  || '$2<=m_0.pages and m_0.pages<=$3'
    }

    void "equals on an association matches the associated node and compares its identifier"() {
        given:
        CypherBuilder builder = builderOf(HandledBook)

        expect:
        cypher(HandledBook, new Query.Equals('author', 5L), builder) == 'ID(m_0)=$1'
        builder.params == ['1': 5L]
        builder.build() == 'MATCH (n:HandledBook), (n)-[:AUTHOR]->(m_0:HandledAuthor) RETURN n as data\n'
    }

    @Unroll
    void "on a relationship entity, equals on #property is [#expected]"() {
        given:
        CypherBuilder builder = builderOf(HandledLoan)

        expect:
        cypher(HandledLoan, new Query.Equals(property, value), builder, 'r') == expected
        builder.params == ['1': value]
        builder.build() == built

        where:
        property | value  || expected      | built
        'from'   | 5L     || 'ID(from)=$1' | 'MATCH (n:HandledLoan) RETURN n as data\n'
        'days'   | 3      || 'r.days=$1'   | 'MATCH (n:HandledLoan) RETURN n as data\n'
        'type'   | 'LENT' || 'TYPE(r)=$1'  | 'MATCH (n:HandledLoan)-[r]->(to:HandledReader) RETURN n as data\n'
    }

    void "on a relationship entity, in on a property of the relationship compares the property"() {
        given:
        CypherBuilder builder = builderOf(HandledLoan)

        expect:
        cypher(HandledLoan, new Query.In('days', [1, 2]), builder, 'r') == 'r.days IN $1'
        builder.params == ['1': [1, 2]]
    }

    void "on a relationship entity, in on its start node compares the identifiers of the given nodes"() {
        given:
        CypherBuilder builder = builderOf(HandledLoan)
        HandledBook first = new HandledBook(title: 'Dune')
        first.id = 11L
        HandledBook second = new HandledBook(title: 'Emma')
        second.id = 12L

        expect:
        cypher(HandledLoan, new Query.In('from', [first, second]), builder, 'r') == 'ID(from) IN $1'
        builder.params == ['1': [11L, 12L]]
    }

    void "there is a handler for each comparison of a property with a value"() {
        expect:
        Neo4jPropertyHandlers.handlers().keySet() == [Query.Equals, Query.IdEquals, Query.Like, Query.ILike, Query.RLike, Query.In,
                                                      Query.IsNull, Query.IsEmpty, Query.IsNotEmpty, Query.IsNotNull, Query.Between] as Set
    }
}
