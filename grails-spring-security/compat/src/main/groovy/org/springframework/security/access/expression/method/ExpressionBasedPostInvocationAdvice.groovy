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

import groovy.transform.CompileStatic

import org.aopalliance.intercept.MethodInvocation

import org.springframework.expression.EvaluationContext
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.PermissionEvaluator
import org.springframework.security.access.prepost.ExpressionBasedAnnotationConfigAttribute
import org.springframework.security.core.Authentication

@CompileStatic
class ExpressionBasedPostInvocationAdvice {

    private static final String[] NO_VARIABLE_NAMES = new String[0]
    private static final Object[] NO_VARIABLE_VALUES = new Object[0]

    final DefaultMethodSecurityExpressionHandler expressionHandler

    private final MethodSecurityExpressions expressions = new MethodSecurityExpressions(false)

    ExpressionBasedPostInvocationAdvice(DefaultMethodSecurityExpressionHandler expressionHandler) {
        this.expressionHandler = expressionHandler
    }

    Object after(Authentication authentication, MethodInvocation invocation, Object attribute, Object returnedObject) {
        if (!(attribute instanceof ExpressionBasedAnnotationConfigAttribute)) {
            return returnedObject
        }

        def expressionAttribute = (ExpressionBasedAnnotationConfigAttribute) attribute
        def filteredObject = applyPostFilter(authentication, expressionAttribute, returnedObject)
        applyPostAuthorize(authentication, expressionAttribute, filteredObject)
        filteredObject
    }

    private Object applyPostFilter(
            Authentication authentication,
            ExpressionBasedAnnotationConfigAttribute expressionAttribute,
            Object returnedObject
    ) {
        if (expressionAttribute.postFilterExpression == null || !(returnedObject instanceof Collection)) {
            return returnedObject
        }

        def collection = (Collection<?>) returnedObject
        List<Object> filtered = []
        if (collection.isEmpty()) {
            return filtered
        }

        def permissionEvaluator = MethodSecurityExpressions.resolvePermissionEvaluator(expressionHandler)
        def expression = expressions.get(expressionAttribute.postFilterExpression)
        MethodSecurityExpressionRoot root = null
        EvaluationContext context = null
        for (def candidate : collection) {
            if (root == null || expression.modifyingContext) {
                root = new MethodSecurityExpressionRoot(authentication, permissionEvaluator)
                context = createEvaluationContext(expression, root)
            }
            // an expression can also assign the properties of the root object
            root.filterObject = candidate
            root.returnObject = returnedObject
            if (expression.evaluate(root, context, NO_VARIABLE_NAMES, NO_VARIABLE_VALUES)) {
                filtered.add(candidate)
            }
        }
        filtered
    }

    private void applyPostAuthorize(
            Authentication authentication,
            ExpressionBasedAnnotationConfigAttribute expressionAttribute,
            Object returnedObject
    ) {
        if (expressionAttribute.postAuthorizeExpression == null) {
            return
        }

        def permissionEvaluator = MethodSecurityExpressions.resolvePermissionEvaluator(expressionHandler)
        def expression = expressions.get(expressionAttribute.postAuthorizeExpression)
        def root = new MethodSecurityExpressionRoot(authentication, permissionEvaluator)
        root.returnObject = returnedObject
        def context = createEvaluationContext(expression, root)
        if (!expression.evaluate(root, context, NO_VARIABLE_NAMES, NO_VARIABLE_VALUES)) {
            throw new AccessDeniedException('Access is denied')
        }
    }

    private EvaluationContext createEvaluationContext(MethodSecurityExpression expression, MethodSecurityExpressionRoot root) {
        expression.direct ?
                null :
                expressions.createEvaluationContext(root, NO_VARIABLE_NAMES, NO_VARIABLE_VALUES)
    }

    @CompileStatic
    static class MethodSecurityExpressionRoot extends AbstractMethodSecurityExpressionRoot {

        Object filterObject
        Object returnObject

        MethodSecurityExpressionRoot(Authentication authentication, PermissionEvaluator permissionEvaluator) {
            super(authentication, permissionEvaluator)
        }
    }
}
