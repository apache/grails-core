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

import org.codehaus.groovy.ast.ClassHelper;
import org.codehaus.groovy.ast.Parameter;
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
     * @param parameterName the name of the parameter of the closure, the criteria that builds the subquery
     */
    static ClosureExpression projections(String functionName, String aggregatePropertyName, VariableScope variableScope,
                                         String parameterName) {
        // getProjectionList is declared by AbstractDetachedCriteria, so any criteria that builds the subquery fits the parameter
        Parameter criteria = new Parameter(ClassHelper.makeWithoutCaching("org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria"), parameterName);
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
        ClosureExpression closure = new ClosureExpression(new Parameter[]{criteria}, body);
        closure.setVariableScope(scope);
        return closure;
    }
}
