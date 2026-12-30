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
package org.springframework.security.web.access.expression

import groovy.transform.CompileStatic

import org.springframework.expression.spel.standard.SpelExpressionParser
import org.springframework.expression.spel.support.ReflectivePropertyAccessor
import org.springframework.expression.spel.support.StandardEvaluationContext
import org.springframework.security.access.expression.AbstractSecurityExpressionHandler
import org.springframework.security.access.expression.SecurityExpressionOperations
import org.springframework.security.authentication.AuthenticationTrustResolver
import org.springframework.security.authentication.AuthenticationTrustResolverImpl
import org.springframework.security.core.Authentication
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.web.FilterInvocation

@CompileStatic
class DefaultWebSecurityExpressionHandler extends AbstractSecurityExpressionHandler<FilterInvocation> {

    private final ReflectivePropertyAccessor propertyAccessor = new ReflectivePropertyAccessor()
    private final AuthenticationTrustResolver defaultTrustResolver = new AuthenticationTrustResolverImpl()

    AuthenticationTrustResolver trustResolver
    String defaultRolePrefix = 'ROLE_'

    @Override
    protected StandardEvaluationContext createEvaluationContextInternal(Authentication authentication, FilterInvocation invocation) {
        StandardEvaluationContext context = super.createEvaluationContextInternal(authentication, invocation)
        // SpEL caches method executors on the parsed expression. Keep mutable method filters context-local
        // and share the property accessor's concurrent reflection caches across evaluations.
        context.propertyAccessors = [propertyAccessor]
        context
    }

    /**
     * Evaluate a single built-in operation with literal arguments. A null result requires normal SpEL evaluation.
     */
    Boolean evaluateBuiltIn(Authentication authentication, String operation, String[] arguments) {
        if (expressionParser.getClass() !== SpelExpressionParser || permissionEvaluator == null) {
            return null
        }
        AuthenticationTrustResolver resolver = trustResolver == null ? defaultTrustResolver : trustResolver
        switch (operation) {
            case 'permitAll':
                return true
            case 'denyAll':
                return false
            case 'isAuthenticated':
                return resolver.isAuthenticated(authentication)
            case 'isAnonymous':
                return resolver.isAnonymous(authentication)
            case 'isRememberMe':
                return resolver.isRememberMe(authentication)
            case 'isFullyAuthenticated':
                return resolver.isFullyAuthenticated(authentication)
            case 'hasRole':
            case 'hasAnyRole':
                return hasAuthority(authentication, arguments, defaultRolePrefix == null ? 'ROLE_' : defaultRolePrefix)
            case 'hasAuthority':
            case 'hasAnyAuthority':
                return hasAuthority(authentication, arguments, '')
            default:
                return null
        }
    }

    private Boolean hasAuthority(Authentication authentication, String[] names, String prefix) {
        // Spring strips one prefix and rejects a second one. Leave validation errors to the expression root.
        if (!prefix.isEmpty()) {
            for (String name : names) {
                if (name.startsWith(prefix) && name.startsWith(prefix, prefix.length())) {
                    return null
                }
            }
        }
        Collection<? extends GrantedAuthority> authorities = authentication.authorities
        if (roleHierarchy != null) {
            authorities = roleHierarchy.getReachableGrantedAuthorities(authorities)
        }
        // Groovy skips a loop over null. Leave the failure to the expression root instead of denying access.
        if (authorities == null) {
            return null
        }
        for (GrantedAuthority granted : authorities) {
            String authority = granted.authority
            if (authority == null || !authority.startsWith(prefix)) {
                continue
            }
            for (String name : names) {
                if (name.startsWith(prefix) ? name.equals(authority) :
                        authority.length() == prefix.length() + name.length() && authority.endsWith(name)) {
                    return true
                }
            }
        }
        false
    }

    @Override
    protected SecurityExpressionOperations createSecurityExpressionRoot(Authentication authentication, FilterInvocation invocation) {
        def root = new WebSecurityExpressionRoot(authentication, invocation)
        root.permissionEvaluator = permissionEvaluator
        root.roleHierarchy = roleHierarchy
        if (trustResolver != null) {
            root.trustResolver = trustResolver
        }
        if (defaultRolePrefix != null) {
            root.defaultRolePrefix = defaultRolePrefix
        }
        root
    }
}
