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

import java.lang.reflect.Array

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.springframework.validation.Errors
import org.springframework.validation.FieldError

/**
 * A {@link FieldError} representing a binding failure propagated or imported from an
 * error-aware nested object onto an enclosing parent object. Because the nested object
 * owns its own {@link Errors}, validation can refresh or clear this error whenever the
 * nested object is later corrected, replaced, moved, or detached.
 */
@CompileStatic
class PropagatedBindingFieldError extends FieldError {

    final Object sourceObject
    final String sourceField
    final String rootProperty
    final boolean importedDuringValidation

    PropagatedBindingFieldError(String objectName, String field, Object rejectedValue,
            boolean bindingFailure, String[] codes, Object[] arguments, String defaultMessage,
            Object sourceObject, String sourceField, String rootProperty, boolean importedDuringValidation) {
        super(objectName, field, rejectedValue, bindingFailure, codes, arguments, defaultMessage)
        this.sourceObject = sourceObject
        this.sourceField = sourceField
        this.rootProperty = rootProperty
        this.importedDuringValidation = importedDuringValidation
    }

    /**
     * Checks whether this propagated binding failure is still active on {@code parentTarget}:
     * the source child must still be attached at the expected location under {@link #rootProperty}
     * and its current {@link Errors} must still contain an active binding failure for {@link #sourceField}.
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
        if (parentTarget != null && !isAttachedToParent(parentTarget, rootProperty, field, sourceField, sourceObject)) {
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

    @CompileDynamic
    private static boolean isAttachedToParent(Object parentTarget, String propertyName, String fullField,
            String sourceField, Object child) {
        String prefixPath = extractPrefixPath(fullField, sourceField)
        if (prefixPath) {
            Object resolved = resolvePath(parentTarget, prefixPath)
            if (resolved != null) {
                return resolved.is(child)
            }
            // Fall through only when the first segment is an unindexed Collection/Map/array
            // that needs membership lookup rather than positional lookup.
            if (prefixPath.contains('.') || prefixPath.contains('[')) {
                return false
            }
        }
        if (!propertyName) {
            return true
        }
        if (parentTarget.metaClass.hasProperty(parentTarget, propertyName) == null) {
            return true
        }
        Object current = parentTarget.getProperty(propertyName)
        if (current == null) {
            return false
        }
        if (current.is(child)) {
            return true
        }
        String indexToken = extractIndexToken(fullField, propertyName)
        if (current instanceof Collection) {
            Collection coll = (Collection) current
            if (indexToken != null) {
                Integer expectedIdx = parseNonNegativeInt(indexToken)
                if (expectedIdx != null) {
                    return elementAt(coll, expectedIdx).is(child)
                }
            }
            for (Object item : coll) {
                if (item.is(child)) {
                    return true
                }
            }
            return false
        }
        if (current instanceof Map) {
            Map map = (Map) current
            if (indexToken != null) {
                String unquoted = stripOuterQuotes(indexToken)
                Object mapped = map.containsKey(unquoted) ? map.get(unquoted) : map.get(indexToken)
                return mapped.is(child)
            }
            for (Object val : map.values()) {
                if (val.is(child)) {
                    return true
                }
            }
            return false
        }
        if (current.getClass().isArray()) {
            int len = Array.getLength(current)
            if (indexToken != null) {
                Integer expectedIdx = parseNonNegativeInt(indexToken)
                if (expectedIdx != null) {
                    return expectedIdx < len && Array.get(current, expectedIdx).is(child)
                }
            }
            for (int i = 0; i < len; i++) {
                if (Array.get(current, i).is(child)) {
                    return true
                }
            }
            return false
        }
        false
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

    @CompileDynamic
    private static Object resolvePath(Object root, String path) {
        Object current = root
        int len = path.length()
        int pos = 0
        while (pos < len && current != null) {
            int bracketDepth = 0
            int segEnd = pos
            while (segEnd < len) {
                char c = path.charAt(segEnd)
                if (c == '[' as char) {
                    bracketDepth++
                } else if (c == ']' as char && bracketDepth > 0) {
                    bracketDepth--
                } else if (c == '.' as char && bracketDepth == 0) {
                    break
                }
                segEnd++
            }
            String segment = path.substring(pos, segEnd)
            pos = segEnd + 1
            if (segment.isEmpty()) {
                continue
            }
            int firstBracket = segment.indexOf('[')
            String propName = firstBracket >= 0 ? segment.substring(0, firstBracket) : segment
            if (!propName.isEmpty()) {
                if (current instanceof Map) {
                    current = ((Map) current).get(propName)
                } else if (current.metaClass.hasProperty(current, propName) != null) {
                    current = current.getProperty(propName)
                } else {
                    return null
                }
            }
            if (firstBracket >= 0 && current != null) {
                int idx = firstBracket
                while (idx >= 0 && idx < segment.length() && current != null) {
                    int closeBracket = segment.indexOf(']', idx + 1)
                    if (closeBracket < 0) {
                        return null
                    }
                    String token = segment.substring(idx + 1, closeBracket)
                    current = resolveIndexedAccess(current, token)
                    idx = segment.indexOf('[', closeBracket + 1)
                }
            }
        }
        current
    }

    private static Object resolveIndexedAccess(Object container, String token) {
        if (container instanceof Collection) {
            Integer idx = parseNonNegativeInt(token)
            return idx != null ? elementAt((Collection) container, idx) : null
        }
        if (container instanceof Map) {
            Map map = (Map) container
            String unquoted = stripOuterQuotes(token)
            return map.containsKey(unquoted) ? map.get(unquoted) : map.get(token)
        }
        if (container.getClass().isArray()) {
            Integer idx = parseNonNegativeInt(token)
            return (idx != null && idx < Array.getLength(container)) ? Array.get(container, idx) : null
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

    private static String extractIndexToken(String fullField, String propertyName) {
        if (!fullField || !propertyName) {
            return null
        }
        String prefix = propertyName + '['
        if (!fullField.startsWith(prefix)) {
            return null
        }
        int closeBracket = fullField.indexOf(']', prefix.length())
        closeBracket > prefix.length() ? fullField.substring(prefix.length(), closeBracket) : null
    }

    private static Integer parseNonNegativeInt(String token) {
        try {
            int val = Integer.parseInt(token)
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

    @CompileDynamic
    private static Errors retrieveErrors(Object target) {
        if (target == null || target.metaClass.hasProperty(target, 'errors') == null) {
            return null
        }
        Object candidate = target.errors
        candidate instanceof Errors ? (Errors) candidate : null
    }
}
