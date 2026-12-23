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

import java.util.HashSet;
import java.util.Set;

import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.VariableScope;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.DeclarationExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.ForStatement;
import org.codehaus.groovy.ast.stmt.Statement;

/**
 * Chooses the name of the parameter of a subquery closure: one that no variable of the application has, so that the
 * closure neither repeats a variable nor hides one that it reads.
 */
final class SubqueryParameterNames {

    static final String BASE_NAME = "$subquery";

    private SubqueryParameterNames() {
    }

    static String choose(VariableScope variableScope, Set<String> reserved, Set<String> alsoReserved) {
        String name = BASE_NAME;
        while (reserved.contains(name) || alsoReserved.contains(name) || isDeclaredInScope(variableScope, name)) {
            name = name + '$';
        }
        return name;
    }

    private static boolean isDeclaredInScope(VariableScope variableScope, String name) {
        for (VariableScope scope = variableScope; scope != null; scope = scope.getParent()) {
            if (scope.getDeclaredVariable(name) != null) {
                return true;
            }
        }
        return false;
    }

    /** The names of the variables that a statement declares or reads, at any depth. */
    static Set<String> variableNamesIn(Statement code) {
        Set<String> names = new HashSet<>();
        if (code != null) {
            code.visit(new CodeVisitorSupport() {
                @Override
                public void visitDeclarationExpression(DeclarationExpression expression) {
                    if (expression.isMultipleAssignmentDeclaration()) {
                        for (Expression element : expression.getTupleExpression().getExpressions()) {
                            if (element instanceof VariableExpression variable) {
                                names.add(variable.getName());
                            }
                        }
                    } else {
                        names.add(expression.getVariableExpression().getName());
                    }
                    super.visitDeclarationExpression(expression);
                }

                @Override
                public void visitVariableExpression(VariableExpression expression) {
                    names.add(expression.getName());
                    super.visitVariableExpression(expression);
                }

                @Override
                public void visitForLoop(ForStatement forLoop) {
                    names.add(forLoop.getVariable().getName());
                    super.visitForLoop(forLoop);
                }
            });
        }
        return names;
    }

    /** The names of the parameters of the closures inside a statement, which a closure around it must not repeat. */
    static Set<String> parameterNamesIn(Statement code) {
        Set<String> names = new HashSet<>();
        if (code != null) {
            code.visit(new CodeVisitorSupport() {
                @Override
                public void visitClosureExpression(ClosureExpression expression) {
                    if (expression.getParameters() != null) {
                        for (Parameter parameter : expression.getParameters()) {
                            names.add(parameter.getName());
                        }
                    }
                    super.visitClosureExpression(expression);
                }
            });
        }
        return names;
    }
}
