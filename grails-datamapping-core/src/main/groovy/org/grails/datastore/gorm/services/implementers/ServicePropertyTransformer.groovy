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
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.Variable
import org.codehaus.groovy.ast.expr.BinaryExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.PropertyExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.control.SourceUnit

/**
 * Reads the properties of a data service from the service, also where the criteria a closure
 * delegates to have a property of the same name, such as {@code alias}
 */
@CompileStatic
class ServicePropertyTransformer extends ClassCodeExpressionTransformer {

    final SourceUnit sourceUnit
    private final ClassNode serviceClass

    ServicePropertyTransformer(SourceUnit sourceUnit, ClassNode serviceClass) {
        this.sourceUnit = sourceUnit
        this.serviceClass = serviceClass
    }

    @Override
    Expression transform(Expression expression) {
        if (expression instanceof ClosureExpression) {
            visitClosureExpression((ClosureExpression) expression)
            return expression
        }
        if (expression instanceof BinaryExpression && ((BinaryExpression) expression).leftExpression instanceof VariableExpression) {
            // the left side names a property of the queried class
            BinaryExpression binary = (BinaryExpression) expression
            binary.rightExpression = transform(binary.rightExpression)
            return binary
        }
        if (expression instanceof VariableExpression && isServiceProperty((VariableExpression) expression)) {
            PropertyExpression property = new PropertyExpression(new VariableExpression('this'), ((VariableExpression) expression).name)
            property.sourcePosition = expression
            return property
        }
        return super.transform(expression)
    }

    private boolean isServiceProperty(VariableExpression variable) {
        Variable accessed = variable.accessedVariable
        boolean local = accessed instanceof Parameter || (accessed instanceof VariableExpression && !accessed.is(variable))
        if (local || variable.thisExpression || variable.superExpression) {
            return false
        }
        String suffix = variable.name.capitalize()
        return serviceClass.getProperty(variable.name) != null ||
                serviceClass.getGetterMethod('get' + suffix) != null ||
                serviceClass.getGetterMethod('is' + suffix) != null
    }
}
