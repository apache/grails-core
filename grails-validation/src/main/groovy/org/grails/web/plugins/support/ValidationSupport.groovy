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

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.validation.Errors
import org.springframework.validation.FieldError
import org.springframework.validation.ObjectError

import grails.gorm.validation.ConstrainedProperty
import grails.gorm.validation.DefaultConstrainedProperty
import grails.util.Environment
import grails.util.Holders
import grails.validation.Constrained
import grails.validation.ConstrainedDelegate
import grails.validation.ValidationErrors
import org.grails.datastore.gorm.support.BeforeValidateHelper
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator

@CompileStatic
class ValidationSupport {

    static final BeforeValidateHelper beforeValidateHelper = new BeforeValidateHelper()

    /**
     * The constraints evaluated by the most recently used {@link ConstraintsEvaluator} bean.
     * <p>
     * One entry on purpose: an application has one evaluator, while a map keyed by evaluator would retain the
     * application context of every evaluator ever seen. A different evaluator, as after the context is replaced,
     * replaces the entry. Volatile so that a thread seeing an entry sees it fully constructed; a race merely
     * evaluates some constraints twice.
     */
    private static volatile EvaluatedConstraints evaluatedConstraints

    static boolean validateInstance(Object object, List fieldsToValidate = null) {
        beforeValidateHelper.invokeBeforeValidate(object, fieldsToValidate)

        if (!object.hasProperty('constraints')) {
            return true
        }

        Map<String, Constrained> constraints = getObjectConstraints(object)
        if (constraints) {
            ValidationErrors localErrors = new ValidationErrors(object, object.getClass().name)
            Errors originalErrors = getObjectErrors(object)
            for (ObjectError originalError in originalErrors.allErrors) {
                if (originalError instanceof FieldError) {
                    if (originalErrors.getFieldError(((FieldError) originalError).field)?.bindingFailure) {
                        localErrors.addError(originalError)
                    }
                } else {
                    localErrors.addError(originalError)
                }
            }
            for (Object constraint in constraints.values()) {
                String propertyName = getPropertyName(constraint)
                if (fieldsToValidate == null || fieldsToValidate.contains(propertyName)) {
                    FieldError fieldError = originalErrors.getFieldError(propertyName)
                    if (fieldError == null || !fieldError.bindingFailure) {
                        validateProperty(constraint, object, getPropertyValue(object, propertyName), localErrors)
                    }
                }
            }
            setObjectErrors(object, localErrors)
        }

        return !getObjectErrors(object).hasErrors()
    }

    /**
     * The constraints of a class. Those evaluated by the application's {@link ConstraintsEvaluator} bean are
     * evaluated once for each class and evaluator, unless class reloading is enabled.
     *
     * @return a new map, which the caller may change, as well as the constrained properties in it, without affecting
     * other callers
     */
    static Map<String, Constrained> getConstrainedPropertiesForClass(Class<?> clazz, boolean defaultNullable = false) {
        ConstraintsEvaluator evaluator = findConstraintsEvaluator()
        if (evaluator == null) {
            // there is no evaluator to cache for, only one made for this call
            evaluatedConstraints = null
            return delegateTo(new DefaultConstraintEvaluator().evaluate(clazz, defaultNullable))
        }

        EvaluatedConstraints evaluated = evaluatedConstraints
        if (evaluated == null || !evaluated.evaluator.is(evaluator)) {
            evaluated = new EvaluatedConstraints(evaluator, !Environment.current.isReloadEnabled())
            evaluatedConstraints = evaluated
        }
        if (!evaluated.cacheable) {
            return delegateTo(evaluator.evaluate(clazz, defaultNullable))
        }

        ConcurrentMap<Class<?>, Map<String, DefaultConstrainedProperty>> constraintsByClass =
                defaultNullable ? evaluated.defaultNullable : evaluated.defaultRequired
        Map<String, DefaultConstrainedProperty> cached = constraintsByClass.get(clazz)
        if (cached == null) {
            // not computeIfAbsent, as a constraints block may ask for the constraints of another class
            Map<String, ConstrainedProperty> constrainedProperties = evaluator.evaluate(clazz, defaultNullable)
            cached = asCopyable(constrainedProperties)
            if (cached == null) {
                return delegateTo(constrainedProperties)
            }
            constraintsByClass.putIfAbsent(clazz, cached)
        }
        Map<String, Constrained> constraints = new LinkedHashMap<>()
        for (Map.Entry<String, DefaultConstrainedProperty> entry in cached.entrySet()) {
            constraints.put(entry.key, ConstrainedDelegate.copyOnWrite(entry.value))
        }
        return constraints
    }

    private static ConstraintsEvaluator findConstraintsEvaluator() {
        BeanFactory ctx = Holders.findApplicationContext()
        if (ctx == null) {
            return null
        }
        try {
            return ctx.getBean(ConstraintsEvaluator)
        } catch (NoSuchBeanDefinitionException e) {
            return null
        }
    }

    /**
     * @return the constrained properties, or null if a custom evaluator made one of a type that cannot be copied, and
     * so cannot be shared without one caller's changes reaching the others
     */
    private static Map<String, DefaultConstrainedProperty> asCopyable(Map<String, ConstrainedProperty> constrainedProperties) {
        Map<String, DefaultConstrainedProperty> copyable = new LinkedHashMap<>()
        for (Map.Entry<String, ConstrainedProperty> entry in constrainedProperties.entrySet()) {
            // the exact class, as the copy of a subclass would lose what the subclass adds
            if (entry.value?.getClass() != DefaultConstrainedProperty) {
                return null
            }
            copyable.put(entry.key, (DefaultConstrainedProperty) entry.value)
        }
        return copyable
    }

    private static Map<String, Constrained> delegateTo(Map<String, ConstrainedProperty> constrainedProperties) {
        Map<String, Constrained> constraints = new LinkedHashMap<>()
        for (Map.Entry<String, ConstrainedProperty> entry in constrainedProperties.entrySet()) {
            constraints.put(entry.key, new ConstrainedDelegate(entry.value))
        }
        return constraints
    }

    private static String getPropertyName(Object constraint) {
        constraint instanceof ConstrainedProperty ?
                ((ConstrainedProperty) constraint).propertyName :
                getPropertyNameDynamically(constraint)
    }

    private static void validateProperty(Object constraint, Object target, Object value, Errors errors) {
        if (constraint instanceof ConstrainedProperty) {
            ((ConstrainedProperty) constraint).validate(target, value, errors)
        } else {
            validatePropertyDynamically(constraint, target, value, errors)
        }
    }

    @CompileDynamic
    private static String getPropertyNameDynamically(Object constraint) {
        constraint.propertyName
    }

    @CompileDynamic
    private static void validatePropertyDynamically(Object constraint, Object target, Object value, Errors errors) {
        constraint.validate(target, value, errors)
    }

    @CompileDynamic
    private static Map<String, Constrained> getObjectConstraints(Object object) {
        object.constraints
    }

    @CompileDynamic
    private static Errors getObjectErrors(Object object) {
        object.errors
    }

    @CompileDynamic
    private static void setObjectErrors(Object object, Errors errors) {
        object.errors = errors
    }

    @CompileDynamic
    private static Object getPropertyValue(Object object, String propertyName) {
        object.getProperty(propertyName)
    }

    private static final class EvaluatedConstraints {

        final ConstraintsEvaluator evaluator
        final boolean cacheable
        final ConcurrentMap<Class<?>, Map<String, DefaultConstrainedProperty>> defaultRequired = new ConcurrentHashMap<>()
        final ConcurrentMap<Class<?>, Map<String, DefaultConstrainedProperty>> defaultNullable = new ConcurrentHashMap<>()

        EvaluatedConstraints(ConstraintsEvaluator evaluator, boolean cacheable) {
            this.evaluator = evaluator
            this.cacheable = cacheable
        }
    }
}
