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
import groovy.transform.PackageScope

import org.springframework.core.convert.TypeDescriptor
import org.springframework.expression.EvaluationContext
import org.springframework.expression.ExpressionInvocationTargetException
import org.springframework.expression.TypeConverter
import org.springframework.expression.spel.SpelCompilerMode
import org.springframework.expression.spel.SpelNode
import org.springframework.expression.spel.SpelParserConfiguration
import org.springframework.expression.spel.ast.Assign
import org.springframework.expression.spel.ast.ConstructorReference
import org.springframework.expression.spel.ast.InlineList
import org.springframework.expression.spel.ast.InlineMap
import org.springframework.expression.spel.ast.Literal
import org.springframework.expression.spel.ast.MethodReference
import org.springframework.expression.spel.ast.OpAnd
import org.springframework.expression.spel.ast.OpDec
import org.springframework.expression.spel.ast.OpInc
import org.springframework.expression.spel.ast.OpOr
import org.springframework.expression.spel.ast.OpPlus
import org.springframework.expression.spel.ast.OperatorNot
import org.springframework.expression.spel.ast.PropertyOrFieldReference
import org.springframework.expression.spel.ast.StringLiteral
import org.springframework.expression.spel.ast.VariableReference
import org.springframework.expression.spel.standard.SpelExpression
import org.springframework.expression.spel.standard.SpelExpressionParser
import org.springframework.expression.spel.support.StandardTypeConverter

/**
 * A parsed method security expression, safe for use by several threads.
 *
 * An expression that only combines <code>hasPermission</code> and <code>hasRole</code> calls with <code>and</code>,
 * <code>or</code> and <code>not</code> is evaluated by calling those methods directly. SpEL evaluates every other one. The
 * decision is made on the syntax tree SpEL parsed, so both ways always agree on what the expression means.
 */
@CompileStatic
@PackageScope
class MethodSecurityExpression {

    // An expression can see unrelated argument or filter element types across evaluations.
    private static final SpelExpressionParser PARSER = new SpelExpressionParser(
            new SpelParserConfiguration(SpelCompilerMode.OFF, null))
    private static final TypeConverter TYPE_CONVERTER = new StandardTypeConverter()
    private static final TypeDescriptor STRING = TypeDescriptor.valueOf(String)

    static final Object READ = 1
    static final Object WRITE = 2
    static final Object CREATE = 4
    static final Object DELETE = 8
    static final Object ADMIN = 16

    private final SpelExpression expression
    private final Condition condition

    /**
     * Whether the parsed expression can be evaluated again with other values.
     */
    private final boolean reusable

    /**
     * Whether SpEL is not needed, in which case no evaluation context is either.
     */
    final boolean direct

    /**
     * Whether an evaluation can leave something behind in the evaluation context, which then must not be used again.
     */
    final boolean modifyingContext

    /**
     * @param beforeInvocation whether the expression is evaluated before the invocation, where <code>hasRole</code> exists
     * but <code>filterObject</code> and <code>returnObject</code> do not
     */
    MethodSecurityExpression(String expressionString, boolean beforeInvocation) {
        this.expression = parse(expressionString)
        this.condition = toCondition(expression.AST, beforeInvocation)
        this.direct = condition != null
        this.modifyingContext = isModifyingContext(expression.AST)
        this.reusable = !modifyingContext && isReusable(expression.AST)
    }

    /**
     * @param context the context to evaluate the expression in, not used if the expression is {@link #direct}
     * @param variableNames the names of the variables by index, <code>null</code> where a value has no name
     */
    boolean evaluate(
            AbstractMethodSecurityExpressionRoot root,
            EvaluationContext context,
            String[] variableNames,
            Object[] variableValues
    ) {
        if (condition == null) {
            def evaluated = reusable ? expression : parse(expression.expressionString)
            return Boolean.TRUE == evaluated.getValue(context, Boolean)
        }

        try {
            return condition.test(root, variableNames, variableValues)
        }
        catch (RuntimeException e) {
            throw e
        }
        catch (Throwable e) {
            // as SpEL does for a method it calls
            throw new ExpressionInvocationTargetException(
                    0, "A problem occurred when trying to evaluate '$expression.expressionString'", e)
        }
    }

    private static SpelExpression parse(String expressionString) {
        (SpelExpression) PARSER.parseExpression(expressionString)
    }

    /**
     * The syntax tree remembers what it has used for earlier values, and some nodes then treat a later value differently
     * than a newly parsed expression does:
     * <ul>
     * <li>a constructor is called again without comparing the argument types, which may be those of another overload</li>
     * <li>a null-safe method call on an {@link Optional} does not compare the type of the object in the Optional</li>
     * <li>a method call is tried a second time if the conversion of an argument fails</li>
     * <li>a property is read or written a second time if its getter or setter fails</li>
     * <li>a string concatenation no longer calls <code>toString()</code> on an operand of a type it has seen</li>
     * <li>a constant list or map no longer counts towards the maximum number of operations</li>
     * </ul>
     * The other nodes only remember what they need to be compiled, or compare all of what it depends on.
     */
    private static boolean isReusable(SpelNode node) {
        if (node instanceof ConstructorReference || node instanceof PropertyOrFieldReference || node instanceof OpPlus ||
                node instanceof InlineList || node instanceof InlineMap) {
            return false
        }
        if (node instanceof MethodReference && (((MethodReference) node).nullSafe || node.childCount > 0)) {
            return false
        }
        for (int i = 0; i < node.childCount; i++) {
            if (!isReusable(node.getChild(i))) {
                return false
            }
        }
        true
    }

    private static boolean isModifyingContext(SpelNode node) {
        if (node instanceof Assign || node instanceof OpInc || node instanceof OpDec) {
            return true
        }
        for (int i = 0; i < node.childCount; i++) {
            if (isModifyingContext(node.getChild(i))) {
                return true
            }
        }
        false
    }

    /**
     * @return <code>null</code> if SpEL has to evaluate the node
     */
    private static Condition toCondition(SpelNode node, boolean beforeInvocation) {
        if (node instanceof OpOr || node instanceof OpAnd) {
            def left = toCondition(node.getChild(0), beforeInvocation)
            def right = toCondition(node.getChild(1), beforeInvocation)
            if (left == null || right == null) {
                return null
            }
            return node instanceof OpOr ? new Or(left, right) : new And(left, right)
        }
        if (node instanceof OperatorNot) {
            def negated = toCondition(node.getChild(0), beforeInvocation)
            return negated == null ? null : new Not(negated)
        }
        node instanceof MethodReference ? toCall((MethodReference) node, beforeInvocation) : null
    }

    private static Condition toCall(MethodReference method, boolean beforeInvocation) {
        int argumentCount = method.childCount
        if (method.name == 'hasRole' && beforeInvocation) {
            // SpEL converts an argument that is not a String
            return argumentCount == 1 && method.getChild(0) instanceof StringLiteral ?
                    new HasRole(stringValue(method.getChild(0))) :
                    null
        }
        if (method.name != 'hasPermission' || (argumentCount != 2 && argumentCount != 3)) {
            return null
        }

        def target = toOperand(method.getChild(0), beforeInvocation)
        def permission = toOperand(method.getChild(argumentCount - 1), beforeInvocation)
        if (target == null || permission == null) {
            return null
        }
        if (argumentCount == 2) {
            return new HasPermission(target, permission)
        }
        method.getChild(1) instanceof StringLiteral ?
                new HasPermissionById(target, stringValue(method.getChild(1)), permission) :
                null
    }

    private static String stringValue(SpelNode literal) {
        (String) ((StringLiteral) literal).literalValue.value
    }

    /**
     * @return <code>null</code> if SpEL has to evaluate the node
     */
    private static Operand toOperand(SpelNode node, boolean beforeInvocation) {
        if (node instanceof Literal) {
            return new Constant(((Literal) node).literalValue.value)
        }
        if (node instanceof VariableReference) {
            String name = node.toStringAST().substring(1)
            return name == 'this' || name == 'root' ? null : new Variable(name)
        }
        if (!(node instanceof PropertyOrFieldReference)) {
            return null
        }
        switch (((PropertyOrFieldReference) node).name) {
            case 'read':
                return new Constant(READ)
            case 'write':
                return new Constant(WRITE)
            case 'create':
                return new Constant(CREATE)
            case 'delete':
                return new Constant(DELETE)
            case 'admin':
                return new Constant(ADMIN)
            case 'filterObject':
                return beforeInvocation ? null : new FilterObject()
            case 'returnObject':
                return beforeInvocation ? null : new ReturnObject()
            default:
                return null
        }
    }

    @CompileStatic
    private static abstract class Condition {

        abstract boolean test(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues)
    }

    @CompileStatic
    private static class Or extends Condition {

        private final Condition left
        private final Condition right

        Or(Condition left, Condition right) {
            this.left = left
            this.right = right
        }

        @Override
        boolean test(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            left.test(root, variableNames, variableValues) || right.test(root, variableNames, variableValues)
        }
    }

    @CompileStatic
    private static class And extends Condition {

        private final Condition left
        private final Condition right

        And(Condition left, Condition right) {
            this.left = left
            this.right = right
        }

        @Override
        boolean test(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            left.test(root, variableNames, variableValues) && right.test(root, variableNames, variableValues)
        }
    }

    @CompileStatic
    private static class Not extends Condition {

        private final Condition negated

        Not(Condition negated) {
            this.negated = negated
        }

        @Override
        boolean test(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            !negated.test(root, variableNames, variableValues)
        }
    }

    @CompileStatic
    private static class HasRole extends Condition {

        private final String role

        HasRole(String role) {
            this.role = role
        }

        @Override
        boolean test(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            ((ExpressionBasedPreInvocationAdvice.MethodSecurityExpressionRoot) root).hasRole(
                    role == null ? null : (String) TYPE_CONVERTER.convertValue(role, STRING, STRING))
        }
    }

    @CompileStatic
    private static class HasPermission extends Condition {

        private final Operand target
        private final Operand permission

        HasPermission(Operand target, Operand permission) {
            this.target = target
            this.permission = permission
        }

        @Override
        boolean test(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            root.hasPermission(
                    target.argument(root, variableNames, variableValues),
                    permission.argument(root, variableNames, variableValues))
        }
    }

    @CompileStatic
    private static class HasPermissionById extends Condition {

        private final Operand targetId
        private final String targetType
        private final Operand permission

        HasPermissionById(Operand targetId, String targetType, Operand permission) {
            this.targetId = targetId
            this.targetType = targetType
            this.permission = permission
        }

        @Override
        boolean test(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            root.hasPermission(
                    targetId.argument(root, variableNames, variableValues),
                    (String) TYPE_CONVERTER.convertValue(targetType, STRING, STRING),
                    permission.argument(root, variableNames, variableValues))
        }
    }

    @CompileStatic
    private static abstract class Operand {

        private static final TypeDescriptor OBJECT = TypeDescriptor.valueOf(Object)

        abstract Object read(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues)

        /**
         * SpEL applies Spring conversion even to Object parameters, including any registered converters.
         */
        final Object argument(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            Object value = read(root, variableNames, variableValues)
            value == null ? null : TYPE_CONVERTER.convertValue(value, TypeDescriptor.forObject(value), OBJECT)
        }
    }

    @CompileStatic
    private static class Constant extends Operand {

        private final Object value

        Constant(Object value) {
            this.value = value
        }

        @Override
        Object read(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            value
        }
    }

    @CompileStatic
    private static class Variable extends Operand {

        private final String name

        Variable(String name) {
            this.name = name
        }

        @Override
        Object read(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            // the last one wins, as when they are set as variables of an evaluation context one after the other
            for (int i = variableNames.length - 1; i >= 0; i--) {
                if (name == variableNames[i]) {
                    return variableValues[i]
                }
            }
            null
        }
    }

    @CompileStatic
    private static class FilterObject extends Operand {

        @Override
        Object read(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            ((ExpressionBasedPostInvocationAdvice.MethodSecurityExpressionRoot) root).filterObject
        }
    }

    @CompileStatic
    private static class ReturnObject extends Operand {

        @Override
        Object read(AbstractMethodSecurityExpressionRoot root, String[] variableNames, Object[] variableValues) {
            ((ExpressionBasedPostInvocationAdvice.MethodSecurityExpressionRoot) root).returnObject
        }
    }
}
