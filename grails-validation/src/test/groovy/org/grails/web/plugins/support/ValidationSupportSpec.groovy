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
import grails.util.Holders
import grails.validation.Constrained
import grails.validation.ValidationErrors
import org.grails.core.support.GrailsApplicationDiscoveryStrategy
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator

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
        second.name.is(first.name)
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
