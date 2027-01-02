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

import org.springframework.context.MessageSource
import org.springframework.validation.Validator
import spock.lang.Specification

import grails.gorm.validation.ConstrainedProperty
import grails.gorm.validation.PersistentEntityValidator
import grails.persistence.Entity
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.util.Environment
import grails.web.databinding.DataBindingUtils
import org.apache.grails.core.testing.support.ConstructedThrowables
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity

/**
 * Pins that with reloading on, a domain class is read from the constraints its validator holds, as validation reads
 * them, so that binding it again evaluates nothing, while a class reloaded, which comes with a validator of its own,
 * is read anew; and that any other class is evaluated on every bind, as validation evaluates it on every call.
 */
class BindableReloadingSpec extends Specification implements ControllerUnitTest<BindableMatrixController>, DataTest {

    private static final Map SOURCE = [name: 'v-name', secret: 'v-secret', note: 'v-note']
    private static final List ALL = ['name', 'secret', 'note']

    private String reloadEnabled
    private String reloadLocation

    Class<?>[] getDomainClassesToMock() {
        [BcReloadable] as Class<?>[]
    }

    void setup() {
        reloadEnabled = System.getProperty(Environment.RELOAD_ENABLED)
        reloadLocation = System.getProperty(Environment.RELOAD_LOCATION)
        System.setProperty(Environment.RELOAD_ENABLED, 'true')
        System.setProperty(Environment.RELOAD_LOCATION, new File('.').absolutePath)
        DataBindingUtils.clearBindingCaches()
    }

    void cleanup() {
        restore(Environment.RELOAD_ENABLED, reloadEnabled)
        restore(Environment.RELOAD_LOCATION, reloadLocation)
        DataBindingUtils.clearBindingCaches()
    }

    void 'with reloading on, binding a domain class again evaluates nothing and throws nothing'() {
        expect:
        Environment.current.reloadEnabled

        when:
        def first = new BcReloadable()
        ConstructedThrowables firstThrown = ConstructedThrowables.during { bind(first) }
        def again = new BcReloadable()
        ConstructedThrowables againThrown = ConstructedThrowables.during { bind(again) }

        then:
        left(first) == ['secret']
        left(again) == ['secret']
        missing(firstThrown) == 0
        missing(againThrown) == 0
    }

    void 'with reloading on, a domain class whose validator is replaced is read from the new validator'() {
        given:
        bind(new BcReloadable())
        PersistentEntity entity = grailsApplication.mappingContext.getPersistentEntity(BcReloadable.name)
        Validator original = grailsApplication.mappingContext.getEntityValidator(entity)

        when: 'the entity gets a validator whose constraints also leave out the note'
        grailsApplication.mappingContext.addEntityValidator(entity, new PersistentEntityValidator(entity, applicationContext,
                new AddingConstraintsEvaluator(applicationContext, grailsApplication.mappingContext, { note bindable: false })))
        def replaced = bind(new BcReloadable())

        and: 'the original validator is put back'
        grailsApplication.mappingContext.addEntityValidator(entity, original)
        def restored = bind(new BcReloadable())

        then:
        left(replaced) == ['secret', 'note']
        left(restored) == ['secret']

        cleanup:
        grailsApplication.mappingContext.addEntityValidator(entity, original)
    }

    void 'with reloading on, a domain class loaded again is read from its own validator'() {
        given: 'a domain class, bound once'
        Class first = compile('secret bindable: false')
        mockDomain(first)
        def firstBound = bind(first.getDeclaredConstructor().newInstance())

        when: 'the class is loaded again with another constraints block, as a reload loads it, and mapped again'
        Class reloaded = compile('note bindable: false')
        mockDomain(reloaded)
        def reloadedBound = bind(reloaded.getDeclaredConstructor().newInstance())

        then:
        !first.is(reloaded)
        left(firstBound) == ['secret']
        left(reloadedBound) == ['note']
    }

    void 'with reloading on, a class that is not a domain class is evaluated on every bind, so a block changed in place is honoured'() {
        given:
        Closure original = BcClosurePogo.constraints

        when:
        def before = bind(new BcClosurePogo())
        BcClosurePogo.constraints = {
            name bindable: false
        }
        ConstructedThrowables thrown = ConstructedThrowables.during { bind(new BcClosurePogo()) }
        def after = bind(new BcClosurePogo())

        then:
        left(before) == ['secret']
        left(after) == ['name']
        missing(thrown) == 1

        cleanup:
        BcClosurePogo.constraints = original
    }

    private static Object bind(Object target) {
        DataBindingUtils.bindObjectToInstance(target, new LinkedHashMap(SOURCE), ALL, [], null)
        target
    }

    private static List<String> left(Object target) {
        ALL.findAll { target[it] == null }
    }

    private static int missing(ConstructedThrowables thrown) {
        thrown.count(MissingMethodException) + thrown.count(MissingPropertyException)
    }

    private static Class compile(String constraint) {
        new GroovyClassLoader(BindableReloadingSpec.classLoader).parseClass("""
            package org.grails.web.binding.bindable.reloaded

            @grails.persistence.Entity
            class BcReloadedLater {
                String name
                String secret
                String note

                static constraints = {
                    ${constraint}
                }
            }
        """)
    }

    private static void restore(String property, String value) {
        if (value == null) {
            System.clearProperty(property)
        } else {
            System.setProperty(property, value)
        }
    }
}

@Entity
class BcReloadable {
    String name
    String secret
    String note

    static constraints = {
        name nullable: true
        secret bindable: false, nullable: true
        note nullable: true
    }
}

/**
 * Evaluates a class with a block of constraints added, as a validator built after a reload of the class would.
 */
class AddingConstraintsEvaluator extends DefaultConstraintEvaluator {

    private final Closure added

    AddingConstraintsEvaluator(MessageSource messageSource, MappingContext mappingContext, Closure added) {
        super(new DefaultConstraintRegistry(messageSource), mappingContext, [:])
        this.added = added
    }

    @Override
    Map<String, ConstrainedProperty> evaluate(Class<?> type) {
        evaluate(type, false, false, added)
    }
}
