/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.testing.gorm

import spock.lang.Specification

import org.grails.web.json.JSONObject

/**
 * A unit test that mocks a domain class with properties stored as JSON sees what a database with a JSON column
 * gives back: what is saved is written to JSON and what is loaded is read from it.
 */
class JsonPropertyDataTestSpec extends Specification implements DataTest {

    Class<?>[] getDomainClassesToMock() {
        [JsonDataTestProduct] as Class<?>[]
    }

    void 'a mocked domain class stores its JSON properties as JSON, a plain object among them'() {
        given:
        Map<String, Object> attributes = [color: 'red', when: new Date(1_700_000_000_000L)]
        JsonDataTestProduct product = new JsonDataTestProduct(attributes: attributes, tags: ['a'],
                dimensions: new JsonDataTestDimensions(width: 1, height: 2), doc: new JSONObject('{"a":1}'))
        JsonDataTestProduct.withNewSession { product.save(flush: true, failOnError: true) }

        when:
        attributes.color = 'blue'
        product.dimensions.width = 9
        JsonDataTestProduct loaded = JsonDataTestProduct.withNewSession { JsonDataTestProduct.get(product.id) }

        then:
        loaded.attributes == [color: 'red', when: 1_700_000_000_000L]
        loaded.tags == ['a']
        loaded.dimensions instanceof JsonDataTestDimensions
        loaded.dimensions.width == 1
        loaded.dimensions.height == 2
        loaded.doc == new JSONObject('{"a":1}')
        !loaded.attributes.is(attributes)
        !loaded.dimensions.is(product.dimensions)
    }

    void 'a change in place is saved by save(flush: true) and a document is found by isNull'() {
        given:
        JsonDataTestProduct product = new JsonDataTestProduct(attributes: [color: 'red'], doc: new JSONObject('{"a":1}'))
        JsonDataTestProduct.withNewSession {
            product.save(flush: true, failOnError: true)
            new JsonDataTestProduct().save(flush: true, failOnError: true)
        }

        when:
        JsonDataTestProduct.withNewSession {
            JsonDataTestProduct loaded = JsonDataTestProduct.get(product.id)
            loaded.attributes.color = 'blue'
            loaded.doc.put('a', 2)
            loaded.save(flush: true)
        }
        JsonDataTestProduct reloaded = JsonDataTestProduct.withNewSession { JsonDataTestProduct.get(product.id) }

        then:
        reloaded.attributes == [color: 'blue']
        reloaded.doc == new JSONObject('{"a":2}')
        JsonDataTestProduct.withNewSession { JsonDataTestProduct.countByAttributesIsNull() } == 1
        JsonDataTestProduct.withNewSession { JsonDataTestProduct.findAllByAttributesIsNotNull()*.id } == [product.id]
    }

    void 'a mocked domain class answers a query on a path into a JSON property, as a criterion or a where expression'() {
        given:
        JsonDataTestProduct.withNewSession {
            new JsonDataTestProduct(attributes: [color: 'red', size: 3], tags: ['a'],
                    dimensions: new JsonDataTestDimensions(width: 3, height: 1), doc: new JSONObject('{"a":1}')).save(flush: true, failOnError: true)
            new JsonDataTestProduct(attributes: [color: 'blue', size: 1], tags: ['b'],
                    dimensions: new JsonDataTestDimensions(width: 1, height: 1), doc: new JSONObject('{"a":2}')).save(flush: true, failOnError: true)
            new JsonDataTestProduct().save(flush: true, failOnError: true)
        }

        expect:
        colors { JsonDataTestProduct.withCriteria { eq('attributes.color', 'red') } } == ['red']
        colors { JsonDataTestProduct.where { attributes.size > 2 }.list() } == ['red']
        colors { JsonDataTestProduct.where { dimensions.width < 2 && tags[0] == 'b' && doc.a == 2 }.list() } == ['blue']
        colors { JsonDataTestProduct.where { attributes.color =~ 'bl%' }.list() } == ['blue']
        JsonDataTestProduct.withNewSession { JsonDataTestProduct.where { attributes.size == null }.count() } == 1
    }

    private static List<String> colors(Closure<List<JsonDataTestProduct>> query) {
        JsonDataTestProduct.withNewSession { query.call()*.attributes*.color }
    }
}
