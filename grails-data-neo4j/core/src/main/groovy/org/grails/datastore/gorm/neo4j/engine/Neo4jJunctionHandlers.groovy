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
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery.CriterionHandler
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery.CypherExpression
import org.grails.datastore.mapping.query.Query

/**
 * The handlers that join the criteria of a conjunction, a disjunction and a negation.
 */
@PackageScope
@CompileStatic
class Neo4jJunctionHandlers {

    static Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Query.Criterion>> handlers() {
        [
                (Query.Conjunction): new CriterionHandler<Query.Conjunction>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.Conjunction criterion, CypherBuilder builder, String prefix) {
                def inner = ((Query.Junction) criterion).criteria
                        .collect { Query.Criterion it -> Neo4jCriterionTranslator.translate(it, entity, builder, prefix).toString() }
                        .join(CriterionHandler.OPERATOR_AND)
                return new CypherExpression(inner ? "( $inner )" : inner)
            }
                },
                (Query.Disjunction): new CriterionHandler<Query.Disjunction>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.Disjunction criterion, CypherBuilder builder, String prefix) {
                def inner = ((Query.Junction) criterion).criteria
                        .collect { Query.Criterion it -> Neo4jCriterionTranslator.translate(it, entity, builder, prefix).toString() }
                        .join(CriterionHandler.OPERATOR_OR)
                return new CypherExpression(inner ? "( $inner )" : inner)
            }
                },
                (Query.Negation): new CriterionHandler<Query.Negation>() {

            @Override
            @CompileStatic
            CypherExpression handle(GraphPersistentEntity entity, Query.Negation criterion, CypherBuilder builder, String prefix) {
                List<Query.Criterion> criteria = criterion.criteria
                def disjunction = new Query.Disjunction(criteria)
                new CypherExpression("NOT (${Neo4jCriterionTranslator.translate(disjunction, entity, builder, prefix)})")
            }
                }
        ] as Map<Class<? extends Query.Criterion>, CriterionHandler<? extends Query.Criterion>>
    }
}
