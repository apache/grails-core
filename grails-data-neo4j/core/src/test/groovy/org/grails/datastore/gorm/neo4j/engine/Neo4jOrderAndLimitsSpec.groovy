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

import grails.gorm.annotation.Entity
import grails.neo4j.Relationship
import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.connections.Neo4jConnectionSourceSettings
import org.grails.datastore.mapping.query.Query

class Neo4jOrderAndLimitsSpec extends Specification {

    @Shared
    Neo4jMappingContext mappingContext = new Neo4jMappingContext(new Neo4jConnectionSourceSettings(), OrderedBook, OrderedReader, OrderedLoan)

    @Shared
    GraphPersistentEntity entity = (GraphPersistentEntity) mappingContext.getPersistentEntity(OrderedBook.name)

    @Unroll
    void "orders #orders, offset #offset and max #max give [#clause] with parameters #parameters"() {
        given:
        CypherBuilder builder = new CypherBuilder(':OrderedBook')

        expect:
        new Neo4jOrderAndLimits(entity).build(orders, offset, max, builder) == clause
        builder.params == parameters

        where:
        orders                                         | offset | max  || clause                                  | parameters
        []                                             | null   | null || ''                                      | [:]
        []                                             | 0      | -1   || ''                                      | [:]
        [Query.Order.asc('title')]                     | null   | null || ' ORDER BY n.title ASC'                 | [:]
        [Query.Order.desc('title')]                    | null   | null || ' ORDER BY n.title DESC'                | [:]
        [Query.Order.asc('title'), Query.Order.desc('pages')] | null | null || ' ORDER BY n.title ASC, n.pages DESC' | [:]
        [Query.Order.asc('id')]                        | null   | null || ' ORDER BY ID(n) ASC'                   | [:]
        []                                             | 5      | null || ' SKIP $1'                              | ['1': 5]
        []                                             | null   | 10   || ' LIMIT $1'                             | ['1': 10]
        []                                             | 5      | 10   || ' SKIP $1 LIMIT $2'                     | ['1': 5, '2': 10]
        []                                             | null   | 0    || ' LIMIT $1'                             | ['1': 0]
        [Query.Order.asc('title')]                     | 5      | 10   || ' ORDER BY n.title ASC SKIP $1 LIMIT $2' | ['1': 5, '2': 10]
    }

    void "a relationship entity is ordered by the properties of its start node"() {
        given:
        GraphPersistentEntity relationship = (GraphPersistentEntity) mappingContext.getPersistentEntity(OrderedLoan.name)

        expect:
        new Neo4jOrderAndLimits(relationship).build([Query.Order.asc('title')], null, null, new CypherBuilder(':OrderedBook')) == ' ORDER BY from.title ASC'
    }

    void "an assigned identifier is ordered by as the property that stores it"() {
        given:
        GraphPersistentEntity assigned = (GraphPersistentEntity) mappingContext.getPersistentEntity(OrderedReader.name)

        expect:
        new Neo4jOrderAndLimits(assigned).build([Query.Order.desc('id')], null, null, new CypherBuilder(':OrderedReader')) == ' ORDER BY n.id DESC'
    }

    void "the offset and the limit take the next parameter numbers of the query"() {
        given:
        CypherBuilder builder = new CypherBuilder(':OrderedBook')
        builder.addParam('Dune')

        expect:
        new Neo4jOrderAndLimits(entity).build([], 5, 10, builder) == ' SKIP $2 LIMIT $3'
        builder.params == ['1': 'Dune', '2': 5, '3': 10]
    }
}

@Entity
class OrderedBook {
    String title
    Integer pages
}

@Entity
class OrderedReader {
    String id
    String name
    static mapping = {
        id generator: 'assigned'
    }
}

@Entity
class OrderedLoan implements Relationship<OrderedBook, OrderedReader> {
    Integer days
}
