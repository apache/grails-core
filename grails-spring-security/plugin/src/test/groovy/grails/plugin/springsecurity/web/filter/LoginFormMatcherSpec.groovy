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
package grails.plugin.springsecurity.web.filter

import org.springframework.mock.web.MockHttpServletRequest
import spock.lang.Specification
import spock.lang.Unroll

class LoginFormMatcherSpec extends Specification {

    @Unroll
    void 'with the login form at #formUrl and the context path "#contextPath", a request of #uri matches: #matches'() {
        given:
        MockHttpServletRequest request = new MockHttpServletRequest('GET', uri)
        request.contextPath = contextPath

        expect:
        LoginFormMatcher.matches(request, formUrl) == matches

        where:
        formUrl                             | contextPath | uri                | matches
        null                                | ''          | '/login/auth'      | false
        ''                                  | ''          | '/login/auth'      | false
        '/login/auth'                       | ''          | '/login/auth'      | true
        '/login/auth'                       | '/app'      | '/app/login/auth'  | true
        '/login/auth'                       | '/app'      | '/login/auth'      | false
        '/login/auth'                       | ''          | '/login/authfail'  | false
        '/login/auth?lang=en'               | ''          | '/login/auth'      | true
        '/login/auth#form'                  | ''          | '/login/auth'      | true
        '/a/../login/auth'                  | ''          | '/login/auth'      | true
        '/login/auth/.'                     | ''          | '/login/auth/'     | true
        '/%2E%2e/login/auth'                | ''          | '/login/auth'      | true
        'https://example.test/login/auth'   | ''          | '/login/auth'      | true
        'HTTP://example.test/login/auth?x'  | ''          | '/login/auth'      | true
        'https://example.test/app/login'    | '/app'      | '/app/login'       | true
        'https://example.test'              | ''          | '/'                | true
        'https://example.test/a/..'         | ''          | '/'                | true
        'https://exa mple.test/login/auth'  | ''          | '/login/auth'      | false
    }
}
