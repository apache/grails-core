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

import org.aopalliance.intercept.MethodInvocation

import org.springframework.expression.EvaluationException
import org.springframework.expression.ParseException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.PermissionEvaluator
import org.springframework.security.access.prepost.ExpressionBasedAnnotationConfigAttribute
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.Authentication

import spock.lang.Specification

/**
 * An expression that only consists of the standard calls is evaluated without SpEL. Comparing it with <code>true</code>
 * leaves its meaning as it is, but makes SpEL evaluate it, so that the two can be compared.
 */
class ExpressionBasedPostInvocationAdviceSpec extends Specification {

    private final Authentication authentication = new TestingAuthenticationToken('user', 'secret', 'ROLE_USER')
    private final RecordingPermissionEvaluator permissionEvaluator = new RecordingPermissionEvaluator()
    private final CountingHandler expressionHandler = new CountingHandler(permissionEvaluator: permissionEvaluator)
    private final ExpressionBasedPostInvocationAdvice advice = new ExpressionBasedPostInvocationAdvice(expressionHandler)
    private final MethodInvocation invocation = Stub()

    void 'keeps the elements SpEL keeps with the same permission checks: #expression'() {
        given:
        permissionEvaluator.granted = granted

        when:
        def direct = filter(expression, ['a', 'b'])
        def directCalls = permissionEvaluator.takeCalls()
        def spel = filter("($expression) == true", ['a', 'b'])
        def spelCalls = permissionEvaluator.takeCalls()

        then:
        direct == (allowed ? ['a', 'b'] : [])
        spel == direct
        directCalls == ['a', 'b'].collectMany { String candidate ->
            calls.collect { [candidate, *it] }
        }
        spelCalls == directCalls

        where:
        expression                                                              | granted  || allowed | calls
        'hasPermission(filterObject, read)'                                     | [1]      || true    | [[1]]
        'hasPermission(filterObject, read)'                                     | [2]      || false   | [[1]]
        "hasPermission(filterObject, 'read')"                                   | ['read'] || true    | [['read']]
        'hasPermission(filterObject, "Report", read)'                           | [1]      || true    | [['Report', 1]]
        'hasPermission(filterObject, read) or hasPermission(filterObject, admin)' | [16]   || true    | [[1], [16]]
        'hasPermission(filterObject, read) or hasPermission(filterObject, admin)' | [1]    || true    | [[1]]
        'hasPermission(filterObject, read) and hasPermission(filterObject, admin)' | [1]   || false   | [[1], [16]]
        '!hasPermission(filterObject, delete)'                                  | [1]      || true    | [[8]]
    }

    void 'SpEL is only used if it is needed: #expression'() {
        when:
        after(expression, null, ['a'])

        then:
        permissionEvaluator.takeCalls()
        permissionEvaluator.calledBySpel == spel

        where:
        expression                                                                || spel
        "hasPermission(filterObject, read) or hasPermission(filterObject, admin)" || false
        "hasPermission(returnObject, read)"                                       || false
        "hasPermission(filterObject, read) == true"                               || true
    }

    void 'filters each element on its own: #expression'() {
        expect:
        filter(expression, ['a', 'bb', 'ccc', 'bb']) == kept

        where:
        expression                                                    || kept
        'filterObject.length() > 1'                                   || ['bb', 'ccc', 'bb']
        "filterObject == 'bb' or filterObject.startsWith('a')"        || ['a', 'bb', 'bb']
        'returnObject.indexOf(filterObject) == 1'                     || ['bb', 'bb']
        '#root.filterObject.length() == 3'                            || ['ccc']
        "authentication.name == 'user' and filterObject != 'a'"       || ['bb', 'ccc', 'bb']
        '#returnObject == null and #filterObject == null'             || ['a', 'bb', 'ccc', 'bb']
        'null'                                                        || []
    }

    void 'an element does not see what the expression assigned for the previous one: #expression'() {
        expect:
        filter(expression, ['a', 'b', 'c']) == ['a', 'b', 'c']

        where:
        expression << ['#seen == null and (#seen = true)',
                       'returnObject != null and (returnObject = null) == null',
                       "filterObject != 'x' and (filterObject = 'x') == 'x'"]
    }

    void 'elements of different types can be filtered by one expression'() {
        expect:
        filter('filterObject.toString().length() == 1', [1, 'a', 'bb', 22, null, 3L].findAll { it != null }) == [1, 'a', 3L]
        filter("filterObject == null or filterObject == 'a'", [null, 'a', 1]) == [null, 'a']
    }

    void 'selects the member of each element as an expression parsed for that element does: #expression'() {
        given:
        def alone = items.findAll { item ->
            new ExpressionBasedPostInvocationAdvice(expressionHandler)
                    .after(authentication, invocation, attribute(expression, null), [item])
        }

        expect:
        alone == kept.collect { items[it] }
        filter(expression, items) == alone
        items.collectMany { filter(expression, [it]) as List } == alone

        where:
        expression                                                         | items                                                         || kept
        'new java.math.BigDecimal(filterObject).scale() == 2'              | [1.0d, '1.00']                                                || [1]
        '1 + new java.math.BigDecimal(filterObject).scale() == 3'          | [1.0d, '1.00']                                                || [1]
        "filterObject?.tag('01') == '01'"                                  | [Optional.of(new NumberTag()), Optional.of(new TextTag())]    || [1]
        "filterObject?.tag('01') == '01'"                                  | [Optional.of(new NumberTag()), Optional.of(new BothTag())]    || [1]
        "filterObject.tag('01') == '01'"                                   | [new NumberTag(), new TextTag(), new BothTag()]               || [1, 2]
        "authentication.name.concat(filterObject.label) == 'usergetter'"   | [new FieldLabel(), new GetterLabel()]                         || [1]
        "filterObject['label'] == 'getter'"                                | [new FieldLabel(), new GetterLabel()]                         || [1]
        "T(String).valueOf(filterObject) == '[a]'"                         | [['a'] as char[], ['a']]                                      || [1]
    }

    void 'a failing property is not tried again after other elements: #expression'() {
        when: 'an expression that has not been evaluated before'
        filter(expression, [failing()])

        then:
        thrown(EvaluationException)

        when: 'the same expression after it has been evaluated for another collection'
        def kept = filter(expression, [working()])
        filter(expression, [failing()])

        then:
        thrown(EvaluationException)
        kept.size() == 1

        when: 'the same expression after it has been evaluated for another element'
        filter(expression, [working(), failing()])

        then:
        thrown(EvaluationException)

        where:
        expression                         | working                     | failing
        '(filterObject.checked = true)'    | { new Item() }              | { new Item(failures: 1) }
        "(filterObject['checked'] = true)" | { new Item() }              | { new Item(failures: 1) }
        '(filterObject.length = 2) == 2'   | { new Item() }              | { new Item(failures: 1) }
        'filterObject.length++ == 2'       | { new Item() }              | { new Item(failures: 1) }
        'filterObject.length == 2'         | { new Item() }              | { new Item(failures: 1) }
        'filterObject.length == 2'         | { ['a', 'b'] as String[] }  | { new Item(failures: 1) }
        'filterObject?.length == 2'        | { Optional.of(new Item()) } | { Optional.of(new Item(failures: 1)) }
        'filterObject?.length == 2'        | { ['a', 'b'] as String[] }  | { Optional.of(new Item(failures: 1)) }
    }

    void 'reads the permission evaluator once for a collection: #expression'() {
        given:
        permissionEvaluator.granted = [1]

        when:
        def filtered = filter(expression, (1..100).toList())

        then:
        filtered == (1..100).toList()
        expressionHandler.reads == 1

        where:
        expression << ['hasPermission(filterObject, read)', 'hasPermission(filterObject, read) == true']
    }

    void 'uses the permission evaluator the handler has at the time of the call'() {
        given:
        permissionEvaluator.granted = [1]

        expect:
        filter('hasPermission(filterObject, read)', ['a']) == ['a']

        when:
        expressionHandler.permissionEvaluator = new RecordingPermissionEvaluator()

        then:
        filter('hasPermission(filterObject, read)', ['a']) == []
    }

    void 'does not evaluate the expression for an empty collection'() {
        expect:
        filter('hasPermission(', []) == []

        when:
        filter('hasPermission(', ['a'])

        then:
        thrown(ParseException)
    }

    void 'returns a new list for a collection and anything else as it is'() {
        given:
        def collection = ['a', 'b'] as Set
        def map = [a: 1]

        expect:
        filter('true', collection) == ['a', 'b']
        !filter('true', collection).is(collection)
        filter('false', map).is(map)
        filter('false', null) == null
        after(null, null, collection).is(collection)
        advice.after(authentication, invocation, 'another attribute', collection).is(collection)
    }

    void 'authorizes the returned object as SpEL does: #expression'() {
        given:
        permissionEvaluator.granted = [1]

        when:
        def direct = authorized(expression, returned)
        def directCalls = permissionEvaluator.takeCalls()
        def spel = authorized("($expression) == true", returned)
        def spelCalls = permissionEvaluator.takeCalls()

        then:
        direct == allowed
        spel == allowed
        directCalls == calls
        spelCalls == calls

        where:
        expression                                                                  | returned              || allowed | calls
        'hasPermission(returnObject, read)'                                         | 'report'              || true    | [['report', 1]]
        'hasPermission(returnObject, admin)'                                        | 'report'              || false   | [['report', 16]]
        'hasPermission(returnObject, admin) or hasPermission(returnObject, read)'   | 'report'              || true    | [['report', 16], ['report', 1]]
        'hasPermission(returnObject, read)'                                         | null                  || true    | [[null, 1]]
        'hasPermission(returnObject, read)'                                         | Optional.of('report') || true    | [['report', 1]]
        'hasPermission(returnObject, read)'                                         | ['a', 'b']            || true    | [[['a', 'b'], 1]]
        'hasPermission(filterObject, read)'                                         | 'report'              || true    | [[null, 1]]
        'hasPermission(#returnObject, read)'                                        | 'report'              || true    | [[null, 1]]
        'returnObject.length() == 6'                                                | 'report'              || true    | []
    }

    void 'authorizes the filtered collection'() {
        given:
        permissionEvaluator.granted = [1]

        expect:
        after("filterObject != 'a'", 'returnObject.size() == 1', ['a', 'b']) == ['b']

        when:
        after("filterObject != 'a'", 'returnObject.size() == 2', ['a', 'b'])

        then:
        def e = thrown(AccessDeniedException)
        e.message == 'Access is denied'
    }

    void 'denies without an authentication or a permission evaluator: #expression'() {
        given:
        permissionEvaluator.granted = [1]

        expect:
        advice.after(null, invocation, attribute(expression, null), ['a']) == []
        new ExpressionBasedPostInvocationAdvice(null)
                .after(authentication, invocation, attribute(expression, null), ['a']) == []

        where:
        expression << ['hasPermission(filterObject, read)', 'hasPermission(filterObject, read) == true']
    }

    void 'hasRole does not exist after the invocation'() {
        when:
        filter("hasRole('ROLE_USER')", ['a'])

        then:
        thrown(EvaluationException)
    }

    private Object filter(String expression, Object returned) {
        after(expression, null, returned)
    }

    private boolean authorized(String expression, Object returned) {
        try {
            after(null, expression, returned)
            true
        }
        catch (AccessDeniedException ignored) {
            false
        }
    }

    private Object after(String filterExpression, String authorizeExpression, Object returned) {
        advice.after(authentication, invocation, attribute(filterExpression, authorizeExpression), returned)
    }

    private static ExpressionBasedAnnotationConfigAttribute attribute(String filterExpression, String authorizeExpression) {
        new ExpressionBasedAnnotationConfigAttribute(null, null, authorizeExpression, filterExpression)
    }

    /**
     * Fails for the given number of calls, and works after that.
     */
    static class Item {

        int failures
        private boolean checked
        private int length = 2

        boolean isChecked() {
            checked
        }

        void setChecked(boolean checked) {
            failIfNeeded()
            this.checked = checked
        }

        int getLength() {
            failIfNeeded()
            length
        }

        void setLength(int length) {
            failIfNeeded()
            this.length = length
        }

        private void failIfNeeded() {
            if (failures > 0) {
                failures--
                throw new IllegalStateException('failed')
            }
        }
    }

    static class NumberTag {

        String tag(int value) {
            value
        }
    }

    static class TextTag {

        String tag(String value) {
            value
        }
    }

    static class BothTag extends NumberTag {

        String tag(String value) {
            value
        }
    }

    static class FieldLabel {

        public String label = 'field'
    }

    static class GetterLabel extends FieldLabel {

        String getLabel() {
            'getter'
        }
    }

    static class CountingHandler extends DefaultMethodSecurityExpressionHandler {

        int reads

        @Override
        protected PermissionEvaluator getPermissionEvaluator() {
            reads++
            super.getPermissionEvaluator()
        }
    }
}
