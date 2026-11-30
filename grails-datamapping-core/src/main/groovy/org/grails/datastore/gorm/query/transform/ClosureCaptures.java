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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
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
 * Adds to a closure inside a rewritten where closure the variables that it must hand to a closure inside it and does not
 * have. The compiler listed the variables of each closure before the rewrite: a closure that the rewrite creates may
 * share the list of the where closure or, for a negation, have an empty one, and a closure inside it still lists a
 * variable that the where closure declares, so the class generator fails looking for that variable in the closure
 * between them.
 *
 * <p>A list changes only where the class generator would fail with the list as it is: a closure or an anonymous class
 * lists a variable that the closure directly around it neither lists nor declares. This pass leaves the lists of a
 * query that the class generator can build as the rewrite made them.</p>
 */
final class ClosureCaptures {

    private ClosureCaptures() {
    }

    static void complete(ClosureExpression whereClosure) {
        // the where closure itself is in the code of the application, whose variables the compiler listed for it
        whereClosure.getCode().visit(new Inside(Collections.singletonList(whereClosure.getVariableScope())));
    }

    /**
     * Completes a closure inside the closures with the given scopes, the closures inside it first.
     *
     * @return the variables that the closure around it must hand to it
     */
    private static Map<String, Variable> complete(ClosureExpression closure, List<VariableScope> around) {
        VariableScope scope = closure.getVariableScope();
        List<VariableScope> enclosing = new ArrayList<>(around);
        enclosing.add(scope);
        Inside inside = new Inside(enclosing);
        if (closure.getParameters() != null) {
            for (Parameter parameter : closure.getParameters()) {
                inside.declared.add(parameter.getName());
            }
            if (closure.getParameters().length == 0) {
                inside.declared.add("it");
            }
        }
        closure.getCode().visit(inside);

        Map<String, Variable> listed = locals(scope);
        Map<String, Variable> missing = new LinkedHashMap<>(inside.handedOn);
        missing.keySet().removeAll(inside.declared);
        missing.keySet().removeAll(listed.keySet());
        if (!missing.isEmpty()) {
            VariableScope listing = scope;
            if (around.stream().anyMatch(other -> other == listing)) {
                // the list is shared with a closure around this one, which declares what this one has to be handed
                scope = copy(scope);
                closure.setVariableScope(scope);
            }
            for (Variable variable : missing.values()) {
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

    private static VariableScope copy(VariableScope scope) {
        VariableScope copy = new VariableScope(scope.getParent());
        copy.setInStaticContext(scope.isInStaticContext());
        for (Iterator<Variable> variables = scope.getDeclaredVariablesIterator(); variables.hasNext(); ) {
            copy.putDeclaredVariable(variables.next());
        }
        locals(scope).values().forEach(copy::putReferencedLocalVariable);
        for (Iterator<Variable> variables = scope.getReferencedClassVariablesIterator(); variables.hasNext(); ) {
            copy.putReferencedClassVariable(variables.next());
        }
        return copy;
    }

    private static void share(Variable variable) {
        if (variable instanceof VariableExpression) {
            ((VariableExpression) variable).setClosureSharedVariable(true);
        }
        else if (variable instanceof Parameter) {
            ((Parameter) variable).setClosureSharedVariable(true);
        }
    }

    /** What the code of a closure declares, and what it has to hand to the closures and anonymous classes it creates. */
    private static final class Inside extends CodeVisitorSupport {

        private final List<VariableScope> enclosing;
        private final Map<String, Variable> handedOn = new LinkedHashMap<>();
        private final Set<String> declared = new HashSet<>();

        private Inside(List<VariableScope> enclosing) {
            this.enclosing = enclosing;
        }

        @Override
        public void visitDeclarationExpression(DeclarationExpression expression) {
            Expression left = expression.getLeftExpression();
            if (left instanceof TupleExpression) {
                for (Expression element : ((TupleExpression) left).getExpressions()) {
                    if (element instanceof VariableExpression) {
                        declared.add(((VariableExpression) element).getName());
                    }
                }
            }
            else if (left instanceof VariableExpression) {
                declared.add(((VariableExpression) left).getName());
            }
            super.visitDeclarationExpression(expression);
        }

        @Override
        public void visitForLoop(ForStatement loop) {
            declared.add(loop.getVariable().getName());
            super.visitForLoop(loop);
        }

        @Override
        public void visitCatchStatement(CatchStatement statement) {
            declared.add(statement.getVariable().getName());
            super.visitCatchStatement(statement);
        }

        @Override
        public void visitClosureExpression(ClosureExpression expression) {
            handedOn.putAll(complete(expression, enclosing));
        }

        @Override
        public void visitConstructorCallExpression(ConstructorCallExpression call) {
            super.visitConstructorCallExpression(call);
            if (call.isUsingAnonymousInnerClass() && call.getType() instanceof InnerClassNode) {
                handedOn.putAll(locals(((InnerClassNode) call.getType()).getVariableScope()));
            }
        }
    }
}
