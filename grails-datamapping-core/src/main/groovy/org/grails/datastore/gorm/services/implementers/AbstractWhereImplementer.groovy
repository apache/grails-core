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

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.Expression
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

    // the transformer keeps this overload package-private, as the patch line adds no public member
    private static final Method TRANSFORM_CLOSURE

    static {
        TRANSFORM_CLOSURE = DetachedCriteriaTransformer.getDeclaredMethod('transformClosureExpression', ClassNode, ClosureExpression, Collection)
        TRANSFORM_CLOSURE.accessible = true
    }

    private static void transformClosure(DetachedCriteriaTransformer transformer, ClassNode domainClassNode, ClosureExpression closureExpression, Collection<String> reservedNames) {
        try {
            TRANSFORM_CLOSURE.invoke(transformer, domainClassNode, closureExpression, reservedNames)
        }
        catch (InvocationTargetException e) {
            throw e.targetException
        }
    }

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
            ClosureExpression closureExpression = AstUtils.makeClosureAwareOfArguments(newMethodNode, originalClosureExpression)
            DetachedCriteriaTransformer transformer = new DetachedCriteriaTransformer(sourceUnit)
            transformClosure(transformer, domainClassNode, closureExpression, newMethodNode.parameters*.name)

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
