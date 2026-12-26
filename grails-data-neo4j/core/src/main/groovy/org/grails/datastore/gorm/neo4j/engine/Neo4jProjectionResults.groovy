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

import org.neo4j.driver.Record
import org.neo4j.driver.Result
import org.neo4j.driver.Value
import org.neo4j.driver.types.Node

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.Neo4jSession
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.ToOne

/**
 * Reads the rows of a query with projections: a projected value as the driver returns it, and a projected to-one
 * association as the entity of the node.
 */
@PackageScope
@CompileStatic
class Neo4jProjectionResults {

    private final PersistentEntity entity
    private final Neo4jSession session

    Neo4jProjectionResults(PersistentEntity entity, Neo4jSession session) {
        this.entity = entity
        this.session = session
    }

    /**
     * @param result the rows the query returned
     * @param projectionCount the number of projections of the query
     * @return one list per row, or the values themselves when the query has a single projection or returned a single row
     */
    List read(Result result, int projectionCount) {
        List projectedResults = []
        while (result.hasNext()) {
            Record record = result.next()
            projectedResults.add(result.keys().collect { String columnName -> read(record.get(columnName), columnName) })
        }
        projectionCount == 1 || projectedResults.size() == 1 ? projectedResults.flatten() : projectedResults
    }

    private Object read(Value value, String columnName) {
        if (value.type() == session.boltDriver.defaultTypeSystem().NODE()) {
            // a projected node is an association: its column is named <property>_<match number>
            String propertyName = columnName.substring(0, columnName.lastIndexOf('_'))
            PersistentProperty property = entity.getPropertyByName(propertyName)
            if (property instanceof ToOne) {
                Association association = (Association) property
                Node childNode = value.asNode()
                Map<String, Object> data = Collections.<String, Object> singletonMap(CypherBuilder.NODE_DATA, childNode)
                return session.getEntityPersister(association.type).unmarshallOrFromCache(association.associatedEntity, data)
            }
        }
        value.asObject()
    }
}
