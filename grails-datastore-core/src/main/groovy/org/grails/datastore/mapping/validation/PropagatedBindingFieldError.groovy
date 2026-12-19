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
package org.grails.datastore.mapping.validation

import java.beans.PropertyDescriptor
import java.lang.reflect.Array
import java.lang.reflect.Field

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.springframework.beans.BeanUtils
import org.springframework.beans.PropertyAccessorUtils
import org.springframework.core.ResolvableType
import org.springframework.validation.AbstractBindingResult
import org.springframework.validation.BindingResult
import org.springframework.validation.Errors
import org.springframework.validation.FieldError

/**
 * A {@link FieldError} representing a binding failure propagated or imported from an
 * error-aware nested object onto an enclosing parent object. Because the nested object
 * owns its own {@link Errors}, validation can refresh, replace, or clear this error
 * whenever the nested object is later corrected, fails on a different field, or is
 * replaced, moved, or detached.
 */
@CompileStatic
class PropagatedBindingFieldError extends FieldError {

    /**
     * One structured property/index access step from an enclosing parent object toward
     * a nested error-aware child object. Storing structured keys avoids re-parsing
     * unescaped bracketed paths such as Map keys containing {@code ]}, {@code [},
     * {@code .}, or literal quotes.
     */
    static final class PathSegment {
        final String propertyName
        final Object indexOrKey
        final boolean indexed

        PathSegment(String propertyName, Object indexOrKey = null, boolean indexed = false) {
            this.propertyName = propertyName
            this.indexOrKey = indexOrKey
            this.indexed = indexed
        }
    }

    /**
     * Snapshot of a current binding failure discovered on an attached nested child object.
     */
    static final class ActiveBindingFailure {
        final FieldError fieldError
        final String relativeField
        final Object sourceObject
        final String sourceField
        final String prefixPath
        final List<PathSegment> pathSegments

        ActiveBindingFailure(FieldError fieldError, String relativeField, Object sourceObject,
                String sourceField, String prefixPath, List<PathSegment> pathSegments) {
            this.fieldError = fieldError
            this.relativeField = relativeField
            this.sourceObject = sourceObject
            this.sourceField = sourceField
            this.prefixPath = prefixPath
            this.pathSegments = pathSegments
        }
    }

    final Object sourceObject
    final String sourceField
    final String rootProperty
    final String prefixPath
    final List<PathSegment> pathSegments
    final boolean importedDuringValidation

    PropagatedBindingFieldError(String objectName, String field, Object rejectedValue,
            boolean bindingFailure, String[] codes, Object[] arguments, String defaultMessage,
            Object sourceObject, String sourceField, String rootProperty, boolean importedDuringValidation) {
        this(objectName, field, rejectedValue, bindingFailure, codes, arguments, defaultMessage,
                sourceObject, sourceField, rootProperty, importedDuringValidation,
                extractPrefixPath(field, sourceField), null)
    }

    PropagatedBindingFieldError(String objectName, String field, Object rejectedValue,
            boolean bindingFailure, String[] codes, Object[] arguments, String defaultMessage,
            Object sourceObject, String sourceField, String rootProperty, boolean importedDuringValidation,
            String prefixPath, List<PathSegment> pathSegments) {
        super(objectName, field, rejectedValue, bindingFailure, codes, arguments, defaultMessage)
        this.sourceObject = sourceObject
        this.sourceField = sourceField
        this.rootProperty = rootProperty
        this.prefixPath = prefixPath != null ? prefixPath : extractPrefixPath(field, sourceField)
        this.pathSegments = pathSegments != null ?
                Collections.unmodifiableList(new ArrayList<PathSegment>(pathSegments)) :
                (rootProperty ? buildFallbackSegments(this.prefixPath, rootProperty) : Collections.<PathSegment>emptyList())
        this.importedDuringValidation = importedDuringValidation
    }

    /**
     * Checks whether {@link #sourceObject} is still attached to {@code parentTarget} at the
     * recorded {@link #pathSegments}.
     */
    boolean isAttachedTo(Object parentTarget) {
        if (sourceObject == null) {
            return false
        }
        if (parentTarget == null) {
            return true
        }
        if (pathSegments.isEmpty()) {
            return rootProperty ? isAttachedByRootProperty(parentTarget, rootProperty, sourceObject) : true
        }
        Object current = parentTarget
        for (int i = 0; i < pathSegments.size(); i++) {
            PathSegment segment = pathSegments.get(i)
            current = resolveSegment(current, segment, pathSegments.size() == 1 && !segment.indexed, sourceObject)
            if (current == null) {
                return false
            }
        }
        current.is(sourceObject)
    }

    /**
     * Checks whether this exact propagated binding failure is still active on {@code parentTarget}:
     * the source child must still be attached at the expected location and its current {@link Errors}
     * must still contain an active binding failure for {@link #sourceField}.
     */
    boolean isStillActiveOn(Object parentTarget) {
        isStillActiveOn(parentTarget, Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()))
    }

    private boolean isStillActiveOn(Object parentTarget, Set<Object> visited) {
        if (sourceObject == null || !sourceField) {
            return false
        }
        if (!visited.add(sourceObject)) {
            return false
        }
        if (!isAttachedTo(parentTarget)) {
            return false
        }
        Errors childErrors = retrieveErrors(sourceObject)
        if (childErrors == null || !childErrors.hasErrors()) {
            return false
        }
        for (FieldError childError : childErrors.fieldErrors) {
            if (childError.field != sourceField) {
                continue
            }
            if (childError instanceof PropagatedBindingFieldError) {
                if (((PropagatedBindingFieldError) childError).isStillActiveOn(sourceObject, visited)) {
                    return true
                }
            } else if (childError.bindingFailure) {
                return true
            }
        }
        false
    }

    /**
     * Collects all currently active binding failures from {@link #sourceObject} (and any recursively
     * attached descendants referenced by nested {@link PropagatedBindingFieldError}s) provided
     * {@link #sourceObject} is still attached to {@code parentTarget}.
     */
    List<ActiveBindingFailure> collectActiveBindingFailures(Object parentTarget) {
        collectActiveBindingFailures(parentTarget, Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()))
    }

    private List<ActiveBindingFailure> collectActiveBindingFailures(Object parentTarget, Set<Object> visited) {
        if (sourceObject == null || !isAttachedTo(parentTarget)) {
            return Collections.emptyList()
        }
        if (!visited.add(sourceObject)) {
            return Collections.emptyList()
        }
        Errors childErrors = retrieveErrors(sourceObject)
        if (childErrors == null || !childErrors.hasErrors()) {
            return Collections.emptyList()
        }
        List<ActiveBindingFailure> results = []
        Set<String> seenFields = new HashSet<String>()
        for (FieldError childError : childErrors.fieldErrors) {
            if (childError instanceof PropagatedBindingFieldError) {
                PropagatedBindingFieldError childPropagated = (PropagatedBindingFieldError) childError
                List<ActiveBindingFailure> nested = childPropagated.collectActiveBindingFailures(sourceObject, visited)
                for (ActiveBindingFailure entry : nested) {
                    String qualifiedField = qualifyPath(prefixPath, entry.relativeField)
                    if (seenFields.add(qualifiedField)) {
                        String combinedPrefix = qualifyPath(prefixPath, entry.prefixPath)
                        List<PathSegment> combinedSegments = combineSegments(pathSegments, entry.pathSegments)
                        results.add(new ActiveBindingFailure(
                                entry.fieldError,
                                qualifiedField,
                                entry.sourceObject,
                                entry.sourceField,
                                combinedPrefix,
                                combinedSegments))
                    }
                }
            } else if (childError.bindingFailure) {
                String qualifiedField = qualifyPath(prefixPath, childError.field)
                if (seenFields.add(qualifiedField)) {
                    results.add(new ActiveBindingFailure(
                            childError,
                            qualifiedField,
                            sourceObject,
                            childError.field,
                            prefixPath,
                            pathSegments))
                }
            }
        }
        results
    }

    /**
     * Refreshes this propagated error into {@code targetErrors} against the current state of
     * {@link #sourceObject}. Validation-imported errors are never carried over. If the child is
     * detached or has no remaining binding failures, nothing is added. If the child now fails on
     * a different field (or with a different rejected value), the current binding failure(s) are
     * qualified and recorded on {@code targetErrors}.
     */
    void refreshInto(Object parentTarget, BindingResult targetErrors) {
        if (importedDuringValidation || targetErrors == null) {
            return
        }
        List<ActiveBindingFailure> active = collectActiveBindingFailures(parentTarget)
        for (ActiveBindingFailure entry : active) {
            if (hasFieldErrorForField(targetErrors, entry.relativeField)) {
                continue
            }
            FieldError leafError = entry.fieldError
            if (entry.relativeField == field &&
                    entry.sourceObject.is(sourceObject) &&
                    entry.sourceField == sourceField &&
                    Objects.equals(leafError.rejectedValue, rejectedValue) &&
                    Objects.equals(leafError.code, code) &&
                    Objects.equals(leafError.defaultMessage, defaultMessage)) {
                targetErrors.addError(this)
            } else {
                String errorCode = leafError.code ?: 'typeMismatch'
                Class<?> parentFieldType = resolveDeclaredFieldType(
                        parentTarget?.getClass(), entry.pathSegments, entry.sourceField)
                Class<?> effectiveFieldType = parentFieldType != null ? parentFieldType :
                        resolveDeclaredFieldType(entry.sourceObject?.getClass(), Collections.<PathSegment>emptyList(), entry.sourceField)
                String[] parentCodes = resolveParentMessageCodes(targetErrors, errorCode, entry.relativeField, effectiveFieldType)
                String[] mergedCodes = mergeFieldErrorCodes(parentCodes, leafError.codes, errorCode, effectiveFieldType, entry.sourceField)
                String targetObjectName = targetErrors.objectName ?: objectName
                targetErrors.addError(new PropagatedBindingFieldError(
                        targetObjectName,
                        entry.relativeField,
                        leafError.rejectedValue,
                        leafError.bindingFailure,
                        mergedCodes,
                        leafError.arguments,
                        leafError.defaultMessage,
                        entry.sourceObject,
                        entry.sourceField,
                        rootProperty,
                        false,
                        entry.prefixPath,
                        entry.pathSegments))
            }
        }
    }

    static List<PathSegment> combineSegments(List<PathSegment> prefix, List<PathSegment> suffix) {
        List<PathSegment> combined = new ArrayList<PathSegment>((prefix?.size() ?: 0) + (suffix?.size() ?: 0))
        if (prefix != null) {
            combined.addAll(prefix)
        }
        if (suffix != null) {
            combined.addAll(suffix)
        }
        Collections.unmodifiableList(combined)
    }

    static String qualifyPath(String prefix, String suffix) {
        if (!prefix) {
            return suffix
        }
        if (!suffix) {
            return prefix
        }
        "${prefix}.${suffix}"
    }

    static Class<?> resolveDeclaredFieldType(Class<?> rootType, List<PathSegment> segments, String trailingPath) {
        if (rootType == null) {
            return null
        }
        ResolvableType currentType = ResolvableType.forClass(rootType)
        if (segments != null) {
            for (PathSegment segment : segments) {
                if (segment.propertyName) {
                    currentType = resolvePropertyResolvableType(currentType, segment.propertyName)
                    if (currentType == null || currentType == ResolvableType.NONE) {
                        return null
                    }
                }
                if (segment.indexed) {
                    currentType = resolveIndexedElementType(currentType)
                    if (currentType == null || currentType == ResolvableType.NONE) {
                        return null
                    }
                }
            }
        }
        if (trailingPath) {
            int len = trailingPath.length()
            int pos = 0
            while (pos < len) {
                int bracketDepth = 0
                int segEnd = pos
                while (segEnd < len) {
                    char c = trailingPath.charAt(segEnd)
                    if (c == '[' as char) {
                        bracketDepth++
                    } else if (c == ']' as char && bracketDepth > 0) {
                        bracketDepth--
                    } else if (c == '.' as char && bracketDepth == 0) {
                        break
                    }
                    segEnd++
                }
                String seg = trailingPath.substring(pos, segEnd)
                pos = segEnd + 1
                if (seg.isEmpty()) {
                    continue
                }
                int firstBracket = seg.indexOf('[')
                String propName = firstBracket >= 0 ? seg.substring(0, firstBracket) : seg
                if (!propName.isEmpty()) {
                    currentType = resolvePropertyResolvableType(currentType, propName)
                    if (currentType == null || currentType == ResolvableType.NONE) {
                        return null
                    }
                }
                if (firstBracket >= 0) {
                    int idx = firstBracket
                    while (idx >= 0 && idx < seg.length()) {
                        int closeBracket = seg.indexOf(']', idx + 1)
                        if (closeBracket < 0) {
                            return null
                        }
                        currentType = resolveIndexedElementType(currentType)
                        if (currentType == null || currentType == ResolvableType.NONE) {
                            return null
                        }
                        idx = seg.indexOf('[', closeBracket + 1)
                    }
                }
            }
        }
        currentType.resolve()
    }

    @CompileDynamic
    private static Object resolveSegment(Object owner, PathSegment segment, boolean allowUnindexedMembership, Object expectedLeaf) {
        Object current = owner
        if (segment.propertyName) {
            if (current instanceof Map) {
                current = ((Map) current).get(segment.propertyName)
            } else if (current.metaClass.hasProperty(current, segment.propertyName) != null) {
                current = current.getProperty(segment.propertyName)
            } else {
                return null
            }
        }
        if (current == null) {
            return null
        }
        if (!segment.indexed) {
            if (current.is(expectedLeaf) || !allowUnindexedMembership) {
                return current
            }
            if (containsIdentity(current, expectedLeaf)) {
                return expectedLeaf
            }
            return current
        }
        if (current instanceof Map) {
            Map map = (Map) current
            if (map.containsKey(segment.indexOrKey)) {
                return map.get(segment.indexOrKey)
            }
            return null
        }
        if (current instanceof Collection) {
            Integer idx = toNonNegativeInt(segment.indexOrKey)
            return idx != null ? elementAt((Collection) current, idx) : null
        }
        if (current.getClass().isArray()) {
            Integer idx = toNonNegativeInt(segment.indexOrKey)
            return (idx != null && idx < Array.getLength(current)) ? Array.get(current, idx) : null
        }
        null
    }

    @CompileDynamic
    private static boolean isAttachedByRootProperty(Object parentTarget, String propertyName, Object child) {
        if (parentTarget.metaClass.hasProperty(parentTarget, propertyName) == null) {
            return true
        }
        Object current = parentTarget.getProperty(propertyName)
        if (current == null) {
            return false
        }
        current.is(child) || containsIdentity(current, child)
    }

    private static boolean containsIdentity(Object container, Object target) {
        if (container instanceof Collection) {
            for (Object item : ((Collection) container)) {
                if (item.is(target)) {
                    return true
                }
            }
            return false
        }
        if (container instanceof Map) {
            for (Object val : ((Map) container).values()) {
                if (val.is(target)) {
                    return true
                }
            }
            return false
        }
        if (container.getClass().isArray()) {
            int len = Array.getLength(container)
            for (int i = 0; i < len; i++) {
                if (Array.get(container, i).is(target)) {
                    return true
                }
            }
            return false
        }
        false
    }

    private static List<PathSegment> buildFallbackSegments(String prefixPath, String rootProperty) {
        if (!prefixPath) {
            if (rootProperty) {
                return Collections.singletonList(new PathSegment(rootProperty))
            }
            return Collections.emptyList()
        }
        List<PathSegment> segments = []
        int len = prefixPath.length()
        int pos = 0
        while (pos < len) {
            int dot = findSegmentDot(prefixPath, pos)
            String part = dot >= 0 ? prefixPath.substring(pos, dot) : prefixPath.substring(pos)
            pos = dot >= 0 ? dot + 1 : len
            if (part.isEmpty()) {
                continue
            }
            int firstBracket = part.indexOf('[')
            if (firstBracket < 0) {
                segments.add(new PathSegment(part))
            } else {
                String propName = part.substring(0, firstBracket)
                int lastBracket = part.lastIndexOf(']')
                if (lastBracket > firstBracket) {
                    String token = stripOuterQuotes(part.substring(firstBracket + 1, lastBracket))
                    segments.add(new PathSegment(propName, token, true))
                } else {
                    segments.add(new PathSegment(propName))
                }
            }
        }
        Collections.unmodifiableList(segments)
    }

    private static int findSegmentDot(String path, int start) {
        int len = path.length()
        int bracketDepth = 0
        for (int i = start; i < len; i++) {
            char c = path.charAt(i)
            if (c == '[' as char) {
                bracketDepth++
            } else if (c == ']' as char && bracketDepth > 0) {
                bracketDepth--
            } else if (c == '.' as char && bracketDepth == 0) {
                return i
            }
        }
        -1
    }

    private static String extractPrefixPath(String fullField, String sourceField) {
        if (!fullField || !sourceField) {
            return null
        }
        String suffix = '.' + sourceField
        if (fullField.endsWith(suffix) && fullField.length() > suffix.length()) {
            return fullField.substring(0, fullField.length() - suffix.length())
        }
        null
    }

    private static Object elementAt(Collection collection, int targetIndex) {
        if (targetIndex < 0 || targetIndex >= collection.size()) {
            return null
        }
        if (collection instanceof List) {
            return ((List) collection).get(targetIndex)
        }
        int idx = 0
        for (Object item : collection) {
            if (idx == targetIndex) {
                return item
            }
            idx++
        }
        null
    }

    private static Integer toNonNegativeInt(Object token) {
        if (token instanceof Integer) {
            Integer val = (Integer) token
            return val.intValue() >= 0 ? val : null
        }
        if (token == null) {
            return null
        }
        try {
            int val = Integer.parseInt(token.toString())
            val >= 0 ? Integer.valueOf(val) : null
        } catch (NumberFormatException ignored) {
            null
        }
    }

    private static String stripOuterQuotes(String token) {
        if (token.length() >= 2 && ((token.startsWith("'") && token.endsWith("'")) ||
                (token.startsWith('"') && token.endsWith('"')))) {
            return token.substring(1, token.length() - 1)
        }
        token
    }

    private static boolean hasFieldErrorForField(Errors targetErrors, String fieldName) {
        for (FieldError existing : targetErrors.fieldErrors) {
            if (existing.field == fieldName) {
                return true
            }
        }
        false
    }

    private static String[] resolveParentMessageCodes(Errors targetErrors, String errorCode,
            String fieldName, Class<?> fieldType) {
        if (targetErrors instanceof AbstractBindingResult) {
            AbstractBindingResult abstractResult = (AbstractBindingResult) targetErrors
            String fullField = abstractResult.nestedPath ? abstractResult.nestedPath + fieldName : fieldName
            String canonicalField = PropertyAccessorUtils.canonicalPropertyName(fullField)
            return abstractResult.messageCodesResolver.resolveMessageCodes(
                    errorCode, abstractResult.objectName, canonicalField, fieldType)
        }
        null
    }

    private static String[] mergeFieldErrorCodes(String[] parentCodes, String[] childCodes,
            String errorCode, Class<?> fieldType, String leafField) {
        String baseCode = errorCode ?: 'typeMismatch'
        String typeCode = fieldType != null ? "${baseCode}.${fieldType.name}" : null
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

        List<String> merged = new ArrayList<String>(primary.size() + leafFallbacks.size() + typeFallbacks.size() + 1)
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

    @CompileDynamic
    private static Errors retrieveErrors(Object target) {
        if (target == null || target.metaClass.hasProperty(target, 'errors') == null) {
            return null
        }
        Object candidate = target.errors
        candidate instanceof Errors ? (Errors) candidate : null
    }
}
