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

package org.grails.datastore.gorm.services.implementers

import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.ClassCodeExpressionTransformer
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.control.SourceUnit

/**
 * Calls the methods of a data service on the service, also where the criteria a closure
 * delegates to have a method of the same name, such as {@code count()}
 */
@CompileStatic
class ServiceCallTransformer extends ClassCodeExpressionTransformer {

    final SourceUnit sourceUnit
    private final List<MethodNode> methods = []

    ServiceCallTransformer(SourceUnit sourceUnit, ClassNode serviceClass) {
        this.sourceUnit = sourceUnit
        for (ClassNode type = serviceClass; type != null && type.name != 'java.lang.Object'; type = type.superClass) {
            methods.addAll(type.methods)
        }
        for (ClassNode type in serviceClass.allInterfaces) {
            methods.addAll(type.methods)
        }
    }

    @Override
    Expression transform(Expression expression) {
        if (expression instanceof ClosureExpression) {
            visitClosureExpression((ClosureExpression) expression)
            return expression
        }
        Expression transformed = super.transform(expression)
        if (transformed instanceof MethodCallExpression) {
            MethodCallExpression call = (MethodCallExpression) transformed
            if (call.implicitThis && isServiceCall(call)) {
                call.objectExpression = new VariableExpression('this')
                call.implicitThis = false
            }
        }
        return transformed
    }

    private boolean isServiceCall(MethodCallExpression call) {
        if (!(call.arguments instanceof TupleExpression)) {
            return false
        }
        int count = ((TupleExpression) call.arguments).expressions.size()
        return methods.any { MethodNode method ->
            !method.private && method.name == call.methodAsString && accepts(method.parameters, count)
        }
    }

    private static boolean accepts(Parameter[] parameters, int count) {
        if (parameters.length > 0 && parameters[parameters.length - 1].type.array && count >= parameters.length - 1) {
            return true
        }
        int required = parameters.count { Parameter parameter -> !parameter.hasInitialExpression() } as int
        return count >= required && count <= parameters.length
    }
}
