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
package org.grails.datastore.gorm.mongo;

import java.util.ArrayList;
import java.util.List;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import org.bson.conversions.Bson;

import org.grails.datastore.mapping.mongo.MongoCodecSession;
import org.grails.datastore.mapping.mongo.MongoDatastore;

class RecordingMongoCodecSession extends MongoCodecSession {

    final List<MongoCollection<?>> reads = new ArrayList<>();
    final List<Boolean> bound = new ArrayList<>();

    RecordingMongoCodecSession(MongoDatastore datastore) {
        super(datastore, datastore.getMappingContext(), datastore.getApplicationEventPublisher());
    }

    @Override
    public <T> FindIterable<T> find(MongoCollection<T> collection, Bson filter) {
        recordRead(collection);
        return super.find(collection, filter);
    }

    @Override
    public <T> FindIterable<T> find(MongoCollection<?> collection, Bson filter, Class<T> type) {
        recordRead(collection);
        return super.find(collection, filter, type);
    }

    private void recordRead(MongoCollection<?> collection) {
        reads.add(collection);
        bound.add(getDatastore().hasCurrentSession());
    }
}
