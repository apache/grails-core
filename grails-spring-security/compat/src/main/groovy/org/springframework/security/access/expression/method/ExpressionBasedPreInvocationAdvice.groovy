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
package org.springframework.security.access.expression.method

import java.lang.annotation.Annotation
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

import groovy.transform.CompileStatic

import org.aopalliance.intercept.MethodInvocation

import org.springframework.security.access.PermissionEvaluator
import org.springframework.security.access.prepost.ExpressionBasedAnnotationConfigAttribute
import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.parameters.P

@CompileStatic
class ExpressionBasedPreInvocationAdvice {

    private static final String[] NO_VARIABLE_NAMES = new String[0]

    DefaultMethodSecurityExpressionHandler expressionHandler

    private final MethodSecurityExpressions expressions = new MethodSecurityExpressions(true)
    private final ConcurrentMap<Method, String[]> variableNamesByMethod = new ConcurrentHashMap<>()

    boolean before(Authentication authentication, MethodInvocation invocation, Object attribute) {
        if (!(attribute instanceof ExpressionBasedAnnotationConfigAttribute)) {
            return true
        }

        def expressionAttribute = (ExpressionBasedAnnotationConfigAttribute) attribute
        if (expressionAttribute.preAuthorizeExpression == null) {
            return true
        }

        def permissionEvaluator = MethodSecurityExpressions.resolvePermissionEvaluator(expressionHandler)
        def root = new MethodSecurityExpressionRoot(authentication, permissionEvaluator)
        String[] variableNames = variableNamesOf(invocation.method)
        Object[] arguments = invocation.arguments
        def expression = expressions.get(expressionAttribute.preAuthorizeExpression)
        def context = expression.direct ?
                null :
                expressions.createEvaluationContext(root, variableNames, arguments)
        expression.evaluate(root, context, variableNames, arguments)
    }

    /**
     * @return the names of the parameters by index, <code>null</code> for a parameter that has no {@link P} annotation
     */
    private String[] variableNamesOf(Method method) {
        def names = variableNamesByMethod.get(method)
        if (names == null) {
            names = findVariableNames(method)
            variableNamesByMethod.put(method, names)
        }
        names
    }

    private static String[] findVariableNames(Method method) {
        // creates a new array on each call
        Annotation[][] parameterAnnotations = method.parameterAnnotations
        String[] names = NO_VARIABLE_NAMES
        for (int i = 0; i < parameterAnnotations.length; i++) {
            for (Annotation annotation : parameterAnnotations[i]) {
                if (annotation instanceof P) {
                    if (names.length == 0) {
                        names = new String[parameterAnnotations.length]
                    }
                    names[i] = ((P) annotation).value()
                }
            }
        }
        names
    }

    @CompileStatic
    static class MethodSecurityExpressionRoot extends AbstractMethodSecurityExpressionRoot {

        MethodSecurityExpressionRoot(Authentication authentication, PermissionEvaluator permissionEvaluator) {
            super(authentication, permissionEvaluator)
        }

        boolean hasRole(String role) {
            Collection<? extends GrantedAuthority> authorities = authentication?.authorities
            if (authorities == null) {
                return false
            }
            for (GrantedAuthority grantedAuthority : authorities) {
                if (grantedAuthority.authority == role) {
                    return true
                }
            }
            false
        }
    }
}
