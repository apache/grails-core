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
package org.grails.datastore.gorm.query.transform;

import java.util.function.Supplier;

import org.codehaus.groovy.ast.ClassHelper;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.Variable;
import org.codehaus.groovy.ast.VariableScope;
import org.codehaus.groovy.ast.expr.ArgumentListExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;

/** Builds the closure of a subquery that selects an aggregate, such as the average of a property. */
final class AggregateSubqueryBuilder {

    private AggregateSubqueryBuilder() {
    }

    /**
     * @param userClosure the closure of the application, or null. The new closure keeps its parameters: it is called with
     *                    the criteria, so the first parameter, or the implicit parameter {@code it} of a closure without an
     *                    arrow, is the receiver of the projection, and the statements of the application keep reading it
     * @param newName the name of the parameter, asked for when the application declares none
     */
    static ClosureExpression projections(String functionName, String aggregatePropertyName, VariableScope variableScope,
                                         ClosureExpression userClosure, Supplier<String> newName) {
        Parameter[] userParameters = userClosure != null ? userClosure.getParameters() : null;
        boolean userDeclares = userParameters != null && userParameters.length > 0;
        VariableScope userScope = userClosure != null ? userClosure.getVariableScope() : null;
        Variable declaredIt = userParameters != null && userParameters.length == 0 && userScope != null ? userScope.getDeclaredVariable("it") : null;
        Parameter implicitParameter = declaredIt instanceof Parameter ? (Parameter) declaredIt : null;
        // getProjectionList is declared by AbstractDetachedCriteria, so any criteria that builds the subquery fits the parameter
        Parameter criteria = userDeclares ? userParameters[0] : implicitParameter != null ? implicitParameter :
                new Parameter(ClassHelper.makeWithoutCaching("org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria"), newName.get());
        VariableScope scope = new VariableScope(variableScope);
        scope.putDeclaredVariable(criteria);
        MethodCallExpression projectionList = new MethodCallExpression(new VariableExpression(criteria), "getProjectionList",
                new ArgumentListExpression());
        projectionList.setImplicitThis(false);
        MethodCallExpression aggregate = new MethodCallExpression(projectionList, functionName,
                new ArgumentListExpression(new ConstantExpression(aggregatePropertyName)));
        aggregate.setImplicitThis(false);
        BlockStatement body = new BlockStatement();
        body.addStatement(new ExpressionStatement(aggregate));
        ClosureExpression closure = new ClosureExpression(userDeclares || implicitParameter != null ? userParameters : new Parameter[]{criteria}, body);
        closure.setVariableScope(scope);
        return closure;
    }

    /** The closure that runs the statements of the application and then adds the projection. */
    static ClosureExpression append(ClosureExpression userClosure, ClosureExpression projectionsClosure) {
        BlockStatement statements = new BlockStatement();
        if (userClosure.getCode() instanceof BlockStatement userBlock) {
            statements.addStatements(userBlock.getStatements());
        } else if (userClosure.getCode() != null) {
            statements.addStatement(userClosure.getCode());
        }
        statements.addStatements(((BlockStatement) projectionsClosure.getCode()).getStatements());
        ClosureExpression combined = new ClosureExpression(projectionsClosure.getParameters(), statements);
        // the scope of the closure of the application stays, with the variables it reads from the code around it
        VariableScope scope = userClosure.getVariableScope() != null ? userClosure.getVariableScope() : projectionsClosure.getVariableScope();
        if (projectionsClosure.getParameters().length > 0) {
            scope.putDeclaredVariable(projectionsClosure.getParameters()[0]);
        }
        combined.setVariableScope(scope);
        return combined;
    }
}
