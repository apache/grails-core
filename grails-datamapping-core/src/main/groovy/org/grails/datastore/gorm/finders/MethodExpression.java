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
package org.grails.datastore.gorm.finders;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import groovy.lang.Range;
import groovy.transform.Generated;

import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.util.Assert;

import grails.gorm.annotation.Entity;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.annotation.InjectedIdentity;
import org.grails.datastore.mapping.model.config.GormProperties;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.Query.Criterion;
import org.grails.datastore.mapping.query.Restrictions;

/**
 *  Method expression used to evaluate a dynamic finder.
 *
 * <p>Every concrete subclass below provides both a {@code (Class, String)} and a {@code (String)}
 * constructor. Neither shape is ever called as a literal {@code new Xxx(...)} expression for every
 * subclass - {@link DynamicFinder}'s registry invokes the {@code (Class, String)} constructor
 * reflectively via {@code Constructor.newInstance}, and {@code MethodExpressionSpec} exercises both
 * shapes reflectively via {@code Class.getConstructor(...).newInstance(...)} - so static usage
 * analysis can't see either call site even though both are genuinely exercised.
 */
public abstract class MethodExpression {

    protected String propertyName;
    protected Object[] arguments;
    protected int argumentsRequired = 1;
    /**
     * @deprecated  Do not use
     */
    @Deprecated
    protected Class<?> targetClass;

    public abstract Query.Criterion createCriterion();

    protected MethodExpression(@SuppressWarnings("unused") Class<?> targetClass, String propertyName) {
        this.propertyName = propertyName;
    }

    protected MethodExpression(String propertyName) {
        this.propertyName = propertyName;
    }

    public int getArgumentsRequired() {
        return argumentsRequired;
    }

    /**
     * Returns the operator type whose argument contract this expression uses.
     * Negation wrappers delegate to their underlying expression.
     *
     * @return The underlying operator type
     */
    public Class<? extends MethodExpression> getExpressionType() {
        return getClass();
    }

    public void convertArguments(PersistentEntity persistentEntity) {
        ConversionService conversionService = persistentEntity
                .getMappingContext().getConversionService();
        PersistentProperty<?> prop = resolveProperty(persistentEntity, this);
        if (prop != null && arguments != null && argumentsRequired > 0) {
            Class<?> type = prop.getType();
            for (int i = 0; i < argumentsRequired; i++) {
                Object arg = arguments[i];
                if (arg != null && !type.isAssignableFrom(arg.getClass())) {
                    // Add special handling for GStringImpl
                    if (arg instanceof CharSequence && arg.getClass() != String.class) {
                        arg = arg.toString();
                        arguments[i] = arg;
                        if (type.isAssignableFrom(arg.getClass())) {
                            break;
                        }
                    }
                    TypeDescriptor typeDescriptor = TypeDescriptor.valueOf(type);
                    if ((typeDescriptor.isArray() || typeDescriptor.isCollection()) && (typeDescriptor.getElementTypeDescriptor() == null || typeDescriptor.getElementTypeDescriptor().getType().isAssignableFrom(arg.getClass()))) {
                        // skip converting argument to collection/array type if argument is correct instance of element type
                        break;
                    }
                    if (conversionService.canConvert(arg.getClass(), type)) {
                        arguments[i] = conversionService.convert(arg, type);
                    }
                }
            }
        }
    }

    public void setArguments(Object[] arguments) {
        this.arguments = arguments;
    }

    public Object[] getArguments() {
        return Arrays.copyOf(arguments, arguments.length);
    }

    public String getPropertyName() {
        return propertyName;
    }

    public static class GreaterThan extends MethodExpression {
        public GreaterThan(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public GreaterThan(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.gt(propertyName, arguments[0]);
        }
    }

    public static class GreaterThanEquals extends MethodExpression {
        public GreaterThanEquals(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public GreaterThanEquals(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.gte(propertyName, arguments[0]);
        }
    }

    public static class LessThan extends MethodExpression {
        public LessThan(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public LessThan(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.lt(propertyName, arguments[0]);
        }
    }

    public static class LessThanEquals extends MethodExpression {
        public LessThanEquals(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public LessThanEquals(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.lte(propertyName, arguments[0]);
        }
    }

    public static class Like extends MethodExpression {
        public Like(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public Like(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.like(propertyName, arguments[0].toString());
        }
    }

    public static class Ilike extends MethodExpression {
        @SuppressWarnings("unused")
        public Ilike(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        @SuppressWarnings("unused")
        public Ilike(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.ilike(propertyName, arguments[0].toString());
        }
    }

    public static class Rlike extends MethodExpression {
        @SuppressWarnings("unused")
        public Rlike(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        @SuppressWarnings("unused")
        public Rlike(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.rlike(propertyName, arguments[0].toString());
        }
    }

    public static class NotInList extends MethodExpression {
        @SuppressWarnings("unused")
        public NotInList(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public NotInList(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            Query.Negation negation = new Query.Negation();
            negation.add(Restrictions.in(propertyName, (Collection<?>) arguments[0]));
            return negation;
        }

        @Override
        public void setArguments(Object[] arguments) {
            Assert.isTrue(arguments.length > 0,
                    "Only a collection of elements is supported in an 'in' query");

            Object arg = arguments[0];
            Assert.isTrue((arg instanceof Collection) || arg == null, "Only a collection of elements is supported in an 'in' query");

            super.setArguments(arguments);
        }

        @Override
        public void convertArguments(PersistentEntity persistentEntity) {
            ConversionService conversionService = persistentEntity
                    .getMappingContext().getConversionService();
            PersistentProperty<?> prop = resolveProperty(persistentEntity, this);
            convertArgumentsForProp(prop, arguments, conversionService);
        }
    }

    public static class InList extends MethodExpression {

        @SuppressWarnings("unused")
        public InList(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public InList(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.in(propertyName, (Collection<?>) arguments[0]);
        }

        @Override
        public void setArguments(Object[] arguments) {
            Assert.isTrue(arguments.length > 0,
                "Only a collection of elements is supported in an 'in' query");

            Object arg = arguments[0];
            Assert.isTrue((arg instanceof Collection) || arg == null, "Only a collection of elements is supported in an 'in' query");

            super.setArguments(arguments);
        }

        @Override
        public void convertArguments(PersistentEntity persistentEntity) {
            ConversionService conversionService = persistentEntity
                    .getMappingContext().getConversionService();
            PersistentProperty<?> prop = resolveProperty(persistentEntity, this);
            convertArgumentsForProp(prop, arguments, conversionService);
        }

    }

    public static class Between extends MethodExpression {

        public Between(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
            argumentsRequired = 2;
        }

        public Between(String propertyName) {
            super(propertyName);
            argumentsRequired = 2;
        }

        @Override
        public Query.Criterion createCriterion() {
            return Restrictions.between(propertyName, arguments[0], arguments[1]);
        }

        @Override
        public void setArguments(Object[] arguments) {
            Assert.isTrue(arguments.length > 1, "A 'between' query requires at least two arguments");
            Assert.isTrue(arguments[0] instanceof Comparable && arguments[1] instanceof Comparable,
                "A 'between' query requires that both arguments are comparable");

            super.setArguments(arguments);
        }

    }

    public static class InRange extends MethodExpression {

        @SuppressWarnings("unused")
        public InRange(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
            argumentsRequired = 1;
        }

        public InRange(String propertyName) {
            super(propertyName);
            argumentsRequired = 1;
        }

        @Override
        public Query.Criterion createCriterion() {
            Range<?> range = (Range<?>) arguments[0];
            return Restrictions.between(propertyName, range.getFrom(), range.getTo());
        }

        @Override
        public void convertArguments(PersistentEntity persistentEntity) {
            // setArguments already made sure arguments[0] is a Range...
            resolveProperty(persistentEntity, this);
        }

        @Override
        public void setArguments(Object[] arguments) {
            Assert.isTrue(arguments.length == 1, "An 'inRange' query requires exactly 1 argument");
            Assert.isTrue(arguments[0] instanceof Range,
                    "An 'inRange' query requires a Range argument");

            super.setArguments(arguments);
        }

    }

    public static class IsNull extends MethodExpression {

        @SuppressWarnings("unused")
        public IsNull(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
            argumentsRequired = 0;
        }

        @SuppressWarnings("unused")
        public IsNull(String propertyName) {
            super(propertyName);
            argumentsRequired = 0;
        }

        @Override
        public Criterion createCriterion() {
            return Restrictions.isNull(propertyName);
        }

    }

    public static class IsNotNull extends MethodExpression {

        @SuppressWarnings("unused")
        public IsNotNull(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
            argumentsRequired = 0;
        }

        @SuppressWarnings("unused")
        public IsNotNull(String propertyName) {
            super(propertyName);
            argumentsRequired = 0;
        }

        @Override
        public Criterion createCriterion() {
            return Restrictions.isNotNull(propertyName);
        }

    }

    public static class IsEmpty extends MethodExpression {

        @SuppressWarnings("unused")
        public IsEmpty(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
            argumentsRequired = 0;
        }

        @SuppressWarnings("unused")
        public IsEmpty(String propertyName) {
            super(propertyName);
            argumentsRequired = 0;
        }

        @Override
        public Criterion createCriterion() {
            return Restrictions.isEmpty(propertyName);
        }

    }

    public static class IsNotEmpty extends MethodExpression {

        @SuppressWarnings("unused")
        public IsNotEmpty(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
            argumentsRequired = 0;
        }

        @SuppressWarnings("unused")
        public IsNotEmpty(String propertyName) {
            super(propertyName);
            argumentsRequired = 0;
        }

        @Override
        public Criterion createCriterion() {
            return Restrictions.isNotEmpty(propertyName);
        }

    }

    public static class Equal extends MethodExpression {

        public Equal(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public Equal(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            Object argument = arguments[0];
            if (argument != null) {
                return Restrictions.eq(propertyName, argument);
            } else {
                return Restrictions.isNull(propertyName);
            }
        }

    }

    public static class NotEqual extends MethodExpression {

        @SuppressWarnings("unused")
        public NotEqual(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName);
        }

        public NotEqual(String propertyName) {
            super(propertyName);
        }

        @Override
        public Query.Criterion createCriterion() {
            Object argument = arguments[0];
            if (argument != null) {
                return Restrictions.ne(propertyName, arguments[0]);
            } else {
                return Restrictions.isNotNull(propertyName);
            }
        }

    }

    /**
     * Resolves mapped identity expressions while preserving an independently persisted
     * {@code id} property. A custom-named identity can leave a synthetic {@code Long id} property
     * in the entity metadata, which must not determine the finder argument type.
     */
    private static PersistentProperty<?> resolveProperty(PersistentEntity persistentEntity, MethodExpression expression) {
        String propertyName = expression.propertyName;
        PersistentProperty<?> identity = persistentEntity.getIdentity();
        if (identity != null && propertyName.equals(identity.getName())) {
            expression.propertyName = identity.getName();
            return identity;
        }
        PersistentProperty<?> property = persistentEntity.getPropertyByName(propertyName);
        if (identity != null && GormProperties.IDENTITY.equals(propertyName) &&
                (property == null || isInjectedIdentity(persistentEntity, propertyName))) {
            expression.propertyName = identity.getName();
            return identity;
        }
        return property;
    }

    private static boolean isInjectedIdentity(PersistentEntity persistentEntity, String propertyName) {
        Class<?> javaClass = persistentEntity.getJavaClass();
        while (javaClass != null && javaClass != Object.class) {
            try {
                Field field = javaClass.getDeclaredField(propertyName);
                if (field.isAnnotationPresent(InjectedIdentity.class)) {
                    return true;
                }
                // Before the marker, GORM emitted a package-access backing field and a
                // generated getter. An ordinary Groovy property has a private field;
                // JPA mappings may expose a separate persistent property named id.
                return javaClass.isAnnotationPresent(Entity.class) &&
                        !javaClass.isAnnotationPresent(jakarta.persistence.Entity.class) &&
                        field.getModifiers() == 0 && javaClass.getDeclaredMethod("getId").isAnnotationPresent(Generated.class);
            }
            catch (NoSuchMethodException ignored) {
                return false;
            }
            catch (NoSuchFieldException ignored) {
                javaClass = javaClass.getSuperclass();
            }
        }
        return false;
    }

    private static void convertArgumentsForProp(PersistentProperty<?> prop, Object[] arguments, ConversionService conversionService) {
        if (prop != null) {
            Class<?> type = prop.getType();
            Collection<?> collection = (Collection<?>) arguments[0];
            List<Object> converted;
            if (collection == null) {
                converted = Collections.emptyList();
            }
            else {
                converted = new ArrayList<>(collection.size());
                for (Object o : collection) {
                    if (o != null && !type.isAssignableFrom(o.getClass())) {
                        o = conversionService.convert(o, type);
                    }
                    converted.add(o);
                }
            }
            arguments[0] = converted;
        }
    }
}
