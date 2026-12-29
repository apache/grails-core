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
package org.grails.web.plugins.support

import org.springframework.context.ApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.validation.Errors
import spock.lang.Specification

import grails.core.GrailsApplication
import grails.gorm.validation.DefaultConstrainedProperty
import grails.util.Holders
import grails.validation.Constrained
import grails.validation.ValidationErrors
import org.grails.core.support.GrailsApplicationDiscoveryStrategy
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.gorm.validation.constraints.registry.ConstraintRegistry
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry

class ValidationSupportSpec extends Specification {

    List<ApplicationContext> contexts = []

    void setup() {
        Holders.clear()
        EvaluationCounter.count = 0
    }

    void cleanup() {
        Holders.clear()
        contexts*.close()
    }

    void 'the constraints of a class are evaluated once for the evaluator of the application'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())

        when:
        def first = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)
        def second = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        then:
        EvaluationCounter.count == 1
        first.name.maxSize == 5
        second.name.maxSize == 5
        !second.name.is(first.name)
    }

    void 'each caller gets a map of its own, which it can add to'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def first = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        when:
        first.put('added', first.name)
        first.remove('name')
        def second = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        then:
        !second.is(first)
        second.containsKey('name')
        !second.containsKey('added')
    }

    void 'a constraint one caller applies does not reach other callers or validation'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def first = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)
        def before = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        when:
        first.name.applyConstraint('maxSize', 1)
        def second = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        then:
        first.name.maxSize == 1
        before.name.maxSize == 5
        second.name.maxSize == 5
        EvaluationCounter.count == 1

        and: 'validation enforces the declared limit, not the one the caller applied'
        ValidationSupport.validateInstance(new CountedThing(name: '12345'))
        !ValidationSupport.validateInstance(new CountedThing(name: '123456'))
        EvaluationCounter.count == 1

        when: 'the caller validates with its own constraint'
        def thing = new CountedThing(name: '12345')
        first.name.validate(thing, thing.name, thing.errors)

        then:
        thing.errors.getFieldError('name')
    }

    void 'changing a date limit in place leaves other callers and validation unchanged'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def first = ValidationSupport.getConstrainedPropertiesForClass(DueCommand)
        def second = ValidationSupport.getConstrainedPropertiesForClass(DueCommand)

        when:
        first.due.max.time = 2000L
        def third = ValidationSupport.getConstrainedPropertiesForClass(DueCommand)

        then:
        first.due.max.time == 2000L
        second.due.max.time == 1000L
        third.due.max.time == 1000L

        when:
        def thing = new DueThing(due: new Date(1500L))
        third.due.validate(thing, thing.due, thing.errors)

        then:
        thing.errors.getFieldError('due').code == 'max.exceeded'

        when:
        def other = new DueThing(due: new Date(1500L))

        then:
        !ValidationSupport.validateInstance(other)
        other.errors.getFieldError('due').code == 'max.exceeded'
    }

    void 'cache eligibility depends on the values shared by a property with #description'() {
        given:
        ConstraintsEvaluator evaluator = Mock()
        useApplicationContext(evaluator)
        def registry = new DefaultConstraintRegistry()

        when:
        2.times { ValidationSupport.getConstrainedPropertiesForClass(DueCommand) }

        then:
        evaluations * evaluator.evaluate(DueCommand, false) >> {
            def property = new DefaultConstrainedProperty(DueCommand, 'due', Date, registry)
            configure.call(property)
            [due: property]
        }

        where:
        description           | configure                                                                             || evaluations
        'a minimum date'      | { it.applyConstraint('min', new Date(1L)) }                                           || 2
        'an excluded date'    | { it.applyConstraint('notEqual', new Date(1L)) }                                      || 2
        'a range of dates'    | { it.applyConstraint('range', new ObjectRange(new Date(1L), new Date(2L))) }          || 2
        'a list of dates'     | { it.applyConstraint('inList', [new Date(1L)]) }                                      || 2
        'a validator closure' | { it.applyConstraint('validator', { value -> value != null }) }                       || 2
        'mutable metadata'    | { it.addMetaConstraint('example', new Date(1L)) }                                     || 2
        'an array'            | { it.addMetaConstraint('example', [1, 2] as int[]) }                                  || 2
        'nested attributes'   | { it.attributes = [options: ['a']] }                                                  || 2
        'immutable metadata'  | { it.addMetaConstraint('example', java.time.Instant.EPOCH) }                          || 1
        'immutable ranges'    | { it.attributes = [sizes: 1..5, letters: 'a'..'z', numbers: 1G..5G] }                 || 1
        'a zone and an enum'  | { it.attributes = [zone: java.time.ZoneOffset.UTC, day: java.time.DayOfWeek.MONDAY] } || 1
    }

    void 'the list in a validation error cannot change the cached inList constraint'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def first = ValidationSupport.getConstrainedPropertiesForClass(MutableValuesCommand)
        def thing = new MutableValuesCommand(name: 'c')
        def errors = new ValidationErrors(thing)

        when:
        first.name.validate(thing, thing.name, errors)
        errors.getFieldError('name').arguments[3] << 'c'
        def second = ValidationSupport.getConstrainedPropertiesForClass(MutableValuesCommand)

        then:
        second.name.inList == ['a', 'b']
        EvaluationCounter.count == 1
    }

    void 'an inList range stays a range in a validation error'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def constraints = ValidationSupport.getConstrainedPropertiesForClass(MutableValuesCommand)
        def thing = new MutableValuesCommand(letter: 'z')
        def errors = new ValidationErrors(thing)

        when:
        constraints.letter.validate(thing, thing.letter, errors)

        then:
        errors.getFieldError('letter').arguments[3] instanceof ObjectRange
    }

    void 'reading an inList range does not change the result of validation'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def price = ValidationSupport.getConstrainedPropertiesForClass(PricedCommand).price

        expect: 'a number in the range is valid whatever its scale'
        priceErrors(price, 2.00).errorCount == 0
        priceErrors(price, 4.00).getFieldError('price').code == 'not.inList'

        when:
        def inList = price.inList

        then:
        priceErrors(price, 2.00).errorCount == 0
        priceErrors(price, 4.00).getFieldError('price').code == 'not.inList'
        inList instanceof NumberRange
    }

    void 'a caller cannot change the constraints of others through #description'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def first = ValidationSupport.getConstrainedPropertiesForClass(MutableValuesCommand)

        when:
        change.call(first.name)
        def second = ValidationSupport.getConstrainedPropertiesForClass(MutableValuesCommand)

        then: 'the caller sees its change'
        read.call(first.name) == changed

        and: 'nobody else does'
        read.call(second.name) == declared
        EvaluationCounter.count == 1

        where:
        description                | change                                                | read                                              || changed    | declared
        'a simple constraint'      | { it.applyConstraint('format', 'x') }                 | { it.format }                                     || 'x'        | 'declared'
        'removing a constraint'    | { it.applyConstraint('maxSize', null) }               | { it.maxSize }                                    || null       | 5
        'the applied constraints'  | { it.appliedConstraints.clear() }                     | { it.hasAppliedConstraint('maxSize') }            || false      | true
        'the delegated property'   | { it.property.order = 9 }                             | { it.order }                                      || 9          | 3
        'the attributes'           | { it.property.attributes = [a: 1] }                   | { it.property.attributes }                        || [a: 1]     | [:]
        'the meta constraints'     | { it.property.addMetaConstraint('bindable', true) }   | { it.property.getMetaConstraintValue('bindable') } || true       | false
        'the inList values'        | { it.inList << 'c' }                                  | { it.inList }                                     || ['a', 'b', 'c'] | ['a', 'b']
        'the inList constraint'    | { it.getAppliedConstraint('inList').list << 'c' }     | { it.inList }                                     || ['a', 'b', 'c'] | ['a', 'b']
    }

    void 'reading and validating uses the cached property without copying it'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def first = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)
        def second = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)
        def thing = new CountedThing(name: '123456')

        when:
        first.name.maxSize
        first.name.nullable
        first.name.inList
        first.name.hasAppliedConstraint('maxSize')
        first.name.validate(thing, thing.name, thing.errors)

        then:
        thing.errors.getFieldError('name')
        first.name.@property.is(second.name.@property)

        when:
        first.name.applyConstraint('maxSize', 1)

        then:
        !first.name.@property.is(second.name.@property)
    }

    void 'constrained properties that cannot be copied are evaluated on every call'() {
        given:
        ConstraintsEvaluator evaluator = Mock()
        useApplicationContext(evaluator)

        when:
        def first = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)
        first.name.applyConstraint('order', 9)
        def second = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        then:
        2 * evaluator.evaluate(CountedCommand, false) >> { [name: new CustomConstrainedProperty()] }
        first.name.order == 9
        second.name.order == 0
    }

    void 'the constraints are evaluated separately for each default of nullable'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())

        when:
        def required = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand, false)
        def nullable = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand, true)

        then:
        EvaluationCounter.count == 2
        !required.name.nullable
        nullable.name.nullable
        !ValidationSupport.getConstrainedPropertiesForClass(CountedCommand, false).name.nullable
    }

    void 'a replaced evaluator evaluates the constraints again'() {
        given:
        ConstraintsEvaluator firstEvaluator = Mock()
        ConstraintsEvaluator secondEvaluator = Mock()
        def evaluated = new DefaultConstraintEvaluator().evaluate(CountedCommand, false)

        when:
        useApplicationContext(firstEvaluator)
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }

        then:
        1 * firstEvaluator.evaluate(CountedCommand, false) >> evaluated

        when:
        useApplicationContext(secondEvaluator)
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }

        then:
        0 * firstEvaluator._
        1 * secondEvaluator.evaluate(CountedCommand, false) >> evaluated

        when:
        useApplicationContext(firstEvaluator)
        ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        then:
        1 * firstEvaluator.evaluate(CountedCommand, false) >> evaluated
    }

    void 'without an application context the constraints are evaluated on every call'() {
        when:
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }

        then:
        EvaluationCounter.count == 2
    }

    void 'without an evaluator bean the constraints are evaluated on every call'() {
        given:
        useApplicationContext(null)

        when:
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }

        then:
        EvaluationCounter.count == 2
    }

    void 'validateInstance validates the constrained properties'() {
        given:
        def thing = new ConstrainedThing(name: 'too long a name', size: 1)

        when:
        def valid = ValidationSupport.validateInstance(thing)

        then:
        !valid
        thing.errors.getFieldError('name')
        thing.errors.getFieldError('size')
        thing.errors.errorCount == 2
    }

    void 'validateInstance validates only the fields it is given'() {
        given:
        def thing = new ConstrainedThing(name: 'too long a name', size: 1)

        when:
        def valid = ValidationSupport.validateInstance(thing, ['size'])

        then:
        !valid
        thing.errors.errorCount == 1
        thing.errors.getFieldError('size')
    }

    void 'validateInstance keeps binding failures and object errors, and drops earlier validation errors'() {
        given:
        def thing = new ConstrainedThing(name: 'short', size: 20)
        thing.errors = new ValidationErrors(thing)
        thing.errors.addError(new org.springframework.validation.FieldError(
                ConstrainedThing.name, 'size', 'x', true, null, null, 'could not be bound'))
        thing.errors.reject('object.error')
        thing.errors.rejectValue('name', 'stale.error')

        when:
        def valid = ValidationSupport.validateInstance(thing)

        then:
        !valid
        thing.errors.getFieldError('size').bindingFailure
        thing.errors.globalErrorCount == 1
        !thing.errors.getFieldError('name')
        thing.errors.errorCount == 2
    }

    void 'validateInstance accepts a constraint that is not a ConstrainedProperty'() {
        given:
        def thing = new CustomConstraintThing()

        expect:
        !ValidationSupport.validateInstance(thing)
        thing.errors.getFieldError('name').code == 'custom.error'
    }

    void 'validateInstance accepts an object without constraints'() {
        expect:
        ValidationSupport.validateInstance(new Object())
    }

    private static Errors priceErrors(Constrained constrained, BigDecimal price) {
        def command = new PricedCommand(price: price)
        def errors = new ValidationErrors(command)
        constrained.validate(command, command.price, errors)
        errors
    }

    private void useApplicationContext(ConstraintsEvaluator evaluator) {
        def context = new GenericApplicationContext()
        context.refresh()
        if (evaluator != null) {
            context.beanFactory.registerSingleton('constraintsEvaluator', evaluator)
        }
        contexts << context
        Holders.clear()
        Holders.addApplicationDiscoveryStrategy(new GrailsApplicationDiscoveryStrategy() {
            @Override
            GrailsApplication findGrailsApplication() {
                null
            }

            @Override
            ApplicationContext findApplicationContext() {
                context
            }
        })
    }
}

class EvaluationCounter {
    static int count
}

class CountedCommand {

    String name

    static constraints = {
        EvaluationCounter.count++
        name maxSize: 5
    }
}

class CountedThing {

    String name
    Errors errors

    Errors getErrors() {
        if (errors == null) {
            errors = new ValidationErrors(this)
        }
        errors
    }

    Map<String, Constrained> getConstraints() {
        ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)
    }
}

class DueCommand {

    Date due

    static constraints = {
        due max: new Date(1000L)
    }
}

class DueThing {

    Date due
    Errors errors = new ValidationErrors(this)

    Map<String, Constrained> getConstraints() {
        ValidationSupport.getConstrainedPropertiesForClass(DueCommand)
    }
}

class MutableValuesCommand {

    String name
    String letter
    String site

    static constraints = {
        EvaluationCounter.count++
        name maxSize: 5, format: 'declared', order: 3, inList: ['a', 'b'], bindable: false
        letter inList: 'a'..'b'
        site url: true
    }
}

class PricedCommand {

    BigDecimal price

    static constraints = {
        price inList: 1.0..3.0
    }
}

class CustomConstrainedProperty extends DefaultConstrainedProperty {

    CustomConstrainedProperty() {
        super(CountedCommand, 'name', String, [findConstraintFactories: { String name -> [] }] as ConstraintRegistry)
    }
}

class ThingConstraints {

    String name
    Integer size

    static constraints = {
        name maxSize: 5
        size min: 10
    }
}

class ConstrainedThing {

    String name
    Integer size
    Errors errors

    Errors getErrors() {
        if (errors == null) {
            errors = new ValidationErrors(this)
        }
        errors
    }

    Map<String, Constrained> getConstraints() {
        ValidationSupport.getConstrainedPropertiesForClass(ThingConstraints)
    }
}

class CustomConstraint {

    String propertyName = 'name'

    void validate(Object target, Object value, Errors errors) {
        errors.rejectValue(propertyName, 'custom.error')
    }
}

class CustomConstraintThing {

    String name
    Errors errors

    Errors getErrors() {
        if (errors == null) {
            errors = new ValidationErrors(this)
        }
        errors
    }

    Map getConstraints() {
        [name: new CustomConstraint()]
    }
}
