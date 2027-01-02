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
package org.grails.web.binding.bindable

import spock.lang.Specification

import grails.gorm.validation.DefaultConstrainedProperty
import grails.persistence.Entity
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.web.databinding.DataBindingUtils
import org.grails.datastore.gorm.schemaless.DynamicAttributes

/**
 * Pins that what may be bound is only ever read from what a class declares, never from data: a dynamic attribute of
 * a GORM entity named like the constraints, which an application may have set from request parameters or loaded from a
 * stored document, is not read as the constraints of its class, and the property an instance holds its constraints in
 * is never bound, so that a bind cannot change what a later bind of the instance leaves out.
 */
class BindableConstraintSourcesSpec extends Specification implements ControllerUnitTest<BindableMatrixController>, DataTest {

    Class<?>[] getDomainClassesToMock() {
        [BcSchemaless] as Class<?>[]
    }

    void setup() {
        DataBindingUtils.clearBindingCaches()
    }

    void 'a dynamic attribute named constraintsMap is not read as the constraints of the entity'() {
        given:
        def entity = new BcSchemaless()
        entity['constraintsMap'] = [:]

        when:
        DataBindingUtils.bindObjectToInstance(entity, [name: 'v-name', secret: 'v-secret'], ['name', 'secret'], [], null)

        then:
        entity.name == 'v-name'
        entity.secret == null
    }

    void 'request parameters an application stores as dynamic attributes do not change what a later bind of the entity leaves out'() {
        given: 'an application that keeps every parameter it does not map as a dynamic attribute'
        def entity = new BcSchemaless()
        params.name = 'v-name'
        params.'constraintsMap.secret' = 'anything'
        params.each { String key, Object value ->
            if (!entity.hasProperty(key)) {
                entity[key] = value
            }
        }

        expect:
        entity['constraintsMap'] instanceof Map

        when:
        DataBindingUtils.bindObjectToInstance(entity, [name: 'v-name', secret: 'v-secret'], ['name', 'secret'], [], null)

        then:
        entity.secret == null
    }

    void 'binding writes no dynamic attribute of an entity'() {
        given:
        def entity = new BcSchemaless()

        when:
        DataBindingUtils.bindObjectToInstance(entity, [name: 'v-name', constraintsMap: [secret: 'anything']])

        then:
        entity.name == 'v-name'
        !entity.attributes().containsKey('constraintsMap')
    }

    void 'the property an instance holds its constraints in is not bound, so a bind cannot change what a later bind leaves out'() {
        given: 'a class with no generated include list, whose instances hold their constraints in a property'
        def target = new BcConstraintsMapPogo()

        when: 'a bind names the property that holds the constraints'
        DataBindingUtils.bindObjectToInstance(target, [name: 'v-name', secret: 'v-secret', constraintsMap: [secret: 'anything']])

        then:
        target.name == 'v-name'
        target.secret == null
        target.constraintsMap.secret instanceof DefaultConstrainedProperty

        when: 'the instance is bound again'
        DataBindingUtils.bindObjectToInstance(target, [secret: 'v-secret'])

        then:
        target.secret == null
    }
}

@Entity
class BcSchemaless implements DynamicAttributes {
    String name
    String secret

    static constraints = {
        name nullable: true
        secret bindable: false, nullable: true
    }
}
