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
package grails.plugin.springsecurity.web.access.expression

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.springframework.expression.Expression
import org.springframework.expression.spel.SpelNode
import org.springframework.expression.spel.ast.MethodReference
import org.springframework.expression.spel.ast.PropertyOrFieldReference
import org.springframework.expression.spel.ast.StringLiteral
import org.springframework.expression.spel.standard.SpelExpression
import org.springframework.security.access.ConfigAttribute
import org.springframework.security.core.Authentication
import org.springframework.security.web.access.expression.DefaultWebSecurityExpressionHandler

/**
 * Simple expression configuration attribute for use in web request authorizations.
 * Based on the class of the same name in Spring Security which is package-default.
 *
 * @author Luke Taylor
 * @author Burt Beckwith
 */
@CompileStatic
class WebExpressionConfigAttribute implements ConfigAttribute {

    private static final long serialVersionUID = 1

    final Expression authorizeExpression
    private final String operation
    private final String[] arguments

    /**
     * Constructor.
     * @param authorizeExpression the expression
     */
    WebExpressionConfigAttribute(Expression authorizeExpression) {
        this.authorizeExpression = authorizeExpression
        if (authorizeExpression?.getClass() !== SpelExpression) {
            return
        }

        // Inspect the entire parsed rule once. Never infer a decision from the text of a custom expression.
        SpelNode node = ((SpelExpression) authorizeExpression).getAST()
        if (node instanceof PropertyOrFieldReference && node.name in ['permitAll', 'denyAll']) {
            operation = node.name
        } else if (node instanceof MethodReference) {
            int count = node.childCount
            if (count == 0 && node.name in ['permitAll', 'denyAll', 'isAuthenticated', 'isAnonymous', 'isRememberMe', 'isFullyAuthenticated']) {
                operation = node.name
            } else if ((count == 1 && node.name in ['hasRole', 'hasAuthority']) ||
                    (count > 0 && node.name in ['hasAnyRole', 'hasAnyAuthority'])) {
                String[] names = new String[count]
                for (int i = 0; i < count; i++) {
                    SpelNode argument = node.getChild(i)
                    if (!(argument instanceof StringLiteral)) {
                        return
                    }
                    String name = (String) argument.literalValue.value
                    if (name.isBlank() || name.contains(',')) {
                        return
                    }
                    names[i] = name
                }
                arguments = names
                operation = node.name
            }
        }
    }

    @PackageScope
    Boolean evaluateBuiltIn(DefaultWebSecurityExpressionHandler handler, Authentication authentication) {
        operation == null ? null : handler.evaluateBuiltIn(authentication, operation, arguments)
    }

    String getAttribute() {}

    @Override
    String toString() {
        authorizeExpression.expressionString
    }
}
