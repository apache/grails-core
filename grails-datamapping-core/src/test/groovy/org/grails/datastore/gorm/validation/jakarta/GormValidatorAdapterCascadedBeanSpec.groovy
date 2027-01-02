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

package org.grails.datastore.gorm.validation.jakarta

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

import jakarta.validation.ConstraintViolation
import jakarta.validation.Path
import jakarta.validation.Valid
import jakarta.validation.Validation
import jakarta.validation.Validator
import jakarta.validation.constraints.NotBlank
import jakarta.validation.executable.ExecutableValidator
import jakarta.validation.groups.ConvertGroup
import jakarta.validation.metadata.BeanDescriptor

import org.springframework.validation.BeanPropertyBindingResult
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The groups a violation is reported in follow the conversions of the beans the provider cascaded through. Hibernate
 * Validator records each of those beans on the path of the violation; with a provider that does not, they are read
 * from the validated object.
 */
class GormValidatorAdapterCascadedBeanSpec extends Specification {

    @Shared
    Validator provider = Validation.buildDefaultValidatorFactory().validator

    @Unroll
    void "the conversions of a bean reached through #property are the ones of its class when the path records no value"() {
        given: 'a provider whose path records no value, and a stop whose class, not its declared type, converts the group'
        def adapter = new GormValidatorAdapter(new PlainPathValidator(provider))
        def errors = new BeanPropertyBindingResult(trail, 'trail')

        expect: 'the provider finds the violation of MarkerChecks through TrailChecks'
        provider.validate(trail, TrailChecks)*.propertyPath*.toString() == [field]

        when: 'the trail is validated in TrailChecks, reporting it alone'
        adapter.validate(trail, errors, false, [TrailChecks] as Class<?>[], [TrailChecks] as Set<Class<?>>)

        then: 'the violation is reported'
        errors.fieldErrors*.field == [field]
        errors.getFieldError(field).code == 'NotBlank'

        when: 'another group is reported'
        errors = new BeanPropertyBindingResult(trail, 'trail')
        adapter.validate(trail, errors, false, [TrailChecks] as Class<?>[], [OtherTrailChecks] as Set<Class<?>>)

        then: 'it is not'
        !errors.hasErrors()

        where:
        property           | trail                                                  | field
        'a property'       | new Trail(stop: stop())                                | 'stop.marker.label'
        'a list'           | new Trail(stops: [stop()])                             | 'stops[0].marker.label'
        'an array'         | new Trail(stopArray: [stop()] as TrailStop[])          | 'stopArray[0].marker.label'
        'a map'            | new Trail(stopsByName: [north: stop()])                | 'stopsByName[north].marker.label'
    }

    void "the declared type stands for an element of a set, which a path that records no value does not tell"() {
        given:
        def adapter = new GormValidatorAdapter(new PlainPathValidator(provider))
        def trail = new Trail(convertingStops: [stop()] as Set, stopSet: [stop()] as Set)
        def errors = new BeanPropertyBindingResult(trail, 'trail')

        expect:
        provider.validate(trail, TrailChecks)*.propertyPath*.toString().sort() == ['convertingStops[].marker.label', 'stopSet[].marker.label']

        when:
        adapter.validate(trail, errors, false, [TrailChecks] as Class<?>[], [TrailChecks] as Set<Class<?>>)

        then: 'the element declared as the converting class is reported, the one declared as its superclass is not'
        errors.fieldErrors*.field == ['convertingStops[].marker.label']
    }

    void "the element Hibernate Validator records on the path stands for an element of a set"() {
        given:
        def adapter = new GormValidatorAdapter(provider)
        def trail = new Trail(stopSet: [stop()] as Set)
        def errors = new BeanPropertyBindingResult(trail, 'trail')

        when:
        adapter.validate(trail, errors, false, [TrailChecks] as Class<?>[], [TrailChecks] as Set<Class<?>>)

        then:
        errors.fieldErrors*.field == ['stopSet[].marker.label']
    }

    private static TrailStop stop() {
        new ConvertingTrailStop(marker: new TrailMarker(label: ''))
    }
}

interface TrailChecks {}

interface MarkerChecks {}

interface OtherTrailChecks {}

@SuppressWarnings('unused')
class Trail {
    @Valid TrailStop stop
    @Valid List<TrailStop> stops
    @Valid TrailStop[] stopArray
    @Valid Map<String, TrailStop> stopsByName
    @Valid Set<TrailStop> stopSet
    @Valid Set<ConvertingTrailStop> convertingStops
}

class TrailStop {
}

@SuppressWarnings('unused')
class ConvertingTrailStop extends TrailStop {
    @Valid
    @ConvertGroup(from = TrailChecks, to = MarkerChecks)
    TrailMarker marker
}

class TrailMarker {
    @NotBlank(groups = MarkerChecks)
    String label
}

/**
 * A provider whose violations carry a path of plain nodes, which record no value, as Bean Validation defines them
 */
class PlainPathValidator implements Validator {

    private final Validator target

    PlainPathValidator(Validator target) {
        this.target = target
    }

    @Override
    <T> Set<ConstraintViolation<T>> validate(T object, Class<?>... groups) {
        Set<ConstraintViolation<T>> plain = new LinkedHashSet<>()
        for (ConstraintViolation<T> violation in target.validate(object, groups)) {
            plain.add((ConstraintViolation<T>) proxy(ConstraintViolation, violation) { Method method ->
                method.name == 'getPropertyPath' ? plainPath(violation.propertyPath) : null
            })
        }
        return plain
    }

    @Override
    <T> Set<ConstraintViolation<T>> validateProperty(T object, String propertyName, Class<?>... groups) {
        target.validateProperty(object, propertyName, groups)
    }

    @Override
    <T> Set<ConstraintViolation<T>> validateValue(Class<T> beanType, String propertyName, Object value, Class<?>... groups) {
        target.validateValue(beanType, propertyName, value, groups)
    }

    @Override
    BeanDescriptor getConstraintsForClass(Class<?> clazz) {
        target.getConstraintsForClass(clazz)
    }

    @Override
    <T> T unwrap(Class<T> type) {
        target.unwrap(type)
    }

    @Override
    ExecutableValidator forExecutables() {
        target.forExecutables()
    }

    private static Path plainPath(Path path) {
        List<Path.Node> nodes = path.collect { Path.Node node -> (Path.Node) proxy(Path.Node, node) { Method method -> null } }
        (Path) proxy(Path, path) { Method method -> method.name == 'iterator' ? nodes.iterator() : null }
    }

    /**
     * A proxy of the one interface, answering with the result of the closure when it gives one and with the target otherwise
     */
    private static Object proxy(Class<?> type, Object target, Closure<?> answer) {
        Proxy.newProxyInstance(type.classLoader, [type] as Class<?>[], { Object proxy, Method method, Object[] args ->
            Object answered = answer.call(method)
            if (answered != null) {
                return answered
            }
            try {
                return method.invoke(target, args)
            }
            catch (InvocationTargetException e) {
                throw e.targetException
            }
        } as InvocationHandler)
    }
}
