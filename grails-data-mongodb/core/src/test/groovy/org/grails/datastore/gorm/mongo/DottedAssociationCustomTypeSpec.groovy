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
package org.grails.datastore.gorm.mongo

import grails.gorm.annotation.Entity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.bson.Document
import org.grails.datastore.mapping.engine.types.AbstractMappingAwareCustomTypeMarshaller
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoSettings
import spock.lang.AutoCleanup
import spock.lang.Shared

/**
 * A custom type can be written as a document whatever its class is, so a dotted name that reaches such a field is not
 * a join, also when the field has the name of an association that the mapping stores elsewhere.
 */
class DottedAssociationCustomTypeSpec extends AutoStartedMongoSpec {

    @Shared
    @AutoCleanup
    MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        datastore = new MongoDatastore([
                (MongoSettings.SETTING_HOST): mongoHost,
                (MongoSettings.SETTING_PORT): mongoPort,
        ])
        datastore.mappingContext.mappingFactory.registerCustomType(
                new AbstractMappingAwareCustomTypeMarshaller<DottedShade, Document, Document>(DottedShade) {
                    @Override
                    protected Object writeInternal(PersistentProperty property, String key, DottedShade value, Document nativeTarget) {
                        nativeTarget.put(key, new Document('name', value.name()))
                    }

                    @Override
                    protected DottedShade readInternal(PersistentProperty property, String key, Document nativeSource) {
                        Document stored = (Document) nativeSource.get(key)
                        stored ? DottedShade.valueOf(stored.getString('name')) : null
                    }
                })
        datastore.mappingContext.addPersistentEntities(DottedPaint, DottedMaker)
    }

    void 'a custom type written as a document is reached under the name of an association'() {
        given:
        DottedPaint.DB.drop()
        new DottedPaint(label: 'p', shade: DottedShade.RED).save(flush: true, failOnError: true)

        expect:
        DottedPaint.createCriteria().count { eq('maker.name', 'RED') } == 1
    }
}

enum DottedShade {
    RED, BLUE
}

@Entity
class DottedMaker {

    String name
}

@Entity
class DottedPaint {

    String label
    DottedMaker maker
    DottedShade shade

    static mapping = {
        maker field: 'makerKey'
        shade field: 'maker'
    }
    static constraints = {
        maker nullable: true
    }
}
