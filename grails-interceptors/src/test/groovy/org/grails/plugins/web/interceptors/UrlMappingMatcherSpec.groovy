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
package org.grails.plugins.web.interceptors

import java.util.regex.Pattern

import grails.artefact.Interceptor
import grails.util.Environment
import grails.web.mapping.UrlMappingInfo
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.environment.RestoreSystemProperties

class UrlMappingMatcherSpec extends Specification {

    @Issue('https://github.com/apache/grails-core/issues/9179')
    void 'test a matcher with a uri does not match all requests'() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        def mappingInfo = Mock(UrlMappingInfo)

        when:
        matcher.matches(uri: '/test/**')

        then:
        !matcher.doesMatch('/demo/index', mappingInfo)
    }

    @RestoreSystemProperties
    @Issue("https://github.com/apache/grails-core/issues/9208")
    void "test caching of results in production"() {
        given:
        System.setProperty(Environment.KEY, "prod")
        String controller = "foo"
        String url = "/foo/test"
        def info = Mock(UrlMappingInfo)
        info.getControllerName() >> controller

        when:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(controller: controller)

        then:
        matcher.doesMatch(url, info)

        when:
        matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(controller: 'bar')

        then:
        !matcher.doesMatch(url, info)
    }

    @Unroll
    void "the matcher matches the path it is given without decoding it again: #uri"() {
        given: "match(uri: '/admin/**').excludes(uri: '/admin/health')"
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(uri: '/admin/**').excludes(uri: '/admin/health')

        expect: "Interceptor canonicalizes the request path once, so a literal semicolon or escape is a different path"
        matcher.doesMatch(uri, null) == matches

        where:
        uri                   | matches
        '/admin/deleteUser'   | true
        '/admin/health'       | false
        '/admin/health;x'     | true
        '/%61dmin/deleteUser' | false
    }

    @Unroll
    void "a pattern is matched against the path within the application under context path /app: #pattern"() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(uri: pattern)

        expect:
        matcher.doesMatch('/save', null, 'GET', '/app') == matches

        where:
        pattern             | matches
        '/save'             | true
        '/*'                | true
        '/app/save'         | true
        '/app'              | false
        '/*/*'              | false
        '/app/*/*'          | false
        '/application/save' | false
    }

    @Unroll
    void "a context-prefixed exclude pattern only strips the context path when one is given: #contextPath"() {
        given: "matchAll().excludes(uri: '/app/mgmt/*')"
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matchAll().excludes(uri: '/app/mgmt/*')

        expect:
        matcher.doesMatch('/mgmt/health', null, 'GET', contextPath) == matches

        where:
        contextPath | matches
        '/app'      | false
        '/'         | true
        ''          | true
        null        | true
    }

    @Unroll
    void "match(controller: #criterion) matches the controller #controller: #matches"() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(controller: criterion)

        expect:
        matcher.doesMatch('/x', mappingInfo(controllerName: controller), 'GET') == matches

        where:
        criterion                                          | controller  || matches
        'demo'                                             | 'demo'      || true
        'demo'                                             | 'demos'     || false
        'demo'                                             | 'Demo'      || false
        'demo'                                             | null        || false
        'demo-book_1'                                      | 'demo-book_1' || true
        '*'                                                | 'anything'  || true
        '*'                                                | null        || true
        null                                               | 'anything'  || true
        ''                                                 | 'anything'  || true
        'book|author'                                      | 'author'    || true
        'book|author'                                      | 'book|author' || false
        'demo.*'                                           | 'demoBook'  || true
        'demo.'                                            | 'demo1'     || true
        'demo?'                                            | 'dem'       || true
        'demo+'                                            | 'demooo'    || true
        '(demo)'                                           | 'demo'      || true
        '[dD]emo'                                          | 'Demo'      || true
        'd{1}emo'                                          | 'demo'      || true
        '^demo$'                                           | 'demo'      || true
        '\\w+'                                             | 'demo'      || true
        ~/demo/                                            | 'demo'      || true
        ~/demo/                                            | 'demos'     || false
        Pattern.compile('demo', Pattern.CASE_INSENSITIVE)  | 'DEMO'      || true
        Pattern.compile('demo.book', Pattern.LITERAL)      | 'demo.book' || true
        Pattern.compile('demo.book', Pattern.LITERAL)      | 'demoXbook' || false
        ~/.*/                                              | 'anything'  || true
    }

    @Unroll
    void "match(#arguments) with method #method matches: #matches"() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(arguments)
        def info = mappingInfo(controllerName: 'demo', actionName: 'another', namespace: 'admin', httpMethod: 'PUT')

        expect:
        matcher.doesMatch('/x', info, method) == matches

        where:
        arguments                                                        | method || matches
        [controller: 'demo', action: 'another']                          | 'GET'  || true
        [controller: 'demo', action: 'other']                            | 'GET'  || false
        [controller: 'demo', action: 'another', namespace: 'admin']      | 'GET'  || true
        [controller: 'demo', action: 'another', namespace: 'api']        | 'GET'  || false
        [controller: 'demo', method: 'GET']                              | 'GET'  || true
        [controller: 'demo', method: 'GET']                              | 'POST' || false
        [controller: 'demo', method: 'PUT']                              | null   || true
        [controller: 'demo', method: 'PUT']                              | ''     || true
        [action: 'another']                                              | 'GET'  || true
    }

    void 'a criterion that was not given reads nothing from the mapping'() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(controller: 'demo')
        def info = Mock(UrlMappingInfo)

        when:
        def matched = matcher.doesMatch('/x', info, null)

        then:
        matched
        1 * info.getControllerName() >> 'demo'
        0 * info._
    }

    @Unroll
    void "matchAll().excludes(#exclude) for #controller/#action: #matches"() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matchAll().excludes(exclude)

        expect:
        matcher.doesMatch('/x', mappingInfo(controllerName: controller, actionName: action, namespace: 'admin',
                httpMethod: 'GET'), 'GET') == matches

        where:
        exclude                                   | controller | action  || matches
        [controller: 'demo', action: 'another']   | 'demo'     | 'another' || false
        [controller: 'demo', action: 'another']   | 'demo'     | 'other'   || true
        [controller: 'demo', action: 'another']   | 'book'     | 'another' || true
        [controller: 'demo']                      | 'demo'     | 'other'   || false
        [controller: 'demo|book']                 | 'book'     | 'other'   || false
        [controller: ~/de.*/]                     | 'demo'     | 'other'   || false
        [action: 'another']                       | 'book'     | 'another' || false
        [namespace: 'admin']                      | 'book'     | 'show'    || false
        [namespace: 'api']                        | 'book'     | 'show'    || true
        [method: 'GET']                           | 'book'     | 'show'    || false
        [method: 'POST']                          | 'book'     | 'show'    || true
        [controller: '*', action: 'show']         | 'book'     | 'show'    || false
        [controller: null, action: 'show']        | 'book'     | 'list'    || true
    }

    void 'an exclude closure is only asked where there is a mapping'() {
        given:
        def calls = 0
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matchAll().excludes { calls++; true }

        expect:
        matcher.doesMatch('/x', null, 'GET')
        calls == 0

        and:
        !matcher.doesMatch('/x', mappingInfo(controllerName: 'demo'), 'GET')
        calls == 1
    }

    void 'the path is only required by a matcher that has URI patterns, or that is a subclass'() {
        given:
        def interceptor = Mock(Interceptor)

        expect:
        !new UrlMappingMatcher(interceptor).matches(controller: 'demo').uriRequired
        !new UrlMappingMatcher(interceptor).matchAll().excludes(controller: 'demo').uriRequired
        new UrlMappingMatcher(interceptor).matches(uri: '/demo/**').uriRequired
        new UrlMappingMatcher(interceptor).matchAll().excludes(uri: '/demo/**').uriRequired
        new UrlMappingMatcher(interceptor) { }.uriRequired
    }

    void 'the pattern fields a subclass reads or sets are the ones matched'() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor)) {
            Pattern controllerPattern() {
                controllerRegex
            }

            void controllerPattern(Pattern pattern) {
                controllerRegex = pattern
            }
        }

        when:
        matcher.matches(controller: 'demo')

        then:
        matcher.controllerPattern().pattern() == 'demo'

        when:
        matcher.controllerPattern(~/bo+k/)

        then:
        matcher.doesMatch('/x', mappingInfo(controllerName: 'book'), 'GET')
        !matcher.doesMatch('/x', mappingInfo(controllerName: 'demo'), 'GET')
    }

    private UrlMappingInfo mappingInfo(Map values) {
        Stub(UrlMappingInfo) {
            getControllerName() >> values.controllerName
            getActionName() >> values.actionName
            getNamespace() >> values.namespace
            getHttpMethod() >> values.httpMethod
        }
    }

    void "the three argument doesMatch behaves as if no context path was given"() {
        given:
        def matcher = new UrlMappingMatcher(Mock(Interceptor))
        matcher.matches(uri: '/app/save')

        expect:
        !matcher.doesMatch('/save', null, 'GET')
        matcher.doesMatch('/app/save', null, 'GET')
    }
}
