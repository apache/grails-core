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
import groovy.transform.Memoized
import jakarta.persistence.criteria.JoinType
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MapExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.ast.stmt.Statement

import grails.gorm.services.Join
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.finders.DynamicFinder
import org.grails.datastore.gorm.finders.MatchSpec
import org.grails.datastore.gorm.finders.MethodExpression
import org.grails.datastore.gorm.services.transform.ServiceTransformation
import org.grails.datastore.mapping.config.Entity
import org.grails.datastore.mapping.config.Property
import org.grails.datastore.mapping.config.groovy.DefaultMappingConfigurationBuilder
import org.grails.datastore.mapping.core.Ordered
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.reflect.ClassPropertyFetcher

import static org.codehaus.groovy.ast.tools.GeneralUtils.args
import static org.codehaus.groovy.ast.tools.GeneralUtils.callX
import static org.codehaus.groovy.ast.tools.GeneralUtils.castX
import static org.codehaus.groovy.ast.tools.GeneralUtils.constX
import static org.codehaus.groovy.ast.tools.GeneralUtils.isInstanceOfX
import static org.codehaus.groovy.ast.tools.GeneralUtils.returnS
import static org.codehaus.groovy.ast.tools.GeneralUtils.ternaryX
import static org.codehaus.groovy.ast.tools.GeneralUtils.varX
import static org.grails.datastore.mapping.reflect.AstUtils.error
import static org.grails.datastore.mapping.reflect.AstUtils.findAnnotation
import static org.grails.datastore.mapping.reflect.AstUtils.hasProperty
import static org.grails.datastore.mapping.reflect.AstUtils.isSubclassOfOrImplementsInterface
import static org.grails.datastore.mapping.reflect.AstUtils.mapX

/**
 * Automatically implement services that find objects based an arguments
 *
 * @since 6.1
 * @author Graeme Rocher
 */
@CompileStatic
class FindAllByImplementer extends AbstractArrayOrIterableResultImplementer implements Ordered, IterableServiceImplementer<GormEntity> {

    static final List<String> HANDLED_PREFIXES = ['listBy', 'findBy', 'findAllBy']
    public static final int POSITION = -100

    // position before FindAllImplementer
    @Override
    int getOrder() {
        return POSITION
    }

    @Override
    boolean doesImplement(ClassNode domainClass, MethodNode methodNode) {
        if (super.doesImplement(domainClass, methodNode)) {
            String methodName = methodNode.name
            int parameterCount = methodNode.parameters.length
            for (String prefix in getHandledPrefixes()) {
                if (methodName.startsWith(prefix) && buildMatchSpec(prefix, methodName, parameterCount) != null) {
                    return true
                }
            }
        }
        return false
    }

    @Memoized(maxCacheSize = 100)
    protected MatchSpec buildMatchSpec(String prefix, String methodName, int parameterCount) {
        MatchSpec matchSpec = DynamicFinder.buildMatchSpec(prefix, methodName, parameterCount)
        if (matchSpec == null) {
            MatchSpec incomplete = DynamicFinder.buildMatchSpec(prefix, methodName, Integer.MAX_VALUE)
            if (incomplete != null && incomplete.methodCallExpressions.size() > 1 &&
                    incomplete.methodCallExpressions.any {
                        it.class != it.expressionType && MethodExpression.Between.isAssignableFrom(it.expressionType)
                    }) {
                // Keep incomplete negated compound finders out of the equality-query fallback.
                return incomplete
            }
        }
        matchSpec
    }

    @Override
    Iterable<String> getHandledPrefixes() {
        return HANDLED_PREFIXES
    }

    @Override
    void doImplement(ClassNode domainClassNode, ClassNode targetClassNode, MethodNode abstractMethodNode, MethodNode newMethodNode, boolean isArray) {
        BlockStatement body = (BlockStatement) newMethodNode.getCode()
        ClassNode returnType = newMethodNode.returnType
        String methodName = newMethodNode.name
        Parameter[] parameters = newMethodNode.parameters
        int parameterCount = parameters.length
        MatchSpec matchSpec = null
        for (String prefix in getHandledPrefixes()) {
            matchSpec = buildMatchSpec(prefix, methodName, parameterCount)
            if (methodName.startsWith(prefix) &&  matchSpec != null) {
                break
            }
        }

        if (matchSpec == null) {
            error(abstractMethodNode.declaringClass.module.context, abstractMethodNode, ServiceTransformation.NO_IMPLEMENTATIONS_MESSAGE)
        }
        else {
            if (matchSpec.methodCallExpressions.size() == 1 &&
                    MethodExpression.InRange.isAssignableFrom(matchSpec.methodCallExpressions[0].expressionType) &&
                    (parameterCount > 1 || findAnnotation(abstractMethodNode, Join) != null)) {
                error(abstractMethodNode.declaringClass.module.context, abstractMethodNode, "Cannot implement dynamic finder [$methodName] for domain class [$domainClassNode.name]. A single InRange expression does not support a query-options Map, @Join or extra arguments. Use Between with two bounds for query options or @Join.")
                return
            }
            // validate the properties
            int parameterIndex = 0
            for (MethodExpression methodExpression in matchSpec.methodCallExpressions) {
                String propertyName = methodExpression.propertyName
                if (parameterIndex + methodExpression.argumentsRequired > parameterCount) {
                    error(abstractMethodNode.declaringClass.module.context, abstractMethodNode, "Cannot implement dynamic finder [$methodName] for domain class [$domainClassNode.name]. Not enough arguments for property [$propertyName].")
                    return
                }
                if (propertyName != GormProperties.IDENTITY && !hasProperty(domainClassNode, propertyName)) {
                    error(abstractMethodNode.declaringClass.module.context, abstractMethodNode, "Cannot implement finder for non-existent property [$propertyName] of class [$domainClassNode.name]")
                }
                else {
                    for (int argumentIndex = 0; argumentIndex < methodExpression.argumentsRequired; argumentIndex++) {
                        Parameter parameter = parameters[parameterIndex + argumentIndex]
                        if (!isValidFinderParameter(domainClassNode, parameter, methodExpression)) {
                            ClassNode propertyType = resolveFinderPropertyType(domainClassNode, propertyName)
                            error(abstractMethodNode.declaringClass.module.context, abstractMethodNode, "Cannot implement dynamic finder [$methodName] for domain class [$domainClassNode.name]. The property [$propertyName] has type [$propertyType.name] which is not compatible with the argument type [$parameter.type.name].")
                        }
                    }
                }
                parameterIndex += methodExpression.argumentsRequired
            }

            int remainingParameters = parameterCount - parameterIndex
            boolean builtInExpressions = matchSpec.methodCallExpressions.every {
                it.expressionType.enclosingClass == MethodExpression
            }
            boolean queryOptions = hasQueryOptionsParameter(parameters, parameterIndex)
            // Only single registered expressions receive optional predicate arguments at runtime.
            if ((builtInExpressions || matchSpec.methodCallExpressions.size() > 1) && (remainingParameters > 1 ||
                    (remainingParameters == 1 && !queryOptions))) {
                error(abstractMethodNode.declaringClass.module.context, abstractMethodNode, "Cannot implement dynamic finder [$methodName] for domain class [$domainClassNode.name]. Only one optional query-options Map is allowed after the predicate arguments.")
                return
            }

            // add a method that invokes list()
            String methodPrefix = getDynamicFinderPrefix()
            String finderCallName = "${methodPrefix}${matchSpec.queryExpression}"
            ArgumentListExpression argList = buildArgs(parameters, abstractMethodNode, body)
            Expression findCall = callX(findStaticApiForConnectionId(domainClassNode, newMethodNode), finderCallName, argList)
            if (isArray || ClassHelper.isNumberType(returnType)) {
                // handle array cast
                findCall = castX(returnType.plainNodeReference, findCall)
            }
            body.addStatement(
                    buildReturnStatement(domainClassNode, abstractMethodNode, newMethodNode, findCall)
            )
        }

    }

    private boolean isValidFinderParameter(ClassNode domainClassNode, Parameter parameter, MethodExpression methodExpression) {
        Class<? extends MethodExpression> expressionType = methodExpression.expressionType
        if (MethodExpression.InList.isAssignableFrom(expressionType) || MethodExpression.NotInList.isAssignableFrom(expressionType)) {
            return isSubclassOfOrImplementsInterface(parameter.type, Collection.name)
        }
        if (MethodExpression.InRange.isAssignableFrom(expressionType)) {
            return isSubclassOfOrImplementsInterface(parameter.type, Range.name)
        }
        ClassNode propertyType = resolveFinderPropertyType(domainClassNode, methodExpression.propertyName)
        if (propertyType != null && ClassHelper.getWrapper(propertyType) == ClassHelper.getWrapper(parameter.type)) {
            return true
        }
        if (methodExpression.propertyName == GormProperties.IDENTITY && MethodExpression.Between.isAssignableFrom(expressionType)) {
            return propertyType != null && isSubclassOfOrImplementsInterface(parameter.type, propertyType.name)
        }
        return isValidParameter(domainClassNode, parameter, methodExpression.propertyName)
    }

    private ClassNode resolveFinderPropertyType(ClassNode domainClassNode, String propertyName) {
        if (propertyName == GormProperties.IDENTITY && !hasDeclaredIdentityProperty(domainClassNode)) {
            String mappedIdentityName = resolveMappedIdentityName(domainClassNode)
            if (mappedIdentityName != null && mappedIdentityName != GormProperties.IDENTITY) {
                return org.grails.datastore.gorm.transform.AstPropertyResolveUtils.getPropertyType(domainClassNode, mappedIdentityName)
            }
        }
        return org.grails.datastore.gorm.transform.AstPropertyResolveUtils.getPropertyType(domainClassNode, propertyName)
    }

    private boolean hasDeclaredIdentityProperty(ClassNode domainClassNode) {
        def identityProperty = domainClassNode.getProperty(GormProperties.IDENTITY)
        return identityProperty != null && (identityProperty.lineNumber > 0 || identityProperty.field?.lineNumber > 0)
    }

    private String resolveMappedIdentityName(ClassNode domainClassNode) {
        String resolvedIdentityName = resolveMappedIdentityNameFromClass(domainClassNode)
        if (resolvedIdentityName != null) {
            return resolvedIdentityName
        }
        ClassNode currentNode = domainClassNode
        while (currentNode != null && currentNode != ClassHelper.OBJECT_TYPE) {
            String identityName = resolveMappedIdentityName(currentNode.getDeclaredField(GormProperties.MAPPING)?.initialExpression)
            if (identityName != null) {
                return identityName
            }
            currentNode = currentNode.superClass
        }
        return null
    }

    private String resolveMappedIdentityNameFromClass(ClassNode domainClassNode) {
        if (!domainClassNode.resolved) {
            return null
        }
        Entity<Property> entity = new Entity<Property>()
        DefaultMappingConfigurationBuilder builder = new DefaultMappingConfigurationBuilder(entity, Property)
        List<Object> mappings = ClassPropertyFetcher.getStaticPropertyValuesFromInheritanceHierarchy(
                domainClassNode.typeClass, GormProperties.MAPPING, Object)
        for (Object mapping in mappings) {
            if (mapping instanceof Closure) {
                builder.evaluate((Closure) mapping)
            }
        }
        return builder.properties[GormProperties.IDENTITY]?.name
    }

    private String resolveMappedIdentityName(Expression mappingExpression) {
        if (!(mappingExpression instanceof ClosureExpression)) {
            return null
        }
        Statement mappingCode = ((ClosureExpression) mappingExpression).code
        if (!(mappingCode instanceof BlockStatement)) {
            return null
        }
        for (Statement statement in ((BlockStatement) mappingCode).statements) {
            if (!(statement instanceof ExpressionStatement)) {
                continue
            }
            Expression expression = ((ExpressionStatement) statement).expression
            if (!(expression instanceof MethodCallExpression)) {
                continue
            }
            MethodCallExpression methodCall = (MethodCallExpression) expression
            if (methodCall.methodAsString != GormProperties.IDENTITY) {
                continue
            }
            Expression arguments = methodCall.arguments
            if (arguments instanceof TupleExpression) {
                for (Expression argument in ((TupleExpression) arguments).expressions) {
                    if (argument instanceof MapExpression) {
                        def nameEntry = ((MapExpression) argument).mapEntryExpressions.find {
                            it.keyExpression.text == 'name'
                        }
                        return nameEntry?.valueExpression?.text
                    }
                }
            }
        }
        return null
    }

    private boolean hasQueryOptionsParameter(Parameter[] parameters, int predicateArgumentCount) {
        if (parameters.length != predicateArgumentCount + 1) {
            return false
        }
        ClassNode optionsType = parameters[predicateArgumentCount].type
        return isSubclassOfOrImplementsInterface(optionsType, Map.name) ||
                (predicateArgumentCount > 0 && optionsType == ClassHelper.OBJECT_TYPE)
    }

    protected ArgumentListExpression buildArgs(Parameter[] parameters, MethodNode abstractMethodNode, BlockStatement body) {
        ArgumentListExpression argList = args(parameters)
        AnnotationNode joinAnn = findAnnotation(abstractMethodNode, Join)
        if (joinAnn != null) {
            Expression joinType = joinAnn.getMember('type')
            if (joinType instanceof ListExpression) {
                List<Expression> joinTypes = ((ListExpression) joinType).expressions
                if (joinTypes.size() > 1) {
                    error(abstractMethodNode.declaringClass.module.context, abstractMethodNode,
                            'Only one join type is allowed for a dynamic finder @Join annotation.')
                    return argList
                }
                joinType = joinTypes ? joinTypes[0] : null
            }
            boolean explicitJoinType = joinType != null
            joinType = joinType ?: constX('join')
            def joinMap = mapX((joinAnn.getMember('value').text): joinType)
            MatchSpec matchSpec = null
            for (String prefix in getHandledPrefixes()) {
                matchSpec = buildMatchSpec(prefix, abstractMethodNode.name, parameters.length)
                if (matchSpec != null) {
                    break
                }
            }
            if (matchSpec != null && hasQueryOptionsParameter(parameters, matchSpec.requiredArguments)) {
                Expression optionsValue = varX(parameters[-1])
                Expression options = ternaryX(isInstanceOfX(optionsValue, ClassHelper.MAP_TYPE),
                        castX(ClassHelper.MAP_TYPE, optionsValue), mapX([:]))
                Expression fetchValue = callX(options, 'get', args(constX('fetch')))
                Expression fetch = ternaryX(isInstanceOfX(fetchValue, ClassHelper.MAP_TYPE),
                        castX(ClassHelper.MAP_TYPE, fetchValue), mapX([:]))
                if (!explicitJoinType) {
                    Expression callerJoinType = callX(fetch, 'get', args(joinAnn.getMember('value')))
                    joinMap = mapX((joinAnn.getMember('value').text): ternaryX(
                            isInstanceOfX(callerJoinType, ClassHelper.make(JoinType)), callerJoinType, joinType))
                }
                argList.expressions.set(parameters.length - 1,
                        callX(options, 'plus', args(mapX(fetch: callX(fetch, 'plus', args(joinMap))))))
            }
            else {
                argList.addExpression(mapX(fetch: joinMap))
            }
        }
        argList
    }

    protected Statement buildReturnStatement(ClassNode domainClass, MethodNode abstractMethodNode, MethodNode newMethodNode, Expression queryExpression) {
        returnS(
            queryExpression
        )
    }

    protected String getDynamicFinderPrefix() {
        return 'findAllBy'
    }
}
