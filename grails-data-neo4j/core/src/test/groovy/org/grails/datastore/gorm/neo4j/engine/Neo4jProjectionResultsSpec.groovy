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

import org.neo4j.driver.Driver
import org.neo4j.driver.Record
import org.neo4j.driver.Result
import org.neo4j.driver.Value
import org.neo4j.driver.types.Node
import org.neo4j.driver.types.Type
import org.neo4j.driver.types.TypeSystem
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.Neo4jSession
import org.grails.datastore.gorm.neo4j.connections.Neo4jConnectionSourceSettings
import org.grails.datastore.mapping.model.PersistentEntity

class Neo4jProjectionResultsSpec extends Specification {

    @Shared
    Neo4jMappingContext mappingContext = new Neo4jMappingContext(new Neo4jConnectionSourceSettings(), ProjectedBook, ProjectedAuthor)

    PersistentEntity book = mappingContext.getPersistentEntity(ProjectedBook.name)
    Type nodeType = Mock()
    Type otherType = Mock()
    Neo4jEntityPersister persister = Mock()
    Neo4jSession session = Mock() {
        getBoltDriver() >> Mock(Driver) {
            defaultTypeSystem() >> Mock(TypeSystem) {
                NODE() >> nodeType
            }
        }
    }

    private Value scalar(Object object) {
        Mock(Value) {
            type() >> otherType
            asObject() >> object
        }
    }

    private Result rows(List<String> columns, List<List<Value>> rows) {
        Iterator<List<Value>> iterator = rows.iterator()
        Mock(Result) {
            keys() >> columns
            hasNext() >> { iterator.hasNext() }
            next() >> {
                List<Value> row = iterator.next()
                Mock(Record) {
                    get(_ as String) >> { String column -> row[columns.indexOf(column)] }
                }
            }
        }
    }

    void "a query that returns no row reads as an empty list"() {
        expect:
        new Neo4jProjectionResults(book, session).read(rows(['n.title'], []), 1) == []
    }

    void "a single projection reads as the list of its values"() {
        expect:
        new Neo4jProjectionResults(book, session).read(rows(['n.title'], [[scalar('Dune')], [scalar('Emma')]]), 1) == ['Dune', 'Emma']
    }

    void "several projections read as one list per row"() {
        given:
        Result result = rows(['n.title', 'n.pages'], [[scalar('Dune'), scalar(412)], [scalar('Emma'), scalar(474)]])

        expect:
        new Neo4jProjectionResults(book, session).read(result, 2) == [['Dune', 412], ['Emma', 474]]
    }

    void "several projections that return a single row read as the values of that row"() {
        expect:
        new Neo4jProjectionResults(book, session).read(rows(['n.title', 'n.pages'], [[scalar('Dune'), scalar(412)]]), 2) == ['Dune', 412]
    }

    void "a single projection whose values are lists reads as one list of all their elements"() {
        expect:
        new Neo4jProjectionResults(book, session).read(rows(['n.tags'], [[scalar(['a', 'b'])], [scalar(['c'])]]), 1) == ['a', 'b', 'c']
    }

    void "a projected to-one association next to a value reads as the entity and the value, row by row"() {
        given:
        Node first = Mock()
        Node second = Mock()
        ProjectedAuthor herbert = new ProjectedAuthor(name: 'Herbert')
        ProjectedAuthor austen = new ProjectedAuthor(name: 'Austen')
        Result result = rows(['author_0', 'n.title'], [
                [Mock(Value) { type() >> nodeType; asNode() >> first }, scalar('Dune')],
                [Mock(Value) { type() >> nodeType; asNode() >> second }, scalar('Emma')]])
        session.getEntityPersister(ProjectedAuthor) >> persister
        persister.unmarshallOrFromCache(_, [(CypherBuilder.NODE_DATA): first]) >> herbert
        persister.unmarshallOrFromCache(_, [(CypherBuilder.NODE_DATA): second]) >> austen

        expect:
        new Neo4jProjectionResults(book, session).read(result, 2) == [[herbert, 'Dune'], [austen, 'Emma']]
    }

    void "a projected to-one association reads as the entity of its node"() {
        given:
        Node node = Mock()
        ProjectedAuthor author = new ProjectedAuthor(name: 'Herbert')
        Value value = Mock(Value) {
            type() >> nodeType
            asNode() >> node
        }

        when:
        List read = new Neo4jProjectionResults(book, session).read(rows(['author_0'], [[value]]), 1)

        then:
        1 * session.getEntityPersister(ProjectedAuthor) >> persister
        1 * persister.unmarshallOrFromCache(mappingContext.getPersistentEntity(ProjectedAuthor.name), [(CypherBuilder.NODE_DATA): node]) >> author
        read == [author]
    }

    void "a node in a column that is not a to-one association reads as the driver returns it"() {
        given:
        Value value = Mock(Value) {
            type() >> nodeType
            asObject() >> 'the node'
        }

        when:
        List read = new Neo4jProjectionResults(book, session).read(rows(['title_0'], [[value]]), 1)

        then:
        0 * session.getEntityPersister(_)
        read == ['the node']
    }
}

@Entity
class ProjectedAuthor {
    String name
}

@Entity
class ProjectedBook {
    String title
    Integer pages
    ProjectedAuthor author
}
