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
package org.apache.grails.data.mongodb.core.aot

import com.mongodb.client.model.Collation
import com.mongodb.client.model.CountOptions
import com.mongodb.client.model.CreateCollectionOptions
import com.mongodb.client.model.DeleteOptions
import com.mongodb.client.model.DropIndexOptions
import com.mongodb.client.model.FindOneAndDeleteOptions
import com.mongodb.client.model.FindOneAndReplaceOptions
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.UpdateOptions
import org.bson.Document
import spock.lang.Shared
import spock.lang.Specification

import org.springframework.aot.hint.MemberCategory
import org.springframework.aot.hint.RuntimeHints
import org.springframework.aot.hint.RuntimeHintsRegistrar
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates
import org.springframework.beans.factory.aot.AotServices

import org.grails.datastore.mapping.mongo.MongoConstants

/**
 * The reflection a native image needs to create the MongoDB driver's options from a map, without which an
 * application with an index on a domain class does not start.
 */
class MongoDriverOptionsRuntimeHintsSpec extends Specification {

    @Shared
    RuntimeHints hints = new RuntimeHints()

    void setupSpec() {
        AotServices.factories().load(RuntimeHintsRegistrar).each { RuntimeHintsRegistrar registrar ->
            registrar.registerHints(hints, getClass().classLoader)
        }
    }

    void 'the registrar Spring loads from aot.factories registers what creating #type.simpleName from a map reflects on'() {
        when: 'the options are created from a map, which is the code the hints are for'
        def options = MongoConstants.mapToObject(type, [(name): value])

        then: 'the option is set through the method of its name'
        options."$getter"() == value

        and: 'an image can call the constructor and that method'
        RuntimeHintsPredicates.reflection().onConstructorInvocation(type.getConstructor()).test(hints)
        type.methods.findAll { it.name == name }.every {
            RuntimeHintsPredicates.reflection().onMethodInvocation(it).test(hints)
        }

        and: 'Groovy can read the declared methods, which is how it answers whether the options respond to a name'
        RuntimeHintsPredicates.reflection().onType(type)
                .withMemberCategory(MemberCategory.INVOKE_DECLARED_METHODS).test(hints)

        where:
        type                     | name        | getter         | value
        IndexOptions             | 'unique'    | 'isUnique'     | true
        CreateCollectionOptions  | 'capped'    | 'isCapped'     | true
        CountOptions             | 'limit'     | 'getLimit'     | 5
        DeleteOptions            | 'hint'      | 'getHint'      | new Document('name', 1)
        FindOneAndDeleteOptions  | 'sort'      | 'getSort'      | new Document('name', 1)
        FindOneAndReplaceOptions | 'upsert'    | 'isUpsert'     | true
        FindOneAndUpdateOptions  | 'upsert'    | 'isUpsert'     | true
        ReplaceOptions           | 'upsert'    | 'isUpsert'     | true
        UpdateOptions            | 'collation' | 'getCollation' | Collation.builder().locale('fr').build()
    }

    void 'the options of dropping an index, which no map can set, can be created'() {
        expect: 'their one option is set through a method with two arguments, so only creating them is left'
        MongoConstants.mapToObject(DropIndexOptions, [:]) != null
        RuntimeHintsPredicates.reflection().onConstructorInvocation(DropIndexOptions.getConstructor()).test(hints)
        RuntimeHintsPredicates.reflection().onType(DropIndexOptions)
                .withMemberCategory(MemberCategory.INVOKE_DECLARED_METHODS).test(hints)
    }
}
