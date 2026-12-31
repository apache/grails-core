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
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors

import org.aopalliance.intercept.MethodInvocation

import org.springframework.core.convert.converter.ConverterRegistry
import org.springframework.core.convert.support.DefaultConversionService
import org.springframework.expression.EvaluationException
import org.springframework.expression.ExpressionInvocationTargetException
import org.springframework.expression.ParseException
import org.springframework.security.access.PermissionEvaluator
import org.springframework.security.access.prepost.ExpressionBasedAnnotationConfigAttribute
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.parameters.P

import spock.lang.Specification

/**
 * An expression that only consists of the standard calls is evaluated without SpEL. Comparing it with <code>true</code>
 * leaves its meaning as it is, but makes SpEL evaluate it, so that the two can be compared.
 */
class ExpressionBasedPreInvocationAdviceSpec extends Specification {

    private final Authentication authentication = new TestingAuthenticationToken('user', 'secret', 'ROLE_USER')
    private final RecordingPermissionEvaluator permissionEvaluator = new RecordingPermissionEvaluator()
    private final DefaultMethodSecurityExpressionHandler expressionHandler =
            new DefaultMethodSecurityExpressionHandler(permissionEvaluator: permissionEvaluator)
    private final ExpressionBasedPreInvocationAdvice advice =
            new ExpressionBasedPreInvocationAdvice(expressionHandler: expressionHandler)

    void 'grants what SpEL grants with the same permission checks: #expression'() {
        given:
        permissionEvaluator.granted = granted

        when:
        boolean direct = before(expression)
        def directCalls = permissionEvaluator.takeCalls()
        boolean spel = before("($expression) == true")
        def spelCalls = permissionEvaluator.takeCalls()

        then:
        direct == allowed
        spel == allowed
        directCalls == calls
        spelCalls == calls

        where:
        expression                                                    | granted || allowed | calls
        "hasRole('ROLE_USER')"                                        | []      || true    | []
        'hasRole("ROLE_USER")'                                        | []      || true    | []
        "hasRole('ROLE_ADMIN')"                                       | []      || false   | []
        "hasRole('USER')"                                             | []      || false   | []
        "!hasRole('ROLE_ADMIN')"                                      | []      || true    | []
        "not hasRole('ROLE_USER')"                                    | []      || false   | []
        'hasPermission(#report, read)'                                | [1]     || true    | [['report', 1]]
        'hasPermission(#report, write)'                               | [1]     || false   | [['report', 2]]
        'hasPermission(#report, create)'                              | [4]     || true    | [['report', 4]]
        'hasPermission(#report, delete)'                              | [8]     || true    | [['report', 8]]
        'hasPermission(#report, admin)'                               | [16]    || true    | [['report', 16]]
        "hasPermission(#report, 'read')"                              | ['read'] || true   | [['report', 'read']]
        'hasPermission(#report, 32)'                                  | [32]    || true    | [['report', 32]]
        'hasPermission(#report, 32L)'                                 | [32L]   || true    | [['report', 32L]]
        'hasPermission(#report, null)'                                | [1]     || false   | [['report', null]]
        'hasPermission(null, read)'                                   | [1]     || true    | [[null, 1]]
        'hasPermission(#missing, read)'                               | [1]     || true    | [[null, 1]]
        'hasPermission(#unnamed, read)'                               | [1]     || true    | [[null, 1]]
        'hasPermission(#report, #id)'                                 | [42L]   || true    | [['report', 42L]]
        'hasPermission(#id, "com.testacl.Report", read)'              | [1]     || true    | [[42L, 'com.testacl.Report', 1]]
        "hasPermission(#id, 'com.testacl.Report', 'approve')"         | []      || false   | [[42L, 'com.testacl.Report', 'approve']]
        'hasPermission(#report, write) or hasPermission(#report, admin)' | [16] || true    | [['report', 2], ['report', 16]]
        'hasPermission(#report, write) or hasPermission(#report, admin)' | [2]  || true    | [['report', 2]]
        'hasPermission(#report, write) || hasPermission(#report, admin)' | []   || false   | [['report', 2], ['report', 16]]
        'hasPermission(#report, write) and hasPermission(#report, admin)' | [2] || false   | [['report', 2], ['report', 16]]
        'hasPermission(#report, write) && hasPermission(#report, admin)' | [16] || false   | [['report', 2]]
        "hasRole('ROLE_USER') and !hasPermission(#report, read)"      | [1]     || false   | [['report', 1]]
        "hasRole('ROLE_USER') or hasPermission(#report, read) and hasRole('NONE')" | [] || true | []
        "(hasRole('ROLE_USER') or hasPermission(#report, read)) and hasRole('NONE')" | [] || false | []
    }

    void 'SpEL is only used if it is needed: #expression'() {
        when:
        before(expression)

        then:
        permissionEvaluator.takeCalls()
        permissionEvaluator.calledBySpel == spel

        where:
        expression                                                                                                 || spel
        "hasPermission(#report, write) or hasPermission(#report, admin)"                                           || false
        "hasPermission(#id, 'com.testacl.Report', read) or hasPermission(#id, 'com.testacl.Report', admin)"        || false
        "hasRole('ROLE_USER') and !hasPermission(#report, 1)"                                                    || false
        "hasPermission(#report, admin) == true"                                                                    || true
        "hasPermission(#report.length(), read)"                                                                    || true
    }

    void 'passes on an argument as SpEL does: #type'() {
        when:
        before('hasPermission(#report, read)', ReportService.getMethod('any', Object), [value] as Object[])
        def direct = permissionEvaluator.takeCalls()
        before('hasPermission(#report, read) == true', ReportService.getMethod('any', Object), [value] as Object[])
        def spel = permissionEvaluator.takeCalls()

        then:
        direct == spel

        where:
        value << [null, 'text', "g${1}string", 1, 2.5G, ['a', 'b'], [], [a: 1], ['a'] as Set, ['a', 'b'] as String[],
                  [1, 2] as int[], new Date(0), UUID.randomUUID(), Optional.of('report'), Optional.empty(),
                  Optional.of(['a']), Optional.of(Optional.of('nested')), String,
                  Locale.ENGLISH, Thread.State.NEW, new StringBuilder('builder')]
        type = value == null ? 'null' : value.getClass().name
    }

    void 'converts target types and roles at evaluation time as SpEL does'() {
        given:
        def call = invocation(ReportService.getMethod('lookup', Long), [42L] as Object[])
        def byId = attribute("hasPermission(#a, 'T', admin)")
        def byRole = attribute("!hasPermission(#a, #a) or hasRole('ROLE_USER')")
        permissionEvaluator.granted = [16, 42L]
        def registry = (ConverterRegistry) DefaultConversionService.sharedInstance
        registry.addConverter(String, String, { String value -> value.toLowerCase(Locale.ROOT) })

        expect:
        advice.before(authentication, call, byId)
        permissionEvaluator.takeCalls() == [[42L, 't', 16]]
        !advice.before(authentication, call, byRole)
        permissionEvaluator.takeCalls() == [[42L, 42L]]

        cleanup:
        registry.removeConvertible(String, String)
    }

    void 'passes on a buffer as SpEL does'() {
        given:
        def method = ReportService.getMethod('any', Object)

        when: 'each evaluation gets its own buffer, because the conversion reads it'
        before('hasPermission(#report, read)', method, [ByteBuffer.wrap([1, 2] as byte[])] as Object[])
        before('hasPermission(#report, read) == true', method, [ByteBuffer.wrap([1, 2] as byte[])] as Object[])

        then:
        permissionEvaluator.takeCalls() == [[[1, 2] as byte[], 1], [[1, 2] as byte[], 1]]
    }

    void 'leaves other expressions to SpEL: #expression'() {
        given:
        permissionEvaluator.granted = [1, 'read']

        expect:
        before(expression) == allowed

        where:
        expression                                               || allowed
        '#id == 42'                                              || true
        '#id > 42'                                               || false
        "#report.startsWith('rep') and hasPermission(#report, read)" || true
        'authentication.name == "user"'                          || true
        '#root.authentication.name == "other"'                   || false
        'hasPermission(#report.length(), read)'                  || true
        "hasPermission(#id, #report, read)"                      || true
        "hasRole(#role)"                                         || true
        "hasRole('ROLE_' + 'USER')"                              || true
        'permissionEvaluator != null'                            || true
        "T(java.lang.Math).max(1, 2) == 2"                       || true
        '#root.hasPermission(#report, read)'                     || true
        'hasPermission(#root, read)'                             || true
        'true'                                                   || true
        'null'                                                   || false
        "'true'"                                                 || true
    }

    void 'fails for what does not exist before the invocation: #expression'() {
        when:
        before(expression)

        then:
        thrown(EvaluationException)

        where:
        expression << ['hasPermission(filterObject, read)', 'hasPermission(returnObject, read)', 'hasPermission(#report, unknown)',
                       "hasAnyRole('ROLE_USER')", 'hasPermission(#report)', 'hasRole()']
    }

    void 'an argument that fails is not tried again after other invocations: #expression'() {
        given:
        def method = ReportService.getMethod('any', Object)
        permissionEvaluator.granted = ['read']

        when: 'an expression that has not been evaluated before'
        before(expression, method, [failing()] as Object[])

        then:
        thrown(RuntimeException)

        when: 'the same expression after it has been evaluated for another argument'
        boolean allowed = before(expression, method, [working()] as Object[])
        before(expression, method, [failing()] as Object[])

        then:
        thrown(RuntimeException)
        allowed

        where:
        expression                               | working                     | failing
        "'x' + #report == 'xtest'"               | { new Names() }             | { new Names(failures: 1) }
        "#report + 'x' == 'testx'"               | { new Names() }             | { new Names(failures: 1) }
        "hasPermission(#report, 'read') == true" | { new Item() }              | { new Item(failures: 1) }
        "#root.hasPermission(#report, 'read')"   | { new Item() }              | { new Item(failures: 1) }
        "#report.label == 'item'"                | { new Item() }              | { new Item(failures: 1) }
        "#report['label'] == 'item'"             | { new Item() }              | { new Item(failures: 1) }
        "#report.describe() == 'item'"           | { new Item() }              | { new Item(failures: 1) }
        "#report?.describe() == 'item'"          | { Optional.of(new Item()) } | { Optional.of(new Item(failures: 1)) }
    }

    void 'evaluates an expression for arguments of different types: #expression'() {
        given:
        def method = ReportService.getMethod('any', Object)

        expect:
        arguments.collect { before(expression, method, [it] as Object[]) } == allowed

        where:
        expression                               | arguments                                       || allowed
        '#report == 1'                           | [1, 'a', 1L, null, 1]                           || [true, false, true, false, true]
        "#report.toString() == '1'"              | [1, 'a', '1', 2L, 1L]                           || [true, false, true, false, true]
        "#report?.toString() == '1'"             | [Optional.of(1), Optional.of('a'), Optional.of('1')] || [true, false, true]
        "#report[0] == 'a'"                      | [['a'], 'abc', ['b', 'a'] as String[], ['a'] as String[]] || [true, true, false, true]
        "#report['name'] == 'a'"                 | [[name: 'a'], new Thread('a'), new Thread('b')] || [true, true, false]
        "#report instanceof T(String)"           | ['a', 1, 'b']                                   || [true, false, true]
        "#report matches 'a+'"                   | ['a', 'b', 'aa']                                || [true, false, true]
        '#report - 1 == 1'                       | [2, 2L, 2.0d, 3]                                || [true, true, true, false]
        '{1, 2}.size() == #report'               | [2, 3, 2]                                       || [true, false, true]
        "{a: 1}['a'] == #report"                 | [1, 2, 1]                                       || [true, false, true]
    }

    void 'counts the operations of a constant #type each time'() {
        given: 'a constant that only exceeds the maximum number of operations together with the elements of the argument'
        def method = ReportService.getMethod('any', Object)
        def expression = "$constant != null and #report.?[true] != null".toString()

        when:
        boolean allowed = before(expression, method, [[1]] as Object[])
        before(expression, method, [Collections.nCopies(9750, 1)] as Object[])

        then:
        thrown(EvaluationException)
        allowed

        where:
        type   | constant
        'list' | "{${(1..1000).join(', ')}}"
        'map'  | "{${(1..500).collect { "k$it: 1" }.join(', ')}}"
    }

    void 'fails each time for an expression that cannot be parsed'() {
        when:
        before('hasRole(')

        then:
        thrown(ParseException)

        when:
        before('hasRole(')

        then:
        thrown(ParseException)
    }

    void 'denies without an authentication: #expression'() {
        given:
        permissionEvaluator.granted = [1]

        expect:
        !advice.before(null, invocation(), attribute(expression))
        !permissionEvaluator.takeCalls()

        where:
        expression << ["hasRole('ROLE_USER')", 'hasPermission(#report, read)', 'hasPermission(#id, "Report", read)',
                       "hasRole('ROLE_USER') == true", 'hasPermission(#report, read) == true']
    }

    void 'denies a permission without a permission evaluator: #expression'() {
        expect:
        !new ExpressionBasedPreInvocationAdvice().before(authentication, invocation(), attribute(expression))
        !new ExpressionBasedPreInvocationAdvice(expressionHandler: new NullPermissionEvaluatorHandler())
                .before(authentication, invocation(), attribute(expression))

        where:
        expression << ['hasPermission(#report, read)', 'hasPermission(#id, "Report", read)', 'hasPermission(#report, read) == true']
    }

    void 'uses the permission evaluator the handler has at the time of the call'() {
        given:
        permissionEvaluator.granted = [1]
        def other = new RecordingPermissionEvaluator()

        expect:
        before('hasPermission(#report, read)')

        when:
        expressionHandler.permissionEvaluator = other

        then:
        !before('hasPermission(#report, read)')
        !before('hasPermission(#report, read) == true')
        other.takeCalls().size() == 2

        when:
        other.granted = [1]

        then:
        before('hasPermission(#report, read)')

        when:
        advice.expressionHandler = new OverridingHandler(replacement: permissionEvaluator)
        permissionEvaluator.granted = []

        then:
        !before('hasPermission(#report, read)')
    }

    void 'a permission evaluator that fails is reported as by SpEL: #failure.class.simpleName'() {
        given:
        permissionEvaluator.failure = failure

        when:
        before('hasPermission(#report, read)')

        then:
        def direct = thrown(RuntimeException)

        when:
        before('hasPermission(#report, read) == true')

        then:
        def spel = thrown(RuntimeException)
        direct.getClass() == spel.getClass()
        failure instanceof RuntimeException ? direct.is(failure) : direct instanceof ExpressionInvocationTargetException
        failure instanceof RuntimeException || direct.cause.is(failure) && spel.cause.is(failure)

        where:
        failure << [new IllegalStateException('failed'), new IOException('failed'), new AssertionError((Object) 'failed')]
    }

    void 'binds the arguments of each method to its own names'() {
        given:
        permissionEvaluator.granted = [1]

        when:
        before('hasPermission(#report, read)', ReportService.getMethod('any', Object), ['first'] as Object[])
        before('hasPermission(#report, read)')
        before('hasPermission(#report, read)', ReportService.getMethod('unannotated', Object), ['none'] as Object[])
        before('hasPermission(#report, read)', ReportService.getMethod('duplicate', Object, Object), ['a', 'b'] as Object[])
        before('hasPermission(#report, read) == true', ReportService.getMethod('duplicate', Object, Object), ['a', 'b'] as Object[])
        before('hasPermission(#report, read)', ReportService.getMethod('duplicate', Object, Object), ['a', null] as Object[])
        before('hasPermission(#report, read) == true', ReportService.getMethod('duplicate', Object, Object), ['a', null] as Object[])

        then:
        permissionEvaluator.takeCalls()*.first() == ['first', 'report', null, 'b', 'b', null, null]
    }

    void 'grants the invocation if there is nothing to evaluate'() {
        expect:
        advice.before(authentication, invocation(), attribute(null))
        advice.before(authentication, invocation(), 'another attribute')
    }

    void 'keeps the arguments of concurrent invocations apart: #expression'() {
        given:
        def evaluator = new PermissionEvaluator() {
            @Override
            boolean hasPermission(Authentication authentication, Object target, Object permission) {
                target == permission
            }

            @Override
            boolean hasPermission(Authentication authentication, Serializable targetId, String targetType, Object permission) {
                false
            }
        }
        expressionHandler.permissionEvaluator = evaluator
        def executor = Executors.newFixedThreadPool(4)
        def method = ReportService.getMethod('pair', Object, Object)

        when:
        def results = executor.invokeAll((1..200).collect { int i ->
            { -> before(expression, method, [i, i % 2 == 0 ? i : -i] as Object[]) == (i % 2 == 0) } as Callable<Boolean>
        })*.get()

        then:
        results.every()

        cleanup:
        executor.shutdownNow()

        where:
        expression << ['hasPermission(#left, #right)', 'hasPermission(#left, #right) == true', '#left == #right']
    }

    private boolean before(String expression) {
        advice.before(authentication, invocation(), attribute(expression))
    }

    private boolean before(String expression, Method method, Object[] arguments) {
        advice.before(authentication, invocation(method, arguments), attribute(expression))
    }

    private MethodInvocation invocation(
            Method method = ReportService.getMethod('update', Long, String, Object, String),
            Object[] arguments = [42L, 'report', 'unnamed', 'ROLE_USER'] as Object[]
    ) {
        Stub(MethodInvocation) {
            getMethod() >> method
            getArguments() >> arguments
        }
    }

    private static ExpressionBasedAnnotationConfigAttribute attribute(String expression) {
        new ExpressionBasedAnnotationConfigAttribute(expression, null, null, null)
    }

    static class ReportService {

        void update(@P('id') Long id, @P('report') String report, Object unnamed, @P('role') String role) {
        }

        void lookup(@P('a') Long a) {
        }

        void any(@P('report') Object report) {
        }

        void unannotated(Object report) {
        }

        void duplicate(@P('report') Object first, @P('report') Object second) {
        }

        void pair(@P('left') Object left, @P('right') Object right) {
        }
    }

    /**
     * Fails for the given number of calls, and works after that. SpEL converts a collection to text without calling its
     * <code>toString()</code>.
     */
    static class Names extends AbstractList<String> {

        int failures

        @Override
        String get(int index) {
            'test'
        }

        @Override
        int size() {
            1
        }

        @Override
        String toString() {
            if (failures > 0) {
                failures--
                throw new IllegalStateException('failed')
            }
            'names'
        }
    }

    /**
     * Fails for the given number of calls, and works after that.
     */
    static class Item {

        int failures

        String getLabel() {
            describe()
        }

        String describe() {
            if (failures > 0) {
                failures--
                throw new IllegalStateException('failed')
            }
            'item'
        }

        /**
         * Called by SpEL to convert an argument.
         */
        Object toObject() {
            describe()
        }
    }

    static class NullPermissionEvaluatorHandler extends DefaultMethodSecurityExpressionHandler {

        @Override
        protected PermissionEvaluator getPermissionEvaluator() {
            null
        }
    }

    static class OverridingHandler extends DefaultMethodSecurityExpressionHandler {

        PermissionEvaluator replacement

        @Override
        protected PermissionEvaluator getPermissionEvaluator() {
            replacement
        }
    }
}
