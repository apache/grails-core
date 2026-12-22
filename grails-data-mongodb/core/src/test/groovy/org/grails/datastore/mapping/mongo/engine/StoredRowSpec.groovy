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
package org.grails.datastore.mapping.mongo.engine

import com.mongodb.ReadPreference
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.CountOptions
import org.bson.Document
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.persistence.Entity
import org.grails.datastore.mapping.mongo.config.MongoMappingContext
import org.grails.datastore.mapping.mongo.connections.MongoConnectionSourceSettings

class StoredRowSpec extends Specification {

    @Shared MongoMappingContext context = new MongoMappingContext(new MongoConnectionSourceSettings(), Vessel, Barge)

    private static Document classOfTheRoot() {
        new Document('$exists', false)
    }

    @Unroll
    void "the query for a #type.simpleName matches only a row of its class"() {
        expect:
        StoredRow.query(context.getPersistentEntity(type.name), 'a') == new Document(expected)

        where:
        type   | expected
        Vessel | [_id: 'a', _class: classOfTheRoot()]
        Barge  | [_id: 'a', _class: 'Barge']
    }

    @Unroll
    void "a row that the primary counts #count times exists: #exists"() {
        given:
        MongoCollection collection = Mock()
        MongoCollection primary = Mock()

        when:
        boolean result = StoredRow.exists(collection, context.getPersistentEntity(Vessel.name), 'a')

        then:
        1 * collection.withReadPreference(ReadPreference.primary()) >> primary
        1 * primary.countDocuments(new Document('_id', 'a').append('_class', classOfTheRoot()), { CountOptions options -> options.limit == 1 }) >> count
        result == exists

        where:
        count | exists
        0L    | false
        1L    | true
    }
}

@Entity
class Vessel {
    String id
}

@Entity
class Barge extends Vessel {
}
