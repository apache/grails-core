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

import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.springframework.expression.EvaluationContext
import org.springframework.expression.MethodResolver
import org.springframework.expression.PropertyAccessor
import org.springframework.expression.spel.SpelCompilerMode
import org.springframework.expression.spel.SpelParserConfiguration
import org.springframework.expression.spel.standard.SpelExpression
import org.springframework.expression.spel.standard.SpelExpressionParser
import org.springframework.expression.spel.support.ReflectiveMethodResolver
import org.springframework.expression.spel.support.ReflectivePropertyAccessor
import org.springframework.expression.spel.support.StandardEvaluationContext
import org.springframework.security.access.PermissionEvaluator

/**
 * The state the advices keep between invocations: the parsed expressions and the thread-safe parts of a SpEL
 * evaluation context, which cache the members they have looked up.
 */
@CompileStatic
@PackageScope
class MethodSecurityExpressions {

    /**
     * The expressions come from annotations, so there are far fewer of them. This only keeps attributes that are created
     * with generated expressions from filling the memory.
     */
    private static final int MAX_CACHED_EXPRESSIONS = 1024

    private static final PermissionEvaluatorAccessors PERMISSION_EVALUATOR_ACCESSORS = new PermissionEvaluatorAccessors()

    private final boolean beforeInvocation
    // A cached expression can see unrelated argument or filter element types across evaluations.
    private final SpelExpressionParser parser = new SpelExpressionParser(
            new SpelParserConfiguration(SpelCompilerMode.OFF, null))
    private final ConcurrentMap<String, MethodSecurityExpression> expressions = new ConcurrentHashMap<>()
    private final List<PropertyAccessor> propertyAccessors =
            Collections.<PropertyAccessor>singletonList(new ReflectivePropertyAccessor())
    private final List<MethodResolver> methodResolvers =
            Collections.<MethodResolver>singletonList(new ReflectiveMethodResolver())

    MethodSecurityExpressions(boolean beforeInvocation) {
        this.beforeInvocation = beforeInvocation
    }

    MethodSecurityExpression get(String expressionString) {
        def expression = expressions.get(expressionString)
        if (expression == null) {
            expression = new MethodSecurityExpression(
                    (SpelExpression) parser.parseExpression(expressionString), beforeInvocation)
            if (expressions.size() < MAX_CACHED_EXPRESSIONS) {
                expressions.put(expressionString, expression)
            }
        }
        expression
    }

    EvaluationContext createEvaluationContext(
            AbstractMethodSecurityExpressionRoot root,
            String[] variableNames,
            Object[] variableValues
    ) {
        def context = new StandardEvaluationContext(root)
        context.propertyAccessors = propertyAccessors
        context.methodResolvers = methodResolvers
        for (int i = 0; i < variableNames.length; i++) {
            if (variableNames[i] != null) {
                context.setVariable(variableNames[i], variableValues[i])
            }
        }
        context
    }

    /**
     * Reads the current permission evaluator of the handler, which can be replaced at any time. Only the member it is read
     * from is cached.
     */
    static PermissionEvaluator resolvePermissionEvaluator(DefaultMethodSecurityExpressionHandler expressionHandler) {
        if (expressionHandler == null) {
            return null
        }

        def accessor = PERMISSION_EVALUATOR_ACCESSORS.get(expressionHandler.getClass())
        if (accessor instanceof Method) {
            return (PermissionEvaluator) ((Method) accessor).invoke(expressionHandler)
        }
        accessor == null ? null : (PermissionEvaluator) ((Field) accessor).get(expressionHandler)
    }

    @CompileStatic
    private static class PermissionEvaluatorAccessors extends ClassValue<Member> {

        @Override
        protected Member computeValue(Class<?> type) {
            Class<?> current = type
            while (current != null) {
                try {
                    def method = current.getDeclaredMethod('getPermissionEvaluator')
                    method.accessible = true
                    return method
                }
                catch (NoSuchMethodException ignored) {
                }

                try {
                    def field = current.getDeclaredField('permissionEvaluator')
                    field.accessible = true
                    return field
                }
                catch (NoSuchFieldException ignored) {
                }

                current = current.superclass
            }
            null
        }
    }
}
