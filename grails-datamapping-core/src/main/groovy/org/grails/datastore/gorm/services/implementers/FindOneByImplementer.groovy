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
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.stmt.BlockStatement

import grails.gorm.services.Join
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.gorm.finders.MatchSpec
import org.grails.datastore.gorm.finders.MethodExpression
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.reflect.AstUtils

import static org.codehaus.groovy.ast.tools.GeneralUtils.callX
import static org.codehaus.groovy.ast.tools.GeneralUtils.returnS
import static org.grails.datastore.mapping.reflect.AstUtils.findAnnotation

/**
 * Handles implementation for a finder that returns a single result
 *
 * @author Graeme Rocher
 * @since 6.1
 */
@CompileStatic
class FindOneByImplementer extends FindAllByImplementer implements SingleResultServiceImplementer<GormEntity> {

    static final List<String> HANDLED_PREFIXES = ['findBy', 'getBy', 'findOneBy']

    @Override
    void doImplement(ClassNode domainClassNode, ClassNode targetClassNode, MethodNode abstractMethodNode, MethodNode newMethodNode, boolean isArray) {
        BlockStatement body = (BlockStatement) newMethodNode.getCode()
        Parameter[] parameters = newMethodNode.parameters
        MatchSpec matchSpec = null
        for (String prefix in getHandledPrefixes()) {
            if (abstractMethodNode.name.startsWith(prefix)) {
                matchSpec = buildMatchSpec(prefix, abstractMethodNode.name, parameters.length)
                break
            }
        }
        if (parameters.length == 1 && parameters[0].name == GormProperties.IDENTITY &&
                findAnnotation(abstractMethodNode, Join) == null &&
                matchSpec != null && matchSpec.methodCallExpressions.size() == 1 &&
                matchSpec.methodCallExpressions[0].class == MethodExpression.Equal &&
                matchSpec.methodCallExpressions[0].propertyName == GormProperties.IDENTITY) {
            // add a method that invokes get(id)
            ArgumentListExpression argList = buildArgs(parameters, abstractMethodNode, body)
            Expression queryMethodCall = callX(findStaticApiForConnectionId(domainClassNode, newMethodNode), 'get', argList)
            body.addStatement(
                returnS(
                    queryMethodCall
                )
            )
        }
        else {
            super.doImplement(domainClassNode, targetClassNode, abstractMethodNode, newMethodNode, isArray)
        }
    }

    @Override
    protected boolean isCompatibleReturnType(ClassNode domainClass, MethodNode methodNode, ClassNode returnType, String prefix) {
        return AstUtils.isDomainClass(returnType)
    }

    @Override
    Iterable<String> getHandledPrefixes() {
        return HANDLED_PREFIXES
    }

    @Override
    protected ClassNode resolveDomainClassForReturnType(ClassNode currentDomainClass, boolean isArray, ClassNode returnType) {
        return returnType
    }

    @Override
    protected String getDynamicFinderPrefix() {
        return 'findBy'
    }
}
