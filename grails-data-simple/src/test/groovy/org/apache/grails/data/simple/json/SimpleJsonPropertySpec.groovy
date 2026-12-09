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
package org.apache.grails.data.simple.json

import spock.lang.AutoCleanup
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.web.json.JSONArray
import org.grails.web.json.JSONElement
import org.grails.web.json.JSONObject

/**
 * A property stored as JSON in the in-memory datastore that unit tests run against: what is saved is written to
 * JSON and what is loaded is read from it, so a test sees the values a database with a JSON column gives back.
 */
class SimpleJsonPropertySpec extends Specification {

    private static final Date NOW = new Date(1_700_000_000_000L)

    @AutoCleanup
    SimpleMapDatastore datastore

    void setup() {
        datastore = open([:])
    }

    void '#description is written as JSON and read back in a new session as a value of its own'() {
        given:
        SimpleJsonProduct product = saved((property): value)

        when:
        SimpleJsonProduct loaded = load(product.id)

        then:
        comparable(loaded[property]) == expected
        type == null || type.isInstance(loaded[property])
        value == null || value instanceof String || !loaded[property].is(product[property])

        where:
        description                         | property      | value                                                     || expected                                       | type
        'a map'                             | 'attributes'  | [color: 'red', size: 3]                                   || [color: 'red', size: 3]                        | Map
        'a map with nested maps and lists'  | 'attributes'  | [nested: [x: [1, 2]], rows: [[a: 1]]]                     || [nested: [x: [1, 2]], rows: [[a: 1]]]          | Map
        'an empty map'                      | 'attributes'  | [:]                                                       || [:]                                            | Map
        'a null map'                        | 'attributes'  | null                                                      || null                                           | null
        'a list of strings'                 | 'tags'        | ['a', 'b']                                                || ['a', 'b']                                     | List
        'an empty list'                     | 'tags'        | []                                                        || []                                             | List
        'a null list'                       | 'tags'        | null                                                      || null                                           | null
        'a set of strings'                  | 'labels'      | ['x', 'y'] as Set                                         || ['x', 'y'] as Set                              | Set
        'a plain object'                    | 'dimensions'  | new SimpleJsonDimensions(width: 1, height: 2)             || [width: 1, height: 2]                          | SimpleJsonDimensions
        'a list of plain objects'           | 'lines'       | [line('s1', 1), line('s2', 2)]                            || [line('s1', 1), line('s2', 2)]                 | List
        'a map of plain objects'            | 'linesByCode' | [c1: line('s1', 1)]                                       || [c1: line('s1', 1)]                            | Map
        'a String holding the JSON text'    | 'raw'         | '{"k": 1}'                                                || '{"k": 1}'                                     | String
        'a JSONObject without a mapping'    | 'doc'         | new JSONObject('{"a":1,"n":{"b":[1,2]}}')                 || new JSONObject('{"a":1,"n":{"b":[1,2]}}')      | JSONObject
        'a JSONArray without a mapping'     | 'docs'        | new JSONArray('[1,{"c":2}]')                              || new JSONArray('[1,{"c":2}]')                   | JSONArray
        'a JSONElement holding an object'   | 'element'     | new JSONObject('{"e":1}')                                 || new JSONObject('{"e":1}')                      | JSONObject
        'a JSONElement holding an array'    | 'element'     | new JSONArray('[1,2]')                                    || new JSONArray('[1,2]')                         | JSONArray
    }

    void 'a value comes back with the type JSON gives #description'() {
        given:
        SimpleJsonProduct product = saved(attributes: [value: value])

        when:
        Map<String, Object> attributes = load(product.id).attributes

        then:
        attributes.containsKey('value')
        attributes.value == expected
        attributes.value?.getClass() == type

        where:
        description     | value                            || expected                         | type
        'a date'        | NOW                              || NOW.time                         | Long
        'an enum'       | SimpleJsonKind.LARGE             || 'LARGE'                          | String
        'an int'        | 3                                || 3                                | Integer
        'a long'        | 12_345_678_901L                  || 12_345_678_901L                  | Long
        'a big integer' | 123456789012345678901234567890G  || 123456789012345678901234567890G  | BigInteger
        'a double'      | 1.5d                             || 1.5d                             | Double
        'a big decimal' | 9.75G                            || 9.75d                            | Double
        'a boolean'     | true                             || true                             | Boolean
        'null'          | null                             || null                             | null
    }

    void 'the elements of a collection or document come back as the declared or JSON types'() {
        given:
        SimpleJsonProduct product = saved(
                labels: ['x'] as Set,
                lines: [line('s1', 1)],
                linesByCode: [c1: line('s2', 2)],
                attributes: [nested: [x: [1]]],
                doc: new JSONObject('{"n":{"b":[1]}}'),
                docs: new JSONArray('[{"c":2},[3]]'))

        when:
        SimpleJsonProduct loaded = load(product.id)

        then:
        loaded.labels instanceof Set
        loaded.lines*.getClass() == [SimpleJsonLine]
        loaded.linesByCode.values()*.getClass() == [SimpleJsonLine]
        loaded.attributes.nested instanceof Map
        loaded.attributes.nested.x instanceof List
        loaded.doc.get('n') instanceof JSONObject
        loaded.doc.getJSONObject('n').get('b') instanceof JSONArray
        loaded.docs.get(0) instanceof JSONObject
        loaded.docs.get(1) instanceof JSONArray
    }

    void 'changing a #description after the save changes nothing stored'() {
        given:
        SimpleJsonProduct product = saved((property): value)

        when:
        change(product)

        then:
        comparable(load(product.id)[property]) == expected

        where:
        description             | property      | value                                          | change                                               || expected
        'map'                   | 'attributes'  | [color: 'red']                                 | { SimpleJsonProduct p -> p.attributes.color = 'blue' } || [color: 'red']
        'nested map'            | 'attributes'  | [nested: [x: 1]]                               | { SimpleJsonProduct p -> p.attributes.nested.x = 2 }  || [nested: [x: 1]]
        'list'                  | 'tags'        | ['a']                                          | { SimpleJsonProduct p -> p.tags << 'b' }              || ['a']
        'set'                   | 'labels'      | ['x'] as Set                                   | { SimpleJsonProduct p -> p.labels << 'y' }            || ['x'] as Set
        'plain object'          | 'dimensions'  | new SimpleJsonDimensions(width: 1, height: 2)  | { SimpleJsonProduct p -> p.dimensions.width = 5 }     || [width: 1, height: 2]
        'list of plain objects' | 'lines'       | [line('s1', 1)]                                | { SimpleJsonProduct p -> p.lines[0].quantity = 5 }    || [line('s1', 1)]
        'map of plain objects'  | 'linesByCode' | [c1: line('s1', 1)]                            | { SimpleJsonProduct p -> p.linesByCode.c1.sku = 's9' } || [c1: line('s1', 1)]
        'JSONObject'            | 'doc'         | new JSONObject('{"a":1}')                      | { SimpleJsonProduct p -> p.doc.put('a', 2) }          || new JSONObject('{"a":1}')
        'JSONArray'             | 'docs'        | new JSONArray('[1]')                           | { SimpleJsonProduct p -> p.docs.add(2) }              || new JSONArray('[1]')
        'JSONElement'           | 'element'     | new JSONObject('{"a":1}')                      | { SimpleJsonProduct p -> ((JSONObject) p.element).put('a', 2) } || new JSONObject('{"a":1}')
    }

    void 'two loads in two sessions give #property values of their own'() {
        given:
        SimpleJsonProduct product = saved(everything())

        when:
        SimpleJsonProduct first = load(product.id)
        SimpleJsonProduct second = load(product.id)

        then:
        first[property] != null
        !first[property].is(second[property])
        comparable(first[property]) == comparable(second[property])

        when: 'the value of one load is changed in place'
        change(first)

        then: 'the other load keeps its own'
        comparable(second[property]) == comparable(load(product.id)[property])
        comparable(first[property]) != comparable(second[property])

        where:
        property      | change
        'attributes'  | { SimpleJsonProduct p -> p.attributes.color = 'blue' }
        'tags'        | { SimpleJsonProduct p -> p.tags << 'c' }
        'labels'      | { SimpleJsonProduct p -> p.labels << 'z' }
        'dimensions'  | { SimpleJsonProduct p -> p.dimensions.width = 9 }
        'lines'       | { SimpleJsonProduct p -> p.lines[0].quantity = 9 }
        'linesByCode' | { SimpleJsonProduct p -> p.linesByCode.c1.quantity = 9 }
        'doc'         | { SimpleJsonProduct p -> p.doc.put('a', 9) }
        'docs'        | { SimpleJsonProduct p -> p.docs.add(9) }
        'element'     | { SimpleJsonProduct p -> ((JSONObject) p.element).put('e', 9) }
    }

    void 'a #description changed in place is saved by save(flush: true)'() {
        given:
        SimpleJsonProduct product = saved(everything())

        when:
        SimpleJsonProduct.withNewSession {
            SimpleJsonProduct loaded = SimpleJsonProduct.get(product.id)
            change(loaded)
            loaded.save(flush: true)
        }
        SimpleJsonProduct reloaded = load(product.id)

        then:
        comparable(reloaded[property]) == expected
        reloaded.version == product.version + 1

        where:
        description            | property      | change                                                          || expected
        'map'                  | 'attributes'  | { SimpleJsonProduct p -> p.attributes.color = 'blue' }          || [color: 'blue', size: 3]
        'nested map'           | 'attributes'  | { SimpleJsonProduct p -> p.attributes.size = [x: 1] }           || [color: 'red', size: [x: 1]]
        'list'                 | 'tags'        | { SimpleJsonProduct p -> p.tags << 'c' }                        || ['a', 'b', 'c']
        'set'                  | 'labels'      | { SimpleJsonProduct p -> p.labels.remove('x') }                 || ['y'] as Set
        'plain object'         | 'dimensions'  | { SimpleJsonProduct p -> p.dimensions.width = 9 }               || [width: 9, height: 2]
        'list of objects'      | 'lines'       | { SimpleJsonProduct p -> p.lines[0].quantity = 9 }              || [line('s1', 9)]
        'map of objects'       | 'linesByCode' | { SimpleJsonProduct p -> p.linesByCode.c2 = line('s2', 2) }    || [c1: line('s1', 1), c2: line('s2', 2)]
        'JSONObject'           | 'doc'         | { SimpleJsonProduct p -> p.doc.put('a', 2) }                    || new JSONObject('{"a":2}')
        'JSONArray'            | 'docs'        | { SimpleJsonProduct p -> p.docs.add(3) }                        || new JSONArray('[1,3]')
        'JSONElement'          | 'element'     | { SimpleJsonProduct p -> ((JSONObject) p.element).put('f', 2) } || new JSONObject('{"e":1,"f":2}')
    }

    void 'a property stored as JSON is saved when #description as a String property is'() {
        given: 'the datastore saves a String property set to another value only when the entity is saved'
        SimpleJsonProduct product = saved(everything())

        when:
        SimpleJsonProduct.withNewSession { session ->
            SimpleJsonProduct loaded = SimpleJsonProduct.get(product.id)
            change(loaded)
            if (save) {
                loaded.save(flush: true)
            }
            else {
                session.flush()
            }
        }
        SimpleJsonProduct reloaded = load(product.id)

        then:
        comparable(reloaded[property]) == expected
        reloaded.version == product.version + versionIncrement

        where:
        description                                    | change                                                 | save  | property     || expected                  | versionIncrement
        'a String set to another value and flushed'    | { SimpleJsonProduct p -> p.name = 'changed' }          | false | 'name'       || 'product'                 | 0
        'a map changed in place and flushed'           | { SimpleJsonProduct p -> p.attributes.color = 'blue' } | false | 'attributes' || [color: 'red', size: 3]   | 0
        'nothing changed and flushed'                  | { SimpleJsonProduct p -> }                             | false | 'attributes' || [color: 'red', size: 3]   | 0
        'a String set to another value and saved'      | { SimpleJsonProduct p -> p.name = 'changed' }          | true  | 'name'       || 'changed'                 | 1
        'a map changed in place and saved'             | { SimpleJsonProduct p -> p.attributes.color = 'blue' } | true  | 'attributes' || [color: 'blue', size: 3]  | 1
        'nothing changed and saved'                    | { SimpleJsonProduct p -> }                             | true  | 'attributes' || [color: 'red', size: 3]   | 1
    }

    void 'when an explicit save does not mark the entity dirty, #description'() {
        given:
        datastore.close()
        datastore = open([(Settings.SETTING_MARK_DIRTY): false])
        SimpleJsonProduct product = saved(everything())

        when:
        SimpleJsonProduct.withNewSession {
            SimpleJsonProduct loaded = SimpleJsonProduct.get(product.id)
            change(loaded)
            loaded.save(flush: true)
        }
        SimpleJsonProduct reloaded = load(product.id)

        then:
        comparable(reloaded[property]) == expected
        reloaded.version == product.version + versionIncrement

        where:
        description                                   | property      | change                                                          || expected                     | versionIncrement
        'an entity with nothing changed is not saved' | 'dimensions'  | { SimpleJsonProduct p -> }                                      || [width: 1, height: 2]        | 0
        'a map set to an equal map is not saved'      | 'attributes'  | { SimpleJsonProduct p -> p.attributes = [color: 'red', size: 3] } || [color: 'red', size: 3]    | 0
        'a String set to another value is saved'      | 'name'        | { SimpleJsonProduct p -> p.name = 'changed' }                   || 'changed'                    | 1
        'a map changed in place is saved'             | 'attributes'  | { SimpleJsonProduct p -> p.attributes.color = 'blue' }          || [color: 'blue', size: 3]     | 1
        'a list changed in place is saved'            | 'tags'        | { SimpleJsonProduct p -> p.tags << 'c' }                        || ['a', 'b', 'c']              | 1
        'a set changed in place is saved'             | 'labels'      | { SimpleJsonProduct p -> p.labels << 'z' }                      || ['x', 'y', 'z'] as Set       | 1
        'a plain object changed in place is saved'    | 'dimensions'  | { SimpleJsonProduct p -> p.dimensions.height = 7 }             || [width: 1, height: 7]        | 1
        'a list of objects changed in place is saved' | 'lines'       | { SimpleJsonProduct p -> p.lines[0].sku = 's9' }                || [line('s9', 1)]              | 1
        'a map of objects changed in place is saved'  | 'linesByCode' | { SimpleJsonProduct p -> p.linesByCode.c1.quantity = 4 }        || [c1: line('s1', 4)]          | 1
        'a JSONObject changed in place is saved'      | 'doc'         | { SimpleJsonProduct p -> p.doc.put('a', 2) }                    || new JSONObject('{"a":2}')    | 1
        'a JSONArray changed in place is saved'       | 'docs'        | { SimpleJsonProduct p -> p.docs.add(3) }                        || new JSONArray('[1,3]')       | 1
        'a JSON text set to another is saved'         | 'raw'         | { SimpleJsonProduct p -> p.raw = '{"k":2}' }                    || '{"k":2}'                    | 1
    }

    void 'a property changed in place is dirty once the entity is saved, with the loaded value as its persistent value, when markDirty is #markDirty'() {
        given:
        datastore.close()
        datastore = open([(Settings.SETTING_MARK_DIRTY): markDirty])
        SimpleJsonProduct product = saved(everything())

        when:
        Map<String, Object> state = SimpleJsonProduct.withNewSession { session ->
            SimpleJsonProduct loaded = SimpleJsonProduct.get(product.id)
            loaded.attributes.color = 'blue'
            Map<String, Object> result = [beforeSave: loaded.isDirty('attributes')]
            loaded.save()
            result.afterSave = loaded.isDirty('attributes')
            result.dirtyNames = loaded.dirtyPropertyNames
            result.persistentValue = loaded.getPersistentValue('attributes')
            result.currentValue = loaded.attributes
            session.flush()
            result.afterFlush = loaded.isDirty('attributes')
            result
        }

        then: 'a change in place is not seen before the save, as the entity tracks only the properties set'
        !state.beforeSave

        and:
        state.afterSave
        state.dirtyNames == ['attributes']
        state.persistentValue == [color: 'red', size: 3]
        state.currentValue == [color: 'blue', size: 3]
        !state.afterFlush
        load(product.id).attributes == [color: 'blue', size: 3]

        where:
        markDirty << [true, false]
    }

    void 'a value set to null is stored as null'() {
        given:
        SimpleJsonProduct product = saved(everything())

        when:
        SimpleJsonProduct.withNewSession {
            SimpleJsonProduct loaded = SimpleJsonProduct.get(product.id)
            loaded.attributes = null
            loaded.dimensions = null
            loaded.doc = null
            loaded.save(flush: true)
        }
        SimpleJsonProduct reloaded = load(product.id)

        then:
        reloaded.attributes == null
        reloaded.dimensions == null
        reloaded.doc == null
        reloaded.tags == ['a', 'b']
    }

    void 'a JSON property declared by a parent entity and one declared by its child are stored as JSON'() {
        given:
        Map<String, Object> settings = [s: 1]
        List<String> notes = ['n']
        SimpleJsonChild child = new SimpleJsonChild(settings: settings, notes: notes)
        SimpleJsonParent parent = new SimpleJsonParent(settings: [p: 1])
        SimpleJsonChild.withNewSession {
            child.save(flush: true, failOnError: true)
            parent.save(flush: true, failOnError: true)
        }

        when:
        settings.s = 2
        notes << 'm'
        SimpleJsonChild asChild = SimpleJsonChild.withNewSession { SimpleJsonChild.get(child.id) }
        SimpleJsonParent asParent = SimpleJsonChild.withNewSession { SimpleJsonParent.get(child.id) }

        then:
        asChild.settings == [s: 1]
        asChild.notes == ['n']
        asParent instanceof SimpleJsonChild
        asParent.settings == [s: 1]
        ((SimpleJsonChild) asParent).notes == ['n']
        !asChild.settings.is(asParent.settings)
        SimpleJsonChild.withNewSession { SimpleJsonParent.get(parent.id).settings } == [p: 1]

        when: 'both are changed in place through the parent class'
        SimpleJsonChild.withNewSession {
            SimpleJsonChild loaded = (SimpleJsonChild) SimpleJsonParent.get(child.id)
            loaded.settings.s = 3
            loaded.notes << 'o'
            loaded.save(flush: true)
        }
        SimpleJsonChild reloaded = SimpleJsonChild.withNewSession { SimpleJsonChild.get(child.id) }

        then:
        reloaded.settings == [s: 3]
        reloaded.notes == ['n', 'o']

        and: 'a query of either class finds the documents'
        SimpleJsonChild.withNewSession { SimpleJsonParent.withCriteria { isNotNull('settings') }*.id.sort() } == [child.id, parent.id].sort()
        SimpleJsonChild.withNewSession { SimpleJsonParent.findAllBySettings([s: 3])*.id } == [child.id]
        SimpleJsonChild.withNewSession { SimpleJsonChild.findAllByNotes(['n', 'o'])*.id } == [child.id]
    }

    void 'two entities saved with the same value share no state'() {
        given:
        Map<String, Object> attributes = [a: 1]
        SimpleJsonProduct product = new SimpleJsonProduct(name: 'product', attributes: attributes)
        SimpleJsonOther other = new SimpleJsonOther(attributes: attributes)
        SimpleJsonProduct.withNewSession {
            product.save(flush: true, failOnError: true)
            other.save(flush: true, failOnError: true)
        }

        when:
        attributes.a = 2
        List<Map<String, Object>> loaded = SimpleJsonProduct.withNewSession {
            [SimpleJsonProduct.get(product.id).attributes, SimpleJsonOther.get(other.id).attributes]
        }

        then:
        loaded == [[a: 1], [a: 1]]
        !loaded[0].is(loaded[1])
    }

    void 'a JSON property of an embedded object is stored as JSON'() {
        given:
        Map<String, Object> extras = [e: 1]
        SimpleJsonHolder holder = new SimpleJsonHolder(address: new SimpleJsonAddress(city: 'c', extras: extras))
        SimpleJsonHolder.withNewSession { holder.save(flush: true, failOnError: true) }

        when:
        extras.e = 2
        SimpleJsonHolder first = SimpleJsonHolder.withNewSession { SimpleJsonHolder.get(holder.id) }
        SimpleJsonHolder second = SimpleJsonHolder.withNewSession { SimpleJsonHolder.get(holder.id) }

        then:
        first.address.city == 'c'
        first.address.extras == [e: 1]
        !first.address.extras.is(second.address.extras)

        when: 'it is changed in place and saved'
        SimpleJsonHolder.withNewSession {
            SimpleJsonHolder loaded = SimpleJsonHolder.get(holder.id)
            loaded.address.extras.e = 3
            loaded.save(flush: true)
        }

        then:
        SimpleJsonHolder.withNewSession { SimpleJsonHolder.get(holder.id).address.extras } == [e: 3]
    }

    void 'a property stored as JSON that an event of the domain class changes in place is saved as JSON'() {
        given:
        Map<String, Object> attributes = [color: 'red']
        SimpleJsonAudited audited = new SimpleJsonAudited(attributes: attributes)
        SimpleJsonAudited.withNewSession { audited.save(flush: true, failOnError: true) }

        when: 'the map that was saved is changed afterwards'
        attributes.color = 'green'

        then: 'what beforeInsert changed is stored, and nothing after'
        SimpleJsonAudited.withNewSession { SimpleJsonAudited.get(audited.id).attributes } == [color: 'red', inserted: true]

        when:
        SimpleJsonAudited.withNewSession {
            SimpleJsonAudited loaded = SimpleJsonAudited.get(audited.id)
            loaded.name = 'changed'
            loaded.save(flush: true)
        }

        then: 'what beforeUpdate changed is stored, and found as the new document'
        SimpleJsonAudited.withNewSession { SimpleJsonAudited.get(audited.id).attributes } == [color: 'red', inserted: true, updates: 1]
        SimpleJsonAudited.withNewSession { SimpleJsonAudited.findAllByAttributes([color: 'red', inserted: true, updates: 1])*.id } == [audited.id]
    }

    void 'a JSON type of Grails whose mapping names another type is kept as the datastore keeps any other map'() {
        given:
        JSONObject original = new JSONObject('{"o":{"p":1}}')
        SimpleJsonProduct product = saved(textDoc: original)

        when: 'the object that was saved is changed afterwards'
        original.put('top', 1)
        original.getJSONObject('o').put('p', 2)
        JSONObject first = load(product.id).textDoc
        JSONObject second = load(product.id).textDoc

        then: 'the change shows, as the entry keeps the object saved and not a JSON document'
        first == new JSONObject('{"top":1,"o":{"p":2}}')
        !first.is(original)
        first.getJSONObject('o').is(original.getJSONObject('o'))
        first.getJSONObject('o').is(second.getJSONObject('o'))

        when: 'a load is changed in place and saved'
        SimpleJsonProduct.withNewSession {
            SimpleJsonProduct loaded = SimpleJsonProduct.get(product.id)
            loaded.textDoc.put('q', 3)
            loaded.save(flush: true)
        }

        then:
        load(product.id).textDoc == new JSONObject('{"q":3,"top":1,"o":{"p":2}}')
    }

    private SimpleMapDatastore open(Map<String, Object> configuration) {
        new SimpleMapDatastore(DatastoreUtils.createPropertyResolver(configuration), new DefaultApplicationEventPublisher(),
                SimpleJsonProduct, SimpleJsonOther, SimpleJsonParent, SimpleJsonChild, SimpleJsonHolder, SimpleJsonAudited)
    }

    private static SimpleJsonProduct saved(Map<String, Object> properties) {
        SimpleJsonProduct product = new SimpleJsonProduct([name: 'product'] + properties)
        SimpleJsonProduct.withNewSession {
            product.save(flush: true, failOnError: true)
        }
        product
    }

    private static SimpleJsonProduct load(Serializable id) {
        SimpleJsonProduct.withNewSession { SimpleJsonProduct.get(id) }
    }

    private static Map<String, Object> everything() {
        [
                attributes : [color: 'red', size: 3],
                tags       : ['a', 'b'],
                labels     : ['x', 'y'] as Set,
                dimensions : new SimpleJsonDimensions(width: 1, height: 2),
                lines      : [line('s1', 1)],
                linesByCode: [c1: line('s1', 1)],
                raw        : '{"k":1}',
                doc        : new JSONObject('{"a":1}'),
                docs       : new JSONArray('[1]'),
                element    : new JSONObject('{"e":1}')
        ]
    }

    private static SimpleJsonLine line(String sku, Integer quantity) {
        new SimpleJsonLine(sku: sku, quantity: quantity)
    }

    /**
     * A plain object compared by its properties, as its class has no equals method.
     */
    private static Object comparable(Object value) {
        value instanceof SimpleJsonDimensions ? [width: value.width, height: value.height] : value
    }
}

@Entity
class SimpleJsonProduct {

    String name
    Map<String, Object> attributes
    List<String> tags
    Set<String> labels
    SimpleJsonDimensions dimensions
    List<SimpleJsonLine> lines
    Map<String, SimpleJsonLine> linesByCode
    String raw
    JSONObject doc
    JSONArray docs
    JSONElement element
    JSONObject textDoc

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        labels type: 'json'
        dimensions type: 'json'
        lines type: 'json'
        linesByCode type: 'json'
        raw type: 'json'
        textDoc type: 'text'
    }

    static constraints = {
        attributes nullable: true
        tags nullable: true
        labels nullable: true
        dimensions nullable: true
        lines nullable: true
        linesByCode nullable: true
        raw nullable: true
        doc nullable: true
        docs nullable: true
        element nullable: true
        textDoc nullable: true
    }
}

@Entity
class SimpleJsonOther {

    Map<String, Object> attributes

    static mapping = {
        attributes type: 'json'
    }
}

@Entity
class SimpleJsonParent {

    Map<String, Object> settings

    static mapping = {
        settings type: 'json'
    }
}

@Entity
class SimpleJsonChild extends SimpleJsonParent {

    List<String> notes

    static mapping = {
        notes type: 'json'
    }
}

@Entity
class SimpleJsonAudited {

    String name
    Map<String, Object> attributes

    static mapping = {
        attributes type: 'json'
    }

    static constraints = {
        name nullable: true
    }

    def beforeInsert() {
        attributes.inserted = true
    }

    def beforeUpdate() {
        attributes.updates = ((Integer) attributes.updates ?: 0) + 1
    }
}

@Entity
class SimpleJsonHolder {

    SimpleJsonAddress address

    static embedded = ['address']
}

/**
 * A plain class embedded in an entity, with a property of its own stored as JSON.
 */
class SimpleJsonAddress {

    String city
    Map<String, Object> extras

    static mapping = {
        extras type: 'json'
    }
}
