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

import java.lang.reflect.Array

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.validation.ConstraintViolation
import jakarta.validation.ElementKind
import jakarta.validation.Path
import jakarta.validation.Validator
import jakarta.validation.executable.ExecutableValidator
import jakarta.validation.groups.Default
import jakarta.validation.metadata.CascadableDescriptor
import jakarta.validation.metadata.ConstraintDescriptor
import jakarta.validation.metadata.ContainerElementTypeDescriptor
import jakarta.validation.metadata.GroupConversionDescriptor
import jakarta.validation.metadata.PropertyDescriptor

import org.codehaus.groovy.runtime.InvokerHelper
import org.hibernate.validator.path.ContainerElementNode
import org.hibernate.validator.path.PropertyNode
import org.springframework.validation.Errors
import org.springframework.validation.FieldError
import org.springframework.validation.beanvalidation.SpringValidatorAdapter

import org.grails.datastore.gorm.GormValidateable
import org.grails.datastore.gorm.validation.CascadingValidator

/**
 * A validator adapter that applies translates the constraint errors into the Errors object of a GORM entity
 *
 * @author Graeme Rocher
 * @since 6.1
 */
@CompileStatic
class GormValidatorAdapter extends SpringValidatorAdapter implements CascadingValidator {

    /**
     * Whether the validation in progress on the thread cascades to the persistent associations of an entity. When
     * {@code false}, the GORM validator cascades to them, and Bean Validation cascades only through the properties
     * marked {@code @Valid} of the entity that are not associations with an entity, a basic collection among them,
     * and from the objects it reaches that way through every property marked {@code @Valid}, see
     * {@link MappingContextTraversableResolver}. A validation started while another one is in progress, such as by a
     * custom constraint validating another entity, leaves the value of the enclosing one in place when it ends.
     */
    public static final ThreadLocal<Boolean> CASCADE_VALIDATION = new ThreadLocal<>()

    final Validator thisValidator

    GormValidatorAdapter(Validator targetValidator) {
        super(targetValidator)
        thisValidator = targetValidator
    }

    @Override
    void validate(Object obj, Errors errors, boolean cascade) {
        Boolean enclosing = CASCADE_VALIDATION.get()
        CASCADE_VALIDATION.set(cascade)
        try {
            validate(obj, errors)
        } finally {
            restoreCascade(enclosing)
        }
    }

    /**
     * Validates the object in the given groups, or in the default group when there are none
     *
     * @param obj The object to validate
     * @param errors The errors to report the violations to
     * @param cascade Whether validation cascades to the associations of the entity with another entity through the
     * properties marked {@code @Valid}; it cascades through the other properties marked {@code @Valid}, a basic
     * collection among them, and from the objects they hold through every property marked {@code @Valid}, either way
     * @param groups The groups to validate
     * @since 9.0.0
     */
    void validate(Object obj, Errors errors, boolean cascade, Class<?>[] groups) {
        Boolean enclosing = CASCADE_VALIDATION.get()
        CASCADE_VALIDATION.set(cascade)
        try {
            validate(obj, errors, (Object[]) groups)
        } finally {
            restoreCascade(enclosing)
        }
    }

    /**
     * Validates the object in the given groups as {@link #validate(Object, Errors, boolean, Class[])} does,
     * reporting only the violations of the constraints declared in one of the reported groups. The provider
     * validates a group together with the groups it extends; when validation cascades from an object validated in
     * a group whose extended groups a {@code @ConvertGroup} converts, the associated object is validated in the
     * group alone, so the violations of the converted groups are left out. The reported groups are the ones of the
     * object; for an object the provider cascades to through the properties marked {@code @Valid}, they are converted
     * along the path of the violation as the {@code @ConvertGroup} annotations of those properties declare, the way
     * the provider converts the groups it validates in, see {@link #isReported}.
     *
     * @param obj The object to validate
     * @param errors The errors to report the violations to
     * @param cascade Whether validation cascades to the associations of the entity with another entity
     * @param groups The groups to validate
     * @param reportedGroups The groups whose violations to report, null to report every violation
     * @since 9.0.0
     */
    void validate(Object obj, Errors errors, boolean cascade, Class<?>[] groups, Set<Class<?>> reportedGroups) {
        if (reportedGroups == null) {
            validate(obj, errors, cascade, groups)
            return
        }
        Boolean enclosing = CASCADE_VALIDATION.get()
        CASCADE_VALIDATION.set(cascade)
        try {
            Set<ConstraintViolation<Object>> reported = new LinkedHashSet<>()
            for (ConstraintViolation<Object> violation : thisValidator.validate(obj, groups)) {
                if (isReported(violation, reportedGroups)) {
                    reported.add(violation)
                }
            }
            processConstraintViolations(reported, errors)
        } finally {
            restoreCascade(enclosing)
        }
    }

    /**
     * Puts the cascade flag of the enclosing validation back, if any, once a validation ends: a validation started
     * while another one is in progress must not change how the enclosing one cascades.
     */
    private static void restoreCascade(Boolean enclosing) {
        if (enclosing == null) {
            CASCADE_VALIDATION.remove()
        }
        else {
            CASCADE_VALIDATION.set(enclosing)
        }
    }

    /**
     * Whether the violation is of a constraint declared in one of the reported groups, as they apply to the bean
     * holding the constraint. The provider cascades to a bean through a property marked {@code @Valid} once for each
     * group it validates the owner in, converting the group as the {@code @ConvertGroup} annotations of the property
     * declare: a converted group is validated as the group it converts to, with the groups that one extends or
     * sequences, and an unconverted group alone. The reported groups follow the same conversions along the path of
     * the violation, from the validated object to the bean holding the constraint, so a violation the provider found
     * through a conversion of a reported group is reported, and one it found through a group that is not reported is
     * not. The beans along the path are the ones the provider cascaded to, read from the validated object, as the
     * conversions and the constraints are the ones of their classes rather than of the declared types of the
     * properties. The default group of a bean stands for the groups of the sequence redefining it, if any, the one a
     * group sequence provider chooses for the bean.
     */
    private boolean isReported(ConstraintViolation<?> violation, Set<Class<?>> reportedGroups) {
        List<Path.Node> nodes = violation.propertyPath.toList()
        Object bean = violation.rootBean
        Class<?> beanClass = violation.rootBeanClass
        Set<Class<?>> groups = reportedGroups
        // the last node is the constrained element, the nodes before it the properties the provider cascaded through
        for (int i = 0; i < nodes.size() - 1; i++) {
            Path.Node node = nodes.get(i)
            if (node.kind != ElementKind.PROPERTY) {
                continue
            }
            PropertyDescriptor property = thisValidator.getConstraintsForClass(beanClass).getConstraintsForProperty(node.name)
            CascadableDescriptor cascaded = JakartaConstraintsTranslator.cascadedDescriptorOf(property)
            if (cascaded != null) {
                groups = convertedGroupsOf(withDefaultGroupsOf(groups, beanClass, bean), cascaded.groupConversions)
            }
            Path.Node next = nodes.get(i + 1)
            bean = i == nodes.size() - 2 ? violation.leafBean : cascadedBeanOf(bean, node, next)
            beanClass = bean?.getClass() ?: cascadedClassOf(property, next)
        }
        return !Collections.disjoint(violation.constraintDescriptor.groups, withDefaultGroupsOf(groups, beanClass, bean))
    }

    /**
     * The groups the provider cascades to a bean with when it validates the owner in the given groups, converted as
     * the given conversions declare: each converted group as the group it converts to, with the groups that one
     * extends or sequences, and each other group alone.
     */
    private static Set<Class<?>> convertedGroupsOf(Set<Class<?>> groups, Set<GroupConversionDescriptor> conversions) {
        if (conversions.isEmpty()) {
            return groups
        }
        Map<Class<?>, Class<?>> targets = new HashMap<>()
        for (GroupConversionDescriptor conversion in conversions) {
            targets.put(conversion.from, conversion.to)
        }
        Set<Class<?>> converted = new LinkedHashSet<>()
        for (Class<?> group in groups) {
            Class<?> target = targets.get(group)
            if (target == null) {
                converted.add(group)
            }
            else {
                converted.addAll(JakartaConstraintsTranslator.validatedGroupsOf(target))
            }
        }
        return converted
    }

    /**
     * The groups with, when the default group is among them, the groups the class redefines it with, for the bean
     * when it is known and a group sequence provider chooses them per instance
     */
    private static Set<Class<?>> withDefaultGroupsOf(Set<Class<?>> groups, Class<?> beanClass, Object bean) {
        if (!groups.contains(Default)) {
            return groups
        }
        Set<Class<?>> expanded = new LinkedHashSet<>(groups)
        expanded.addAll(JakartaConstraintsTranslator.defaultGroupsOf(beanClass, bean))
        return expanded
    }

    /**
     * The bean a cascaded property of the given bean leads to: the value the node of the property records when the
     * provider records it, as Hibernate Validator does, the bean it cascaded to, an element of a container when the
     * property holds one; otherwise the value of the property, or, when the next node of the path is an element of a
     * container, the element at its index or key. Null when the bean is unknown, the property cannot be read, or the
     * element cannot be told, as one of a set whose node records no value, which the declared type of the property
     * then stands for, see {@link #cascadedClassOf}.
     */
    private static Object cascadedBeanOf(Object bean, Path.Node node, Path.Node next) {
        Object recorded = recordedValueOf(node)
        if (recorded != null) {
            return recorded
        }
        if (bean == null) {
            return null
        }
        Object value
        try {
            value = InvokerHelper.getProperty(bean, node.name)
        }
        catch (MissingPropertyException ignored) {
            return null
        }
        if (!next.isInIterable()) {
            return value
        }
        if (next.key != null) {
            return value instanceof Map ? ((Map) value).get(next.key) : null
        }
        Integer index = next.index
        if (index == null) {
            return null
        }
        if (value instanceof List) {
            List list = (List) value
            return index < list.size() ? list.get(index) : null
        }
        if (value != null && value.getClass().isArray()) {
            return index < Array.getLength(value) ? Array.get(value, index) : null
        }
        return null
    }

    /**
     * The value Hibernate Validator records on a node of the path of a violation: on the node of a cascaded
     * property, the bean the provider cascaded to, the element of a container when the property holds one, which
     * the path does not tell for a set. Null for a node of another provider.
     */
    private static Object recordedValueOf(Path.Node node) {
        if (node instanceof PropertyNode) {
            return ((PropertyNode) node).getValue()
        }
        if (node instanceof ContainerElementNode) {
            return ((ContainerElementNode) node).getValue()
        }
        return null
    }

    /**
     * The declared class of the bean a cascaded property leads to: the cascaded type argument of the container when
     * the next node of the path is an element of one, otherwise the type of the property, {@code Object} when unknown
     */
    private static Class<?> cascadedClassOf(PropertyDescriptor property, Path.Node next) {
        if (property == null) {
            return Object
        }
        if (next.isInIterable()) {
            ContainerElementTypeDescriptor element = property.constrainedContainerElementTypes
                    .find { ContainerElementTypeDescriptor candidate -> candidate.isCascaded() }
            return element?.elementClass ?: Object
        }
        return property.elementClass ?: Object
    }

    @Override
    <T> Set<ConstraintViolation<T>> validate(T object, Class<?>[] groups) {
        def constraintViolations = super.validate(object, groups)
        if (object instanceof GormValidateable) {
            def errors = ((GormValidateable) object).getErrors()
            processConstraintViolations(constraintViolations, errors)
        }
        return constraintViolations
    }

    /**
     * Reports a violation of a class level constraint as an error of the nested path of the errors, such as
     * {@code lines[0]} when GORM cascades validation to an associated object, as Spring reports it when Bean
     * Validation cascades through {@code @Valid}. Without a nested path it remains a global error.
     */
    @Override
    protected void processConstraintViolations(Set<ConstraintViolation<Object>> violations, Errors errors) {
        String nestedPath = errors.getNestedPath()
        if (!nestedPath) {
            super.processConstraintViolations(violations, errors)
            return
        }
        String path = nestedPath.endsWith(Errors.NESTED_PATH_SEPARATOR)
                ? nestedPath.substring(0, nestedPath.length() - Errors.NESTED_PATH_SEPARATOR.length())
                : nestedPath
        for (ConstraintViolation<Object> violation : violations) {
            if (determineField(violation)) {
                super.processConstraintViolations(Collections.singleton(violation), errors)
                continue
            }
            FieldError fieldError = errors.getFieldError('')
            if (fieldError == null || !fieldError.isBindingFailure()) {
                ConstraintDescriptor<?> descriptor = violation.getConstraintDescriptor()
                errors.rejectValue('', determineErrorCode(descriptor),
                        getArgumentsForConstraint(errors.getObjectName(), path, descriptor), violation.getMessage())
            }
        }
    }

    /**
     * The field of the errors a violation is reported on, as Spring determines it from the path of the violation,
     * with a property a class takes from a trait under the name the trait declares rather than the name of the field
     * holding it, which the provider gives it, see {@link JakartaConstraintsTranslator#propertyNameOf}.
     */
    @Override
    protected String determineField(ConstraintViolation<Object> violation) {
        String field = super.determineField(violation)
        if (!field.contains('__')) {
            return field
        }
        StringBuilder result = new StringBuilder()
        Object bean = violation.rootBean
        Class<?> beanClass = violation.rootBeanClass
        boolean first = true
        Iterator<Path.Node> nodes = violation.propertyPath.iterator()
        while (nodes.hasNext()) {
            Path.Node node = nodes.next()
            if (node.isInIterable() && !first) {
                Object index = node.index != null ? node.index : node.key
                result.append('[').append(index != null ? index : '').append(']')
            }
            String name = node.name
            if (name != null && node.kind == ElementKind.PROPERTY && !name.startsWith('<')) {
                if (!first) {
                    result.append('.')
                }
                first = false
                // the last property is the one of the bean holding the constraint, the others lead to the bean they record
                Class<?> owner = nodes.hasNext() ? beanClass : (violation.leafBean?.getClass() ?: beanClass)
                result.append(JakartaConstraintsTranslator.propertyNameOf(owner, name))
                bean = recordedValueOf(node)
                beanClass = bean?.getClass()
            }
        }
        return result.toString()
    }

    @Override
    @CompileDynamic
    ExecutableValidator forExecutables() {
        return thisValidator.forExecutables()
    }
}
