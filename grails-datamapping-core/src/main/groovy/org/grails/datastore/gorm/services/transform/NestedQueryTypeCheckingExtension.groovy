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
import org.codehaus.groovy.ast.expr.PropertyExpression
import org.codehaus.groovy.ast.expr.TernaryExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.transform.stc.StaticTypeCheckingVisitor
import org.codehaus.groovy.transform.stc.StaticTypesMarker
import org.codehaus.groovy.transform.stc.TypeCheckingExtension

import grails.gorm.api.GormStaticOperations
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.query.GormQueryOperations
import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria
import org.grails.datastore.mapping.query.api.Criteria
import org.grails.datastore.mapping.query.api.ProjectionList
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
 *
 * The projections in the projections block of a query are added to that query in the same way. In such a
 * block a projection such as {@code count()} also hides a method of the service that takes the same arguments.
 */
@CompileStatic
class NestedQueryTypeCheckingExtension extends TypeCheckingExtension {

    private static final ClassNode CRITERIA = ClassHelper.make(Criteria)
    private static final ClassNode DETACHED_CRITERIA = ClassHelper.make(AbstractDetachedCriteria)
    private static final ClassNode PROJECTION_LIST = ClassHelper.make(ProjectionList)
    private static final ClassNode QUERY_OPERATIONS = ClassHelper.make(GormQueryOperations)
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

        /**
         * One entry for each enclosing closure, the innermost first: {@link #DETACHED_CRITERIA}, {@link #CRITERIA}
         * or {@link #PROJECTION_LIST} when the method it is passed to sets one as the delegate, {@link #QUERY_OPERATIONS}
         * when the delegate is only known at runtime, or null. The delegate is a detached criteria or, for a named
         * query, a proxy in that case. The proxy is no {@link Criteria}, it forwards the calls to one.
         */
        private final LinkedList<ClassNode> delegates = new LinkedList<>()

        /** The calls that were changed by {@link #useReceiverType}: a call chained to one has the same receiver type */
        private final Map<Expression, ClassNode> receiverTypes = new IdentityHashMap<>()

        /** The criterion a call on {@link #QUERY_OPERATIONS} stands for, as such a call has no target method */
        private final Map<Expression, MethodNode> criterionMethods = new IdentityHashMap<>()

        @Override
        void visitMethodCallExpression(MethodCallExpression call) {
            boolean implicit = call.implicitThis
            if (implicit) {
                useOwnDelegate(call)
            }
            call.objectExpression.visit(this)
            ClassNode receiverType = receiverTypes.get(call.objectExpression)
            if (!implicit && receiverType != null) {
                MethodNode resolved = getTargetMethod(call)
                useReceiverType(call, receiverType, resolved == null ? null : findMethod(receiverType, resolved))
            }
            call.method.visit(this)
            ClassNode delegate = findDelegate(call)
            for (Expression argument in ((TupleExpression) call.arguments).expressions) {
                visitArgument(argument, delegate)
            }
        }

        private void visitArgument(Expression argument, ClassNode delegate) {
            if (argument instanceof ClosureExpression) {
                visitClosure((ClosureExpression) argument, delegate)
            }
            else if (argument instanceof CastExpression) {
                visitArgument(((CastExpression) argument).expression, delegate)
            }
            else if (argument instanceof TernaryExpression) {
                TernaryExpression ternary = (TernaryExpression) argument
                ternary.booleanExpression.visit(this)
                visitArgument(ternary.trueExpression, delegate)
                visitArgument(ternary.falseExpression, delegate)
            }
            else {
                argument.visit(this)
            }
        }

        @Override
        void visitClosureExpression(ClosureExpression expression) {
            visitClosure(expression, null)
        }

        private void visitClosure(ClosureExpression closure, ClassNode delegate) {
            delegates.push(delegate)
            ClassNode ownDelegate = findOwnDelegate()
            if (ownDelegate != null && ownDelegate != DETACHED_CRITERIA) {
                closure.putNodeMetaData(StaticTypesMarker.INFERRED_RETURN_TYPE, ClassHelper.OBJECT_TYPE)
            }
            super.visitClosureExpression(closure)
            delegates.pop()
        }

        private ClassNode findDelegate(MethodCallExpression call) {
            MethodNode method = getTargetMethod(call) ?: criterionMethods.get(call)
            if (method == null) {
                // the criteria builders have a projections method that Criteria does not declare
                ClassNode receiverType = call.implicitThis ? findOwnDelegate() : receiverTypes.get(call.objectExpression)
                return call.methodAsString == 'projections' && receiverType in [CRITERIA, QUERY_OPERATIONS] ? PROJECTION_LIST : null
            }
            ClassNode type = method.declaringClass
            if (isType(type, CRITERIA)) {
                boolean detached = isType(type, DETACHED_CRITERIA)
                if (method.name == 'projections') {
                    return PROJECTION_LIST
                }
                if (JUNCTION_METHODS.contains(method.name) && call.implicitThis && delegates.count { ClassNode delegate -> isQuery(delegate) } < 2) {
                    return null // the blocks of the outermost query are left as they are
                }
                return detached ? DETACHED_CRITERIA : CRITERIA
            }
            if (DOMAIN_QUERY_METHODS.contains(method.name) &&
                    (AstUtils.isDomainClass(type) || DOMAIN_TYPES.any { ClassNode domainType -> isType(type, domainType) })) {
                return method.name == 'withCriteria' ? CRITERIA : DETACHED_CRITERIA
            }
            return isType(type, QUERY_OPERATIONS) ? QUERY_OPERATIONS : null
        }

        private ClassNode findOwnDelegate() {
            delegates.find { ClassNode delegate -> delegate != null }
        }

        private MethodNode findProjection(MethodCallExpression call) {
            MethodNode resolved = getTargetMethod(call)
            MethodNode projection = resolved == null ? null : PROJECTION_LIST.getMethod(resolved.name, resolved.parameters)
            if (projection != null) {
                return projection
            }
            List<Expression> arguments = ((TupleExpression) call.arguments).expressions
            // the parameters of all projections are strings
            if (!arguments.every { Expression argument -> getType(argument) in [ClassHelper.STRING_TYPE, ClassHelper.GSTRING_TYPE] }) {
                return null
            }
            PROJECTION_LIST.getMethods(call.methodAsString).find { MethodNode method -> method.parameters.length == arguments.size() }
        }

        private boolean isQuery(ClassNode delegate) {
            delegate != null && delegate != PROJECTION_LIST
        }

        /**
         * The receiver is a path from the closure of the call, such as {@code owner.owner.delegate}
         */
        private void useOwnDelegate(MethodCallExpression call) {
            String receiver = call.getNodeMetaData(StaticTypesMarker.IMPLICIT_RECEIVER)
            boolean onDelegate = receiver != null && receiver.endsWith('delegate')
            MethodNode projection = findOwnDelegate() == PROJECTION_LIST ? findProjection(call) : null
            MethodNode target = getTargetMethod(call)
            if (projection == null && target != null && !isType(target.declaringClass, CRITERIA)) {
                return // a method of the service, or the delegate of a block such as with { .. }
            }
            int own = delegates.findIndexOf { ClassNode delegate -> projection == null ? isQuery(delegate) : delegate != null }
            if (own < 0 || (onDelegate ? receiver.count('owner') < own : projection == null)) {
                return
            }
            if (onDelegate && receiver.count('owner') == own && delegates[own] != QUERY_OPERATIONS &&
                    (delegates[own] == DETACHED_CRITERIA || target == null || !isType(target.declaringClass, DETACHED_CRITERIA))) {
                return // already resolved to the own delegate and a type it has
            }
            call.putNodeMetaData(StaticTypesMarker.IMPLICIT_RECEIVER, 'owner.' * own + 'delegate')
            if (delegates[own] != DETACHED_CRITERIA) {
                useReceiverType(call, delegates[own], projection ?: (target == null ? null : findMethod(CRITERIA, target)))
                if (call.methodTarget == null) {
                    useExplicitReceiver(call, own, delegates[own])
                }
            }
        }

        /**
         * A call that is resolved at runtime ignores the implicit receiver. The closure looks for the method itself then,
         * and finds the enclosing query first when its delegate only forwards the call, as the proxy of a named query does.
         */
        private void useExplicitReceiver(MethodCallExpression call, int own, ClassNode type) {
            Expression receiver = new VariableExpression('this', ClassHelper.CLOSURE_TYPE)
            own.times {
                receiver = closureProperty(receiver, 'owner', ClassHelper.CLOSURE_TYPE)
            }
            receiver = closureProperty(receiver, 'delegate', ClassHelper.OBJECT_TYPE)
            receiverTypes.put(receiver, type)
            call.objectExpression = receiver
            call.implicitThis = false
            call.removeNodeMetaData(StaticTypesMarker.IMPLICIT_RECEIVER)
        }

        private Expression closureProperty(Expression object, String name, ClassNode type) {
            PropertyExpression property = new PropertyExpression(object, name)
            property.implicitThis = object instanceof VariableExpression
            property.putNodeMetaData(StaticTypesMarker.INFERRED_TYPE, type)
            property
        }

        private MethodNode findMethod(ClassNode type, MethodNode method) {
            (type == QUERY_OPERATIONS ? CRITERIA : type).getMethod(method.name, method.parameters)
        }

        /**
         * Calls the method on another type than the one the call was resolved to
         */
        private void useReceiverType(MethodCallExpression call, ClassNode type, MethodNode method) {
            receiverTypes.put(call, type)
            MethodNode target = type == QUERY_OPERATIONS ? null : method
            if (type == QUERY_OPERATIONS) {
                criterionMethods.put(call, method)
            }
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
