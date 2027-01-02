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
package functional.tests

import spock.lang.Specification

import grails.testing.mixin.integration.Integration
import grails.web.databinding.DataBindingUtils

/**
 * Pins that a dynamic attribute of a MongoDB entity named like the constraints, set by the application or loaded from
 * a stored document, is not read as the constraints of the entity's class: a property the class constrains
 * {@code bindable: false} is left out of binding through an include list naming it.
 */
@Integration(applicationClass = Application)
class BindableDynamicAttributesSpec extends Specification {

    private static final Map SOURCE = [name: 'v-name', secret: 'v-secret']

    void cleanup() {
        BindableProfile.withNewSession {
            BindableProfile.list()*.delete(flush: true)
        }
    }

    void 'a dynamic attribute named constraintsMap set on an entity is not read as its constraints'() {
        given:
        def profile = new BindableProfile()
        profile['constraintsMap'] = [:]

        when:
        DataBindingUtils.bindObjectToInstance(profile, new LinkedHashMap(SOURCE), ['name', 'secret'], [], null)

        then:
        profile.name == 'v-name'
        profile.secret == null
    }

    void 'a dynamic attribute named constraintsMap loaded from a stored document is not read as the constraints'() {
        given: 'a document stored with such an attribute'
        def id = BindableProfile.withNewSession {
            def stored = new BindableProfile(name: 'stored')
            stored['constraintsMap'] = [secret: 'anything']
            stored.save(flush: true, failOnError: true).id
        }

        when:
        def loaded = BindableProfile.withNewSession { BindableProfile.get(id) }

        then:
        loaded['constraintsMap'] instanceof Map

        when:
        DataBindingUtils.bindObjectToInstance(loaded, new LinkedHashMap(SOURCE), ['name', 'secret'], [], null)

        then:
        loaded.name == 'v-name'
        loaded.secret == null
    }
}
