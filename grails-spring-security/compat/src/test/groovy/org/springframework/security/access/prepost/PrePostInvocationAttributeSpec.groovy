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
package org.springframework.security.access.prepost

import org.aopalliance.intercept.MethodInvocation

import org.springframework.security.access.AccessDecisionVoter
import org.springframework.security.access.SecurityConfig
import org.springframework.security.access.expression.method.ExpressionBasedPostInvocationAdvice
import org.springframework.security.access.expression.method.ExpressionBasedPreInvocationAdvice
import org.springframework.security.authentication.TestingAuthenticationToken

import spock.lang.Specification

class PrePostInvocationAttributeSpec extends Specification {

    private final authentication = new TestingAuthenticationToken('user', 'secret', 'ROLE_USER')
    private final other = new SecurityConfig('ROLE_USER')
    private final MethodInvocation invocation = Stub {
        getMethod() >> Object.getMethod('toString')
        getArguments() >> new Object[0]
    }

    void 'the voter votes on the first attribute with an expression to evaluate before the invocation'() {
        given:
        def voter = new PreInvocationAuthorizationAdviceVoter(new ExpressionBasedPreInvocationAdvice())

        expect:
        voter.vote(authentication, invocation, attributes.collect { it ?: other }) == vote

        where:
        attributes                                      || vote
        []                                              || AccessDecisionVoter.ACCESS_ABSTAIN
        [null]                                          || AccessDecisionVoter.ACCESS_ABSTAIN
        [post('true')]                                  || AccessDecisionVoter.ACCESS_ABSTAIN
        [null, post('true'), pre("hasRole('ROLE_USER')")] || AccessDecisionVoter.ACCESS_GRANTED
        [pre("hasRole('NONE')"), pre('true')]           || AccessDecisionVoter.ACCESS_DENIED
    }

    void 'the provider applies the first attribute with an expression to evaluate after the invocation'() {
        given:
        def provider = new PostInvocationAdviceProvider(new ExpressionBasedPostInvocationAdvice(null))

        expect:
        provider.decide(authentication, object ?: invocation, attributes.collect { it ?: other }, ['a', 'b']) == returned

        where:
        object   | attributes                                         || returned
        null     | []                                                 || ['a', 'b']
        null     | [null, pre('false')]                               || ['a', 'b']
        null     | [null, post("filterObject == 'a'"), post('false')] || ['a']
        'object' | [post('false')]                                    || ['a', 'b']
    }

    private static ExpressionBasedAnnotationConfigAttribute pre(String expression) {
        new ExpressionBasedAnnotationConfigAttribute(expression, null, null, null)
    }

    private static ExpressionBasedAnnotationConfigAttribute post(String expression) {
        new ExpressionBasedAnnotationConfigAttribute(null, null, null, expression)
    }
}
