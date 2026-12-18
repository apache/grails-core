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
package org.grails.web.databinding

import java.beans.PropertyDescriptor
import java.lang.reflect.Field

import groovy.transform.CompileStatic

import org.springframework.beans.BeanUtils
import org.springframework.beans.PropertyAccessorUtils
import org.springframework.context.MessageSource
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.core.ResolvableType
import org.springframework.validation.AbstractBindingResult
import org.springframework.validation.BindingResult
import org.springframework.validation.FieldError

import grails.databinding.errors.BindingError
import grails.databinding.events.DataBindingListenerAdapter
import grails.util.GrailsNameUtils

@CompileStatic
class GrailsWebDataBindingListener extends DataBindingListenerAdapter {

    private final MessageSource messageSource

    GrailsWebDataBindingListener(MessageSource messageSource) {
        this.messageSource = messageSource
    }

    @Override
    void bindingError(BindingError error, errors) {
        BindingResult bindingResult = (BindingResult) errors
        String className = error.object?.getClass()?.getName()
        String classAsPropertyName = GrailsNameUtils.getPropertyNameRepresentation(className)
        String propertyName = error.getPropertyName()
        String[] codes = [
            className + '.' + propertyName + '.typeMismatch.error',
            className + '.' + propertyName + '.typeMismatch',
            classAsPropertyName + '.' + propertyName + '.typeMismatch.error',
            classAsPropertyName + '.' + propertyName + '.typeMismatch',
            resolveMessageCodesWithoutAutoGrow(bindingResult, 'typeMismatch', propertyName),
        ].flatten() as String[]
        Object[] args = [getPropertyName(className, classAsPropertyName, propertyName)] as Object[]
        def defaultMessage = error.cause?.message ?: 'Data Binding Failed'
        def fieldError = new FieldError(className, propertyName, error.getRejectedValue(), true, codes, args, defaultMessage)
        bindingResult.addError(fieldError)
    }

    static String[] resolveMessageCodesWithoutAutoGrow(BindingResult bindingResult, String errorCode, String fieldName,
            Class<?> fallbackFieldType = null) {
        if (bindingResult instanceof AbstractBindingResult) {
            AbstractBindingResult abstractResult = (AbstractBindingResult) bindingResult
            String fullField = abstractResult.nestedPath ? abstractResult.nestedPath + fieldName : fieldName
            String canonicalField = PropertyAccessorUtils.canonicalPropertyName(fullField)
            Class<?> fieldType = resolveDeclaredFieldType(abstractResult.target?.getClass(), canonicalField)
            if (fieldType == null) {
                fieldType = fallbackFieldType
            }
            return abstractResult.messageCodesResolver.resolveMessageCodes(
                    errorCode, abstractResult.objectName, canonicalField, fieldType)
        }
        bindingResult.resolveMessageCodes(errorCode, fieldName)
    }

    static Class<?> resolveDeclaredFieldType(Class<?> rootType, String propertyPath) {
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

    static String[] mergeFieldErrorCodes(String[] parentCodes, String[] childCodes,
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

    protected String getPropertyName(String className, String classAsPropertyName, String propertyName) {
        if (!messageSource) return propertyName

        final Locale locale = LocaleContextHolder.getLocale()
        String propertyNameCode = className + '.' + propertyName + '.label'
        String resolvedPropertyName = messageSource.getMessage(propertyNameCode, null, propertyName, locale)
        if (resolvedPropertyName.equals(propertyName)) {
            propertyNameCode = classAsPropertyName + '.' + propertyName + '.label'
            resolvedPropertyName = messageSource.getMessage(propertyNameCode, null, propertyName, locale)
        }
        return resolvedPropertyName
    }
}
