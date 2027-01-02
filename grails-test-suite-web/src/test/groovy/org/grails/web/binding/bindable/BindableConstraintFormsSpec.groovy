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

import grails.testing.web.controllers.ControllerUnitTest
import grails.validation.Validateable
import grails.web.databinding.DataBindingUtils
import org.grails.web.databinding.BindingIncludeLists

/**
 * Pins that a class whose hierarchy declares its {@code constraints} in more than one form, a block in one class and a
 * map in another, has every property either form declares {@code bindable: false} left out, and that the blocks of
 * such a class are evaluated for validation.
 */
class BindableConstraintFormsSpec extends Specification implements ControllerUnitTest<BindableMatrixController> {

    private static final Map SOURCE = [name: 'v-name', secret: 'v-secret', note: 'v-note']

    void setup() {
        DataBindingUtils.clearBindingCaches()
        BcFormsMapValidateable.clearConstraintsMapCache()
        BcFormsClosureOverMapValidateable.clearConstraintsMapCache()
    }

    @Unroll
    void 'binding #type.simpleName through an include list naming every property leaves out #expectedOut'() {
        given:
        def target = type.getDeclaredConstructor().newInstance()

        when:
        DataBindingUtils.bindObjectToInstance(target, SOURCE, ['name', 'secret', 'note'], [], null)

        then:
        ['name', 'secret', 'note'].findAll { target[it] == null } == expectedOut

        when: 'the class is bound again'
        def again = type.getDeclaredConstructor().newInstance()
        DataBindingUtils.bindObjectToInstance(again, SOURCE, ['name', 'secret', 'note'], [], null)

        then:
        ['name', 'secret', 'note'].findAll { again[it] == null } == expectedOut

        where:
        type                              || expectedOut
        BcFormsClosureOverMap             || ['secret', 'note']
        BcFormsMapOverClosure             || ['secret', 'note']
        BcFormsMapAllowingOverClosure     || ['note']
        BcFormsClosureOverMapValidateable || ['secret', 'note']
    }

    @Unroll
    void 'the list of unbindable properties Grails computes for #type.simpleName is #expectedOut'() {
        expect:
        BindingIncludeLists.unbindablePropertyNames(type).toSorted() == expectedOut

        where:
        type                              || expectedOut
        BcFormsClosureOverMap             || ['note', 'secret']
        BcFormsMapOverClosure             || ['note', 'secret']
        BcFormsMapAllowingOverClosure     || ['note']
        BcFormsClosureOverMapValidateable || ['note', 'secret']
    }

    void 'a validateable class that declares its constraints in a map validates without them, as they are not a block'() {
        expect:
        new BcFormsMapValidateable(name: 'v-name', secret: 'v-secret').validate()
    }

    void 'a validateable class whose superclass declares its constraints in a map validates with its own block'() {
        given:
        def command = new BcFormsClosureOverMapValidateable(name: 'v-name', secret: 'v-secret', note: 'too long a note')

        expect:
        !command.validate()
        command.errors.getFieldError('note').code == 'maxSize.exceeded'
        command.errors.getFieldError('secret') == null
    }
}

class BcFormsMapBase {
    String name
    String secret

    static Map constraints = [
            secret: BindableMatrixFixtures.constrained(BcFormsMapBase, 'secret', String, false)
    ]
}

class BcFormsClosureOverMap extends BcFormsMapBase {
    String note

    static constraints = {
        note bindable: false
    }
}

class BcFormsClosureBase {
    String name
    String secret

    static constraints = {
        secret bindable: false
    }
}

class BcFormsMapOverClosure extends BcFormsClosureBase {
    String note

    static Map constraints = [
            note: BindableMatrixFixtures.constrained(BcFormsMapOverClosure, 'note', String, false)
    ]
}

class BcFormsMapAllowingOverClosure extends BcFormsClosureBase {
    String note

    static Map constraints = [
            secret: BindableMatrixFixtures.constrained(BcFormsMapAllowingOverClosure, 'secret', String, true),
            note  : BindableMatrixFixtures.constrained(BcFormsMapAllowingOverClosure, 'note', String, false)
    ]
}

class BcFormsMapValidateable implements Validateable {
    String name
    String secret

    static Map constraints = [
            secret: BindableMatrixFixtures.constrained(BcFormsMapValidateable, 'secret', String, false)
    ]
}

class BcFormsClosureOverMapValidateable extends BcFormsMapValidateable {
    String note

    static constraints = {
        note bindable: false, maxSize: 5
    }
}
