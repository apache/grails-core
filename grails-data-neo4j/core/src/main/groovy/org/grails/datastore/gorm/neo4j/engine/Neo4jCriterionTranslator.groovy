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
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery.CriterionHandler
import org.grails.datastore.gorm.neo4j.engine.Neo4jQuery.CypherExpression
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.query.Query

/**
 * Translates a criterion to Cypher with the handler registered for its class.
 */
@PackageScope
@CompileStatic
class Neo4jCriterionTranslator {

    /**
     * Looks up and invokes the handler registered for the given criterion's runtime class.
     * The unchecked cast is safe because CRITERION_HANDLERS is constructed so that each key's
     * value only ever receives instances of that key's class - a property the wildcard map type
     * can't express statically.
     */
    static <C extends Query.Criterion> CypherExpression translate(C criterion, GraphPersistentEntity entity, CypherBuilder builder, String prefix) {
        CriterionHandler<C> handler = (CriterionHandler<C>) Neo4jQuery.CRITERION_HANDLERS.get(criterion.getClass())
        if (handler == null) {
            throw new UnsupportedOperationException("Criterion of type ${criterion.class.name} are not supported by GORM for Neo4j")
        }
        handler.handle(entity, criterion, builder, prefix)
    }

    /**
     * Adds the value of the criterion to the query, in the form the driver stores it.
     *
     * @return the number of the parameter
     */
    static int addParameter(CypherBuilder builder, PersistentEntity entity, Query.PropertyCriterion criterion) {
        Neo4jMappingContext mappingContext = (Neo4jMappingContext) entity.mappingContext
        builder.addParam(mappingContext.convertToNative(criterion.value))
    }
}
