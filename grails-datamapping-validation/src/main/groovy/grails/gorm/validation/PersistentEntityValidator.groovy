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

package grails.gorm.validation

import java.beans.PropertyDescriptor
import java.lang.reflect.Field

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.springframework.beans.BeanUtils
import org.springframework.beans.PropertyAccessorUtils
import org.springframework.context.MessageSource
import org.springframework.core.ResolvableType
import org.springframework.validation.AbstractBindingResult
import org.springframework.validation.BindingResult
import org.springframework.validation.Errors
import org.springframework.validation.FieldError

import org.grails.datastore.gorm.support.BeforeValidateHelper
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.ToMany
import org.grails.datastore.mapping.model.types.ToOne
import org.grails.datastore.mapping.proxy.ProxyHandler
import org.grails.datastore.mapping.reflect.EntityReflector
import org.grails.datastore.mapping.validation.PropagatedBindingFieldError

/**
 * A Validator that validates a {@link org.grails.datastore.mapping.model.PersistentEntity} against known constraints
 *
 * @author Graeme Rocher
 * @since 6.0
 */
@CompileStatic
class PersistentEntityValidator implements CascadingValidator, ConstrainedEntity {

    private static final List<String> EMBEDDED_EXCLUDES = Arrays.asList(
                                                            GormProperties.IDENTITY,
                                                            GormProperties.VERSION)

    private static final ThreadLocal<List<PropagatedBindingFieldError.PathSegment>> ACTIVE_CASCADE_SEGMENTS =
            new ThreadLocal<List<PropagatedBindingFieldError.PathSegment>>()

    final PersistentEntity entity
    final EntityReflector entityReflector
    final MessageSource messageSource
    final Class targetClass
    final Map<String, ConstrainedProperty> constrainedProperties
    final BeforeValidateHelper validateHelper = new BeforeValidateHelper()

    protected final ProxyHandler proxyHandler

    PersistentEntityValidator(PersistentEntity entity, MessageSource messageSource, ConstraintsEvaluator constraintsEvaluator) {
        this.entity = entity
        this.messageSource = messageSource
        this.targetClass = entity.javaClass
        def mappingContext = entity.getMappingContext()
        this.entityReflector = mappingContext.getEntityReflector(entity)
        this.proxyHandler = mappingContext.getProxyHandler()

        def evaluated = constraintsEvaluator.evaluate(targetClass)
        this.constrainedProperties = Collections.unmodifiableMap(evaluated)
        if (constrainedProperties == null) {
            throw new IllegalStateException("Constraint evaluator returned null for class: $targetClass")
        }
    }

    @Override
    void validate(Object obj, Errors errors, boolean cascade = true) {
        if (obj == null || !targetClass.isInstance(obj)) {
            throw new IllegalArgumentException("Argument [$obj] is not an instance of [$targetClass] which this validator is configured for")
        }

        Map<String, ConstrainedProperty> constrainedProperties = this.constrainedProperties
        Set<String> constrainedPropertyNames = new HashSet<>(constrainedProperties.keySet())

        def validatedObjects = new HashSet()
        validatedObjects.add(obj)
        List<PropagatedBindingFieldError.PathSegment> previousSegments = ACTIVE_CASCADE_SEGMENTS.get()
        ACTIVE_CASCADE_SEGMENTS.remove()
        try {
            for (PersistentProperty pp in entity.persistentProperties) {
                def propertyName = pp.name

                ConstrainedProperty constrainedProperty = constrainedProperties.get(propertyName)

                if (constrainedProperty != null) {
                    validatePropertyWithConstraint(obj, propertyName, entityReflector, errors, constrainedProperty, pp)
                }

                if (pp instanceof Association) {
                    Association association = (Association) pp
                    if (cascade) {
                        cascadeToAssociativeProperty(obj, errors, entityReflector, association, validatedObjects)
                    }
                }

                constrainedPropertyNames.remove(propertyName)
            }

            for (String remainingProperty in constrainedPropertyNames) {
                ConstrainedProperty constrainedProperty = constrainedProperties.get(remainingProperty)
                if (remainingProperty != null) {
                    validatePropertyWithConstraint(obj, remainingProperty, entityReflector, errors, constrainedProperty, null)
                }
            }
        } finally {
            if (previousSegments != null) {
                ACTIVE_CASCADE_SEGMENTS.set(previousSegments)
            } else {
                ACTIVE_CASCADE_SEGMENTS.remove()
            }
        }

    }

    /**
     * Cascades validation onto an associative property maybe a one-to-many, one-to-one or many-to-one relationship.
     *
     * @param errors The Errors instnace
     * @param bean The original bean
     * @param association The associative property
     */
    protected void cascadeToAssociativeProperty(Object parent, Errors errors, EntityReflector reflector, Association association, Set validatedObjects) {
        String propertyName = association.getName()
        if (errors.hasFieldErrors(propertyName)) {
            return
        }

        if (association instanceof ToOne) {
            Object associatedObject = reflector.getProperty(parent, propertyName)

            if (associatedObject != null && proxyHandler?.isInitialized(associatedObject)) {
                if (association.doesCascadeValidate(associatedObject)) {
                    cascadeValidationToOne(parent, propertyName, (ToOne) association, errors, reflector, associatedObject, null, validatedObjects)
                }
                else {
                    Errors existingErrors = retrieveErrors(associatedObject)
                    if (existingErrors != null && existingErrors.hasErrors()) {
                        List<PropagatedBindingFieldError.PathSegment> prefixSegments =
                                PropagatedBindingFieldError.combineSegments(
                                        ACTIVE_CASCADE_SEGMENTS.get(),
                                        Collections.singletonList(new PropagatedBindingFieldError.PathSegment(propertyName)))
                        String currentNested = errors.nestedPath ? errors.nestedPath : ''
                        String basePrefix = currentNested + propertyName
                        String rootProp = prefixSegments.isEmpty() ? propertyName : prefixSegments.get(0).propertyName
                        for (FieldError error in existingErrors.fieldErrors) {
                            if (error instanceof PropagatedBindingFieldError) {
                                if (errors instanceof BindingResult) {
                                    List<PropagatedBindingFieldError.ActiveBindingFailure> active =
                                            ((PropagatedBindingFieldError) error).collectActiveBindingFailures(associatedObject)
                                    for (PropagatedBindingFieldError.ActiveBindingFailure entry : active) {
                                        String path = "${propertyName}." + entry.relativeField
                                        List<PropagatedBindingFieldError.PathSegment> combinedSegments =
                                                PropagatedBindingFieldError.combineSegments(prefixSegments, entry.pathSegments)
                                        String combinedPrefix = PropagatedBindingFieldError.qualifyPath(basePrefix, entry.prefixPath)
                                        importChildBindingFailure((BindingResult) errors, path, entry.fieldError,
                                                entry.sourceObject, rootProp, combinedPrefix, combinedSegments)
                                    }
                                }
                            } else if (error.bindingFailure && errors instanceof BindingResult) {
                                String path = "${propertyName}." + error.field
                                importChildBindingFailure((BindingResult) errors, path, error, associatedObject,
                                        rootProp, basePrefix, prefixSegments)
                            } else {
                                String path = "${propertyName}." + error.field
                                errors.rejectValue(path, error.code, error.arguments, error.defaultMessage)
                            }
                        }
                    }
                }
            }
        }
        else if (association instanceof ToMany) {
            if (association.doesCascadeValidate(null)) {
                cascadeValidationToMany(parent, propertyName, association, errors, reflector, validatedObjects)
            }
        }

    }

    @CompileDynamic
    protected Errors retrieveErrors(associatedObject) {
        if (associatedObject == null || associatedObject.metaClass.hasProperty(associatedObject, 'errors') == null) {
            return null
        }
        Object candidate = associatedObject.errors
        candidate instanceof Errors ? (Errors) candidate : null
    }

    private static void importChildBindingFailure(BindingResult bindingResult, String relativePath,
            FieldError childError, Object associatedObject, String rootProperty,
            String prefixPath, List<PropagatedBindingFieldError.PathSegment> pathSegments) {
        String fullPath = bindingResult.nestedPath ? bindingResult.nestedPath + relativePath : relativePath
        if (hasFieldErrorForField(bindingResult, fullPath)) {
            return
        }
        String errorCode = childError.code ?: 'typeMismatch'
        Class<?> fallbackFieldType = resolveDeclaredFieldType(associatedObject?.getClass(), childError.field)
        Class<?> resolvedFieldType = bindingResult instanceof AbstractBindingResult ?
                PropagatedBindingFieldError.resolveDeclaredFieldType(
                        ((AbstractBindingResult) bindingResult).target?.getClass(), pathSegments, childError.field) : null
        Class<?> effectiveFieldType = resolvedFieldType != null ? resolvedFieldType : fallbackFieldType
        String[] parentCodes = resolveMessageCodesWithoutTraversal(bindingResult, errorCode, relativePath, effectiveFieldType)
        String[] codes = mergeFieldErrorCodes(parentCodes, childError.codes, errorCode, effectiveFieldType, fullPath)
        // PropagatedBindingFieldError with importedDuringValidation = true and bindingFailure = false ensures
        // subsequent validations refresh imported errors if the associated object is corrected or replaced, while
        // still forwarding cleanly across non-cascading associations without reading or auto-growing rejected paths.
        bindingResult.addError(new PropagatedBindingFieldError(
                bindingResult.objectName,
                fullPath,
                childError.rejectedValue,
                false,
                codes,
                childError.arguments,
                childError.defaultMessage,
                associatedObject,
                childError.field,
                rootProperty,
                true,
                prefixPath,
                pathSegments))
    }

    private static String[] resolveMessageCodesWithoutTraversal(BindingResult bindingResult, String errorCode,
            String fieldName, Class<?> fieldType) {
        if (bindingResult instanceof AbstractBindingResult) {
            AbstractBindingResult abstractResult = (AbstractBindingResult) bindingResult
            String fullField = abstractResult.nestedPath ? abstractResult.nestedPath + fieldName : fieldName
            String canonicalField = PropertyAccessorUtils.canonicalPropertyName(fullField)
            return abstractResult.messageCodesResolver.resolveMessageCodes(
                    errorCode, abstractResult.objectName, canonicalField, fieldType)
        }
        bindingResult.resolveMessageCodes(errorCode, fieldName)
    }

    private static Class<?> resolveDeclaredFieldType(Class<?> rootType, String propertyPath) {
        if (rootType == null || !propertyPath) {
            return null
        }
        ResolvableType currentType = ResolvableType.forClass(rootType)
        int len = propertyPath.length()
        int pos = 0
        while (pos < len) {
            int bracketDepth = 0
            int segEnd = pos
            while (segEnd < len) {
                char c = propertyPath.charAt(segEnd)
                if (c == '[' as char) {
                    bracketDepth++
                } else if (c == ']' as char && bracketDepth > 0) {
                    bracketDepth--
                } else if (c == '.' as char && bracketDepth == 0) {
                    break
                }
                segEnd++
            }
            String segment = propertyPath.substring(pos, segEnd)
            pos = segEnd + 1
            if (segment.isEmpty()) {
                continue
            }
            int firstBracket = segment.indexOf('[')
            String propName = firstBracket >= 0 ? segment.substring(0, firstBracket) : segment
            if (!propName.isEmpty()) {
                currentType = resolvePropertyResolvableType(currentType, propName)
                if (currentType == null || currentType == ResolvableType.NONE) {
                    return null
                }
            }
            if (firstBracket >= 0) {
                int idx = firstBracket
                while (idx >= 0 && idx < segment.length()) {
                    int closeBracket = segment.indexOf(']', idx + 1)
                    if (closeBracket < 0) {
                        return null
                    }
                    currentType = resolveIndexedElementType(currentType)
                    if (currentType == null || currentType == ResolvableType.NONE) {
                        return null
                    }
                    idx = segment.indexOf('[', closeBracket + 1)
                }
            }
        }
        currentType.resolve()
    }

    private static ResolvableType resolvePropertyResolvableType(ResolvableType ownerType, String propName) {
        Class<?> ownerClass = ownerType.resolve()
        if (ownerClass == null) {
            return null
        }
        PropertyDescriptor pd = BeanUtils.getPropertyDescriptor(ownerClass, propName)
        if (pd?.readMethod != null) {
            return ResolvableType.forType(pd.readMethod.genericReturnType, ownerType)
        }
        Class<?> current = ownerClass
        while (current != null && current != Object) {
            try {
                Field field = current.getDeclaredField(propName)
                return ResolvableType.forField(field, ownerType)
            } catch (NoSuchFieldException ignored) {
                current = current.superclass
            }
        }
        null
    }

    private static ResolvableType resolveIndexedElementType(ResolvableType containerType) {
        if (containerType.isArray()) {
            return containerType.componentType
        }
        Class<?> raw = containerType.resolve()
        if (raw == null) {
            return null
        }
        if (Collection.isAssignableFrom(raw)) {
            return containerType.asCollection().getGeneric(0)
        }
        if (Map.isAssignableFrom(raw)) {
            return containerType.asMap().getGeneric(1)
        }
        null
    }

    private static String[] mergeFieldErrorCodes(String[] parentCodes, String[] childCodes,
            String errorCode, Class<?> fieldType, String fullPath) {
        String baseCode = errorCode ?: 'typeMismatch'
        String typeCode = fieldType != null ? "${baseCode}.${fieldType.name}" : null
        String leafField = extractLeafField(fullPath)
        String bareLeafCode = leafField ? "${baseCode}.${leafField}" : null
        String unindexedLeaf = stripIndexes(leafField)
        String bareUnindexedLeafCode = (unindexedLeaf && unindexedLeaf != leafField) ? "${baseCode}.${unindexedLeaf}" : null

        List<String> primary = []
        List<String> leafFallbacks = []
        List<String> typeFallbacks = []

        Closure<Void> collect = { String[] sourceCodes ->
            if (sourceCodes == null) {
                return
            }
            for (String code : sourceCodes) {
                if (!code || code == baseCode) {
                    continue
                }
                if (code == typeCode) {
                    if (!typeFallbacks.contains(code)) {
                        typeFallbacks.add(code)
                    }
                } else if (code == bareLeafCode || code == bareUnindexedLeafCode) {
                    if (!leafFallbacks.contains(code)) {
                        leafFallbacks.add(code)
                    }
                } else if (!primary.contains(code)) {
                    primary.add(code)
                }
            }
        }

        collect.call(parentCodes)
        collect.call(childCodes)

        List<String> merged = new ArrayList<>(primary.size() + leafFallbacks.size() + typeFallbacks.size() + 1)
        merged.addAll(primary)
        for (String code : leafFallbacks) {
            if (!merged.contains(code)) {
                merged.add(code)
            }
        }
        for (String code : typeFallbacks) {
            if (!merged.contains(code)) {
                merged.add(code)
            }
        }
        merged.add(baseCode)
        merged as String[]
    }

    private static String extractLeafField(String fullPath) {
        if (!fullPath) {
            return null
        }
        int bracketDepth = 0
        int lastDot = -1
        for (int i = 0; i < fullPath.length(); i++) {
            char c = fullPath.charAt(i)
            if (c == '[' as char) {
                bracketDepth++
            } else if (c == ']' as char && bracketDepth > 0) {
                bracketDepth--
            } else if (c == '.' as char && bracketDepth == 0) {
                lastDot = i
            }
        }
        lastDot >= 0 ? fullPath.substring(lastDot + 1) : fullPath
    }

    private static String stripIndexes(String field) {
        if (!field || !field.contains('[')) {
            return field
        }
        StringBuilder sb = new StringBuilder(field.length())
        int depth = 0
        for (int i = 0; i < field.length(); i++) {
            char c = field.charAt(i)
            if (c == '[' as char) {
                depth++
            } else if (c == ']' as char && depth > 0) {
                depth--
            } else if (depth == 0) {
                sb.append(c)
            }
        }
        sb.toString()
    }

    private static boolean hasFieldErrorForField(BindingResult bindingResult, String fullPath) {
        for (FieldError existing : bindingResult.fieldErrors) {
            if (existing.field == fullPath) {
                return true
            }
        }
        false
    }

    /**
     * Cascades validation to a one-to-many type relationship. Normally a collection such as a List or Set
     * each element in the association will also be validated.
     *
     * @param errors The Errors instance
     * @param entityReflector The entity reflector
     * @param association An association whose isOneToMeny() method returns true
     * @param propertyName The name of the property
     */
    @SuppressWarnings('rawtypes')
    protected void cascadeValidationToMany(Object parentObject, String propertyName, Association association, Errors errors, EntityReflector entityReflector, Set validatedObjects) {

        Object collection = entityReflector.getProperty(parentObject, propertyName)
        if (collection == null || !proxyHandler?.isInitialized(collection)) {
            return
        }

        if (collection instanceof List || collection instanceof SortedSet) {
            int idx = 0
            for (Object associatedObject : ((Collection) collection)) {
                cascadeValidationToOne(parentObject, propertyName, association, errors, entityReflector, associatedObject, idx++, validatedObjects)
            }
        }
        else if (collection instanceof Collection) {
            Integer index = 0
            for (Object associatedObject : ((Collection) collection)) {
                cascadeValidationToOne(parentObject, propertyName, association, errors, entityReflector, associatedObject, index++, validatedObjects)
            }
        }
        else if (collection instanceof Map) {

            for (Object entryObject in ((Map) collection).entrySet()) {
                Map.Entry entry = (Map.Entry) entryObject
                cascadeValidationToOne(parentObject, propertyName, association, errors, entityReflector, entry.value, entry.key, validatedObjects)
            }
        }
    }

    /**
     * Cascades validation to a one-to-one or many-to-one property.
     *
     * @param errors The Errors instance
     * @param bean The original BeanWrapper
     * @param associatedObject The associated object's current value
     * @param association The GrailsDomainClassProperty instance
     * @param propertyName The name of the property
     * @param indexOrKey
     */
    @SuppressWarnings('rawtypes')
    protected void cascadeValidationToOne(Object parentObject, String propertyName, Association association, Errors errors, EntityReflector reflector, Object associatedObject, Object indexOrKey, Set validatedObjects) {
        if (associatedObject == null) {
            return
        }

        if (validatedObjects.contains(associatedObject)) {
            return
        }

        validatedObjects.add(associatedObject)

        PersistentEntity associatedEntity = association.getAssociatedEntity()
        if (associatedEntity == null) {
            return
        }

        // Make sure this object is eligible to cascade validation at all.
        if (!association.doesCascadeValidate(associatedObject)) {
            return
        }

        MappingContext mappingContext = associatedEntity.getMappingContext()
        EntityReflector associatedReflector = mappingContext.getEntityReflector(associatedEntity)

        Association otherSide = null
        if (association.isBidirectional()) {
            otherSide = association.getInverseSide()
        }

        Map associatedConstrainedProperties

        def validator = mappingContext.getEntityValidator(associatedEntity)
        if (validator instanceof PersistentEntityValidator) {
            associatedConstrainedProperties = ((PersistentEntityValidator) validator).getConstrainedProperties()
        }
        else {
            associatedConstrainedProperties = Collections.<String, ConstrainedProperty>emptyMap()
        }

        // Invoke any beforeValidate callbacks on the associated object before validating
        validateHelper.invokeBeforeValidate(associatedObject, associatedConstrainedProperties.keySet() as List<String>)

        List<PersistentProperty> associatedPersistentProperties = associatedEntity.getPersistentProperties()
        String nestedPath = errors.getNestedPath()
        List<PropagatedBindingFieldError.PathSegment> previousSegments = ACTIVE_CASCADE_SEGMENTS.get()
        PropagatedBindingFieldError.PathSegment currentSegment = new PropagatedBindingFieldError.PathSegment(
                propertyName, indexOrKey, indexOrKey != null)
        List<PropagatedBindingFieldError.PathSegment> currentSegments = PropagatedBindingFieldError.combineSegments(
                previousSegments, Collections.singletonList(currentSegment))
        ACTIVE_CASCADE_SEGMENTS.set(currentSegments)
        try {
            String currentPrefix = buildNestedPath(nestedPath, propertyName, indexOrKey)
            errors.setNestedPath(currentPrefix)

            if (errors instanceof BindingResult) {
                Errors existingChildErrors = retrieveErrors(associatedObject)
                if (existingChildErrors != null && existingChildErrors.hasErrors()) {
                    String rootProp = currentSegments.isEmpty() ? propertyName : currentSegments.get(0).propertyName
                    for (FieldError childError : existingChildErrors.fieldErrors) {
                        if (childError instanceof PropagatedBindingFieldError) {
                            PropagatedBindingFieldError propagated = (PropagatedBindingFieldError) childError
                            if (!propagated.importedDuringValidation &&
                                    !(propagated.rootProperty && associatedEntity.getPropertyByName(propagated.rootProperty) instanceof Association)) {
                                List<PropagatedBindingFieldError.ActiveBindingFailure> active =
                                        propagated.collectActiveBindingFailures(associatedObject)
                                for (PropagatedBindingFieldError.ActiveBindingFailure entry : active) {
                                    List<PropagatedBindingFieldError.PathSegment> combinedSegments =
                                            PropagatedBindingFieldError.combineSegments(currentSegments, entry.pathSegments)
                                    String combinedPrefix = PropagatedBindingFieldError.qualifyPath(currentPrefix, entry.prefixPath)
                                    importChildBindingFailure((BindingResult) errors, entry.relativeField, entry.fieldError,
                                            entry.sourceObject, rootProp, combinedPrefix, combinedSegments)
                                }
                            }
                        } else if (childError.bindingFailure) {
                            importChildBindingFailure((BindingResult) errors, childError.field, childError,
                                    associatedObject, rootProp, currentPrefix, currentSegments)
                        }
                    }
                }
            }

            for (PersistentProperty associatedPersistentProperty : associatedPersistentProperties) {
                if (association.isEmbedded() && EMBEDDED_EXCLUDES.contains(associatedPersistentProperty.getName())) {
                    continue
                }

                String associatedPropertyName = associatedPersistentProperty.getName()
                if (associatedConstrainedProperties.containsKey(associatedPropertyName)) {
                    ConstrainedProperty associatedConstrainedProperty = associatedConstrainedProperties.get(associatedPropertyName)
                    validatePropertyWithConstraint(associatedObject, errors.getNestedPath() + associatedPropertyName, associatedReflector, errors, associatedConstrainedProperty, associatedPersistentProperty)
                }

                // Don't continue cascade if the the other side is equal to avoid stack overflow
                if (associatedPersistentProperty == otherSide) {
                    continue
                }

                if (associatedPersistentProperty instanceof Association) {
                    if (association.isBidirectional() && associatedPersistentProperty == association.inverseSide) {
                        // If this property is the inverse side of the currently processed association then
                        // we don't want to process it
                        continue
                    }

                    cascadeToAssociativeProperty(
                        associatedObject,
                        errors,
                        associatedReflector,
                        (Association) associatedPersistentProperty,
                        validatedObjects)
                }
            }
        }
        finally {
            errors.setNestedPath(nestedPath)
            if (previousSegments != null) {
                ACTIVE_CASCADE_SEGMENTS.set(previousSegments)
            } else {
                ACTIVE_CASCADE_SEGMENTS.remove()
            }
        }
    }

    private String buildNestedPath(String nestedPath, String componentName, Object indexOrKey) {
        if (indexOrKey == null) {
            // Component is neither part of a Collection nor Map.
            return nestedPath + componentName
        }

        if (indexOrKey instanceof Integer) {
            // Component is part of a Collection. Collection access string
            // e.g. path.object[1] will be appended to the nested path.
            return nestedPath + componentName + '[' + indexOrKey + ']'
        }

        // Component is part of a Map. Nested path should have a key surrounded
        // with apostrophes at the end.
        return nestedPath + componentName + "['" + indexOrKey + "']"
    }

    private void validatePropertyWithConstraint(Object obj, String propertyName, EntityReflector reflector, Errors errors, ConstrainedProperty constrainedProperty, PersistentProperty persistentProperty) {

        int i = propertyName.lastIndexOf('.')
        String constrainedPropertyName
        if (i > -1) {
            constrainedPropertyName = propertyName.substring(i + 1, propertyName.length())
        }
        else {
            constrainedPropertyName = propertyName
        }
        FieldError fieldError = errors.getFieldError(constrainedPropertyName)
        if (fieldError == null) {
            if (persistentProperty != null) {
                constrainedProperty.validate(obj, reflector.getProperty(obj, constrainedPropertyName), errors)
            }
            else {
                if (obj instanceof GroovyObject) {
                    constrainedProperty.validate(obj, ((GroovyObject) obj).getProperty(constrainedPropertyName), errors)
                }
            }
        }
    }
    @Override
    boolean supports(Class<?> clazz) {
        return targetClass.is(clazz)
    }
}
