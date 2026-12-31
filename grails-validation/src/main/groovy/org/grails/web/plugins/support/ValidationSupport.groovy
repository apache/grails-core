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
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.MonthDay
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.Period
import java.time.Year
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.regex.Pattern

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.codehaus.groovy.runtime.GroovyCategorySupport
import org.codehaus.groovy.runtime.InvokerHelper

import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.validation.Errors
import org.springframework.validation.FieldError
import org.springframework.validation.ObjectError

import grails.gorm.validation.ConstrainedProperty
import grails.gorm.validation.Constraint
import grails.gorm.validation.DefaultConstrainedProperty
import grails.util.Environment
import grails.util.Holders
import grails.validation.Constrained
import grails.validation.ConstrainedDelegate
import grails.validation.ValidationErrors
import org.grails.core.lifecycle.ShutdownOperations
import org.grails.datastore.gorm.support.BeforeValidateHelper
import org.grails.datastore.gorm.validation.constraints.BlankConstraint
import org.grails.datastore.gorm.validation.constraints.CreditCardConstraint
import org.grails.datastore.gorm.validation.constraints.EmailConstraint
import org.grails.datastore.gorm.validation.constraints.InListConstraint
import org.grails.datastore.gorm.validation.constraints.MatchesConstraint
import org.grails.datastore.gorm.validation.constraints.MaxConstraint
import org.grails.datastore.gorm.validation.constraints.MaxSizeConstraint
import org.grails.datastore.gorm.validation.constraints.MinConstraint
import org.grails.datastore.gorm.validation.constraints.MinSizeConstraint
import org.grails.datastore.gorm.validation.constraints.NotEqualConstraint
import org.grails.datastore.gorm.validation.constraints.NullableConstraint
import org.grails.datastore.gorm.validation.constraints.RangeConstraint
import org.grails.datastore.gorm.validation.constraints.ScaleConstraint
import org.grails.datastore.gorm.validation.constraints.SizeConstraint
import org.grails.datastore.gorm.validation.constraints.UrlConstraint
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry

@CompileStatic
class ValidationSupport {

    static final BeforeValidateHelper beforeValidateHelper = new BeforeValidateHelper()

    private static final Set<Class> IMMUTABLE_TYPES = Set.of(
            String, Boolean, Character, Byte, Short, Integer, Long, Float, Double, BigInteger, BigDecimal,
            Class, Pattern, URI, URL, UUID, Locale, Currency, IntRange,
            LocalDate, LocalTime, LocalDateTime, Instant, ZonedDateTime, OffsetDateTime, OffsetTime,
            Year, YearMonth, MonthDay, Duration, Period)

    /**
     * The constraints that keep no state between validations, so that callers can share an instance. A
     * {@code ValidatorConstraint} is not one of them, as it sets the delegate of its closure on each validation.
     */
    private static final Set<Class> STATELESS_CONSTRAINTS = Set.of(
            BlankConstraint, CreditCardConstraint, EmailConstraint, InListConstraint, MatchesConstraint, MaxConstraint,
            MaxSizeConstraint, MinConstraint, MinSizeConstraint, NotEqualConstraint, NullableConstraint, RangeConstraint,
            ScaleConstraint, SizeConstraint, UrlConstraint)

    /** The lists that contain what equals one of their elements, as the {@code ArrayList} they are copied to does */
    private static final Set<Class> COPYABLE_LISTS = [
            ArrayList, LinkedList, Arrays.asList(1).getClass(), Collections.emptyList().getClass(),
            Collections.singletonList(1).getClass(), List.of().getClass(), List.of(1).getClass(), List.of(1, 2, 3).getClass()
    ] as Set<Class>

    /** The maps that a copy into a {@code LinkedHashMap} behaves like; the empty map is the default of a property */
    private static final Set<Class> COPYABLE_MAPS = [
            HashMap, LinkedHashMap, Collections.emptyMap().getClass()
    ] as Set<Class>

    /**
     * The evaluated constraints, held by the class they belong to, so that the class can be unloaded.
     */
    private static final ClassValue<CachedConstraints> CACHED_CONSTRAINTS = new ClassValue<CachedConstraints>() {
        @Override
        protected CachedConstraints computeValue(Class<?> type) {
            return new CachedConstraints()
        }
    }

    /** What {@link #clearConstraintsCache()} has to empty. Weak, as the classes hold their constraints. */
    private static final Set<CachedConstraints> FILLED = Collections.newSetFromMap(new WeakHashMap<CachedConstraints, Boolean>())

    /** Incremented when the cache is cleared, so that constraints evaluated before that are not cached after it */
    private static volatile int generation

    static {
        ShutdownOperations.addOperation({
            clearConstraintsCache()
        } as Runnable, true)
    }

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
     * The constraints of a class. They are evaluated once for each class when reloading is disabled, the application's
     * {@link ConstraintsEvaluator} bean is a plain {@link DefaultConstraintEvaluator} and all constraints and their
     * values can be safely shared, and on every call otherwise. Registering a constraint with the evaluator's registry
     * evaluates them again.
     *
     * @return a new map, which the caller may change, as well as the constrained properties in it, without affecting
     * other callers
     */
    static Map<String, Constrained> getConstrainedPropertiesForClass(Class<?> clazz, boolean defaultNullable = false) {
        ConstraintsEvaluator evaluator = findConstraintsEvaluator()
        if (evaluator == null) {
            // there is no evaluator to cache for, only one made for this call
            clearConstraintsCache()
            return delegateTo(new DefaultConstraintEvaluator().evaluate(clazz, defaultNullable))
        }
        if (Environment.current.isReloadEnabled()) {
            clearConstraintsCache()
            return delegateTo(evaluator.evaluate(clazz, defaultNullable))
        }
        if (!isStandard(evaluator)) {
            return delegateTo(evaluator.evaluate(clazz, defaultNullable))
        }

        CachedConstraints cachedConstraints = CACHED_CONSTRAINTS.get(clazz)
        // read before evaluating, so that a constraint registered meanwhile evaluates them again
        long registrationCount = getRegistrationCount(evaluator)
        Map<String, DefaultConstrainedProperty> cached = cachedConstraints.find(evaluator, registrationCount, defaultNullable)
        if (cached == null) {
            int startedIn = generation
            Map<String, ConstrainedProperty> constrainedProperties = evaluator.evaluate(clazz, defaultNullable)
            cached = asCopyable(constrainedProperties)
            if (cached == null) {
                return delegateTo(constrainedProperties)
            }
            cache(cachedConstraints, new EvaluatedConstraints(evaluator, registrationCount, cached), defaultNullable, startedIn)
        }
        Map<String, Constrained> constraints = new LinkedHashMap<>()
        for (Map.Entry<String, DefaultConstrainedProperty> entry in cached.entrySet()) {
            constraints.put(entry.key, ConstrainedDelegate.copyOnWrite(entry.value))
        }
        return constraints
    }

    /**
     * Forgets the constraints evaluated so far, so that they are evaluated again when next asked for. Shutting the
     * application down does so too.
     *
     * @since 10.0
     */
    static synchronized void clearConstraintsCache() {
        generation++
        for (CachedConstraints cachedConstraints in FILLED) {
            cachedConstraints.clear()
        }
        FILLED.clear()
    }

    private static synchronized void cache(CachedConstraints cachedConstraints, EvaluatedConstraints evaluated,
                                           boolean defaultNullable, int startedIn) {
        if (startedIn == generation) {
            cachedConstraints.put(evaluated, defaultNullable)
            FILLED.add(cachedConstraints)
        }
    }

    /**
     * Whether the evaluator is known to evaluate a class to the same constraints each time. The exact classes, as a
     * subclass can evaluate them in any way.
     */
    private static boolean isStandard(ConstraintsEvaluator evaluator) {
        evaluator.getClass() == DefaultConstraintEvaluator &&
                ((DefaultConstraintEvaluator) evaluator).getConstraintRegistry()?.getClass() == DefaultConstraintRegistry
    }

    /**
     * @param evaluator A {@link #isStandard standard} evaluator
     */
    private static long getRegistrationCount(ConstraintsEvaluator evaluator) {
        ((DefaultConstraintRegistry) ((DefaultConstraintEvaluator) evaluator).getConstraintRegistry()).getRegistrationCount()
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
     * @return the constrained properties, or null if copying them would lose custom behavior or share mutable values
     */
    private static Map<String, DefaultConstrainedProperty> asCopyable(Map<String, ConstrainedProperty> constrainedProperties) {
        Map<String, DefaultConstrainedProperty> copyable = new LinkedHashMap<>()
        for (Map.Entry<String, ConstrainedProperty> entry in constrainedProperties.entrySet()) {
            // the exact class, as the copy of a subclass would lose what the subclass adds
            if (entry.value?.getClass() != DefaultConstrainedProperty) {
                return null
            }
            DefaultConstrainedProperty property = (DefaultConstrainedProperty) entry.value
            if (!isSafelyCacheable(property)) {
                return null
            }
            copyable.put(entry.key, property)
        }
        return copyable
    }

    private static boolean isSafelyCacheable(DefaultConstrainedProperty property) {
        // copy() duplicates the maps and the inList container, but their contents and other parameters are shared.
        for (Constraint constraint in property.appliedConstraints) {
            if (!STATELESS_CONSTRAINTS.contains(constraint.getClass())) {
                return false
            }
            // UrlConstraint normalizes its parameter to its own immutable URL validator.
            if (constraint.getClass() == UrlConstraint) {
                continue
            }
            Object parameter = constraint.parameter
            if (constraint.getClass() == InListConstraint && COPYABLE_LISTS.contains(parameter.getClass())) {
                if (!((List) parameter).every { isImmutableValue(it) }) {
                    return false
                }
            }
            else if (!isImmutableValue(parameter)) {
                return false
            }
        }
        return hasImmutableEntries(property.metaConstraints) &&
                (property.attributes == null || COPYABLE_MAPS.contains(property.attributes.getClass())) &&
                hasImmutableEntries(property.attributes)
    }

    private static boolean hasImmutableEntries(Map<?, ?> entries) {
        return entries == null || entries.every { key, value -> isImmutableValue(key) && isImmutableValue(value) }
    }

    private static boolean isImmutableValue(Object value) {
        if (value == null || value instanceof Enum || value instanceof ZoneId || IMMUTABLE_TYPES.contains(value.getClass())) {
            return true
        }
        if (value.getClass() == ObjectRange || value.getClass() == NumberRange || value.getClass() == EmptyRange) {
            Range range = (Range) value
            return isImmutableValue(range.from) && isImmutableValue(range.to) &&
                    (!(value instanceof NumberRange) || isImmutableValue(((NumberRange) value).stepSize))
        }
        return false
    }

    private static Map<String, Constrained> delegateTo(Map<String, ConstrainedProperty> constrainedProperties) {
        Map<String, Constrained> constraints = new LinkedHashMap<>()
        for (Map.Entry<String, ConstrainedProperty> entry in constrainedProperties.entrySet()) {
            constraints.put(entry.key, new ConstrainedDelegate(entry.value))
        }
        return constraints
    }

    private static String getPropertyName(Object constraint) {
        isStaticallyCallable(constraint) ?
                ((ConstrainedProperty) constraint).getPropertyName() :
                getPropertyNameDynamically(constraint)
    }

    private static void validateProperty(Object constraint, Object target, Object value, Errors errors) {
        if (isStaticallyCallable(constraint)) {
            ((ConstrainedProperty) constraint).validate(target, value, errors)
        } else {
            validatePropertyDynamically(constraint, target, value, errors)
        }
    }

    /**
     * Whether a static call does what a dynamic one does. It does not for a subclass, which can overload a method for
     * the types of its own arguments, nor when a category is used or methods were added to the meta class.
     */
    private static boolean isStaticallyCallable(Object constraint) {
        Class<?> type = constraint.getClass()
        if (type != ConstrainedDelegate && type != DefaultConstrainedProperty ||
                GroovyCategorySupport.hasCategoryInCurrentThread()) {
            return false
        }
        // not constraint.metaClass, for which Groovy creates a wrapper that hides whether there are changes
        MetaClass metaClass = InvokerHelper.getMetaClass(constraint)
        return metaClass.getClass() == MetaClassImpl ||
                metaClass.getClass() == ExpandoMetaClass && !((ExpandoMetaClass) metaClass).isModified()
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

    /**
     * The constraints of one class, for each default of nullable.
     */
    private static final class CachedConstraints {

        private volatile EvaluatedConstraints defaultRequired
        private volatile EvaluatedConstraints defaultNullable

        Map<String, DefaultConstrainedProperty> find(ConstraintsEvaluator evaluator, long registrationCount, boolean nullable) {
            EvaluatedConstraints evaluated = nullable ? defaultNullable : defaultRequired
            return evaluated != null && evaluated.registrationCount == registrationCount && evaluated.evaluator.refersTo(evaluator) ?
                    evaluated.constrainedProperties :
                    null
        }

        void put(EvaluatedConstraints evaluated, boolean nullable) {
            if (nullable) {
                defaultNullable = evaluated
            } else {
                defaultRequired = evaluated
            }
        }

        void clear() {
            defaultNullable = null
            defaultRequired = null
        }
    }

    /**
     * The constraints that an evaluator evaluated. Immutable, so that a thread that sees them sees all of them. The
     * evaluator is only compared with, and held weakly, as it can belong to an application that has been shut down.
     */
    private static final class EvaluatedConstraints {

        final WeakReference<ConstraintsEvaluator> evaluator

        /** The registrations of the evaluator's registry before the constraints were evaluated */
        final long registrationCount

        final Map<String, DefaultConstrainedProperty> constrainedProperties

        EvaluatedConstraints(ConstraintsEvaluator evaluator, long registrationCount,
                             Map<String, DefaultConstrainedProperty> constrainedProperties) {
            this.evaluator = new WeakReference<>(evaluator)
            this.registrationCount = registrationCount
            this.constrainedProperties = constrainedProperties
        }
    }
}
