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
package grails.gorm.validation

import spock.lang.Specification

import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry

class DefaultConstrainedPropertyCopySpec extends Specification {

    DefaultConstrainedProperty original

    void setup() {
        original = new DefaultConstrainedProperty(CopiedThing, 'name', String, new DefaultConstraintRegistry())
        original.applyConstraint('nullable', true)
        original.applyConstraint('inList', ['a', 'b'])
        original.applyConstraint('maxSize', 5)
        original.displayType = DisplayType.INPUT_ONLY
        original.editable = false
        original.order = 3
        original.format = 'format'
        original.widget = 'textarea'
        original.password = true
        original.attributes = [rows: 2]
        original.addMetaConstraint('bindable', false)
    }

    void 'a copy has everything the original has, in the same order'() {
        when:
        def copy = original.copy()

        then:
        !copy.is(original)
        copy.owner == CopiedThing
        copy.propertyName == 'name'
        copy.propertyType == String
        copy.appliedConstraints*.name == ['nullable', 'inList', 'maxSize']
        copy.nullable
        copy.inList == ['a', 'b']
        copy.maxSize == 5
        copy.displayType == DisplayType.INPUT_ONLY
        !copy.editable
        copy.order == 3
        copy.format == 'format'
        copy.widget == 'textarea'
        copy.password
        copy.attributes == [rows: 2]
        copy.metaConstraints == [bindable: false]
    }

    void 'a copy has its own attributes even when the original map is empty'() {
        given:
        original.attributes = [:]

        when:
        original.copy().attributes.rows = 9

        then:
        original.attributes.isEmpty()
    }

    void 'changing a copy leaves the original as it is'() {
        given:
        def copy = original.copy()

        when:
        copy.applyConstraint('maxSize', 1)
        copy.applyConstraint('nullable', null)
        copy.inList << 'c'
        copy.attributes.rows = 9
        copy.addMetaConstraint('bindable', true)
        copy.order = 9

        then:
        original.maxSize == 5
        original.nullable
        original.inList == ['a', 'b']
        original.attributes == [rows: 2]
        original.metaConstraints == [bindable: false]
        original.order == 3
    }

    void 'a copy keeps an inList range, which matches numbers regardless of their scale'() {
        given:
        def range = 1.0..3.0
        def property = new DefaultConstrainedProperty(CopiedThing, 'price', BigDecimal, new DefaultConstraintRegistry())
        property.applyConstraint('inList', range)

        when:
        def copy = property.copy()

        then:
        copy.inList.is(range)
        copy.inList.contains(2.00)
        !copy.inList.contains(4.00)
    }
}

class CopiedThing {
    String name
    BigDecimal price
}
