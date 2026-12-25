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
package grails.gorm.tests

import org.apache.grails.data.neo4j.core.Neo4jGormDatastoreSpec

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery
import org.grails.datastore.mapping.query.Query

/**
 * An application can register a handler for a criterion of its own in {@code Neo4jQuery.CRITERION_HANDLERS}. A
 * handler written for the four-argument form of {@code handle} keeps working.
 */
class CriterionHandlerCompatibilitySpec extends Neo4jGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(NullTestMate, NullTestBond, NullTestFeud)
    }

    void cleanup() {
        Neo4jQuery.CRITERION_HANDLERS.remove(NameIs)
    }

    void "a handler that implements the four-argument form is called with the entity, the builder and the variable of the query"() {
        given:
        Neo4jQuery.CRITERION_HANDLERS.put(NameIs, new Neo4jQuery.CriterionHandler<NameIs>() {

            @Override
            Neo4jQuery.CypherExpression handle(GraphPersistentEntity entity, NameIs criterion, CypherBuilder builder, String prefix) {
                int param = builder.addParam(criterion.value)
                new Neo4jQuery.CypherExpression(entity.formatProperty(prefix, criterion.property), "\$$param", OPERATOR_EQUALS)
            }
        })
        new NullTestMate(name: 'a').save(flush: true, failOnError: true)
        new NullTestMate(name: 'b').save(flush: true, failOnError: true)
        NullTestMate.withSession { it.clear() }

        expect:
        list(new NameIs('name', 'b')) == ['b']
    }

    void "a handler that implements neither form says so"() {
        given:
        Neo4jQuery.CRITERION_HANDLERS.put(NameIs, new Neo4jQuery.CriterionHandler<NameIs>() { })

        when:
        list(new NameIs('name', 'b'))

        then:
        UnsupportedOperationException e = thrown()
        e.message.contains('implements neither form of handle')
    }

    private static List<String> list(Query.Criterion criterion) {
        NullTestMate.withSession { session ->
            Query query = session.createQuery(NullTestMate)
            query.add(criterion)
            query.list()*.name
        }
    }
}

class NameIs extends Query.PropertyCriterion {

    NameIs(String name, Object value) {
        super(name, value)
    }
}
