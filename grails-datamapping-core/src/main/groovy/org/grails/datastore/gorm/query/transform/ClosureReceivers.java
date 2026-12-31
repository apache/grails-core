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
import java.util.Iterator;
import java.util.Set;

import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.Variable;
import org.codehaus.groovy.ast.VariableScope;
import org.codehaus.groovy.ast.expr.ArgumentListExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.DeclarationExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.TupleExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.CatchStatement;
import org.codehaus.groovy.ast.stmt.ForStatement;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.messages.LocatedMessage;
import org.codehaus.groovy.syntax.Token;

/**
 * Keeps the calls the transform wrote from being read as variables of the application. The transform writes a call on the
 * implicit {@code this} of a closure, such as {@code eq}, and a receiver named {@code delegate}. The class generator reads
 * the call as a call on a variable of the same name that the closure holds (a variable handed to it from the code around
 * it), and the receiver as that variable when the closure declares or holds one with that name. A where query that
 * names a variable {@code eq} or {@code delegate} then called the variable.
 *
 * <p>The transform computes the variable scopes of the class again once it has rewritten the where queries, and that pass
 * reads a call as a call of any variable or parameter of the same name that the call can see: one the closure holds, one
 * it declares, a parameter of it, and one of the method or closures around the query that is declared before it. So it
 * runs before that pass, and where a closure can see a variable with the name of a call it makes, the call goes through
 * the delegate of the closure that is asked by its method, {@code getDelegate()}, the way the call would have been
 * dispatched. A closure that can see a variable named {@code getDelegate} as well is a compile error on that call, which
 * names the line, and the other queries of the class are left as they are.</p>
 */
final class ClosureReceivers {

    private static final String DELEGATE = "delegate";
    private static final String DELEGATE_GETTER = "getDelegate";

    private ClosureReceivers() {
    }

    static void apply(ClosureExpression whereClosure, SourceUnit sourceUnit) {
        rewrite(whereClosure, sourceUnit, whereClosure, visibleAround(whereClosure));
    }

    /** The variables and parameters of the method and closures around the query that the query can see. */
    private static Set<String> visibleAround(ClosureExpression whereClosure) {
        Set<String> visible = new HashSet<>();
        VariableScope scope = whereClosure.getVariableScope();
        for (VariableScope around = scope != null ? scope.getParent() : null; around != null && !around.isClassScope(); around = around.getParent()) {
            for (Variable variable : around.getDeclaredVariables().values()) {
                if (isDeclaredBefore(variable, whereClosure)) {
                    visible.add(variable.getName());
                }
            }
        }
        return visible;
    }

    private static boolean isDeclaredBefore(Variable variable, ASTNode closure) {
        if (variable instanceof Parameter || !(variable instanceof ASTNode) || closure.getLineNumber() < 1) {
            return true;
        }
        ASTNode declaration = (ASTNode) variable;
        return declaration.getLineNumber() < 1 || declaration.getLineNumber() < closure.getLineNumber() ||
                declaration.getLineNumber() == closure.getLineNumber() && declaration.getColumnNumber() < closure.getColumnNumber();
    }

    /**
     * @param position the nearest node of the source around the closure: a call or closure the transform wrote has none
     * @param around the names that the closure can see from the code around it
     */
    private static void rewrite(ClosureExpression closure, SourceUnit sourceUnit, ASTNode position, Set<String> around) {
        Set<String> inScope = new HashSet<>(around);
        for (Iterator<Variable> variables = closure.getVariableScope().getReferencedLocalVariablesIterator(); variables.hasNext(); ) {
            inScope.add(variables.next().getName());
        }
        if (closure.getParameters() != null) {
            for (Parameter parameter : closure.getParameters()) {
                inScope.add(parameter.getName());
            }
        }
        closure.getCode().visit(new Declarations(inScope));
        closure.getCode().visit(new Calls(inScope, sourceUnit, closure.getLineNumber() > 0 ? closure : position));
    }

    /** What the code of one closure declares, not what the closures inside it do. */
    private static final class Declarations extends CodeVisitorSupport {

        private final Set<String> declared;

        private Declarations(Set<String> declared) {
            this.declared = declared;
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
            // its declarations are its own
        }
    }

    /** The calls of one closure; a closure inside it is rewritten on its own. */
    private static final class Calls extends CodeVisitorSupport {

        private final Set<String> inScope;
        private final SourceUnit sourceUnit;
        private final ASTNode position;

        private Calls(Set<String> inScope, SourceUnit sourceUnit, ASTNode position) {
            this.inScope = inScope;
            this.sourceUnit = sourceUnit;
            this.position = position;
        }

        @Override
        public void visitClosureExpression(ClosureExpression expression) {
            rewrite(expression, sourceUnit, position, inScope);
        }

        /** The call when it came from the source, else the nearest node of the source around it. */
        private ASTNode line(ASTNode call) {
            return call.getLineNumber() > 0 ? call : position;
        }

        @Override
        public void visitMethodCallExpression(MethodCallExpression call) {
            super.visitMethodCallExpression(call);
            Expression receiver = call.getObjectExpression();
            boolean shadowedCall = call.isImplicitThis() && call.getMethod() instanceof ConstantExpression &&
                    inScope.contains(call.getMethodAsString());
            boolean shadowedDelegate = receiver instanceof VariableExpression &&
                    DELEGATE.equals(((VariableExpression) receiver).getName()) &&
                    ((VariableExpression) receiver).getAccessedVariable() == null && inScope.contains(DELEGATE);
            if (!shadowedCall && !shadowedDelegate) {
                return;
            }
            if (inScope.contains(DELEGATE_GETTER)) {
                // the call that replaces it would be read as a call on that variable too
                String name = shadowedCall ? call.getMethodAsString() : DELEGATE;
                sourceUnit.getErrorCollector().addError(new LocatedMessage("A where query cannot use a variable named " + name +
                        " together with a variable named " + DELEGATE_GETTER + ": rename one of them",
                        Token.newString(name, line(call).getLineNumber(), line(call).getColumnNumber()), sourceUnit));
                return;
            }
            MethodCallExpression delegate = new MethodCallExpression(VariableExpression.THIS_EXPRESSION, DELEGATE_GETTER, ArgumentListExpression.EMPTY_ARGUMENTS);
            delegate.setImplicitThis(true);
            delegate.setSourcePosition(call);
            call.setObjectExpression(delegate);
            call.setImplicitThis(false);
        }
    }
}
