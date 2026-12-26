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

class Neo4jJunctionHandlersSpec extends Specification {

    @Shared
    Neo4jMappingContext mappingContext = new Neo4jMappingContext(new Neo4jConnectionSourceSettings(),
            HandledBook, HandledAuthor, HandledLoan, HandledReader)

    @Shared
    GraphPersistentEntity book = (GraphPersistentEntity) mappingContext.getPersistentEntity(HandledBook.name)

    CypherBuilder builder = new CypherBuilder(':HandledBook')

    private static Query.Criterion titleIs(String title) {
        new Query.Equals('title', title)
    }

    private static Query.Junction of(Query.Junction junction, Query.Criterion... criteria) {
        criteria.each { junction.add(it) }
        junction
    }

    private String cypher(Query.Criterion criterion) {
        Neo4jJunctionHandlers.handlers()[criterion.getClass()].handle(book, criterion, builder, 'n')
    }

    @Unroll
    void "#junction.class.simpleName of #count criteria is [#expected]"() {
        expect:
        cypher(junction) == expected
        builder.params == parameters

        where:
        junction                                                                     || expected                                  | parameters
        new Query.Conjunction()                                                      || ''                                        | [:]
        of(new Query.Conjunction(), titleIs('a'))                                    || '( n.title=$1 )'                          | ['1': 'a']
        of(new Query.Conjunction(), titleIs('a'), new Query.IsNull('pages'))         || '( n.title=$1 AND n.pages IS NULL )'      | ['1': 'a']
        new Query.Disjunction()                                                      || ''                                        | [:]
        of(new Query.Disjunction(), titleIs('a'))                                    || '( n.title=$1 )'                          | ['1': 'a']
        of(new Query.Disjunction(), titleIs('a'), titleIs('b'))                      || '( n.title=$1 OR n.title=$2 )'            | ['1': 'a', '2': 'b']
        new Query.Negation()                                                         || 'NOT ()'                                  | [:]
        of(new Query.Negation(), titleIs('a'))                                       || 'NOT (( n.title=$1 ))'                    | ['1': 'a']
        of(new Query.Negation(), titleIs('a'), new Query.IsNull('pages'))            || 'NOT (( n.title=$1 OR n.pages IS NULL ))' | ['1': 'a']
        count = junction.criteria.size()
    }

    void "a junction inside a junction keeps its own brackets"() {
        given:
        Query.Junction inner = of(new Query.Disjunction(), titleIs('a'), titleIs('b'))

        expect:
        cypher(of(new Query.Conjunction(), inner, new Query.IsNotNull('pages'))) == '( ( n.title=$1 OR n.title=$2 ) AND n.pages IS NOT NULL )'
        builder.params == ['1': 'a', '2': 'b']
    }

    void "the criteria of a junction use the prefix the junction was given"() {
        expect:
        Neo4jJunctionHandlers.handlers()[Query.Conjunction].handle(book, of(new Query.Conjunction(), titleIs('a')), builder, 'm_0').toString() == '( m_0.title=$1 )'
    }

    void "there is a handler for the conjunction, the disjunction and the negation"() {
        expect:
        Neo4jJunctionHandlers.handlers().keySet() == [Query.Conjunction, Query.Disjunction, Query.Negation] as Set
    }
}
