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
package org.grails.datastore.mapping.mongo;

import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import org.bson.Document;

import org.grails.datastore.mapping.engine.Persister;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;

class AbstractMongoSessionTestHelpers {

    static AbstractMongoSession createMinimalSession(MongoDatastore datastore, MappingContext mappingContext) {
        return new AbstractMongoSession(datastore, mappingContext, null) {
            @Override
            public void flush(WriteConcern writeConcern) {
            }

            @Override
            public <T> T decode(Class<T> type, Object nativeObject) {
                return null;
            }

            @Override
            @SuppressWarnings("rawtypes")
            protected Persister createPersister(Class cls, MappingContext ctx) {
                return null;
            }
        };
    }

    static class FailingGetCollectionCodecSession extends MongoCodecSession {
        int getCollectionOverrideCalls = 0;

        FailingGetCollectionCodecSession(MongoDatastore datastore, MappingContext mappingContext) {
            super(datastore, mappingContext, null);
        }

        @Override
        public MongoCollection<Document> getCollection(PersistentEntity entity) {
            getCollectionOverrideCalls++;
            throw new AssertionError("getMongoCollection should not dispatch through overridden getCollection");
        }
    }
}
