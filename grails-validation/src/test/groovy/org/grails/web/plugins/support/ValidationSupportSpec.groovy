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

import java.lang.ref.WeakReference

import org.springframework.context.ApplicationContext
import org.springframework.context.MessageSource
import org.springframework.context.support.GenericApplicationContext
import org.springframework.context.support.StaticMessageSource
import org.springframework.validation.Errors
import spock.lang.Specification

import grails.core.GrailsApplication
import grails.gorm.validation.ConstrainedProperty
import grails.gorm.validation.DefaultConstrainedProperty
import grails.util.Environment
import grails.util.Holders
import grails.validation.Constrained
import grails.validation.ConstrainedDelegate
import grails.validation.ValidationErrors
import org.grails.core.lifecycle.ShutdownOperations
import org.grails.core.support.GrailsApplicationDiscoveryStrategy
import org.grails.datastore.gorm.validation.constraints.AbstractConstraint
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.gorm.validation.constraints.factory.DefaultConstraintFactory
import org.grails.datastore.gorm.validation.constraints.registry.ConstraintRegistry
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext

class ValidationSupportSpec extends Specification {

    List<ApplicationContext> contexts = []

    void setup() {
        Holders.clear()
        EvaluationCounter.count = 0
    }

    void cleanup() {
        ValidationSupport.clearConstraintsCache()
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

    void 'constraints are evaluated #evaluations time(s) in two calls for a property with #description'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        ConfigurableCommand.rules = rules

        when:
        2.times { ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand) }

        then:
        EvaluationCounter.count == evaluations

        cleanup:
        ConfigurableCommand.rules = null

        where:
        description              | rules                                                                               || evaluations
        'a minimum date'         | { due min: new Date(1L) }                                                           || 2
        'an excluded date'       | { due notEqual: new Date(1L) }                                                      || 2
        'a range of dates'       | { due range: new ObjectRange(new Date(1L), new Date(2L)) }                          || 2
        'a list of dates'        | { due inList: [new Date(1L)] }                                                      || 2
        'a validator closure'    | { due validator: { value -> value != null } }                                       || 2
        'mutable metadata'       | { due example: new Date(1L) }                                                       || 2
        'an array'               | { due example: [1, 2] as int[] }                                                    || 2
        'nested attributes'      | { due attributes: [options: ['a']] }                                                || 2
        'sorted attributes'      | { due attributes: new TreeMap(a: 1) }                                               || 2
        'read-only attributes'   | { due attributes: Collections.unmodifiableMap([a: 1]) }                             || 2
        'a list of its own kind' | { name inList: new CaseInsensitiveList(['a']) }                                     || 2
        'an unmodifiable list'   | { name inList: Collections.unmodifiableList(['a']) }                                || 2
        'an array list'          | { name inList: ['a', 'b'] }                                                         || 1
        'a linked list'          | { name inList: new LinkedList(['a']) }                                              || 1
        'a list of an array'     | { name inList: Arrays.asList('a') }                                                 || 1
        'an immutable list'      | { name inList: List.of('a', 'b', 'c') }                                             || 1
        'an empty range'         | { name inList: new EmptyRange('a') }                                                || 1
        'plain attributes'       | { due attributes: [rows: 2] }                                                       || 1
        'immutable metadata'     | { due example: java.time.Instant.EPOCH }                                            || 1
        'immutable ranges'       | { due attributes: [sizes: 1..5, letters: 'a'..'z', numbers: 1G..5G] }               || 1
        'a zone and an enum'     | { due attributes: [zone: java.time.ZoneOffset.UTC, day: java.time.DayOfWeek.MONDAY] } || 1
        'built-in constraints'   | { name blank: false, email: true, creditCard: false, matches: '.*', size: 1..9, minSize: 1, notEqual: 'x', url: true, nullable: true } || 1
    }

    void 'reading an inList of its own kind does not change what it contains'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        ConfigurableCommand.rules = { name inList: new CaseInsensitiveList(['a']) }
        ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand)
        def constrained = ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand).name
        def command = new ConfigurableCommand(name: 'A')
        def errors = new ValidationErrors(command)

        expect:
        constrained.inList.contains('A')

        when:
        constrained.validate(command, command.name, errors)

        then:
        !errors.hasErrors()

        cleanup:
        ConfigurableCommand.rules = null
    }

    void 'the error of an inList of its own kind keeps that list'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def allowed = new CaseInsensitiveList(['a'])
        ConfigurableCommand.rules = { name inList: allowed }
        def constrained = ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand).name
        def command = new ConfigurableCommand(name: 'b')
        def errors = new ValidationErrors(command)

        when:
        constrained.validate(command, command.name, errors)
        def fieldError = errors.getFieldError('name')

        then:
        fieldError.code == 'not.inList'
        fieldError.arguments[3].is(allowed)
        ((List) fieldError.arguments[3]).contains('A')

        cleanup:
        ConfigurableCommand.rules = null
    }

    void 'the attributes that a constraints block gives keep the way they compare their keys'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def attributes = new TreeMap(String.CASE_INSENSITIVE_ORDER)
        attributes.rows = 2
        ConfigurableCommand.rules = { due attributes: attributes }

        when:
        ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand)
        def constrained = ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand).due

        then:
        constrained.property.attributes.get('ROWS') == 2

        cleanup:
        ConfigurableCommand.rules = null
    }

    void 'a subclass of the default evaluator is asked on every call'() {
        given:
        def evaluator = new LimitingEvaluator()
        useApplicationContext(evaluator)

        when:
        evaluator.limit = 3
        def first = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)
        evaluator.limit = 4
        def second = ValidationSupport.getConstrainedPropertiesForClass(CountedCommand)

        then:
        first.name.maxSize == 3
        second.name.maxSize == 4
    }

    void 'the default evaluator is asked on every call when it has a registry of its own kind'() {
        given:
        def registry = new DefaultConstraintRegistry(new StaticMessageSource()) {
        }
        useApplicationContext(new DefaultConstraintEvaluator(registry, new KeyValueMappingContext('test'), [:]))

        when:
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }

        then:
        EvaluationCounter.count == 2
    }

    void 'the state of a custom constraint does not reach other callers'() {
        given:
        def registry = new DefaultConstraintRegistry(new StaticMessageSource())
        registry.addConstraint(OnceConstraint)
        useApplicationContext(new DefaultConstraintEvaluator(registry, new KeyValueMappingContext('test'), [:]))
        ConfigurableCommand.rules = { name once: true }

        when:
        def errorCounts = (1..2).collect {
            def command = new ConfigurableCommand(name: 'a')
            def errors = new ValidationErrors(command)
            ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand).name.validate(command, command.name, errors)
            errors.errorCount
        }

        then:
        errorCounts == [0, 0]

        cleanup:
        ConfigurableCommand.rules = null
    }

    void 'a constraint applies from the next lookup when #description registers it after the first'() {
        given:
        def messageSource = new StaticMessageSource()
        def registry = new DefaultConstraintRegistry(messageSource)
        useApplicationContext(new DefaultConstraintEvaluator(registry, new KeyValueMappingContext('test'), [:]))
        ConfigurableCommand.rules = { name externalRule: true }

        expect: 'the rule is not known yet'
        nameErrorCodes('bad') == []

        when:
        register(registry, messageSource)

        then:
        nameErrorCodes('bad') == ['external.invalid']
        nameErrorCodes('good') == []

        cleanup:
        ConfigurableCommand.rules = null

        where:
        description                | register
        'addConstraint'            | { r, m -> r.addConstraint(ExternalRuleConstraint) }
        'addConstraint with types' | { r, m -> r.addConstraint(ExternalRuleConstraint, [String]) }
        'addConstraintFactory'     | { r, m -> r.addConstraintFactory(new DefaultConstraintFactory(ExternalRuleConstraint, m, [String])) }
        'setConstraintFactories'   | { r, m -> r.setConstraintFactories(new DefaultConstraintFactory(ExternalRuleConstraint, m, [String])) }
    }

    void 'a default constraint of the application applies from the next lookup when it is registered after the first'() {
        given: 'a default that is ignored, not kept as metadata, while its constraint is unknown'
        def registry = new DefaultConstraintRegistry(new StaticMessageSource())
        def defaults = ['*': [externalRule: true]]
        useApplicationContext(new DefaultConstraintEvaluator(registry, new KeyValueMappingContext('test'), defaults))
        ConfigurableCommand.rules = { name maxSize: 5 }

        expect:
        nameErrorCodes('bad') == []

        when:
        registry.addConstraint(ExternalRuleConstraint)

        then:
        nameErrorCodes('bad') == ['external.invalid']

        cleanup:
        ConfigurableCommand.rules = null
    }

    void 'constraints with metadata are evaluated once until a constraint is registered'() {
        given:
        def registry = new DefaultConstraintRegistry(new StaticMessageSource())
        useApplicationContext(new DefaultConstraintEvaluator(registry, new KeyValueMappingContext('test'), [:]))
        ConfigurableCommand.rules = { name widget: 'textarea', example: true }

        when:
        3.times { ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand) }

        then:
        EvaluationCounter.count == 1

        when:
        registry.addConstraint(ExternalRuleConstraint)
        3.times { ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand) }

        then:
        EvaluationCounter.count == 2

        cleanup:
        ConfigurableCommand.rules = null
    }

    void 'a constraint registered while the constraints are evaluated applies from the next lookup'() {
        given:
        def registry = new DefaultConstraintRegistry(new StaticMessageSource())
        useApplicationContext(new DefaultConstraintEvaluator(registry, new KeyValueMappingContext('test'), [:]))
        ConfigurableCommand.rules = {
            name externalRule: true
            if (EvaluationCounter.count == 1) {
                registry.addConstraint(ExternalRuleConstraint)
            }
        }

        expect:
        nameErrorCodes('bad') == []
        nameErrorCodes('bad') == ['external.invalid']

        cleanup:
        ConfigurableCommand.rules = null
    }

    void 'enabling reloading evaluates the constraints again, and so does disabling it'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())
        def limit = 5
        ConfigurableCommand.rules = { name maxSize: limit }
        def environment = Environment.current
        def maxSize = { ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand).name.maxSize }

        expect: 'the constraints are cached'
        maxSize() == 5

        when:
        System.setProperty(Environment.RELOAD_LOCATION, '.')
        System.setProperty(Environment.RELOAD_ENABLED, 'true')
        limit = 6

        then:
        maxSize() == 6

        when:
        limit = 7

        then:
        maxSize() == 7

        when:
        System.clearProperty(Environment.RELOAD_ENABLED)
        System.clearProperty(Environment.RELOAD_LOCATION)
        environment.@reloadLocation = null
        limit = 8

        then:
        maxSize() == 8

        cleanup:
        System.clearProperty(Environment.RELOAD_ENABLED)
        System.clearProperty(Environment.RELOAD_LOCATION)
        environment.@reloadLocation = null
        ConfigurableCommand.rules = null
    }

    void 'every shutdown clears the cached constraints'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())

        when:
        2.times {
            2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }
            ShutdownOperations.runOperations()
        }

        then:
        EvaluationCounter.count == 2
    }

    void 'an application that has been shut down can be garbage collected'() {
        given:
        WeakReference<ConstraintsEvaluator> evaluator = cacheConstraintsOfTemporaryApplication()

        when:
        ShutdownOperations.runOperations()

        then:
        isCollected(evaluator)
    }

    void 'the message source of an application that has been shut down can be garbage collected'() {
        given:
        WeakReference<MessageSource> messageSource = cacheConstraintsOfTemporaryMessageSource()

        when:
        ShutdownOperations.runOperations()

        then:
        isCollected(messageSource)
    }

    void 'the cache does not keep a class from being garbage collected while the application runs'() {
        given:
        useApplicationContext(new DefaultConstraintEvaluator())

        when:
        WeakReference<Class> type = cacheConstraintsOfTemporaryClass()

        then:
        EvaluationCounter.count == 1

        when: 'Groovy, which keeps soft references to the meta data of a class whether or not it is cached, drops them'
        clearSoftReferences()

        then:
        isCollected(type)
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

    void 'an evaluator that is not the default one is asked on every call'() {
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
        when:
        useApplicationContext(new DefaultConstraintEvaluator())
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }

        then:
        EvaluationCounter.count == 1

        when:
        useApplicationContext(new DefaultConstraintEvaluator())
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }

        then:
        EvaluationCounter.count == 2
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

    void 'validateInstance calls a validate method added to the meta class of #description'() {
        given:
        def constraint = newConstraint.call()
        constraint.metaClass.validate = { Object target, Object value, Errors errors ->
            errors.rejectValue('name', 'added.error')
        }
        def thing = new CustomConstraintThing(constraint: constraint, name: 'valid')

        expect:
        !ValidationSupport.validateInstance(thing)
        thing.errors.getFieldError('name').code == 'added.error'

        where:
        description              | newConstraint
        'a constraint delegate'  | { new ConstrainedDelegate(new CustomConstrainedProperty()) }
        'a constrained property' | { newConstrainedProperty() }
        'a property subclass'    | { new CustomConstrainedProperty() }
    }

    void 'validateInstance calls the validate method of a category for #description'() {
        given:
        def thing = new CustomConstraintThing(constraint: constraint, name: 'valid')

        expect:
        ValidationSupport.validateInstance(thing)

        when:
        def valid = use(RejectingCategory) { ValidationSupport.validateInstance(thing) }

        then:
        !valid
        thing.errors.getFieldError('name').code == 'category.error'

        where:
        description              | constraint
        'a constraint delegate'  | new ConstrainedDelegate(newConstrainedProperty())
        'a constrained property' | newConstrainedProperty()
    }

    void 'validateInstance calls the validate method that a constrained property subclass #description'() {
        given:
        def thing = new CustomConstraintThing(constraint: constraint, name: 'forbidden')

        expect:
        !ValidationSupport.validateInstance(thing)
        thing.errors.getFieldError('name').code == code

        where:
        description                    | constraint                           || code
        'overloads for the value type' | new OverloadingConstrainedProperty() || 'overload.error'
        'overrides'                    | new OverridingConstrainedProperty()  || 'override.error'
    }

    void 'validateInstance uses a property name added to the meta class of a constraint'() {
        given:
        def constraint = new ConstrainedDelegate(new CustomConstrainedProperty())
        constraint.metaClass.getPropertyName = { -> 'other' }
        def validated = []
        constraint.metaClass.validate = { Object target, Object value, Errors errors -> validated << value }
        def thing = new CustomConstraintThing(constraint: constraint, name: 'name value', other: 'other value')

        when:
        ValidationSupport.validateInstance(thing, ['name'])

        then:
        validated.empty

        when:
        ValidationSupport.validateInstance(thing, ['other'])

        then:
        validated == ['other value']
    }

    void 'validateInstance accepts an object without constraints'() {
        expect:
        ValidationSupport.validateInstance(new Object())
    }

    private static DefaultConstrainedProperty newConstrainedProperty() {
        new DefaultConstrainedProperty(CountedCommand, 'name', String, new DefaultConstraintRegistry(new StaticMessageSource()))
    }

    private static List<String> nameErrorCodes(String name) {
        def command = new ConfigurableCommand(name: name)
        def errors = new ValidationErrors(command)
        ValidationSupport.getConstrainedPropertiesForClass(ConfigurableCommand).name.validate(command, command.name, errors)
        errors.allErrors*.code
    }

    private static Errors priceErrors(Constrained constrained, BigDecimal price) {
        def command = new PricedCommand(price: price)
        def errors = new ValidationErrors(command)
        constrained.validate(command, command.price, errors)
        errors
    }

    private WeakReference<ConstraintsEvaluator> cacheConstraintsOfTemporaryApplication() {
        def evaluator = new DefaultConstraintEvaluator()
        useTemporarily(evaluator)
        new WeakReference<ConstraintsEvaluator>(evaluator)
    }

    private WeakReference<MessageSource> cacheConstraintsOfTemporaryMessageSource() {
        def messageSource = new StaticMessageSource()
        useTemporarily(new DefaultConstraintEvaluator(messageSource))
        new WeakReference<MessageSource>(messageSource)
    }

    private void useTemporarily(ConstraintsEvaluator evaluator) {
        useApplicationContext(evaluator)
        2.times { ValidationSupport.getConstrainedPropertiesForClass(CountedCommand) }
        assert EvaluationCounter.count == 1
        Holders.clear()
        contexts*.close()
        contexts.clear()
    }

    private static WeakReference<Class> cacheConstraintsOfTemporaryClass() {
        def loader = new GroovyClassLoader(ValidationSupportSpec.classLoader)
        def type = loader.parseClass("""
class TemporaryCommand {
    String name
    static constraints = {
        org.grails.web.plugins.support.EvaluationCounter.count++
        name maxSize: 5
    }
}
""")
        2.times { ValidationSupport.getConstrainedPropertiesForClass(type) }
        new WeakReference<Class>(type)
    }

    /**
     * The virtual machine clears all soft references before it fails an allocation, here of more than the whole heap.
     */
    private static void clearSoftReferences() {
        try {
            new long[(Runtime.runtime.maxMemory().intdiv(8) + 1) as int]
        } catch (OutOfMemoryError ignored) {
            // as intended
        }
    }

    private static boolean isCollected(WeakReference<?> reference) {
        for (int i = 0; i < 50 && reference.get() != null; i++) {
            System.gc()
            sleep(20)
        }
        reference.get() == null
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

class ConfigurableCommand {

    static Closure rules

    String name
    Date due

    static constraints = {
        EvaluationCounter.count++
        def configured = (Closure) rules.clone()
        configured.delegate = delegate
        configured.resolveStrategy = Closure.DELEGATE_FIRST
        configured.call()
    }
}

class CaseInsensitiveList extends ArrayList<String> {

    CaseInsensitiveList(Collection<String> values) {
        super(values)
    }

    @Override
    boolean contains(Object value) {
        any { it.equalsIgnoreCase(value as String) }
    }
}

/**
 * Accepts a value only the first time it validates.
 */
class OnceConstraint extends AbstractConstraint {

    private boolean used

    OnceConstraint(Class<?> owner, String propertyName, Object parameter, MessageSource messageSource) {
        super(owner, propertyName, parameter, messageSource)
    }

    @Override
    protected Object validateParameter(Object parameter) {
        parameter
    }

    @Override
    protected void processValidate(Object target, Object value, Errors errors) {
        if (used) {
            errors.rejectValue(constraintPropertyName, 'used')
        }
        used = true
    }

    @Override
    boolean supports(Class type) {
        true
    }

    @Override
    String getName() {
        'once'
    }
}

class ExternalRuleConstraint extends AbstractConstraint {

    ExternalRuleConstraint(Class<?> owner, String propertyName, Object parameter, MessageSource messageSource) {
        super(owner, propertyName, parameter, messageSource)
    }

    @Override
    protected Object validateParameter(Object parameter) {
        parameter
    }

    @Override
    protected void processValidate(Object target, Object value, Errors errors) {
        if (value == 'bad') {
            errors.rejectValue(constraintPropertyName, 'external.invalid')
        }
    }

    @Override
    boolean supports(Class type) {
        true
    }

    @Override
    String getName() {
        'externalRule'
    }
}

class LimitingEvaluator extends DefaultConstraintEvaluator {

    int limit

    @Override
    Map evaluate(Class type, boolean defaultNullable) {
        def constrainedProperties = super.evaluate(type, defaultNullable)
        constrainedProperties.name.applyConstraint('maxSize', limit)
        constrainedProperties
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

class OverloadingConstrainedProperty extends CustomConstrainedProperty {

    void validate(CustomConstraintThing target, String value, Errors errors) {
        errors.rejectValue(propertyName, 'overload.error')
    }
}

class OverridingConstrainedProperty extends CustomConstrainedProperty {

    @Override
    void validate(Object target, Object value, Errors errors) {
        errors.rejectValue(propertyName, 'override.error')
    }
}

class RejectingCategory {

    static void validate(ConstrainedProperty self, Object target, Object value, Errors errors) {
        errors.rejectValue('name', 'category.error')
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

    Object constraint = new CustomConstraint()
    String name
    String other
    Errors errors

    Errors getErrors() {
        if (errors == null) {
            errors = new ValidationErrors(this)
        }
        errors
    }

    Map getConstraints() {
        [name: constraint]
    }
}
