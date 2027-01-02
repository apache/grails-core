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

import java.util.concurrent.atomic.AtomicBoolean

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.validation.FieldError

import grails.core.GrailsApplication
import grails.util.Holders
import grails.validation.Constrained
import grails.validation.ConstrainedDelegate
import grails.validation.ValidationErrors
import org.grails.datastore.gorm.support.BeforeValidateHelper
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.validation.ConstraintEvalUtils

class ValidationSupport {

    private static final Logger LOG = LoggerFactory.getLogger(ValidationSupport)
    private static final String FALLBACK_MAPPING_CONTEXT = 'default'
    // Reported once for each class; a ClassValue does not keep a reloaded class reachable.
    private static final ClassValue<AtomicBoolean> FAILURES_REPORTED = new ClassValue<AtomicBoolean>() {
        @Override
        protected AtomicBoolean computeValue(Class<?> type) {
            new AtomicBoolean()
        }
    }

    static final BeforeValidateHelper beforeValidateHelper = new BeforeValidateHelper()

    static boolean validateInstance(object, List fieldsToValidate = null) {
        beforeValidateHelper.invokeBeforeValidate(object, fieldsToValidate)

        if (!object.hasProperty('constraints')) {
            return true
        }

        Map<String, Constrained> constraints = getObjectConstraints(object)
        if (constraints) {
            def localErrors = new ValidationErrors(object, object.class.name)
            def originalErrors = object.errors
            for (originalError in originalErrors.allErrors) {
                if (originalError instanceof FieldError) {
                    if (originalErrors.getFieldError(originalError.field)?.bindingFailure) {
                        localErrors.addError(originalError)
                    }
                } else {
                    localErrors.addError(originalError)
                }
            }
            for (prop in constraints.values()) {
                if (fieldsToValidate == null || fieldsToValidate.contains(prop.propertyName)) {
                    def fieldError = originalErrors.getFieldError(prop.propertyName)
                    if (fieldError == null || !fieldError.bindingFailure) {
                        prop.validate(object, object.getProperty(prop.propertyName), localErrors)
                    }
                }
            }
            object.errors = localErrors
        }

        return !object.errors.hasErrors()
    }

    @CompileDynamic
    private static Map<String, Constrained> getObjectConstraints(object) {
        object.constraints
    }

    @CompileStatic
    static Map<String, Constrained> getConstrainedPropertiesForClass(Class<?> clazz, boolean defaultNullable = false) {
        ConstraintsEvaluator evaluator = findConstraintsEvaluator()
        if (evaluator == null) {
            evaluator = new DefaultConstraintEvaluator()
        }

        Map<String, grails.gorm.validation.ConstrainedProperty> evaluatedConstraints = evaluator.evaluate(clazz, defaultNullable)
        Map<String, Constrained> finalConstraints = [:]
        for (entry in evaluatedConstraints) {
            finalConstraints.put(entry.key, new ConstrainedDelegate(entry.value))
        }
        return finalConstraints
    }

    /**
     * The constraints of a class as data binding reads them: what each property is constrained {@code bindable}.
     *
     * <p>The class is evaluated as {@link #getConstrainedPropertiesForClass} evaluates it, with the shared constraints
     * the configuration defines, except that a declaration the evaluation cannot apply, such as a shared constraint the
     * configuration does not define, does not end it: every {@code bindable} constraint the {@code constraints} blocks
     * declare is read, since none of them depends on what failed, and what failed is logged once for the class, as
     * validation reports it when it validates the class. Where the blocks themselves fail to run, the failure is thrown,
     * so that binding, which cannot know what they declare, binds nothing of the class.</p>
     *
     * @param clazz the class
     * @return the constraints, with every {@code bindable} constraint the class declares
     */
    @CompileStatic
    static Map<String, Constrained> getBindableConstrainedPropertiesForClass(Class<?> clazz) {
        ConstraintsEvaluator evaluator = findConstraintsEvaluator()
        List<String> failures = []
        Map<String, grails.gorm.validation.ConstrainedProperty> evaluatedConstraints
        if (evaluator == null || evaluator.getClass() == DefaultConstraintEvaluator) {
            BindingConstraintsEvaluator bindingEvaluator = evaluator == null ?
                    new BindingConstraintsEvaluator(new KeyValueMappingContext(FALLBACK_MAPPING_CONTEXT), defaultConstraints()) :
                    new BindingConstraintsEvaluator(((DefaultConstraintEvaluator) evaluator).mappingContext, evaluator.defaultConstraints)
            evaluatedConstraints = bindingEvaluator.evaluate(clazz, false)
            failures.addAll(bindingEvaluator.getFailures())
        } else {
            try {
                evaluatedConstraints = evaluator.evaluate(clazz, false)
            } catch (RuntimeException e) {
                BindingConstraintsEvaluator bindingEvaluator =
                        new BindingConstraintsEvaluator(new KeyValueMappingContext(FALLBACK_MAPPING_CONTEXT), defaultConstraints())
                evaluatedConstraints = bindingEvaluator.evaluate(clazz, false)
                failures << e.message
                failures.addAll(bindingEvaluator.getFailures())
            }
        }
        if (!failures.isEmpty() && FAILURES_REPORTED.get(clazz).compareAndSet(false, true)) {
            LOG.warn('The constraints of [{}] could not all be applied: {}. Data binding still leaves out every property ' +
                    'they declare bindable: false; validating the class fails until they are corrected.', clazz.name, failures.join('; '))
        }
        Map<String, Constrained> finalConstraints = [:]
        for (entry in evaluatedConstraints) {
            finalConstraints.put(entry.key, new ConstrainedDelegate(entry.value))
        }
        return finalConstraints
    }

    @CompileStatic
    private static Map<String, Object> defaultConstraints() {
        GrailsApplication application = Holders.findApplication()
        application != null ? ConstraintEvalUtils.getDefaultConstraints(application.config) : Collections.<String, Object> emptyMap()
    }

    /**
     * Whether {@link #getConstrainedPropertiesForClass} evaluates the class of an entity as the validators of its
     * mapping context do: with the framework's own evaluator, reading the types and the derived properties of the
     * entity from the mapping context that maps it.
     *
     * @param entity the entity
     * @return true where an evaluation of the entity's class finds the constraints its validator was built with
     */
    @CompileStatic
    static boolean evaluatesAsValidatorsOf(PersistentEntity entity) {
        ConstraintsEvaluator evaluator = findConstraintsEvaluator()
        if (evaluator == null || evaluator.getClass() != DefaultConstraintEvaluator) {
            return false
        }
        MappingContext mappingContext = ((DefaultConstraintEvaluator) evaluator).mappingContext
        mappingContext != null && mappingContext.is(entity.mappingContext) &&
                mappingContext.getPersistentEntity(entity.name).is(entity)
    }

    /**
     * The constraints evaluator of the running application: the one of its type, the primary one among several, or
     * {@code null} where there is no application context, none, or no single one, or where the application context
     * answers with something else.
     */
    @CompileStatic
    private static ConstraintsEvaluator findConstraintsEvaluator() {
        BeanFactory ctx = Holders.findApplicationContext()
        if (ctx == null) {
            return null
        }
        ObjectProvider provider = ctx.getBeanProvider(ConstraintsEvaluator)
        Object evaluator = provider?.getIfUnique()
        evaluator instanceof ConstraintsEvaluator ? (ConstraintsEvaluator) evaluator : null
    }
}
