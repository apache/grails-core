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

import spock.lang.Specification

import org.springframework.context.ApplicationContext
import org.springframework.expression.Expression
import org.springframework.expression.spel.support.StandardEvaluationContext
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.PermissionEvaluator
import org.springframework.security.access.SecurityConfig
import org.springframework.security.access.expression.ExpressionUtils
import org.springframework.security.access.expression.SecurityExpressionHandler
import org.springframework.security.access.expression.SecurityExpressionOperations
import org.springframework.security.access.hierarchicalroles.RoleHierarchy
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.AuthenticationTrustResolver
import org.springframework.security.authentication.AuthenticationTrustResolverImpl
import org.springframework.security.authentication.RememberMeAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.web.FilterInvocation
import org.springframework.security.web.access.expression.DefaultWebSecurityExpressionHandler
import org.springframework.security.web.access.expression.WebSecurityExpressionRoot

import grails.plugin.springsecurity.MutableRoleHierarchy
import grails.plugin.springsecurity.access.vote.ClosureConfigAttribute
import grails.plugin.springsecurity.access.vote.ClosureVoter

import static org.springframework.security.access.AccessDecisionVoter.ACCESS_ABSTAIN
import static org.springframework.security.access.AccessDecisionVoter.ACCESS_DENIED
import static org.springframework.security.access.AccessDecisionVoter.ACCESS_GRANTED

class WebExpressionVoterSpec extends Specification {

    private final handler = new DefaultWebSecurityExpressionHandler()
    private final voter = new WebExpressionVoter(expressionHandler: handler)
    private final invocation = new FilterInvocation(new MockHttpServletRequest('GET', '/profile'), new MockHttpServletResponse(), new MockFilterChain())
    private final authorities = AuthorityUtils.createAuthorityList('ROLE_ADMIN', 'read', 'CUSTOM_EDITOR')
    private final admin = UsernamePasswordAuthenticationToken.authenticated('admin', 'password', authorities)

    void 'the vote for #rule agrees with Spring for each authentication state'() {
        given:
        def expression = handler.expressionParser.parseExpression(rule)
        def attribute = new WebExpressionConfigAttribute(expression)
        def users = [admin, new AnonymousAuthenticationToken('key', 'anonymous', authorities),
                     new RememberMeAuthenticationToken('key', 'user', authorities),
                     UsernamePasswordAuthenticationToken.unauthenticated('pending', 'password')]

        expect:
        users.every { Authentication user ->
            boolean granted = ExpressionUtils.evaluateAsBoolean(expression, handler.createEvaluationContext(user, invocation))
            voter.vote(user, invocation, [new SecurityConfig('ROLE_USER'), attribute]) == (granted ? ACCESS_GRANTED : ACCESS_DENIED)
        }

        where:
        rule << ['permitAll', 'denyAll', 'permitAll()', 'denyAll()', 'isAnonymous()', 'isAuthenticated()', 'isRememberMe()',
                 'isFullyAuthenticated()', 'hasRole("ADMIN")', 'hasRole("ROLE_ADMIN")', 'hasRole("USER")',
                 'hasAuthority("read")', 'hasAuthority("ADMIN")', 'hasAnyRole("USER", "ROLE_ADMIN")',
                 'hasAnyAuthority("write", "read")', 'hasAnyRole("NONE", "USER")', 'hasAnyAuthority("write", "ADMIN")',
                 'hasAnyAuthority("read,write")', 'hasRole(authentication.name)', 'hasAuthority("r" + "ead")',
                 'permitAll && denyAll', 'isAuthenticated() && request.method == "GET"', '!hasRole("USER")']
    }

    void 'a single #rule can be decided without reading the request'() {
        given:
        def unused = Mock(FilterInvocation)
        def attributes = new LinkedHashSet([attribute(rule)])

        when:
        int result = voter.vote(admin, unused, attributes)

        then:
        result == expected
        0 * unused._

        where:
        rule                         || expected
        'permitAll'                  || ACCESS_GRANTED
        'denyAll'                    || ACCESS_DENIED
        'isAuthenticated()'          || ACCESS_GRANTED
        'hasRole("ADMIN")'           || ACCESS_GRANTED
        'hasAnyAuthority("x", "y")'  || ACCESS_DENIED
    }

    void 'cached literal rules respect changes to the prefix and role hierarchy'() {
        given:
        def hierarchy = new MutableRoleHierarchy()
        handler.roleHierarchy = hierarchy
        def editor = attribute('hasAnyRole("EDITOR", "OTHER")')
        def user = attribute('hasRole("USER")')
        def read = attribute('hasRole("read")')

        expect:
        voter.vote(admin, invocation, [editor]) == ACCESS_DENIED
        voter.vote(admin, invocation, [user]) == ACCESS_DENIED

        when:
        handler.defaultRolePrefix = 'CUSTOM_'

        then:
        voter.vote(admin, invocation, [editor]) == ACCESS_GRANTED
        voter.vote(admin, invocation, [attribute('hasRole("CUSTOM_EDITOR")')]) == ACCESS_GRANTED
        voter.vote(admin, invocation, [attribute('hasAuthority("EDITOR")')]) == ACCESS_DENIED

        when:
        handler.defaultRolePrefix = ''
        hierarchy.hierarchy = 'ROLE_ADMIN > ROLE_USER'

        then:
        voter.vote(admin, invocation, [read]) == ACCESS_GRANTED
        voter.vote(admin, invocation, [user]) == ACCESS_DENIED
        voter.vote(admin, invocation, [attribute('hasAuthority("ROLE_USER")')]) == ACCESS_GRANTED

        when:
        handler.defaultRolePrefix = null

        then:
        voter.vote(admin, invocation, [user]) == ACCESS_GRANTED

        when:
        hierarchy.hierarchy = null

        then:
        voter.vote(admin, invocation, [user]) == ACCESS_DENIED
    }

    void '#rule fails for null authorities as it does in Spring, with role hierarchy: #withHierarchy'() {
        given:
        def user = Stub(Authentication) {
            isAuthenticated() >> true
            getAuthorities() >> (withHierarchy ? authorities : null)
        }
        handler.roleHierarchy = withHierarchy ? Stub(RoleHierarchy) { getReachableGrantedAuthorities(_) >> null } : null
        def expression = handler.expressionParser.parseExpression(rule)

        when:
        ExpressionUtils.evaluateAsBoolean(expression, handler.createEvaluationContext(user, invocation))

        then:
        thrown(NullPointerException)

        when:
        voter.vote(user, invocation, [new WebExpressionConfigAttribute(expression)])

        then:
        thrown(NullPointerException)

        where:
        [rule, withHierarchy] << [["hasRole('ADMIN')", "hasAnyRole('ADMIN', 'USER')", "hasAuthority('read')",
                                   "hasAnyAuthority('read', 'write')"], [false, true]].combinations()
    }

    void 'trust checks use the configured resolver for #rule'() {
        given:
        handler.trustResolver = Stub(AuthenticationTrustResolver) {
            isAuthenticated(admin) >> false
            isFullyAuthenticated(admin) >> false
            isAnonymous(admin) >> true
            isRememberMe(admin) >> true
        }

        expect:
        voter.vote(admin, invocation, [attribute(rule)]) == expected

        where:
        rule                     || expected
        'isAuthenticated()'      || ACCESS_DENIED
        'isFullyAuthenticated()' || ACCESS_DENIED
        'isAnonymous()'          || ACCESS_GRANTED
        'isRememberMe()'         || ACCESS_GRANTED
    }

    void 'permission checks and request data are evaluated anew on each vote'() {
        given:
        def evaluator = Mock(PermissionEvaluator)
        handler.permissionEvaluator = evaluator
        def rule = attribute('hasPermission(request.method, "execute") && principal == "admin"')

        when:
        int first = voter.vote(admin, invocation, [rule])
        invocation.request.method = 'POST'
        int second = voter.vote(admin, invocation, [rule])

        then:
        1 * evaluator.hasPermission(admin, 'GET', 'execute') >> true
        1 * evaluator.hasPermission(admin, 'POST', 'execute') >> false
        first == ACCESS_GRANTED
        second == ACCESS_DENIED
    }

    void 'custom handlers and subclasses retain control of built-in expressions'() {
        given:
        def rule = attribute('permitAll')
        def custom = Mock(SecurityExpressionHandler)
        voter.expressionHandler = custom

        when:
        int result = voter.vote(admin, invocation, [rule])

        then:
        1 * custom.createEvaluationContext(admin, invocation) >> new StandardEvaluationContext(new DenyingRoot())
        result == ACCESS_DENIED

        when:
        voter.expressionHandler = new DefaultWebSecurityExpressionHandler() {
            @Override
            protected SecurityExpressionOperations createSecurityExpressionRoot(Authentication authentication, FilterInvocation fi) {
                new WebSecurityExpressionRoot(authentication, fi).tap { defaultRolePrefix = 'CUSTOM_' }
            }
        }

        then:
        voter.vote(admin, invocation, [attribute('hasRole("ADMIN")')]) == ACCESS_DENIED
        voter.vote(admin, invocation, [attribute('hasRole("EDITOR")')]) == ACCESS_GRANTED
    }

    void 'a custom expression cannot opt into a built-in decision by its text'() {
        given:
        def expression = Stub(Expression) {
            getExpressionString() >> 'permitAll'
            getValue(_, Boolean) >> false
        }

        expect:
        voter.vote(admin, invocation, [new WebExpressionConfigAttribute(expression)]) == ACCESS_DENIED
    }

    void 'closure rules stay with the closure voter and see the current authentication'() {
        given:
        def context = Stub(ApplicationContext) {
            getBean('authenticationTrustResolver', _) >> new AuthenticationTrustResolverImpl()
            getBean('roleHierarchy', _) >> new MutableRoleHierarchy()
            getBean('permissionEvaluator', _) >> Stub(PermissionEvaluator)
        }
        def closureVoter = new ClosureVoter(applicationContext: context)
        def rule = new ClosureConfigAttribute({ authentication.name == 'admin' && request.method == 'GET' })
        def other = UsernamePasswordAuthenticationToken.authenticated('other', 'password', authorities)

        expect:
        voter.vote(admin, invocation, [rule]) == ACCESS_ABSTAIN
        closureVoter.vote(admin, invocation, [rule]) == ACCESS_GRANTED
        closureVoter.vote(other, invocation, [rule]) == ACCESS_DENIED
    }

    private WebExpressionConfigAttribute attribute(String text) {
        new WebExpressionConfigAttribute(handler.expressionParser.parseExpression(text))
    }

    private static class DenyingRoot {
        boolean permitAll = false
    }
}
