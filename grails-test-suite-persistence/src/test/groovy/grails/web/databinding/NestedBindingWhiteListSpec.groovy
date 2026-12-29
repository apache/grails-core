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
package grails.web.databinding

import spock.lang.Specification

import grails.config.Settings
import grails.databinding.SimpleMapDataBindingSource
import grails.persistence.Entity
import grails.testing.gorm.DataTest

/**
 * A nested object is bound by its own white list in the permissive mode, whichever way its owner is bound.
 *
 * <p>The source of the nested object holds what a client that sends back the JSON it was given holds: a
 * property that changed ({@code name}), a property Grails manages ({@code dateCreated}, with a value that
 * converts, so that binding it would overwrite the property) and the values of
 * two properties that have a getter and no setter ({@code displayName} and {@code removable}).</p>
 *
 * <pre>
 * shape of the nested value            | name    | dateCreated | read-only properties
 * to-one, a map with the id            | bound   | left alone  | left alone, no error
 * to-one, a map without an id          | bound   | left alone  | left alone, no error
 * to-one, a map for a missing value    | bound   | left alone  | left alone, no error
 * to-many, a list of maps with the id  | bound   | left alone  | left alone, no error
 * to-many, an indexed map with the id  | bound   | left alone  | left alone, no error
 * </pre>
 *
 * <p>Each shape is bound through the binder and through {@code DataBindingUtils}, with the white list of
 * the owner's class and with an include list that names the association. The binder also gets the include
 * list in its wildcard form, {@code item.*}.</p>
 */
class NestedBindingWhiteListSpec extends Specification implements DataTest {

    private static final Map<String, Closure> BINDERS = [
            'binder, class white list'           : { GrailsWebDataBinder binder, owner, Map source ->
                binder.bind(owner, new SimpleMapDataBindingSource(source))
            },
            'binder, include list'               : { GrailsWebDataBinder binder, owner, Map source ->
                binder.bind(owner, new SimpleMapDataBindingSource(source), ['item', 'items'])
            },
            'binder, wildcard include list'      : { GrailsWebDataBinder binder, owner, Map source ->
                binder.bind(owner, new SimpleMapDataBindingSource(source), ['item.*', 'items.*'])
            },
            'DataBindingUtils, class white list' : { GrailsWebDataBinder binder, owner, Map source ->
                DataBindingUtils.bindObjectToInstance(owner, source)
            },
            'DataBindingUtils, include list'     : { GrailsWebDataBinder binder, owner, Map source ->
                DataBindingUtils.bindObjectToInstance(owner, source, ['item', 'items'], null, null)
            }
    ]

    private static final Map<String, Closure<Map>> SOURCES = [
            'to-one, a map with the id'          : { NestedWhiteListItem item -> [item: nested(item.id)] },
            'to-one, a map without an id'        : { NestedWhiteListItem item -> [item: nested(null)] },
            'to-one, a map for a missing value'  : { NestedWhiteListItem item -> [item: nested(null)] },
            'to-many, a list of maps with the id': { NestedWhiteListItem item -> [items: [nested(item.id)]] },
            'to-many, an indexed map with the id': { NestedWhiteListItem item -> ['items[0]': nested(item.id)] }
    ]

    GrailsWebDataBinder binder

    void setupSpec() {
        mockDomains(NestedWhiteListOwner, NestedWhiteListItem)
    }

    void setup() {
        binder = grailsApplication.mainContext.getBean(DataBindingUtils.DATA_BINDER_BEAN_NAME) as GrailsWebDataBinder
    }

    void cleanup() {
        grailsApplication.config.setAt(Settings.DATABINDING_DENY_BY_DEFAULT, null)
        DataBindingUtils.clearBindingCaches()
    }

    private static Map nested(Object id) {
        Map values = [name: 'changed', dateCreated: new Date(0), displayName: 'sent back', removable: false]
        if (id != null) {
            values.id = id
        }
        values
    }

    private static NestedWhiteListOwner ownerOf(String shape) {
        NestedWhiteListItem item = new NestedWhiteListItem(name: 'original').save(flush: true, failOnError: true)
        NestedWhiteListOwner owner = new NestedWhiteListOwner(title: 'owner')
        if (shape.startsWith('to-many')) {
            owner.addToItems(item)
        } else if (shape != 'to-one, a map for a missing value') {
            owner.item = item
        }
        owner.save(flush: true, failOnError: true)
    }

    private static NestedWhiteListItem boundItem(NestedWhiteListOwner owner, String shape) {
        shape.startsWith('to-many') ? owner.items[0] : owner.item
    }

    void 'in the permissive mode a nested object is bound by its own white list (#shape, #api)'() {
        given:
        NestedWhiteListOwner owner = ownerOf(shape)
        NestedWhiteListItem existing = boundItem(owner, shape)
        Date created = existing?.dateCreated
        Map source = SOURCES[shape].call(NestedWhiteListItem.findByName('original'))

        when:
        BINDERS[api].call(binder, owner, source)
        NestedWhiteListItem item = boundItem(owner, shape)

        then: 'the property that changed is bound'
        item.name == 'changed'

        and: 'the instance that was there is the one bound'
        existing == null || item.is(existing)

        and: 'a property Grails manages is left alone'
        item.dateCreated == created

        and: 'the properties without a setter are not bound, so they leave no error'
        !item.hasErrors()
        !owner.hasErrors()

        where:
        [shape, api] << [SOURCES.keySet(), BINDERS.keySet()].combinations()
    }

    void 'in the secure mode a property named in an include list has all of its value bound (#api)'() {
        given:
        grailsApplication.config.setAt(Settings.DATABINDING_DENY_BY_DEFAULT, true)
        NestedWhiteListOwner owner = ownerOf('to-one, a map with the id')

        when:
        BINDERS[api].call(binder, owner, [item: [id: owner.item.id, name: 'changed', code: 'changed']])

        then:
        owner.item.name == 'changed'
        owner.item.code == 'changed'

        where:
        api << ['binder, include list', 'DataBindingUtils, include list']
    }

    void 'in the secure mode the white list of the class binds only the bindable properties of a nested object (#api)'() {
        given:
        grailsApplication.config.setAt(Settings.DATABINDING_DENY_BY_DEFAULT, true)
        NestedWhiteListOwner owner = ownerOf('to-one, a map with the id')
        Date created = owner.item.dateCreated

        when:
        BINDERS[api].call(binder, owner, [item: [id: owner.item.id] + nested(null) + [code: 'changed']])

        then:
        owner.item.name == 'changed'
        owner.item.code == null
        owner.item.dateCreated == created
        !owner.item.hasErrors()

        where:
        api << ['binder, class white list', 'DataBindingUtils, class white list']
    }
}

@Entity
class NestedWhiteListOwner {
    String title
    NestedWhiteListItem item
    List<NestedWhiteListItem> items

    static hasMany = [items: NestedWhiteListItem]

    static constraints = {
        item nullable: true, bindable: true
        items bindable: true
    }
}

@Entity
class NestedWhiteListItem {
    String name
    String code
    Date dateCreated

    static constraints = {
        name bindable: true
        code nullable: true
        dateCreated nullable: true
    }

    String getDisplayName() {
        "item ${name}"
    }

    boolean isRemovable() {
        true
    }
}
