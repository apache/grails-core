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

package org.grails.datastore.gorm.validation.constraints.registry

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

import groovy.transform.CompileStatic

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.MessageSource

import grails.gorm.validation.Constraint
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
import org.grails.datastore.gorm.validation.constraints.ValidatorConstraint
import org.grails.datastore.gorm.validation.constraints.factory.ConstraintFactory
import org.grails.datastore.gorm.validation.constraints.factory.DefaultConstraintFactory

/**
 * Default implementation of the {@link ConstraintRegistry} interface. Provides lookup and registration of constraints
 *
 * @author Graeme Rocher
 * @since 6.0
 */
@CompileStatic
class DefaultConstraintRegistry implements ConstraintRegistry {

    protected Map<String, List<ConstraintFactory>> factoriesByName = new ConcurrentHashMap<String, List<ConstraintFactory>>().withDefault { String name ->
        return [] as List<ConstraintFactory>
    }
    protected Map<Class<? extends Constraint>, List<ConstraintFactory>> factoriesByType = new ConcurrentHashMap<Class<? extends Constraint>, List<ConstraintFactory>>().withDefault { Class<? extends Constraint> type ->
        return [] as List<ConstraintFactory>
    }

    protected final MessageSource messageSource

    private final AtomicLong registrationCount = new AtomicLong()

    DefaultConstraintRegistry(MessageSource messageSource) {
        this.messageSource = messageSource

        def charSequenceType = [CharSequence]
        def comparableNumberType = [Comparable, Number]
        def charSequenceIterableType = [CharSequence, Iterable]

        addConstraint(BlankConstraint, charSequenceType)
        addConstraint(CreditCardConstraint, charSequenceType)
        addConstraint(EmailConstraint, charSequenceType)
        addConstraint(InListConstraint)
        addConstraint(MatchesConstraint, charSequenceType)
        addConstraint(MaxConstraint, comparableNumberType)
        addConstraint(MaxSizeConstraint, charSequenceIterableType)
        addConstraint(MinConstraint, comparableNumberType)
        addConstraint(MinSizeConstraint, charSequenceIterableType)
        addConstraint(NotEqualConstraint)
        addConstraint(NullableConstraint)
        addConstraint(RangeConstraint, comparableNumberType)
        addConstraint(ScaleConstraint, [BigDecimal, Double, Float])
        addConstraint(SizeConstraint, charSequenceIterableType)
        addConstraint(UrlConstraint, charSequenceType)
        addConstraint(ValidatorConstraint)
    }

    @Autowired(required = false)
    void setConstraintFactories(ConstraintFactory... constraintFactories) {
        for (factory in constraintFactories) {
            addConstraintFactory(factory)
        }
    }

    @Override
    void addConstraintFactory(ConstraintFactory factory) {
        factoriesByType.get(factory.type).add(factory)
        factoriesByName.get(factory.name).add(factory)
        // last, so that whoever sees the new count sees the factory too
        registrationCount.incrementAndGet()
    }

    /**
     * How many constraint factories have been registered so far. Constraints that were evaluated at another count may
     * lack what has been registered since.
     *
     * @return The number of registrations, including those of the built-in constraints
     * @since 10.0
     */
    long getRegistrationCount() {
        registrationCount.get()
    }

    @Override
    void addConstraint(Class<? extends Constraint> constraintClass, List<Class> targetPropertyTypes = [Object] as List<Class>) {
        addConstraintFactory(new DefaultConstraintFactory(constraintClass, messageSource, targetPropertyTypes))
    }

    @Override
    List<ConstraintFactory> findConstraintFactories(String name) {
        return factoriesByName.get(name)
    }

    @Override
    <T extends Constraint> List<ConstraintFactory<T>> findConstraintFactories(Class<T> constraintType) {
        return factoriesByType.get(constraintType) as List<ConstraintFactory<T>>
    }
}
