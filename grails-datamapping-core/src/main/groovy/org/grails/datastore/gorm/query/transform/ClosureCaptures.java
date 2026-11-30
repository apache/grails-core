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

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.InnerClassNode;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.Variable;
import org.codehaus.groovy.ast.VariableScope;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstructorCallExpression;
import org.codehaus.groovy.ast.expr.DeclarationExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.TupleExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.CatchStatement;
import org.codehaus.groovy.ast.stmt.ForStatement;

/**
 * Corrects the local variables that a where closure and the closures inside it take from the code around them, once the
 * closure has been rewritten. The compiler listed them before the rewrite: a closure that no longer uses a variable
 * still lists it, and a closure that the rewrite creates shares the list of the closure around it, so the class
 * generator looks for a variable that the closure around does not hold. Only the rewritten closures are touched.
 */
final class ClosureCaptures {

    private final Set<VariableScope> assigned = Collections.newSetFromMap(new IdentityHashMap<>());

    private ClosureCaptures() {
    }

    static void correct(ClosureExpression whereClosure) {
        new ClosureCaptures().correct(whereClosure, null);
    }

    /**
     * @return the local variables of the code around the closure that it uses, by name
     */
    private Map<String, Variable> correct(ClosureExpression closure, VariableScope parent) {
        VariableScope scope = closure.getVariableScope();
        Map<String, Variable> listed = new LinkedHashMap<>();
        if (scope != null) {
            for (Iterator<Variable> variables = scope.getReferencedLocalVariablesIterator(); variables.hasNext(); ) {
                Variable variable = variables.next();
                listed.put(variable.getName(), variable);
            }
        }
        if (scope == null || !assigned.add(scope)) {
            VariableScope own = new VariableScope(parent);
            own.setInStaticContext(scope != null && scope.isInStaticContext());
            closure.setVariableScope(own);
            assigned.add(own);
            scope = own;
        }

        Usage usage = new Usage(scope, listed);
        if (closure.getParameters() != null) {
            for (Parameter parameter : closure.getParameters()) {
                usage.declared.add(parameter);
            }
        }
        closure.getCode().visit(usage);
        usage.used.values().removeIf(usage.declared::contains);

        for (Iterator<Variable> variables = scope.getReferencedLocalVariablesIterator(); variables.hasNext(); ) {
            variables.next();
            variables.remove();
        }
        for (Variable variable : usage.used.values()) {
            share(variable);
            scope.putReferencedLocalVariable(variable);
        }
        return usage.used;
    }

    private static void share(Variable variable) {
        if (variable instanceof VariableExpression) {
            ((VariableExpression) variable).setClosureSharedVariable(true);
        }
        else if (variable instanceof Parameter) {
            ((Parameter) variable).setClosureSharedVariable(true);
        }
    }

    private final class Usage extends CodeVisitorSupport {

        private final VariableScope scope;
        private final Map<String, Variable> listed;
        private final Map<String, Variable> used = new LinkedHashMap<>();
        private final Set<Variable> declared = Collections.newSetFromMap(new IdentityHashMap<>());

        private Usage(VariableScope scope, Map<String, Variable> listed) {
            this.scope = scope;
            this.listed = listed;
        }

        @Override
        public void visitVariableExpression(VariableExpression expression) {
            Variable variable = expression.getAccessedVariable();
            if (variable == null) {
                // an expression the rewrite made, which names a variable the closure listed
                variable = listed.get(expression.getName());
            }
            if (variable instanceof VariableExpression || variable instanceof Parameter) {
                if (!"this".equals(variable.getName()) && !"super".equals(variable.getName())) {
                    used.put(variable.getName(), variable);
                }
            }
        }

        @Override
        public void visitDeclarationExpression(DeclarationExpression expression) {
            Expression left = expression.getLeftExpression();
            if (left instanceof TupleExpression) {
                for (Expression element : ((TupleExpression) left).getExpressions()) {
                    if (element instanceof VariableExpression) {
                        declared.add((VariableExpression) element);
                    }
                }
            }
            else if (left instanceof VariableExpression) {
                declared.add((VariableExpression) left);
            }
            super.visitDeclarationExpression(expression);
        }

        @Override
        public void visitForLoop(ForStatement loop) {
            declared.add(loop.getVariable());
            super.visitForLoop(loop);
        }

        @Override
        public void visitCatchStatement(CatchStatement statement) {
            declared.add(statement.getVariable());
            super.visitCatchStatement(statement);
        }

        @Override
        public void visitClosureExpression(ClosureExpression expression) {
            used.putAll(correct(expression, scope));
        }

        @Override
        public void visitConstructorCallExpression(ConstructorCallExpression call) {
            super.visitConstructorCallExpression(call);
            if (call.isUsingAnonymousInnerClass() && call.getType() instanceof InnerClassNode) {
                VariableScope anonymous = ((InnerClassNode) call.getType()).getVariableScope();
                if (anonymous != null) {
                    for (Iterator<Variable> variables = anonymous.getReferencedLocalVariablesIterator(); variables.hasNext(); ) {
                        Variable variable = variables.next();
                        used.put(variable.getName(), variable);
                    }
                }
            }
        }
    }
}
