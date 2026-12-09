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
import grails.gorm.tests.HibernateGormDatastoreSpec

class JsonTypeSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(H7JsonProduct)
    }

    void "probe"() {
        when:
        def p = new H7JsonProduct(name: 'a', attributes: [color: 'red', size: 3, nested: [x: 1.5]], tags: ['a', 'b'],
                dimensions: new H7JsonDimensions(width: 1, height: 2), lines: [new H7JsonDimensions(width: 3, height: 4)],
                raw: '{"k": [1, 2]}').save(flush: true, failOnError: true)
        session.clear()
        def loaded = H7JsonProduct.get(p.id)
        def row = H7JsonProduct.withSession { it.createNativeQuery('select attributes, tags, dimensions, lines, raw, (attributes)."color" c from h7_json_product', Object[]).list() }.collect { it.collect { v -> v instanceof byte[] ? new String(v, 'UTF-8') : v } }
        def cols = H7JsonProduct.withSession { it.createNativeQuery("select column_name, data_type from information_schema.columns where table_name = 'H7_JSON_PRODUCT'", Object[]).list() }
        println "ROW $row"
        println "COLS ${cols.collect { it as List }}"
        println "LOADED ${loaded.attributes} ${loaded.attributes.getClass()} ${loaded.tags} ${loaded.dimensions?.width} ${loaded.lines} ${loaded.lines[0].getClass()} ${loaded.raw}"
        loaded.attributes.color = 'blue'
        loaded.tags << 'c'
        loaded.dimensions.width = 9
        println "DIRTY ${loaded.isDirty()} ${loaded.dirtyPropertyNames}"
        session.flush()
        session.clear()
        def again = H7JsonProduct.get(p.id)
        println "AGAIN ${again.attributes} ${again.tags} ${again.dimensions.width} v=${again.version}"
        session.flush()
        session.clear()
        println "UNTOUCHED v=${H7JsonProduct.get(p.id).version}"

        then:
        loaded.attributes.color == 'blue'
    }
}

@Entity
class H7JsonProduct {
    String name
    Map<String, Object> attributes
    List<String> tags
    H7JsonDimensions dimensions
    List<H7JsonDimensions> lines
    String raw

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        dimensions type: 'json'
        lines type: 'json'
        raw type: 'json'
    }
    static constraints = {
        attributes nullable: true
        tags nullable: true
        dimensions nullable: true
        lines nullable: true
        raw nullable: true
    }
}

class H7JsonDimensions {
    BigDecimal width
    BigDecimal height
}
