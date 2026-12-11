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
package grails.gorm.tests.json

import java.sql.Connection
import java.sql.ResultSet

import groovy.json.JsonSlurper
import org.hibernate.Session
import org.hibernate.jdbc.Work
import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.web.json.JSONArray
import org.grails.web.json.JSONElement
import org.grails.web.json.JSONObject

@Issue('https://github.com/apache/grails-core/issues/14594')
class H5JsonPropertySpec extends Specification {

    @Shared
    SqlCapture sqlCapture = new SqlCapture()

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    void setupSpec() {
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url'                               : 'jdbc:h2:mem:h5JsonPropertySpec;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'                          : 'create-drop',
                'hibernate.hbm2ddl.auto'                       : 'create',
                'hibernate.session_factory.statement_inspector': sqlCapture,
        ]), H5JsonProduct, H5JsonOrder, H5JsonVehicle, H5JsonCar, H5JsonShipment, H5JsonDocument, H5JsonColumns, H5JsonStamped)
    }

    void "a #kind stored as JSON reads back from the database in a new session"() {
        given:
        Long id = saveProduct((property): value)

        when:
        def loaded = reload(id)[property]

        then:
        check(loaded)

        where:
        kind                       | property      | value                                                                    | check
        'map'                      | 'attributes'  | [color: 'red', size: 3]                                                  | { it == [color: 'red', size: 3] }
        'map of nested values'     | 'attributes'  | [spec: [weight: 2, parts: ['a', [deep: true]]], empty: [:], none: []]    | { it == [spec: [weight: 2, parts: ['a', [deep: true]]], empty: [:], none: []] }
        'list of strings'          | 'tags'        | ['b', 'a', 'b']                                                          | { it == ['b', 'a', 'b'] && it instanceof List }
        'set of strings'           | 'labels'      | ['x', 'y'] as Set                                                        | { it == ['x', 'y'] as Set && it instanceof Set }
        'plain object'             | 'dimensions'  | new H5JsonDimensions(width: 2, height: 3, unit: 'cm')                    | { it instanceof H5JsonDimensions && it.width == 2 && it.height == 3 && it.unit == 'cm' }
        'list of plain objects'    | 'lines'       | [new H5JsonLine(sku: 'A', quantity: 1), new H5JsonLine(sku: 'B', quantity: 2)] | { it*.getClass() == [H5JsonLine, H5JsonLine] && it*.sku == ['A', 'B'] && it*.quantity == [1, 2] }
        'map of plain objects'     | 'linesByCode' | [a: new H5JsonLine(sku: 'A', quantity: 1)]                               | { it.keySet() == ['a'] as Set && it.a instanceof H5JsonLine && it.a.sku == 'A' && it.a.quantity == 1 }
        'raw JSON document'        | 'raw'         | '{"a": [1, 2], "b": {"c": null}}'                                       | { it instanceof String && new JsonSlurper().parseText(it) == [a: [1, 2], b: [c: null]] }
        'empty map'                | 'attributes'  | [:]                                                                      | { it == [:] }
        'empty list'               | 'tags'        | []                                                                       | { it == [] && it instanceof List }
        'null map'                 | 'attributes'  | null                                                                     | { it == null }
        'null plain object'        | 'dimensions'  | null                                                                     | { it == null }
        'null raw document'        | 'raw'         | null                                                                     | { it == null }
    }

    void "the values of a JSON map read back as the JSON types Jackson reads"() {
        given:
        Long id = saveProduct(attributes: [
                'int'    : 1,
                'long'   : 3_000_000_000L,
                'big'    : 2G**70,
                'decimal': 1.25G,
                'double' : 2.5d,
                'true'   : true,
                'false'  : false,
                'null'   : null,
                'string' : 'text',
                'list'   : [1, 'a', null, [x: 1]],
                'map'    : [y: 'z'],
        ])

        when:
        Map attributes = reload(id).attributes

        then:
        attributes['int'] == 1 && attributes['int'] instanceof Integer
        attributes['long'] == 3_000_000_000L && attributes['long'] instanceof Long
        attributes['big'] == 2G**70 && attributes['big'] instanceof BigInteger
        attributes['decimal'] == 1.25d && attributes['decimal'] instanceof Double
        attributes['double'] == 2.5d && attributes['double'] instanceof Double
        attributes['true'] == true && attributes['false'] == false
        attributes.containsKey('null') && attributes['null'] == null
        attributes['string'] == 'text'
        attributes['list'] == [1, 'a', null, [x: 1]] && attributes['list'] instanceof List
        attributes['map'] == [y: 'z'] && attributes['map'] instanceof Map
    }

    void "#description with save(flush: true) is written and increments the version"() {
        given:
        Long id = saveProduct(fullProduct())

        when:
        H5JsonProduct.withNewTransaction {
            H5JsonProduct product = H5JsonProduct.get(id)
            change.call(product)
            product.save(flush: true, failOnError: true)
        }
        H5JsonProduct reloaded = reload(id)

        then:
        check(reloaded)
        reloaded.version == 1

        where:
        description                                  | change                                                  | check
        'a map reassigned'                           | { H5JsonProduct p -> p.attributes = [color: 'green'] }  | { H5JsonProduct p -> p.attributes == [color: 'green'] }
        'a key of a map put in place'                | { H5JsonProduct p -> p.attributes.color = 'blue' }      | { H5JsonProduct p -> p.attributes.color == 'blue' }
        'a key of a nested map put in place'         | { H5JsonProduct p -> p.attributes.spec.weight = 9 }     | { H5JsonProduct p -> p.attributes.spec == [weight: 9] }
        'a key of a map removed in place'            | { H5JsonProduct p -> p.attributes.remove('color') }     | { H5JsonProduct p -> !p.attributes.containsKey('color') }
        'an element added to a list in place'        | { H5JsonProduct p -> p.tags << 'c' }                    | { H5JsonProduct p -> p.tags == ['a', 'b', 'c'] }
        'an element added to a set in place'         | { H5JsonProduct p -> p.labels << 'z' }                  | { H5JsonProduct p -> p.labels == ['x', 'z'] as Set }
        'a field of a plain object set in place'     | { H5JsonProduct p -> p.dimensions.width = 7 }           | { H5JsonProduct p -> p.dimensions.width == 7 }
        'a field of an object in a list set'         | { H5JsonProduct p -> p.lines[0].quantity = 5 }          | { H5JsonProduct p -> p.lines*.quantity == [5] }
        'a field of an object in a map set'          | { H5JsonProduct p -> p.linesByCode.a.sku = 'Z' }        | { H5JsonProduct p -> p.linesByCode.a.sku == 'Z' }
        'a raw document reassigned'                  | { H5JsonProduct p -> p.raw = '{"b": 2}' }               | { H5JsonProduct p -> new JsonSlurper().parseText(p.raw) == [b: 2] }
        'a map set to null'                          | { H5JsonProduct p -> p.attributes = null }              | { H5JsonProduct p -> p.attributes == null }
    }

    void "#description with a flush and no save is written by the flush"() {
        given:
        Long id = saveProduct(fullProduct())

        when:
        List<String> updates = H5JsonProduct.withNewTransaction {
            H5JsonProduct product = H5JsonProduct.get(id)
            change.call(product)
            sqlCapture.clear()
            H5JsonProduct.withSession { Session session -> session.flush() }
            sqlCapture.updatesOf('h5json_product')
        }
        H5JsonProduct reloaded = reload(id)

        then: 'the flush, not the commit after it, writes the change'
        updates.size() == 1
        check(reloaded)
        reloaded.version == 1

        where:
        description                                  | change                                                  | check
        'a key of a map put in place'                | { H5JsonProduct p -> p.attributes.color = 'blue' }      | { H5JsonProduct p -> p.attributes.color == 'blue' }
        'an element added to a list in place'        | { H5JsonProduct p -> p.tags << 'c' }                    | { H5JsonProduct p -> p.tags == ['a', 'b', 'c'] }
        'a field of a plain object set in place'     | { H5JsonProduct p -> p.dimensions.width = 7 }           | { H5JsonProduct p -> p.dimensions.width == 7 }
        'a field of an object in a list set'         | { H5JsonProduct p -> p.lines[0].quantity = 5 }          | { H5JsonProduct p -> p.lines*.quantity == [5] }
    }

    void "an entity whose JSON values nobody changed is not updated by #operation"() {
        given:
        Long id = saveProduct(fullProduct())

        when: 'every value is read, as a view would, and the entity is flushed'
        sqlCapture.clear()
        H5JsonProduct.withNewTransaction {
            H5JsonProduct product = H5JsonProduct.get(id)
            assert product.attributes.color == 'red'
            assert product.dimensions.width == 2
            assert product.lines*.sku == ['A']
            assert product.linesByCode.a.quantity == 1
            operation == 'save' ? product.save(flush: true, failOnError: true) : H5JsonProduct.withSession { Session session -> session.flush() }
        }

        then:
        sqlCapture.updatesOf('h5json_product').isEmpty()
        reload(id).version == 0

        where:
        operation << ['save', 'flush']
    }

    void "an unchanged JSON value is not dirty, and one changed in place is dirty and keeps its persistent value"() {
        given:
        Long id = saveProduct(fullProduct())

        when:
        Map<String, Object> observed = H5JsonProduct.withNewTransaction {
            H5JsonProduct product = H5JsonProduct.get(id)
            Map<String, Object> before = [dirty: product.isDirty(), attributesDirty: product.isDirty('attributes'), names: product.dirtyPropertyNames]
            product.attributes.color = 'blue'
            product.dimensions.height = 30
            [
                    before          : before,
                    dirty           : product.isDirty(),
                    attributesDirty : product.isDirty('attributes'),
                    dimensionsDirty : product.isDirty('dimensions'),
                    tagsDirty       : product.isDirty('tags'),
                    names           : product.dirtyPropertyNames.sort(),
                    persistentColor : product.getPersistentValue('attributes').color,
                    persistentHeight: product.getPersistentValue('dimensions').height,
                    hasChanged      : product.hasChanged('attributes'),
            ]
        }

        then: 'nothing is dirty after the load'
        observed.before == [dirty: false, attributesDirty: false, names: []]

        and: 'Hibernate compares the values with the copies it loaded'
        observed.dirty
        observed.attributesDirty
        observed.dimensionsDirty
        !observed.tagsDirty
        observed.names == ['attributes', 'dimensions']
        observed.persistentColor == 'red'
        observed.persistentHeight == 3

        and: 'no setter was called, so the change tracking of the entity itself does not see it'
        !observed.hasChanged
    }

    void "H2 stores a JSON value as a JSON document in a json column"() {
        given:
        Long id = saveProduct(attributes: [color: 'red', nested: [n: 1]], tags: ['a'], raw: '{"a": [1, 2]}')

        expect:
        columnsOf('H5JSON_PRODUCT').subMap(['ATTRIBUTES', 'TAGS', 'DIMENSIONS', 'RAW']).values()*.type.unique() == ['JSON']

        and: 'members of the documents can be read in SQL, so they are documents and not JSON strings'
        row("select (attributes).\"color\", attributes is json object, ((attributes).\"nested\").\"n\", tags is json array, (raw).\"a\" " +
                "from h5json_product where id = ${id}") == ['"red"', true, '1', true, '[1,2]']
    }

    void "a null JSON value is stored as SQL NULL, and an empty one as an empty document"() {
        given:
        Long id = saveProduct(attributes: null, tags: [], dimensions: null)

        expect:
        row("select attributes is null, cast(tags as varchar), dimensions is null from h5json_product where id = ${id}") == [true, '[]', true]
    }

    void "the type of the column of a JSON value is #expected when #mapping"() {
        expect:
        columnsOf('H5JSON_COLUMNS')[column].with { [it.type, it.length] } == expected

        where:
        mapping                                                     | column             || expected
        'the mapping names no sqlType'                              | 'PLAIN'            || ['JSON', 1_000_000_000]
        'the mapping names sqlType clob'                            | 'AS_CLOB'          || ['CHARACTER LARGE OBJECT', Long.MAX_VALUE]
        'the mapping names sqlType varchar(1000)'                   | 'AS_VARCHAR'       || ['CHARACTER VARYING', 1000]
        'a raw document has a maxSize constraint'                   | 'RAW_WITH_MAX_SIZE'|| ['JSON', 1_000_000_000]
        'the mapping gives the column a length'                     | 'WITH_LENGTH'      || ['JSON', 1_000_000_000]
    }

    void "a JSON value in a column whose sqlType the mapping names is stored as its text and reads back"() {
        given:
        Long id = H5JsonColumns.withNewTransaction {
            new H5JsonColumns(plain: [a: 1], asClob: [b: [2]], asVarchar: [c: 'd'], rawWithMaxSize: '{"e":5}', withLength: [f: true])
                    .save(flush: true, failOnError: true).id
        }

        when:
        H5JsonColumns loaded = H5JsonColumns.withNewSession { H5JsonColumns.get(id) }

        then:
        loaded.plain == [a: 1]
        loaded.asClob == [b: [2]]
        loaded.asVarchar == [c: 'd']
        new JsonSlurper().parseText(loaded.rawWithMaxSize) == [e: 5]
        loaded.withLength == [f: true]
        row("select as_clob, as_varchar from h5json_columns where id = ${id}") == ['{"b":[2]}', '{"c":"d"}']
    }

    void "a maxSize constraint on a raw JSON document validates the length of its text"() {
        expect:
        H5JsonColumns.withNewSession {
            !new H5JsonColumns(rawWithMaxSize: '{"a":"' + 'x' * 200 + '"}').validate(['rawWithMaxSize']) &&
                    new H5JsonColumns(rawWithMaxSize: '{"a":"x"}').validate(['rawWithMaxSize'])
        }
    }

    void "a JSON value of a subclass in a table-per-hierarchy mapping is stored, read back and changed in place"() {
        given:
        Long id = H5JsonCar.withNewTransaction {
            new H5JsonCar(name: 'car', features: [seats: 4, extras: ['radio']]).save(flush: true, failOnError: true).id
        }
        H5JsonVehicle.withNewTransaction {
            new H5JsonVehicle(name: 'vehicle').save(flush: true, failOnError: true)
        }

        when:
        H5JsonCar.withNewTransaction {
            H5JsonCar car = H5JsonCar.get(id)
            car.features.extras << 'heating'
            H5JsonCar.withSession { Session session -> session.flush() }
        }
        H5JsonCar loaded = H5JsonCar.withNewSession { H5JsonCar.get(id) }

        then:
        loaded.features == [seats: 4, extras: ['radio', 'heating']]
        loaded.version == 1
        H5JsonVehicle.withNewSession { H5JsonVehicle.findByName('vehicle') }.with { !(it instanceof H5JsonCar) }
        columnsOf('H5JSON_VEHICLE').FEATURES.with { it.type == 'JSON' && it.nullable }
    }

    void "a JSON value of an embedded component is stored, read back and changed in place"() {
        given:
        Long id = H5JsonShipment.withNewTransaction {
            new H5JsonShipment(name: 'shipment', address: new H5JsonAddress(street: 'Main', geo: [lat: 1.5, tags: ['x']]))
                    .save(flush: true, failOnError: true).id
        }

        when:
        H5JsonShipment loaded = H5JsonShipment.withNewSession { H5JsonShipment.get(id) }

        then:
        loaded.address.street == 'Main'
        loaded.address.geo == [lat: 1.5d, tags: ['x']]
        columnsOf('H5JSON_SHIPMENT').ADDRESS_GEO.type == 'JSON'

        when:
        H5JsonShipment.withNewTransaction {
            H5JsonShipment shipment = H5JsonShipment.get(id)
            shipment.address.geo.tags << 'y'
            H5JsonShipment.withSession { Session session -> session.flush() }
        }

        then:
        H5JsonShipment.withNewSession { H5JsonShipment.get(id) }.with { it.address.geo.tags == ['x', 'y'] && it.version == 1 }
    }

    void "properties of the same name in two entities read back as their own declared types"() {
        given:
        Long productId = saveProduct(lines: [new H5JsonLine(sku: 'A', quantity: 1)])
        Long orderId = H5JsonOrder.withNewTransaction {
            new H5JsonOrder(lines: [[sku: 'A', quantity: 1]], attributes: [count: 1]).save(flush: true, failOnError: true).id
        }

        when:
        H5JsonProduct product = reload(productId)
        H5JsonOrder order = H5JsonOrder.withNewSession { H5JsonOrder.get(orderId) }

        then:
        product.lines[0] instanceof H5JsonLine
        order.lines[0] instanceof Map
        order.lines == [[sku: 'A', quantity: 1]]
        order.attributes == [count: 1]
    }

    void "two entities loaded with the same document do not share the value"() {
        given:
        Long first = saveProduct(attributes: [color: 'red'])
        Long second = saveProduct(attributes: [color: 'red'])

        when:
        sqlCapture.clear()
        H5JsonProduct.withNewTransaction {
            H5JsonProduct.get(first).attributes.color = 'blue'
            H5JsonProduct.get(second)
            H5JsonProduct.withSession { Session session -> session.flush() }
        }

        then:
        sqlCapture.updatesOf('h5json_product').size() == 1
        reload(first).attributes == [color: 'blue']
        reload(second).attributes == [color: 'red']
    }

    void "a value saved once and changed in place before the next flush is written again"() {
        given: 'a value that is the very instance the entity was saved with'
        Map<String, Object> attributes = [color: 'red']

        when:
        Long id = H5JsonProduct.withNewTransaction {
            H5JsonProduct product = new H5JsonProduct(name: 'product', attributes: attributes).save(flush: true, failOnError: true)
            attributes.color = 'blue'
            H5JsonProduct.withSession { Session session -> session.flush() }
            product.id
        }

        then:
        reload(id).attributes == [color: 'blue']
        reload(id).version == 1
    }

    void "a detached entity whose JSON value was changed in place is written by #operation"() {
        given:
        Long id = saveProduct(fullProduct())
        H5JsonProduct detached = reload(id)
        detached.attributes.color = 'blue'

        when:
        sqlCapture.clear()
        H5JsonProduct.withNewTransaction {
            operation == 'merge' ? detached.merge(flush: true) : detached.save(flush: true)
        }

        then:
        sqlCapture.updatesOf('h5json_product').size() == 1
        reload(id).attributes.color == 'blue'
        reload(id).version == 1

        where:
        operation << ['save', 'merge']
    }

    void "a detached entity nobody changed is #outcome by #operation"() {
        given:
        Long id = saveProduct(fullProduct())
        H5JsonProduct detached = reload(id)

        when:
        sqlCapture.clear()
        H5JsonProduct.withNewTransaction {
            operation == 'merge' ? detached.merge(flush: true) : detached.save(flush: true)
        }

        then:
        sqlCapture.updatesOf('h5json_product').size() == updates
        reload(id).version == updates

        where:
        operation | updates | outcome
        'merge'   | 0       | 'not updated, as merge compares it with the state it loads'
        'save'    | 1       | 'updated, as the state its JSON values were loaded with is not known'
    }

    void "lastUpdated is written when only a JSON value changed in place, with dynamic update"() {
        given:
        Long id = H5JsonStamped.withNewTransaction {
            new H5JsonStamped(attributes: [color: 'red']).save(flush: true, failOnError: true).id
        }
        Date before = H5JsonStamped.withNewSession { H5JsonStamped.get(id).lastUpdated }
        sleep(20)

        when:
        sqlCapture.clear()
        H5JsonStamped.withNewTransaction {
            H5JsonStamped.get(id).attributes.color = 'blue'
            H5JsonStamped.withSession { Session session -> session.flush() }
        }
        H5JsonStamped loaded = H5JsonStamped.withNewSession { H5JsonStamped.get(id) }

        then:
        sqlCapture.updatesOf('h5json_stamped').size() == 1
        sqlCapture.updatesOf('h5json_stamped')[0].contains('last_updated=')
        loaded.attributes.color == 'blue'
        loaded.lastUpdated > before
        loaded.version == 1
    }

    void "a #kind declared with no mapping is stored as JSON and reads back as #expectedClass.simpleName"() {
        given:
        Long id = H5JsonDocument.withNewTransaction {
            new H5JsonDocument((property): value).save(flush: true, failOnError: true).id
        }

        when:
        def loaded = H5JsonDocument.withNewSession { H5JsonDocument.get(id) }[property]

        then:
        loaded.getClass() == expectedClass
        loaded.toString() == expected

        and:
        String columnName = property.replaceAll(/([A-Z])/, '_$1').toUpperCase()
        columnsOf('H5JSON_DOCUMENT')[columnName].type == 'JSON'

        where:
        kind                              | property  | value                                                       || expectedClass | expected
        'JSONObject'                      | 'jsonObject'  | new JSONObject('{"a":1,"nested":{"b":[1,2]},"none":null}') || JSONObject    | new JSONObject('{"a":1,"nested":{"b":[1,2]},"none":null}').toString()
        'JSONArray'                       | 'jsonArray'   | new JSONArray('[1,"two",{"three":3}]')                     || JSONArray     | '[1,"two",{"three":3}]'
        'JSONElement holding an object'   | 'jsonElement' | new JSONObject('{"a":1}')                                  || JSONObject    | '{"a":1}'
        'JSONElement holding an array'    | 'jsonElement' | new JSONArray('[1,2]')                                     || JSONArray     | '[1,2]'
    }

    void "a JSONObject and a JSONArray read back with their nested values as JSON elements"() {
        given:
        Long id = H5JsonDocument.withNewTransaction {
            new H5JsonDocument(jsonObject: new JSONObject('{"nested":{"b":[1,2]},"none":null}'), jsonArray: new JSONArray('[{"c":3},[4]]'))
                    .save(flush: true, failOnError: true).id
        }

        when:
        H5JsonDocument loaded = H5JsonDocument.withNewSession { H5JsonDocument.get(id) }

        then:
        loaded.jsonObject.nested instanceof JSONObject
        loaded.jsonObject.nested.b instanceof JSONArray
        loaded.jsonObject.containsKey('none')
        loaded.jsonObject.none == null
        loaded.jsonArray[0] instanceof JSONObject
        loaded.jsonArray[1] instanceof JSONArray
    }

    void "#description of a JSON element is written by a flush"() {
        given:
        Long id = H5JsonDocument.withNewTransaction {
            new H5JsonDocument(jsonObject: new JSONObject('{"a":1}'), jsonArray: new JSONArray('[1,2]'), jsonElement: new JSONObject('{"e":1}'))
                    .save(flush: true, failOnError: true).id
        }

        when:
        H5JsonDocument.withNewTransaction {
            change.call(H5JsonDocument.get(id))
            H5JsonDocument.withSession { Session session -> session.flush() }
        }
        H5JsonDocument loaded = H5JsonDocument.withNewSession { H5JsonDocument.get(id) }

        then:
        check(loaded)
        loaded.version == 1

        where:
        description                     | change                                                      | check
        'a key put in a JSONObject'     | { H5JsonDocument d -> d.jsonObject.put('a', 2) }                | { H5JsonDocument d -> d.jsonObject.a == 2 }
        'an element added to JSONArray' | { H5JsonDocument d -> d.jsonArray.add(3) }                      | { H5JsonDocument d -> d.jsonArray == new JSONArray('[1,2,3]') }
        'a key put in a JSONElement'    | { H5JsonDocument d -> ((JSONObject) d.jsonElement).put('f', 2) } | { H5JsonDocument d -> d.jsonElement == new JSONObject('{"e":1,"f":2}') }
    }

    void "an unchanged JSON element is not updated"() {
        given:
        Long id = H5JsonDocument.withNewTransaction {
            new H5JsonDocument(jsonObject: new JSONObject('{"a":1,"b":{"c":[1,2]}}'), jsonArray: new JSONArray('[1,{"x":2}]'), jsonElement: new JSONArray('[3]'))
                    .save(flush: true, failOnError: true).id
        }

        when:
        sqlCapture.clear()
        H5JsonDocument.withNewTransaction {
            H5JsonDocument document = H5JsonDocument.get(id)
            assert document.jsonObject.b.c == new JSONArray('[1,2]')
            H5JsonDocument.withSession { Session session -> session.flush() }
        }

        then:
        sqlCapture.updatesOf('h5json_document').isEmpty()
    }

    void "a JSONObject property whose mapping names another type is not stored as JSON"() {
        expect:
        !columnsOf('H5JSON_DOCUMENT').containsKey('MAPPED_AS_TEXT')
        !tables().any { it.contains('MAPPED_AS_TEXT') }
    }

    private Map<String, Object> fullProduct() {
        [
                attributes : [color: 'red', spec: [weight: 1]],
                tags       : ['a', 'b'],
                labels     : ['x'] as Set,
                dimensions : new H5JsonDimensions(width: 2, height: 3, unit: 'cm'),
                lines      : [new H5JsonLine(sku: 'A', quantity: 1)],
                linesByCode: [a: new H5JsonLine(sku: 'A', quantity: 1)],
                raw        : '{"a": 1}',
        ]
    }

    private Long saveProduct(Map<String, Object> values) {
        H5JsonProduct.withNewTransaction {
            H5JsonProduct product = new H5JsonProduct(name: 'product')
            values.each { String name, Object value -> product[name] = value }
            product.save(flush: true, failOnError: true).id
        }
    }

    private H5JsonProduct reload(Long id) {
        H5JsonProduct.withNewSession { H5JsonProduct.get(id) }
    }

    private List<Object> row(String sql) {
        List<Object> values = []
        jdbc { Connection connection ->
            connection.createStatement().withCloseable {
                ResultSet rs = it.executeQuery(sql)
                assert rs.next()
                for (int i = 1; i <= rs.metaData.columnCount; i++) {
                    Object value = rs.getObject(i)
                    values << (value instanceof Boolean || value == null ? value : rs.getString(i))
                }
            }
        }
        values
    }

    private Map<String, Map<String, Object>> columnsOf(String table) {
        Map<String, Map<String, Object>> columns = [:]
        jdbc { Connection connection ->
            connection.createStatement().withCloseable {
                ResultSet rs = it.executeQuery("select column_name, data_type, character_maximum_length, is_nullable " +
                        "from information_schema.columns where table_name = '${table}'")
                while (rs.next()) {
                    columns[rs.getString(1)] = [type: rs.getString(2), length: rs.getObject(3), nullable: rs.getString(4) == 'YES']
                }
            }
        }
        columns
    }

    private List<String> tables() {
        List<String> names = []
        jdbc { Connection connection ->
            connection.createStatement().withCloseable {
                ResultSet rs = it.executeQuery("select table_name from information_schema.tables where table_schema = 'PUBLIC'")
                while (rs.next()) {
                    names << rs.getString(1)
                }
            }
        }
        names
    }

    private void jdbc(Closure work) {
        H5JsonProduct.withNewSession { Session session ->
            session.doWork(work as Work)
        }
    }

    static class SqlCapture implements StatementInspector {

        final List<String> statements = Collections.synchronizedList(new ArrayList<String>())

        @Override
        String inspect(String sql) {
            statements.add(sql)
            sql
        }

        void clear() {
            statements.clear()
        }

        List<String> updatesOf(String table) {
            statements.findAll { it.toLowerCase().startsWith("update ${table} ") }
        }
    }
}

@Entity
class H5JsonProduct {

    String name
    Map<String, Object> attributes
    List<String> tags
    Set<String> labels
    H5JsonDimensions dimensions
    List<H5JsonLine> lines
    Map<String, H5JsonLine> linesByCode
    String raw

    static constraints = {
        attributes nullable: true
        tags nullable: true
        labels nullable: true
        dimensions nullable: true
        lines nullable: true
        linesByCode nullable: true
        raw nullable: true
    }

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        labels type: 'json'
        dimensions type: 'json'
        lines type: 'json'
        linesByCode type: 'json'
        raw type: 'json'
    }
}

class H5JsonDimensions {
    BigDecimal width
    Integer height
    String unit
}

class H5JsonLine {
    String sku
    int quantity
}

@Entity
class H5JsonOrder {

    List<Map<String, Object>> lines
    Map<String, Integer> attributes

    static mapping = {
        lines type: 'json'
        attributes type: 'JSON'
    }
}

@Entity
class H5JsonVehicle {
    String name
}

@Entity
class H5JsonCar extends H5JsonVehicle {

    Map<String, Object> features

    static mapping = {
        features type: 'json'
    }
}

@Entity
class H5JsonShipment {

    String name
    H5JsonAddress address

    static embedded = ['address']
}

class H5JsonAddress {

    String street
    Map<String, Object> geo

    static mapping = {
        geo type: 'json'
    }
}

@Entity
class H5JsonDocument {

    JSONObject jsonObject
    JSONArray jsonArray
    JSONElement jsonElement
    JSONObject mappedAsText

    static constraints = {
        jsonObject nullable: true
        jsonArray nullable: true
        jsonElement nullable: true
        mappedAsText nullable: true
    }

    static mapping = {
        mappedAsText type: 'text'
    }
}

@Entity
class H5JsonStamped {

    Map<String, Object> attributes
    Date lastUpdated

    static mapping = {
        attributes type: 'json'
        dynamicUpdate true
    }
}

@Entity
class H5JsonColumns {

    Map<String, Object> plain
    Map<String, Object> asClob
    Map<String, Object> asVarchar
    String rawWithMaxSize
    Map<String, Object> withLength

    static constraints = {
        plain nullable: true
        asClob nullable: true
        asVarchar nullable: true
        rawWithMaxSize nullable: true, maxSize: 100
        withLength nullable: true
    }

    static mapping = {
        plain type: 'json'
        asClob type: 'json', sqlType: 'clob'
        asVarchar type: 'json', sqlType: 'varchar(1000)'
        rawWithMaxSize type: 'json'
        withLength type: 'json', length: 20
    }
}
