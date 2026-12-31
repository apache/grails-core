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
package org.springframework.security.access.expression.method

import java.lang.reflect.Method

import org.aopalliance.intercept.MethodInvocation

import org.springframework.core.NestedExceptionUtils
import org.springframework.expression.spel.SpelCompilerMode
import org.springframework.expression.spel.SpelEvaluationException
import org.springframework.expression.spel.SpelParserConfiguration
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PostAuthorize
import org.springframework.security.access.prepost.PostFilter
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.access.prepost.PrePostAnnotationSecurityMetadataSource
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.parameters.P

import spock.lang.Specification

class MethodSecurityAdviceSpec extends Specification {

    private final authentication = new TestingAuthenticationToken('user', 'secret', 'ROLE_USER')
    private final evaluator = new RecordingPermissionEvaluator(granted: ['read', 'CONVERTED'])
    private final handler = new DefaultMethodSecurityExpressionHandler(permissionEvaluator: evaluator)
    private final metadata = new PrePostAnnotationSecurityMetadataSource(new ExpressionBasedAnnotationAttributeFactory(handler))
    private final preAdvice = new ExpressionBasedPreInvocationAdvice(expressionHandler: handler)
    private final postAdvice = new ExpressionBasedPostInvocationAdvice(handler)

    void 'cached pre-authorization expressions accept unrelated argument types with immediate compilation enabled'() {
        given:
        def method = ReportService.getMethod('find', Object)
        def attribute = metadata.getAttributes(method, ReportService).first()

        expect:
        new SpelParserConfiguration().compilerMode == SpelCompilerMode.IMMEDIATE
        [new Report(), new Report(), new Report(), new Folder()].every {
            preAdvice.before(authentication, invocation(method, it), attribute)
        }
        !preAdvice.before(authentication, invocation(method, new Folder(name: 'other')), attribute)
    }

    void 'a post-filter accepts unrelated element types with immediate compilation enabled'() {
        given:
        def method = ReportService.getMethod('find', Object)
        def attribute = metadata.getAttributes(method, ReportService).first()
        def items = [new Report(), new Report(), new Report(), new Folder()]

        expect:
        new SpelParserConfiguration().compilerMode == SpelCompilerMode.IMMEDIATE
        postAdvice.after(authentication, invocation(method, items.first()), attribute, items) == items
    }

    void 'pre-authorization and post-filtering convert the target before calling the evaluator'() {
        given:
        def method = ReportService.getMethod('read', Object)
        def attribute = metadata.getAttributes(method, ReportService).first()
        def value = new ToObj()
        def call = invocation(method, value)

        expect:
        preAdvice.before(authentication, call, attribute)
        evaluator.takeCalls() == [['CONVERTED', 'read']]
        postAdvice.after(authentication, call, attribute, [value]) == [value]
        evaluator.takeCalls() == [['CONVERTED', 'read']]
    }

    void 'permission checks convert the permission and the returned object'() {
        given:
        def value = new ToObj()
        def check = ReportService.getMethod('check', Object)
        def checkAttribute = metadata.getAttributes(check, ReportService).first()
        def call = invocation(check, value)

        expect:
        preAdvice.before(authentication, call, checkAttribute)
        evaluator.takeCalls() == [[1, 'Report', 'CONVERTED']]
        postAdvice.after(authentication, call, checkAttribute, value).is(value)
        evaluator.takeCalls() == [['CONVERTED', 'read']]
    }

    void 'a failed target conversion prevents the permission check'() {
        given:
        def method = ReportService.getMethod('read', Object)
        def attribute = metadata.getAttributes(method, ReportService).first()
        def failure = new IllegalStateException('cannot convert target')

        when:
        preAdvice.before(authentication, invocation(method, new ToObj(failure: failure)), attribute)

        then:
        def error = thrown(SpelEvaluationException)
        NestedExceptionUtils.getMostSpecificCause(error).is(failure)
        evaluator.takeCalls() == []
    }

    void 'a post-filter selects the constructor for each element'() {
        given:
        def method = ReportService.getMethod('amounts', Object)
        def attribute = metadata.getAttributes(method, ReportService).first()

        expect:
        postAdvice.after(authentication, invocation(method, null), attribute, items) == kept

        where:
        items                           || kept
        [1.0d, '1.00']                  || ['1.00']
        ['1.00', 1.0d]                  || ['1.00']
        [1.0d, '1.00', 1, '2.50', 2.5d] || ['1.00', '2.50']
    }

    void 'consecutive post-filters select the constructor for their own elements'() {
        given:
        def method = ReportService.getMethod('amounts', Object)
        def attribute = metadata.getAttributes(method, ReportService).first()
        def call = invocation(method, null)

        expect:
        postAdvice.after(authentication, call, attribute, [1.0d]) == []
        postAdvice.after(authentication, call, attribute, ['1.00']) == ['1.00']
        postAdvice.after(authentication, call, attribute, [1.0d]) == []
    }

    void 'consecutive authorizations select the constructor for their own value'() {
        given:
        def method = ReportService.getMethod('amount', Object)
        def attribute = metadata.getAttributes(method, ReportService).first()

        expect:
        !preAdvice.before(authentication, invocation(method, 1.0d), attribute)
        preAdvice.before(authentication, invocation(method, '1.00'), attribute)

        when:
        postAdvice.after(authentication, invocation(method, null), attribute, 1.0d)

        then:
        thrown(AccessDeniedException)

        when:
        def returned = postAdvice.after(authentication, invocation(method, null), attribute, '1.00')

        then:
        returned == '1.00'
    }

    private MethodInvocation invocation(Method method, Object argument) {
        Stub(MethodInvocation) {
            getMethod() >> method
            getArguments() >> ([argument] as Object[])
        }
    }

    static class ReportService {

        @PreAuthorize("#a.name == 'x'")
        @PostFilter("filterObject.name == 'x'")
        List find(@P('a') Object a) { }

        @PreAuthorize("hasPermission(#a, 'read')")
        @PostFilter("hasPermission(filterObject, 'read')")
        List read(@P('a') Object a) { }

        @PreAuthorize("hasPermission(1, 'Report', #a)")
        @PostAuthorize("hasPermission(returnObject, 'read')")
        Object check(@P('a') Object a) { }

        @PostFilter("new java.math.BigDecimal(filterObject).scale() == 2")
        List amounts(@P('a') Object a) { }

        @PreAuthorize("new java.math.BigDecimal(#a).scale() == 2")
        @PostAuthorize("new java.math.BigDecimal(returnObject).scale() == 2")
        Object amount(@P('a') Object a) { }
    }

    static class Report {
        String name = 'x'
    }

    static class Folder {
        String name = 'x'
    }

    static class ToObj {
        RuntimeException failure

        Object toObject() {
            if (failure != null) {
                throw failure
            }
            'CONVERTED'
        }
    }
}
