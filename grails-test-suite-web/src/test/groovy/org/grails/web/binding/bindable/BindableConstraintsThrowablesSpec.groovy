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

import groovy.transform.CompileStatic

import org.springframework.validation.Validator
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.validation.PersistentEntityValidator
import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.web.databinding.DataBindingUtils
import org.apache.grails.core.testing.support.ConstructedThrowables
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.validation.ConstraintEvalUtils

/**
 * Pins that finding which properties a class constrains {@code bindable: false} or {@code bindable: true} throws
 * nothing once it has been found for the class: binding neither looks up the constraints of a class in the ways it
 * does not have them, which threw a missing property or missing method exception each, nor evaluates the
 * {@code constraints} block of a domain class again, which threw one for each constraint, nor asks each constraint in
 * the ways it does not answer.
 *
 * <p>A domain class is read from the constraints its validator already holds, so its first bind throws nothing either,
 * unless it has a derived property, whose constraints a validator does not hold. Only the exceptions the constraints
 * are found with are counted.</p>
 */
class BindableConstraintsThrowablesSpec extends Specification implements ControllerUnitTest<BindableMatrixController>, DataTest {

    private static final List<String> DOMAINS = BindableMatrix.FIXTURES.findAll { it.value.domain }.keySet().toList()

    /**
     * No datastore maps the class a domain class embeds, so its constraints block, of one constraint, is evaluated,
     * once.
     */
    private static final int EMBEDDED_CONSTRAINTS_EVALUATED_ONCE = 1

    /**
     * The constraints the constraints block of {@link BcAuthor} declares.
     */
    private static final int BC_AUTHOR_CONSTRAINTS = 2

    /**
     * A validator holds no constraints for a derived property, so the constraints block of {@link BcDerived}, of three
     * constraints, is evaluated for binding, once.
     */
    private static final int BC_DERIVED_CONSTRAINTS_EVALUATED_ONCE = 3

    Closure doWithConfig() {{ config ->
        config['grails.gorm.default.constraints'] = {
            '*'(nullable: true)
            bcShared(maxSize: 50)
        }
        config['dataSources'] = [secondary: [url: 'jdbc:h2:mem:secondary']]
    }}

    Class<?>[] getDomainClassesToMock() {
        DOMAINS.collect { BindableMatrix.FIXTURES[it].type } as Class<?>[]
    }

    void setup() {
        ConstraintEvalUtils.clearDefaultConstraints()
        DataBindingUtils.clearBindingCaches()
    }

    void cleanup() {
        ConstraintEvalUtils.clearDefaultConstraints()
        DataBindingUtils.clearBindingCaches()
    }

    @Unroll
    void 'binding #fixture again throws nothing in finding its bindable constraints'() {
        given:
        bind(fixture)

        when:
        ConstructedThrowables thrown = bindCounting(fixture)

        then:
        lookupThrowables(thrown) == []

        where:
        fixture << BindableMatrix.FIXTURES.keySet().toList()
    }

    @Unroll
    void 'binding the domain class #fixture for the first time throws #expected in finding its bindable constraints'() {
        given: 'the classes the binder reads the domain class with are set up by a bind of another instance of them'
        bind('BcPlainPogo')

        when:
        ConstructedThrowables thrown = bindCounting(fixture)

        then:
        lookupThrowables(thrown).size() == expected

        where:
        fixture << DOMAINS
        expected = [BcPublisher: EMBEDDED_CONSTRAINTS_EVALUATED_ONCE, BcDerived: BC_DERIVED_CONSTRAINTS_EVALUATED_ONCE][fixture] ?: 0
    }

    void 'a class with a propertyMissing method of its own is not asked for its constraints, which it does not declare'() {
        given:
        bind('BcPropertyMissingPogo')

        when:
        ConstructedThrowables thrown = bindCounting('BcPropertyMissingPogo')

        then:
        thrown.count(MissingPropertyException) == 0
    }

    void 'a domain class whose validator holds no constraints has its constraints block evaluated, on its first bind only'() {
        given:
        PersistentEntity entity = grailsApplication.mappingContext.getPersistentEntity(BcAuthor.name)
        Validator original = grailsApplication.mappingContext.getEntityValidator(entity)
        grailsApplication.mappingContext.addEntityValidator(entity, new NoConstraintsValidator())

        when:
        ConstructedThrowables first = bindCounting('BcAuthor')
        ConstructedThrowables second = bindCounting('BcAuthor')

        then: 'each constraint of the block throws a missing method exception as it is evaluated'
        lookupThrowables(first).size() == BC_AUTHOR_CONSTRAINTS
        lookupThrowables(second) == []

        cleanup:
        grailsApplication.mappingContext.addEntityValidator(entity, original)
    }

    void 'a domain class whose validator is rebuilt is read from the new validator, without evaluating its constraints block'() {
        given:
        bind('BcAuthor')
        PersistentEntity entity = grailsApplication.mappingContext.getPersistentEntity(BcAuthor.name)
        Validator original = grailsApplication.mappingContext.getEntityValidator(entity)
        def evaluator = new DefaultConstraintEvaluator(applicationContext, grailsApplication.mappingContext)
        grailsApplication.mappingContext.addEntityValidator(entity, new PersistentEntityValidator(entity, applicationContext, evaluator))

        when:
        ConstructedThrowables thrown = bindCounting('BcAuthor')

        then:
        lookupThrowables(thrown) == []

        cleanup:
        grailsApplication.mappingContext.addEntityValidator(entity, original)
    }

    void 'a constraint that is a map is looked up as before, on the first bind of its class only'() {
        when:
        ConstructedThrowables first = bindCounting('BcMapValuesPogo')
        ConstructedThrowables second = bindCounting('BcMapValuesPogo')

        then: 'a map answers property lookups itself, so the lookups are made, once, as they always were'
        lookupThrowables(first).size() == 4
        lookupThrowables(second) == []
    }

    /**
     * The throwables the constraints of the class were found with: the missing property and missing method exceptions
     * binding threw looking them up, and any that passed through the code that finds them.
     */
    private static List<String> lookupThrowables(ConstructedThrowables thrown) {
        thrown.descriptions.findAll { String description ->
            description.startsWith(MissingPropertyException.name) || description.startsWith(MissingMethodException.name) ||
                    description.contains('MissingPropertyExceptionNoStack') || description.contains('MissingMethodExceptionNoStack') ||
                    description =~ /at (org\.grails\.web\.databinding\.(BindableConstraints|MetaClassLookups|BindingIncludeLists)|grails\.web\.databinding\.DataBindingUtils\.(get|add)\w*PropertyNames)/
        }
    }

    private static void bind(String fixture) {
        Map definition = BindableMatrix.FIXTURES[fixture]
        Object target = ((Class) definition.type).getDeclaredConstructor().newInstance()
        Map source = BindableMatrix.copySource((Map) definition.source)
        DataBindingUtils.bindObjectToInstance(target, source, new ArrayList(source.keySet()), [], null)
    }

    @CompileStatic
    private static ConstructedThrowables bindCounting(String fixture) {
        Map definition = BindableMatrix.FIXTURES[fixture]
        Object target = ((Class) definition.type).getDeclaredConstructor().newInstance()
        Map source = BindableMatrix.copySource((Map) definition.source)
        List include = new ArrayList(source.keySet())
        ConstructedThrowables.during {
            DataBindingUtils.bindObjectToInstance(target, source, include, [], null)
        }
    }
}
