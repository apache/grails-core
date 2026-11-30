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
 * Completes the lists of the local variables that the closures of a rewritten where closure take from the code around
 * them. The compiler listed them before the rewrite: a closure that the rewrite creates shares the list of the closure
 * around it, and a closure inside it still lists a variable that the closures around it no longer do, so the class
 * generator looks for a variable that the closure around does not hold.
 *
 * <p>Nothing is taken off a list that the compiler made. A closure that the rewrite created gets a list of its own, of
 * the variables its code names and those its closures list, and every other closure also lists what its closures
 * list and it does not declare.</p>
 */
final class ClosureCaptures {

    private final Set<VariableScope> assigned = Collections.newSetFromMap(new IdentityHashMap<>());

    private ClosureCaptures() {
    }

    static void complete(ClosureExpression whereClosure) {
        new ClosureCaptures().complete(whereClosure, null);
    }

    /**
     * @return the local variables of the code around the closure that it lists, by name
     */
    private Map<String, Variable> complete(ClosureExpression closure, VariableScope parent) {
        VariableScope scope = closure.getVariableScope();
        // the compiler gives a closure a scope of its own, inside the scope around it
        boolean created = scope == null || scope.getParent() == null || assigned.contains(scope);
        Map<String, Variable> around = locals(scope);
        if (created) {
            VariableScope own = new VariableScope(parent);
            own.setInStaticContext(scope != null && scope.isInStaticContext());
            closure.setVariableScope(own);
            scope = own;
        }
        assigned.add(scope);

        Usage usage = new Usage(scope, around);
        if (closure.getParameters() != null) {
            for (Parameter parameter : closure.getParameters()) {
                usage.declared.add(parameter);
            }
        }
        closure.getCode().visit(usage);

        Map<String, Variable> needed = new LinkedHashMap<>(usage.listedInside);
        if (created) {
            needed.putAll(usage.named);
        }
        for (Variable variable : needed.values()) {
            if (!usage.declared.contains(variable) && scope.getDeclaredVariable(variable.getName()) != variable &&
                    scope.getReferencedLocalVariable(variable.getName()) == null) {
                share(variable);
                scope.putReferencedLocalVariable(variable);
            }
        }
        return locals(scope);
    }

    private static Map<String, Variable> locals(VariableScope scope) {
        Map<String, Variable> locals = new LinkedHashMap<>();
        if (scope != null) {
            for (Iterator<Variable> variables = scope.getReferencedLocalVariablesIterator(); variables.hasNext(); ) {
                Variable variable = variables.next();
                locals.put(variable.getName(), variable);
            }
        }
        return locals;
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
        private final Map<String, Variable> around;
        private final Map<String, Variable> named = new LinkedHashMap<>();
        private final Map<String, Variable> listedInside = new LinkedHashMap<>();
        private final Set<Variable> declared = Collections.newSetFromMap(new IdentityHashMap<>());

        private Usage(VariableScope scope, Map<String, Variable> around) {
            this.scope = scope;
            this.around = around;
        }

        @Override
        public void visitVariableExpression(VariableExpression expression) {
            Variable variable = expression.getAccessedVariable();
            if (variable == null) {
                // an expression the rewrite made, which names a variable the closure around it lists
                variable = around.get(expression.getName());
            }
            if (variable instanceof VariableExpression || variable instanceof Parameter) {
                if (!"this".equals(variable.getName()) && !"super".equals(variable.getName())) {
                    named.put(variable.getName(), variable);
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
            listedInside.putAll(complete(expression, scope));
        }

        @Override
        public void visitConstructorCallExpression(ConstructorCallExpression call) {
            super.visitConstructorCallExpression(call);
            if (call.isUsingAnonymousInnerClass() && call.getType() instanceof InnerClassNode) {
                listedInside.putAll(locals(((InnerClassNode) call.getType()).getVariableScope()));
            }
        }
    }
}
