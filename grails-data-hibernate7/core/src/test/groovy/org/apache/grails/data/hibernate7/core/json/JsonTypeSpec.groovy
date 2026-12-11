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
package org.apache.grails.data.hibernate7.core.json

import grails.gorm.annotation.Entity
import grails.gorm.tests.DatabaseContainers
import grails.gorm.tests.HibernateGormDatastoreSpec
import groovy.json.JsonSlurper
import org.testcontainers.containers.GenericContainer
import spock.lang.Issue
import spock.lang.Requires
import spock.lang.Unroll

import org.grails.web.json.JSONArray
import org.grails.web.json.JSONElement
import org.grails.web.json.JSONObject

@Issue('https://github.com/apache/grails-core/issues/14594')
class JsonTypeSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(H7JsonProduct, H7JsonSpecialProduct, H7JsonDocument, H7JsonOwner)
    }

    private static List<Object[]> nativeRows(String sql) {
        H7JsonProduct.withSession { it.createNativeQuery(sql, Object[]).list() } as List<Object[]>
    }

    private H7JsonProduct reload(H7JsonProduct product) {
        session.flush()
        session.clear()
        H7JsonProduct.get(product.id)
    }

    @Unroll
    void "a #kind is read back from the database as it was saved"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a')
        saved[property] = value
        saved.save(flush: true, failOnError: true)

        when:
        Object loaded = reload(saved)[property]

        then:
        loaded == value
        !loaded.is(value)

        where:
        kind                    | property     | value
        'map'                   | 'attributes' | [color: 'red', size: 3]
        'map of nested values'  | 'attributes' | [nested: [x: 1, list: ['a', [b: 2]]], none: null, on: true]
        'empty map'             | 'attributes' | [:]
        'list of texts'         | 'tags'       | ['a', 'b', 'a']
        'empty list'            | 'tags'       | []
        'set of texts'          | 'labels'     | ['a', 'b'] as Set
    }

    void "the values of a map are read back with the types JSON gives them"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a', attributes: [
                text: 'red', small: 3, large: 3000000000L, huge: 30000000000000000000G, decimal: 1.5,
                on: true, none: null, list: [1, 'a'], nested: [x: 1], kind: H7JsonKind.NEW]).save(flush: true, failOnError: true)

        when:
        Map loaded = reload(saved).attributes

        then:
        loaded.text == 'red'
        loaded.small instanceof Integer
        loaded.large instanceof Long
        loaded.huge instanceof BigInteger
        loaded.decimal instanceof Double
        loaded.on == true
        loaded.containsKey('none') && loaded.none == null
        loaded.list == [1, 'a']
        loaded.nested == [x: 1]
        loaded.kind == 'NEW'
        loaded.keySet() as List == ['text', 'small', 'large', 'huge', 'decimal', 'on', 'none', 'list', 'nested', 'kind']
    }

    void "a plain object, and the plain objects in a list and in a map, are read back as their class"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a',
                dimensions: new H7JsonDimensions(width: 1.5, height: 2, unit: new H7JsonUnit(name: 'cm')),
                parts: [new H7JsonDimensions(width: 3, height: 4)],
                byCode: [x: new H7JsonDimensions(width: 5, height: 6)]).save(flush: true, failOnError: true)

        when:
        H7JsonProduct loaded = reload(saved)

        then:
        loaded.dimensions.width == 1.5
        loaded.dimensions.height == 2
        loaded.dimensions.unit.name == 'cm'
        loaded.parts[0] instanceof H7JsonDimensions
        loaded.parts[0].width == 3
        loaded.byCode.x instanceof H7JsonDimensions
        loaded.byCode.x.height == 6
    }

    void "a String holds the JSON document itself"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a', raw: '{"k":[1,2]}').save(flush: true, failOnError: true)

        expect:
        reload(saved).raw == '{"k":[1,2]}'
        nativeRows('select (raw)."k" from h7_json_product')[0][0] as String == '[1,2]'
    }

    void "a null value is stored as NULL and read back as null"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a').save(flush: true, failOnError: true)

        when:
        H7JsonProduct loaded = reload(saved)

        then:
        loaded.attributes == null
        loaded.tags == null
        loaded.dimensions == null
        loaded.raw == null
        nativeRows('select count(*) from h7_json_product where attributes is null and tags is null and dimensions is null and raw is null')[0][0] == 1
    }

    void "the columns have the JSON type of the database and hold JSON documents"() {
        given:
        new H7JsonProduct(name: 'a', attributes: [color: 'red', nested: [x: 1]], tags: ['a', 'b'],
                dimensions: new H7JsonDimensions(width: 1, height: 2)).save(flush: true, failOnError: true)

        when:
        Map<String, String> types = nativeRows("select column_name, data_type from information_schema.columns where table_name = 'H7_JSON_PRODUCT'")
                .collectEntries { [(it[0]): it[1]] }
        Object[] members = nativeRows('select (attributes)."color", (attributes)."nested"."x", (tags)[2], (dimensions)."width" from h7_json_product')[0]

        then:
        ['ATTRIBUTES', 'TAGS', 'LABELS', 'DIMENSIONS', 'PARTS', 'BY_CODE', 'RAW'].every { types[it] == 'JSON' }
        types.NAME == 'CHARACTER VARYING'
        members.collect { it as String } == ['"red"', '1', '"b"', '1']
    }

    void "a new value replaces the stored one"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a', attributes: [color: 'red'], tags: ['a'],
                dimensions: new H7JsonDimensions(width: 1, height: 2)).save(flush: true, failOnError: true)
        H7JsonProduct loaded = reload(saved)

        when:
        loaded.attributes = [size: 3]
        loaded.tags = null
        loaded.dimensions = new H7JsonDimensions(width: 9, height: 9)
        loaded.save(flush: true, failOnError: true)
        H7JsonProduct again = reload(loaded)

        then:
        again.attributes == [size: 3]
        again.tags == null
        again.dimensions.width == 9
        again.version == 1
    }

    @Unroll
    void "a value changed in place is written by #flushedBy"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a', attributes: [color: 'red', nested: [x: 1]], tags: ['a'],
                labels: ['a'] as Set, dimensions: new H7JsonDimensions(width: 1, height: 2),
                parts: [new H7JsonDimensions(width: 3, height: 4)]).save(flush: true, failOnError: true)
        H7JsonProduct loaded = reload(saved)

        when:
        loaded.attributes.color = 'blue'
        loaded.attributes.nested.x = 2
        loaded.tags << 'b'
        loaded.labels << 'b'
        loaded.dimensions.width = 9
        loaded.parts[0].height = 8
        if (save) {
            loaded.save(failOnError: true)
        }
        H7JsonProduct again = reload(loaded)

        then:
        again.attributes == [color: 'blue', nested: [x: 2]]
        again.tags == ['a', 'b']
        again.labels == ['a', 'b'] as Set
        again.dimensions.width == 9
        again.parts[0].height == 8
        again.version == 1

        where:
        save  | flushedBy
        true  | 'save and the flush of the session'
        false | 'the flush of the session alone'
    }

    void "an entity nobody changed is not updated, although its plain objects have no equals"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a', attributes: [color: 'red', nested: [x: 1]], tags: ['a'],
                labels: ['a', 'b'] as Set, dimensions: new H7JsonDimensions(width: 1, height: 2),
                parts: [new H7JsonDimensions(width: 3, height: 4)], byCode: [x: new H7JsonDimensions(width: 5, height: 6)],
                raw: '{"k":1}').save(flush: true, failOnError: true)

        when:
        H7JsonProduct loaded = reload(saved)
        boolean dirty = loaded.isDirty()
        List<String> names = loaded.dirtyPropertyNames
        H7JsonProduct again = reload(loaded)

        then:
        !dirty
        names == []
        again.version == 0
    }

    void "an entity reports the values changed in place as dirty and keeps the loaded ones as persistent values"() {
        given:
        H7JsonProduct saved = new H7JsonProduct(name: 'a', attributes: [color: 'red'], tags: ['a'],
                dimensions: new H7JsonDimensions(width: 1, height: 2)).save(flush: true, failOnError: true)
        H7JsonProduct loaded = reload(saved)

        when:
        loaded.attributes.color = 'blue'
        loaded.dimensions.width = 9

        then:
        loaded.isDirty()
        loaded.isDirty('attributes')
        loaded.isDirty('dimensions')
        !loaded.isDirty('tags')
        !loaded.isDirty('name')
        loaded.dirtyPropertyNames.sort() == ['attributes', 'dimensions']
        loaded.getPersistentValue('attributes') == [color: 'red']
        ((H7JsonDimensions) loaded.getPersistentValue('dimensions')).width == 1
    }

    void "two entities loaded from the same row share no state, and neither do two properties"() {
        given:
        Map shared = [color: 'red']
        H7JsonProduct first = new H7JsonProduct(name: 'a', attributes: shared).save(flush: true, failOnError: true)
        H7JsonProduct second = new H7JsonProduct(name: 'b', attributes: shared).save(flush: true, failOnError: true)
        session.clear()

        when:
        H7JsonProduct loaded = H7JsonProduct.get(first.id)
        loaded.attributes.color = 'blue'
        session.flush()
        session.clear()

        then:
        H7JsonProduct.get(first.id).attributes == [color: 'blue']
        H7JsonProduct.get(second.id).attributes == [color: 'red']
        shared == [color: 'red']
    }

    void "a subclass in the table of its parent stores the json properties of both"() {
        given:
        H7JsonSpecialProduct saved = new H7JsonSpecialProduct(name: 'a', attributes: [color: 'red'], extras: [gift: true])
                .save(flush: true, failOnError: true)
        session.clear()

        when:
        H7JsonSpecialProduct loaded = H7JsonSpecialProduct.get(saved.id)
        loaded.extras.gift = false
        session.flush()
        session.clear()

        then:
        H7JsonProduct.get(saved.id) instanceof H7JsonSpecialProduct
        H7JsonSpecialProduct.get(saved.id).attributes == [color: 'red']
        H7JsonSpecialProduct.get(saved.id).extras == [gift: false]
    }

    void "a json property of an embedded object has a JSON column, and a change in place is written"() {
        given:
        H7JsonOwner saved = new H7JsonOwner(name: 'a', address: new H7JsonAddress(city: 'x', geo: [lat: 1]))
                .save(flush: true, failOnError: true)
        session.clear()

        when:
        H7JsonOwner untouched = H7JsonOwner.get(saved.id)
        boolean dirtyBefore = untouched.isDirty()
        session.flush()
        session.clear()
        H7JsonOwner loaded = H7JsonOwner.get(saved.id)
        long versionUntouched = loaded.version
        loaded.address.geo.lat = 2
        boolean dirtyAfter = loaded.isDirty()
        session.flush()
        session.clear()
        H7JsonOwner again = H7JsonOwner.get(saved.id)

        then:
        nativeRows("select data_type from information_schema.columns where table_name = 'H7_JSON_OWNER' and column_name = 'ADDRESS_GEO'")[0][0] == 'JSON'
        !dirtyBefore
        versionUntouched == 0
        dirtyAfter
        again.address.geo == [lat: 2]
        again.address.city == 'x'
        again.version == 1
    }

    void "lastUpdated is written when only a json value changed in place"() {
        given:
        H7JsonOwner saved = new H7JsonOwner(name: 'a', attributes: [a: 1]).save(flush: true, failOnError: true)
        session.clear()
        H7JsonOwner loaded = H7JsonOwner.get(saved.id)
        Date before = loaded.lastUpdated

        when:
        sleep(20)
        loaded.attributes.a = 2
        session.flush()
        session.clear()

        then:
        H7JsonOwner.get(saved.id).lastUpdated > before
    }

    @Unroll
    void "a detached entity #state is #outcome by #operation"() {
        given:
        H7JsonOwner saved = new H7JsonOwner(name: 'a', attributes: [a: 1]).save(flush: true, failOnError: true)
        session.clear()
        H7JsonOwner detached = H7JsonOwner.get(saved.id)
        session.clear()

        when:
        if (changed) {
            detached.attributes.a = 2
        }
        if (operation == 'save') {
            detached.save(flush: true, failOnError: true)
        } else {
            detached.merge(flush: true)
        }
        session.clear()
        H7JsonOwner again = H7JsonOwner.get(saved.id)

        then:
        again.attributes == [a: changed ? 2 : 1]
        again.version == (changed ? 1 : 0)

        where:
        changed | operation
        true    | 'save'
        true    | 'merge'
        false   | 'save'
        false   | 'merge'

        state = changed ? 'whose json value was changed in place' : 'nobody changed'
        outcome = changed ? 'written' : 'not updated'
    }

    @Unroll
    @Requires({ HibernateGormDatastoreSpec.isDockerAvailable() })
    void "#db stores json values in a #columnType column, reads them back and writes a change made in place"() {
        given:
        Map h2Config = manager.grailsConfig
        useDatabase(container)
        H7JsonProduct saved = new H7JsonProduct(name: 'a', attributes: [color: 'red', size: 3, nested: [x: 1.5]],
                tags: ['a', 'b'], labels: ['a'] as Set, dimensions: new H7JsonDimensions(width: 1, height: 2),
                parts: [new H7JsonDimensions(width: 3, height: 4)], raw: '{"k":[1,2]}').save(flush: true, failOnError: true)
        H7JsonDocument document = new H7JsonDocument(payload: new JSONObject('{"a":1,"none":null,"nested":{"c":"d"}}'),
                items: new JSONArray('[1,"a"]')).save(flush: true, failOnError: true)
        session.clear()

        when:
        H7JsonProduct loaded = H7JsonProduct.get(saved.id)
        H7JsonDocument loadedDocument = H7JsonDocument.get(document.id)
        List<Object[]> types = nativeRows("select column_name, data_type from information_schema.columns where lower(table_name) = 'h7_json_product' and lower(column_name) in ('attributes', 'tags', 'dimensions', 'raw')")
        Object member = nativeRows(memberQuery)[0][0]

        then:
        loaded.attributes == [color: 'red', size: 3, nested: [x: 1.5d]]
        loaded.tags == ['a', 'b']
        loaded.labels == ['a'] as Set
        loaded.dimensions.width == 1
        loaded.parts[0].height == 4
        new JsonSlurper().parseText(loaded.raw) == [k: [1, 2]]
        loadedDocument.payload == new JSONObject('{"a":1,"none":null,"nested":{"c":"d"}}')
        loadedDocument.payload.nested instanceof JSONObject
        loadedDocument.items == new JSONArray('[1,"a"]')
        types.size() == 4
        types.every { (it[1] as String).toLowerCase() == columnType }
        member as String == 'red'

        when:
        session.flush()
        session.clear()
        loaded = H7JsonProduct.get(saved.id)
        long versionUntouched = loaded.version
        loaded.attributes.color = 'blue'
        loaded.dimensions.width = 9
        session.flush()
        session.clear()
        H7JsonProduct again = H7JsonProduct.get(saved.id)

        then:
        versionUntouched == 0
        again.attributes.color == 'blue'
        again.dimensions.width == 9
        again.version == 1

        cleanup:
        manager.destroy()
        manager.grailsConfig = h2Config
        manager.setup(this.class)

        where:
        db           | container                  | columnType | memberQuery
        'PostgreSQL' | DatabaseContainers.POSTGRES | 'jsonb'    | "select attributes->>'color' from h7_json_product"
        'MySQL'      | DatabaseContainers.MYSQL    | 'json'     | "select json_unquote(json_extract(attributes, '\$.color')) from h7_json_product"
    }

    private void useDatabase(GenericContainer container) {
        DatabaseContainers.start(container)
        manager.destroy()
        manager.grailsConfig = [
                'dataSource.url'            : container.jdbcUrl,
                'dataSource.driverClassName': container.driverClassName,
                'dataSource.username'       : container.username,
                'dataSource.password'       : container.password,
                'dataSource.dbCreate'       : 'create-drop'
        ]
        manager.setup(this.class)
    }

    void "the JSON types of Grails are stored as JSON without a mapping and read back as such elements"() {
        given:
        H7JsonDocument saved = new H7JsonDocument(
                payload: new JSONObject('{"a":1,"none":null,"list":[1,{"b":2}],"nested":{"c":"d"}}'),
                items: new JSONArray('[1,"a",{"b":2}]'),
                element: new JSONArray('[true]')).save(flush: true, failOnError: true)
        session.clear()

        when:
        H7JsonDocument loaded = H7JsonDocument.get(saved.id)
        Map<String, String> types = nativeRows("select column_name, data_type from information_schema.columns where table_name = 'H7_JSON_DOCUMENT'")
                .collectEntries { [(it[0]): it[1]] }

        then:
        loaded.payload instanceof JSONObject
        loaded.payload == new JSONObject('{"a":1,"none":null,"list":[1,{"b":2}],"nested":{"c":"d"}}')
        loaded.payload.isNull('none')
        loaded.payload.list instanceof JSONArray
        loaded.payload.nested instanceof JSONObject
        loaded.items instanceof JSONArray
        loaded.items == new JSONArray('[1,"a",{"b":2}]')
        loaded.element instanceof JSONArray
        loaded.element == new JSONArray('[true]')
        types.PAYLOAD == 'JSON'
        types.ITEMS == 'JSON'
        types.ELEMENT == 'JSON'
        nativeRows('select (payload)."nested"."c", (items)[3]."b" from h7_json_document')[0].collect { it as String } == ['"d"', '2']
    }

    void "an element of Grails changed in place is written, and an untouched one is not"() {
        given:
        H7JsonDocument saved = new H7JsonDocument(payload: new JSONObject('{"a":1,"none":null}'), items: new JSONArray('[1]'))
                .save(flush: true, failOnError: true)
        session.clear()

        when:
        H7JsonDocument untouched = H7JsonDocument.get(saved.id)
        session.flush()
        session.clear()

        then:
        H7JsonDocument.get(saved.id).version == 0

        when:
        session.clear()
        H7JsonDocument loaded = H7JsonDocument.get(saved.id)
        loaded.payload.put('a', 2)
        loaded.items.add(3)
        session.flush()
        session.clear()
        H7JsonDocument again = H7JsonDocument.get(saved.id)

        then:
        untouched != null
        again.payload.a == 2
        again.items == new JSONArray('[1,3]')
        again.version == 1
    }
}

@Entity
class H7JsonProduct {
    String name
    Map<String, Object> attributes
    List<String> tags
    Set<String> labels
    H7JsonDimensions dimensions
    List<H7JsonDimensions> parts
    Map<String, H7JsonDimensions> byCode
    String raw

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        labels type: 'json'
        dimensions type: 'json'
        parts type: 'json'
        byCode type: 'json'
        raw type: 'json'
    }
    static constraints = {
        attributes nullable: true
        tags nullable: true
        labels nullable: true
        dimensions nullable: true
        parts nullable: true
        byCode nullable: true
        raw nullable: true
    }
}

@Entity
class H7JsonSpecialProduct extends H7JsonProduct {
    Map<String, Object> extras

    static mapping = {
        extras type: 'json'
    }
}

@Entity
class H7JsonOwner {
    String name
    Map<String, Object> attributes
    H7JsonAddress address
    Date dateCreated
    Date lastUpdated

    static embedded = ['address']
    static mapping = {
        attributes type: 'json'
    }
    static constraints = {
        attributes nullable: true
        address nullable: true
    }
}

class H7JsonAddress {
    String city
    Map<String, Object> geo

    static mapping = {
        geo type: 'json'
    }
    static constraints = {
        geo nullable: true
    }
}

@Entity
class H7JsonDocument {
    JSONObject payload
    JSONArray items
    JSONElement element

    static constraints = {
        payload nullable: true
        items nullable: true
        element nullable: true
    }
}

class H7JsonDimensions {
    BigDecimal width
    BigDecimal height
    H7JsonUnit unit
}

class H7JsonUnit {
    String name
}

enum H7JsonKind {
    NEW
}
