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

import spock.lang.Specification

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.web.FilterInvocation

class DefaultWebSecurityExpressionHandlerSpec extends Specification {

    void 'evaluation reuses reflection metadata but isolates authentication, variables and method filters'() {
        given:
        def handler = new DefaultWebSecurityExpressionHandler()
        def expression = handler.expressionParser.parseExpression('authentication.name + #suffix')
        def first = handler.createEvaluationContext(UsernamePasswordAuthenticationToken.unauthenticated('one', ''), new FilterInvocation('/one', 'GET'))
        def second = handler.createEvaluationContext(UsernamePasswordAuthenticationToken.unauthenticated('two', ''), new FilterInvocation('/two', 'GET'))

        when:
        first.setVariable('suffix', '!')
        first.registerMethodFilter(String, { methods -> [] })

        then:
        first.propertyAccessors.first().is(second.propertyAccessors.first())
        !first.propertyAccessors.is(second.propertyAccessors)
        expression.getValue(first) == 'one!'
        second.lookupVariable('suffix') == null
        handler.expressionParser.parseExpression('authentication.name.toUpperCase()').getValue(second) == 'TWO'

        when:
        second.setVariable('suffix', '?')

        then:
        expression.getValue(second) == 'two?'
        expression.getValue(first) == 'one!'
    }
}
