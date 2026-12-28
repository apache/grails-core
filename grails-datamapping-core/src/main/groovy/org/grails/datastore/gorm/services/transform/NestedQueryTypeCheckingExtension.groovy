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

package org.grails.datastore.gorm.services.transform

import groovy.transform.CompileStatic
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.expr.CastExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.TernaryExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.transform.stc.StaticTypeCheckingVisitor
import org.codehaus.groovy.transform.stc.StaticTypesMarker
import org.codehaus.groovy.transform.stc.TypeCheckingExtension

import grails.gorm.api.GormStaticOperations
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria
import org.grails.datastore.mapping.query.api.Criteria
import org.grails.datastore.mapping.reflect.AstUtils

/**
 * Applies the criteria of a query built inside another query to the inner query.
 *
 * The static compiler looks a call up in the enclosing closures first and skips the delegate of
 * the inner closure when both delegates have the same type, so it calls the criteria of the
 * inner query on the enclosing one (GROOVY-9283). This runs after the calls are resolved. It changes
 * the delegate such a call is made on and, when that is not a detached criteria, also the method
 * that is called, or it leaves the call to be resolved at runtime. Calls that were resolved to the
 * service, to a parameter or to a local variable are left alone.
 */
@CompileStatic
class NestedQueryTypeCheckingExtension extends TypeCheckingExtension {

    private static final ClassNode CRITERIA = ClassHelper.make(Criteria)
    private static final ClassNode DETACHED_CRITERIA = ClassHelper.make(AbstractDetachedCriteria)
    private static final List<ClassNode> DOMAIN_TYPES = [ClassHelper.make(GormEntity), ClassHelper.make(GormStaticOperations)]
    private static final Set<String> DOMAIN_QUERY_METHODS = ['where', 'whereLazy', 'whereAny', 'find', 'findAll', 'withCriteria'] as Set
    private static final Set<String> JUNCTION_METHODS = ['and', 'or', 'not'] as Set

    NestedQueryTypeCheckingExtension(StaticTypeCheckingVisitor typeCheckingVisitor) {
        super(typeCheckingVisitor)
    }

    @Override
    void afterVisitMethod(MethodNode node) {
        node.code?.visit(new ReceiverVisitor())
    }

    private static boolean isType(ClassNode type, ClassNode expected) {
        type.isDerivedFrom(expected) || type.implementsInterface(expected)
    }

    private class ReceiverVisitor extends CodeVisitorSupport {

        /** One entry for each enclosing closure, the innermost first: the method it is passed to when that sets a query as the delegate, or null */
        private final LinkedList<MethodNode> closures = new LinkedList<>()

        /** The calls that were changed by {@link #useCriteriaType}: a call chained to one has the same receiver type */
        private final Set<Expression> criteriaTypeCalls = Collections.newSetFromMap(new IdentityHashMap<Expression, Boolean>())

        @Override
        void visitMethodCallExpression(MethodCallExpression call) {
            if (call.implicitThis) {
                useOwnQuery(call)
            }
            call.objectExpression.visit(this)
            if (criteriaTypeCalls.contains(call.objectExpression)) {
                useCriteriaType(call)
            }
            call.method.visit(this)
            MethodNode target = setsQueryDelegate(call) ? getTargetMethod(call) : null
            for (Expression argument in ((TupleExpression) call.arguments).expressions) {
                visitArgument(argument, target)
            }
        }

        private void visitArgument(Expression argument, MethodNode query) {
            if (argument instanceof ClosureExpression) {
                visitClosure((ClosureExpression) argument, query)
            }
            else if (argument instanceof CastExpression) {
                visitArgument(((CastExpression) argument).expression, query)
            }
            else if (argument instanceof TernaryExpression) {
                TernaryExpression ternary = (TernaryExpression) argument
                ternary.booleanExpression.visit(this)
                visitArgument(ternary.trueExpression, query)
                visitArgument(ternary.falseExpression, query)
            }
            else {
                argument.visit(this)
            }
        }

        @Override
        void visitClosureExpression(ClosureExpression expression) {
            visitClosure(expression, null)
        }

        private void visitClosure(ClosureExpression closure, MethodNode query) {
            closures.push(query)
            if (ownQueryUsesCriteriaType()) {
                closure.putNodeMetaData(StaticTypesMarker.INFERRED_RETURN_TYPE, ClassHelper.OBJECT_TYPE)
            }
            super.visitClosureExpression(closure)
            closures.pop()
        }

        private boolean setsQueryDelegate(MethodCallExpression call) {
            MethodNode method = getTargetMethod(call)
            if (method == null) {
                return false
            }
            ClassNode type = method.declaringClass
            if (isType(type, CRITERIA)) {
                if (JUNCTION_METHODS.contains(method.name)) {
                    // the blocks of the outermost query are left as they are
                    return !call.implicitThis || closures.count { MethodNode query -> query != null } > 1
                }
                return method.name != 'projections'
            }
            return DOMAIN_QUERY_METHODS.contains(method.name) &&
                    (AstUtils.isDomainClass(type) || DOMAIN_TYPES.any { ClassNode domainType -> isType(type, domainType) })
        }

        /**
         * The receiver is a path from the closure of the call, such as {@code owner.owner.delegate}
         */
        private void useOwnQuery(MethodCallExpression call) {
            String receiver = call.getNodeMetaData(StaticTypesMarker.IMPLICIT_RECEIVER)
            int ownQuery = closures.findIndexOf { MethodNode query -> query != null }
            if (receiver == null || !receiver.endsWith('delegate') || ownQuery < 0 || receiver.count('owner') <= ownQuery) {
                return
            }
            MethodNode target = getTargetMethod(call)
            if (target != null && !isType(target.declaringClass, CRITERIA)) {
                return // the delegate of a block such as with { .. }
            }
            call.putNodeMetaData(StaticTypesMarker.IMPLICIT_RECEIVER, 'owner.' * ownQuery + 'delegate')
            if (ownQueryUsesCriteriaType()) {
                useCriteriaType(call)
            }
        }

        /**
         * Whether the delegate of the query is another {@link Criteria} than the detached criteria the calls were resolved to
         */
        private boolean ownQueryUsesCriteriaType() {
            MethodNode query = closures.find { MethodNode method -> method != null }
            return query != null && !isType(query.declaringClass, DETACHED_CRITERIA) &&
                    (query.name == 'withCriteria' || !DOMAIN_QUERY_METHODS.contains(query.name))
        }

        private void useCriteriaType(MethodCallExpression call) {
            criteriaTypeCalls.add(call)
            MethodNode resolved = getTargetMethod(call)
            MethodNode target = resolved == null ? null : CRITERIA.getMethod(resolved.name, resolved.parameters)
            call.methodTarget = target
            if (target != null) {
                call.putNodeMetaData(StaticTypesMarker.DIRECT_METHOD_CALL_TARGET, target)
                call.putNodeMetaData(StaticTypesMarker.INFERRED_TYPE, target.returnType)
            }
            else {
                call.removeNodeMetaData(StaticTypesMarker.DIRECT_METHOD_CALL_TARGET)
                call.putNodeMetaData(StaticTypesMarker.DYNAMIC_RESOLUTION, ClassHelper.OBJECT_TYPE)
                call.putNodeMetaData(StaticTypesMarker.INFERRED_TYPE, ClassHelper.OBJECT_TYPE)
            }
        }
    }
}
