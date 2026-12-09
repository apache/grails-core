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
package org.apache.grails.datastore.core.json

import grails.gorm.annotation.Entity
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.model.types.Simple
import org.grails.web.json.JSONArray
import org.grails.web.json.JSONElement
import org.grails.web.json.JSONObject

class JsonTypeMappingSpec extends Specification {

    private static PersistentEntity entityOf(Class type) {
        def context = new KeyValueMappingContext('test')
        def entity = context.addPersistentEntity(type)
        context.initialize()
        entity
    }

    @Unroll
    def "a #declared property mapped with type json is a simple property"() {
        given:
        PersistentEntity entity = entityOf(JsonMappedProduct)

        when:
        PersistentProperty property = entity.getPropertyByName(name)

        then:
        property instanceof Simple
        !(property instanceof Basic)
        property.type == type
        property.mapping.mappedForm.json
        !entity.associations*.name.contains(name)

        where:
        declared      | name         | type
        'Map'         | 'attributes' | Map
        'List'        | 'tags'       | List
        'Set'         | 'labels'     | Set
        'plain class' | 'dimensions' | JsonMappedDimensions
        'String'      | 'raw'        | String
    }

    def "the name of the type is matched in any case"() {
        expect:
        entityOf(JsonMappedUpperCase).getPropertyByName('attributes') instanceof Simple
    }

    def "without the json type a map and a collection stay basic collections and a plain class is not persistent"() {
        given:
        PersistentEntity entity = entityOf(JsonUnmappedProduct)

        expect:
        entity.getPropertyByName('attributes') instanceof Basic
        entity.getPropertyByName('tags') instanceof Basic
        entity.getPropertyByName('dimensions') == null
        !entity.getPropertyByName('name').mapping.mappedForm.json
    }

    def "a property the mapping does not name is not json although another one is"() {
        given:
        PersistentEntity entity = entityOf(JsonMappedProduct)

        expect:
        entity.getPropertyByName('others') instanceof Basic
        !entity.getPropertyByName('name').mapping.mappedForm.json
    }

    @Unroll
    def "a #type.simpleName property is stored as json without a mapping that says so"() {
        given:
        PersistentEntity entity = entityOf(JsonElementDocument)

        when:
        PersistentProperty property = entity.getPropertyByName(name)

        then:
        property instanceof Simple
        !(property instanceof Basic)
        property.type == type
        property.mapping.mappedForm.json
        property.mapping.mappedForm.type == 'json'

        where:
        name      | type
        'object'  | JSONObject
        'array'   | JSONArray
        'element' | JSONElement
    }

    def "a JSON type of Grails the mapping gives another type is not stored as json"() {
        given:
        PersistentEntity entity = entityOf(JsonElementDocument)

        expect:
        !entity.getPropertyByName('other').mapping.mappedForm.json
        entity.getPropertyByName('other').mapping.mappedForm.type == 'text'
    }

    def "a subclass inherits the json mapping of its parent"() {
        given:
        def context = new KeyValueMappingContext('test')
        context.addPersistentEntity(JsonMappedProduct)
        PersistentEntity child = context.addPersistentEntity(JsonMappedChildProduct)
        context.initialize()

        expect:
        child.getPropertyByName('attributes') instanceof Simple
        child.getPropertyByName('extras') instanceof Simple
    }
}

@Entity
class JsonMappedProduct {
    Long id
    String name
    Map<String, Object> attributes
    List<String> tags
    Set<String> labels
    JsonMappedDimensions dimensions
    String raw
    List<String> others

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        labels type: 'json'
        dimensions type: 'json'
        raw type: 'json'
    }
}

@Entity
class JsonMappedChildProduct extends JsonMappedProduct {
    Map<String, Object> extras

    static mapping = {
        extras type: 'json'
    }
}

@Entity
class JsonElementDocument {
    Long id
    JSONObject object
    JSONArray array
    JSONElement element
    JSONObject other

    static mapping = {
        other type: 'text'
    }
}

@Entity
class JsonMappedUpperCase {
    Long id
    Map<String, Object> attributes

    static mapping = {
        attributes type: 'JSON'
    }
}

@Entity
class JsonUnmappedProduct {
    Long id
    String name
    Map<String, Object> attributes
    List<String> tags
    JsonMappedDimensions dimensions
}

class JsonMappedDimensions {
    BigDecimal width
    BigDecimal height
}
