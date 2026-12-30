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
package org.grails.web.servlet.mvc

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockMultipartHttpServletRequest
import org.springframework.mock.web.MockServletContext
import spock.lang.Specification

import org.grails.web.util.WebUtils

class GrailsWebRequestHasParameterSpec extends Specification {

    MockServletContext servletContext = new MockServletContext()
    MockHttpServletRequest request = new MockHttpServletRequest(servletContext)
    GrailsWebRequest webRequest = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)

    void 'a parameter of the request is found, with a value of "#value", before and after the params are read'() {
        given:
        request.addParameter('format', value)

        expect:
        webRequest.hasParameter('format')
        !webRequest.hasParameter('other')

        when:
        webRequest.params

        then:
        webRequest.hasParameter('format')
        !webRequest.hasParameter('other')

        where:
        value << ['json', '']
    }

    void 'asking for a parameter does not create the params'() {
        when: 'a parameter is added after asking'
        def before = webRequest.hasParameter('format')
        request.addParameter('format', 'json')

        then: 'the params are read from the request as it is now'
        !before
        webRequest.params.format == 'json'
    }

    void 'a text field of the resolved multipart request is found'() {
        given:
        def multipartRequest = new MockMultipartHttpServletRequest()
        multipartRequest.addParameter('format', 'json')
        request.setAttribute(WebUtils.MULTIPART_HTTP_SERVLET_REQUEST_ATTRIBUTE, multipartRequest)

        expect:
        webRequest.hasParameter('format')
        !webRequest.hasParameter('other')
        webRequest.params.format == 'json'
    }

    void 'a parameter that was added to the params is found until they are reset'() {
        when:
        webRequest.params.format = 'json'

        then:
        webRequest.hasParameter('format')

        when:
        webRequest.resetParams()

        then:
        !webRequest.hasParameter('format')
    }

    void 'a parameter that was removed from the params is not found although the request has it'() {
        given:
        request.addParameter('format', 'json')

        when:
        webRequest.params.remove('format')

        then:
        !webRequest.hasParameter('format')
    }

    void 'a parameter that was added to the original params is found, as the params are created from them'() {
        when:
        webRequest.originalParams.format = 'json'

        then:
        webRequest.hasParameter('format')
        webRequest.params.format == 'json'
    }
}
