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
import spock.lang.Unroll

import grails.gorm.validation.exceptions.ValidationConfigurationException
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.web.databinding.DataBindingUtils
import org.apache.grails.core.testing.support.LogCapture
import org.grails.validation.ConstraintEvalUtils
import org.grails.web.databinding.BindingIncludeLists
import org.grails.web.plugins.support.ValidationSupport

/**
 * Pins that a class whose constraints cannot all be evaluated never binds more than it would with them evaluated:
 * every property its {@code constraints} blocks declare {@code bindable: false} is left out although a shared
 * constraint they reference is not configured, and a class whose blocks fail to run binds nothing.
 */
abstract class BindableFailClosedSpecification extends Specification {

    private static final Map SOURCE = [name: 'v-name', secret: 'v-secret', code: 'v-code', extra: 'v-extra']

    Closure doWithConfig() {{ config ->
        config['grails.gorm.default.constraints'] = {
            bcShared(maxSize: 50)
        }
    }}

    void setup() {
        ConstraintEvalUtils.clearDefaultConstraints()
        DataBindingUtils.clearBindingCaches()
        BcUnresolvedSharedCommand.clearConstraintsMapCache()
        BcUnresolvedSharedSubCommand.clearConstraintsMapCache()
    }

    void cleanup() {
        ConstraintEvalUtils.clearDefaultConstraints()
        DataBindingUtils.clearBindingCaches()
    }

    @Unroll
    void 'what #type.simpleName declares bindable: false is left out although the shared constraint it references is not configured'() {
        given:
        Object target = type.getDeclaredConstructor().newInstance()
        List properties = target.hasProperty('extra') ? ['name', 'secret', 'code', 'extra'] : ['name', 'secret', 'code']

        when:
        DataBindingUtils.bindObjectToInstance(target, new LinkedHashMap(SOURCE), properties, [], null)

        then:
        properties.findAll { target."$it" == null } == unbindable

        and:
        BindingIncludeLists.unbindablePropertyNames(type) == unbindable
        BindingIncludeLists.bindablePropertyNames(type) == ['code']

        where:
        type                         | unbindable
        BcUnresolvedSharedCommand    | ['secret']
        BcUnresolvedSharedSubCommand | ['secret', 'extra']
        BcUnresolvedSharedPogo       | ['secret']
    }

    void 'validating a class whose shared constraint is not configured fails, as binding reports'() {
        when:
        new BcUnresolvedSharedCommand().validate()

        then:
        ValidationConfigurationException e = thrown()
        e.message.contains('bcNotConfigured')
    }

    void 'a class whose constraints block fails to run binds none of its properties'() {
        given:
        def target = new BcBrokenBlockPogo()

        when:
        def result = DataBindingUtils.bindObjectToInstance(target, [name: 'v-name', secret: 'v-secret'], ['name', 'secret'], [], null)

        then:
        result.hasErrors()
        target.name == null
        target.secret == null
    }

    void 'a class whose constraints block fails to run binds none of its properties through its generated include list either'() {
        given:
        def target = new BcBrokenBlockPogo()

        when:
        def result = DataBindingUtils.bindObjectToInstance(target, [name: 'v-name', secret: 'v-secret'])

        then:
        result.hasErrors()
        target.name == null
        target.secret == null
    }
}

class BindableFailClosedNoDatastoreSpec extends BindableFailClosedSpecification implements ControllerUnitTest<BindableMatrixController> {

    void 'what a domain class no datastore maps declares bindable: false is left out although the shared constraint it references is not configured'() {
        given:
        def target = new BcUnresolvedSharedDomain()

        when:
        DataBindingUtils.bindObjectToInstance(target, [name: 'v-name', secret: 'v-secret', code: 'v-code'], ['name', 'secret', 'code'], [], null)

        then:
        target.name == 'v-name'
        target.secret == null
        target.code == 'v-code'
    }

    void 'the shared constraint that is not configured is reported once for the class'() {
        given:
        LogCapture log = new LogCapture(ValidationSupport)

        when:
        2.times {
            DataBindingUtils.clearBindingCaches()
            DataBindingUtils.bindObjectToInstance(new BcUnresolvedSharedLogged(), [name: 'v-name', secret: 'v-secret'], ['name', 'secret'], [], null)
        }

        then:
        log.events*.formattedMessage.findAll { it.contains(BcUnresolvedSharedLogged.name) }.size() == 1
        log.events*.formattedMessage.find { it.contains(BcUnresolvedSharedLogged.name) }.contains('bcNotConfigured')

        cleanup:
        log.close()
    }
}

class BindableFailClosedDataTestSpec extends BindableFailClosedSpecification implements ControllerUnitTest<BindableMatrixController>, DataTest {
}
