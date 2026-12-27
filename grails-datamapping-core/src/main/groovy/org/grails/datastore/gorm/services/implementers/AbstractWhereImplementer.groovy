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
import groovy.transform.TypeCheckingMode
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.Statement
import org.codehaus.groovy.control.SourceUnit

import grails.gorm.DetachedCriteria
import grails.gorm.services.Where
import org.grails.datastore.gorm.query.transform.DetachedCriteriaTransformer
import org.grails.datastore.mapping.reflect.AstUtils

import static org.codehaus.groovy.ast.tools.GeneralUtils.args
import static org.codehaus.groovy.ast.tools.GeneralUtils.assignS
import static org.codehaus.groovy.ast.tools.GeneralUtils.callX
import static org.codehaus.groovy.ast.tools.GeneralUtils.classX
import static org.codehaus.groovy.ast.tools.GeneralUtils.ctorX
import static org.codehaus.groovy.ast.tools.GeneralUtils.declS
import static org.codehaus.groovy.ast.tools.GeneralUtils.propX
import static org.codehaus.groovy.ast.tools.GeneralUtils.returnS
import static org.codehaus.groovy.ast.tools.GeneralUtils.varX
import static org.grails.datastore.mapping.reflect.AstUtils.processVariableScopes

/**
 * Abstract implementation for queries annotated with {@link Where}
 *
 * @author Graeme Rocher
 * @since 6.1
 */
@CompileStatic
abstract class AbstractWhereImplementer extends AbstractReadOperationImplementer implements AnnotatedServiceImplementer<Where> {

    public static final int POSITION = FindAllByImplementer.POSITION - 100

    @Override
    int getOrder() {
        return POSITION
    }

    @Override
    boolean isAnnotated(ClassNode domainClass, MethodNode methodNode) {
        AstUtils.findAnnotation(methodNode, Where) != null
    }

    @Override
    boolean doesImplement(ClassNode domainClass, MethodNode methodNode) {
        if (isAnnotated(domainClass, methodNode)) {
            return isCompatibleReturnType(domainClass, methodNode, methodNode.returnType, methodNode.name)
        }
        return false
    }

    @Override
    void doImplement(ClassNode domainClassNode, MethodNode abstractMethodNode, MethodNode newMethodNode, ClassNode targetClassNode) {

        AnnotationNode annotationNode = AstUtils.findAnnotation(abstractMethodNode, Where)
        abstractMethodNode.annotations.remove(annotationNode)
        Expression expr = annotationNode.getMember('value')
        SourceUnit sourceUnit = abstractMethodNode.declaringClass.module.context
        if (expr instanceof ClosureExpression) {
            ClosureExpression originalClosureExpression = (ClosureExpression) expr
            boolean nestedQuery = containsNestedQuery(originalClosureExpression)
            if (nestedQuery) {
                // the static compiler applies the criteria of a nested query to the enclosing one (GROOVY-9283)
                AnnotationNode compileDynamic = new AnnotationNode(AstUtils.COMPILE_STATIC_TYPE)
                compileDynamic.setMember('value', propX(classX(TypeCheckingMode), TypeCheckingMode.SKIP.name()))
                newMethodNode.addAnnotation(compileDynamic)
                // the criteria come first at runtime, the static compiler puts the service first
                new ServiceCallTransformer(sourceUnit, abstractMethodNode.declaringClass).visitClosureExpression(originalClosureExpression)
            }
            ClosureExpression closureExpression = AstUtils.makeClosureAwareOfArguments(newMethodNode, originalClosureExpression)
            DetachedCriteriaTransformer transformer = new DetachedCriteriaTransformer(sourceUnit)
            transformer.transformClosureExpression(domainClassNode, closureExpression)
            if (nestedQuery) {
                // only now, the names left are not properties of the domain class
                new ServicePropertyTransformer(sourceUnit, abstractMethodNode.declaringClass).visitClosureExpression(closureExpression)
            }

            BlockStatement body = (BlockStatement) newMethodNode.getCode()

            Expression argsExpression = findArgsExpression(newMethodNode)
            VariableExpression queryVar = varX('$query')
            // def query = new DetachedCriteria(Foo)
            body.addStatement(
                    declS(queryVar, ctorX(getDetachedCriteriaType(domainClassNode), args(classX(domainClassNode.plainNodeReference))))
            )
            body.addStatement(
                    assignS(queryVar, callX(queryVar, 'build', closureExpression))
            )
            Expression connectionId = findConnectionId(abstractMethodNode)

            if (connectionId != null) {
                body.addStatement(
                        assignS(queryVar, callX(queryVar, 'withConnection', connectionId))
                )
            }
            Expression queryExpression = callX(queryVar, getQueryMethodToExecute(domainClassNode, newMethodNode), argsExpression != null ? argsExpression : AstUtils.ZERO_ARGUMENTS)
            body.addStatement(
                buildReturnStatement(domainClassNode, abstractMethodNode, newMethodNode, queryExpression)
            )
            processVariableScopes(sourceUnit, targetClassNode, newMethodNode)
        }
        else {
            AstUtils.error(sourceUnit, annotationNode, '@Where value must be a closure')
        }
    }

    /**
     * Whether the closure contains another closure that is not just a block of the same query, such as {@code or { .. }}
     */
    private static boolean containsNestedQuery(ClosureExpression closureExpression) {
        boolean found = false
        closureExpression.code.visit(new CodeVisitorSupport() {
            @Override
            void visitMethodCallExpression(MethodCallExpression call) {
                if (call.implicitThis && call.arguments instanceof TupleExpression) {
                    for (Expression argument in ((TupleExpression) call.arguments).expressions) {
                        if (argument instanceof ClosureExpression) {
                            ((ClosureExpression) argument).code.visit(this)
                        }
                        else {
                            argument.visit(this)
                        }
                    }
                }
                else {
                    super.visitMethodCallExpression(call)
                }
            }

            @Override
            void visitClosureExpression(ClosureExpression expression) {
                found = true
            }
        })
        return found
    }

    // domainClassNode is unused here, but kept so subclasses can override this as a
    // polymorphic extension point and pick a DetachedCriteria type based on the domain class
    @SuppressWarnings(['unused', 'MethodMayBeStatic'])
    protected ClassNode getDetachedCriteriaType(ClassNode domainClassNode) {
        ClassHelper.make(DetachedCriteria)
    }

    protected Statement buildReturnStatement(ClassNode domainClass, MethodNode abstractMethodNode, MethodNode methodNode, Expression queryExpression) {
        returnS(queryExpression)
    }

    protected String getQueryMethodToExecute(ClassNode domainClass, MethodNode newMethodNode) {
        'find'
    }

    @Override
    Iterable<String> getHandledPrefixes() {
        return Collections.emptyList()
    }
}
