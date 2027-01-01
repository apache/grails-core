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
import org.grails.datastore.mapping.query.QueryException

class Neo4jProjectionHandlersSpec extends Specification {

    @Shared
    Neo4jMappingContext mappingContext = new Neo4jMappingContext(new Neo4jConnectionSourceSettings(),
            HandledBook, HandledAuthor, HandledLoan, HandledReader)

    CypherBuilder builder = new CypherBuilder(':HandledBook')

    private GraphPersistentEntity entity(Class type) {
        (GraphPersistentEntity) mappingContext.getPersistentEntity(type.name)
    }

    private String columnOf(Class type, Query.Projection projection) {
        Neo4jProjectionHandlers.handlers()[projection.getClass()].handle(entity(type), projection, builder)
    }

    @Unroll
    void "#projection.class.simpleName of #type.simpleName returns the column #column"() {
        expect:
        columnOf(type, projection) == column
        builder.build() == 'MATCH (n:HandledBook) RETURN n as data\n'

        where:
        type        | projection                                  || column
        HandledBook | new Query.CountProjection()                 || 'count(*)'
        HandledBook | new Query.IdProjection()                    || 'ID(n)'
        HandledLoan | new Query.IdProjection()                    || 'ID(r)'
        HandledBook | new Query.CountDistinctProjection('title')  || 'count( distinct n.title )'
        HandledBook | new Query.MinProjection('pages')            || 'min(n.pages)'
        HandledBook | new Query.MaxProjection('pages')            || 'max(n.pages)'
        HandledBook | new Query.SumProjection('pages')            || 'sum(n.pages)'
        HandledBook | new Query.AvgProjection('pages')            || 'avg(n.pages)'
        HandledBook | new Query.PropertyProjection('title')       || 'n.title'
        HandledBook | new Query.PropertyProjection('tags')        || 'n.tags'
        HandledLoan | new Query.PropertyProjection('days')        || 'r.days'
    }

    void "a projected association matches its node and returns it"() {
        expect:
        columnOf(HandledBook, new Query.PropertyProjection('author')) == 'author_0'
        builder.build() == 'MATCH (n:HandledBook), (n)-[:AUTHOR]->(author_0) RETURN n as data\n'
    }

    void "a second projected association takes the next match number"() {
        expect:
        columnOf(HandledBook, new Query.PropertyProjection('author')) == 'author_0'
        columnOf(HandledBook, new Query.PropertyProjection('author')) == 'author_1'
    }

    void "an association of a relationship entity cannot be projected"() {
        when:
        columnOf(HandledLoan, new Query.PropertyProjection('from'))

        then:
        QueryException e = thrown()
        e.message.contains('Associations on relationships are not allowed')
    }

    void "there is a handler for each projection GORM for Neo4j supports"() {
        expect:
        Neo4jProjectionHandlers.handlers().keySet() == [Query.CountProjection, Query.IdProjection, Query.CountDistinctProjection,
                                                        Query.MinProjection, Query.MaxProjection, Query.SumProjection,
                                                        Query.AvgProjection, Query.PropertyProjection] as Set
    }

    void "each call returns a map of its own, so a change to one does not reach another"() {
        expect:
        !Neo4jProjectionHandlers.handlers().is(Neo4jProjectionHandlers.handlers())
    }
}
