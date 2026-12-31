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
import org.springframework.mock.web.MockMultipartFile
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

    void 'a request with only the parameter "#parameter" has "#name": #expected, before and after the params are read'() {
        given:
        request.addParameter(parameter, 'json')

        when:
        def before = webRequest.hasParameter(name)
        def value = webRequest.params.get(name)

        then:
        before == expected
        (value != null) == expected
        webRequest.hasParameter(name) == expected

        where:
        parameter         | name          || expected
        'format.name'     | 'format'      || true
        'format.name'     | 'format.name' || true
        'format.name'     | 'name'        || false
        'format.name'     | 'form'        || false
        'format.name'     | 'formatted'   || false
        'format.name.ext' | 'format'      || true
        'format.name.ext' | 'format.name' || false
        'format.'         | 'format'      || true
        '_format.name'    | 'format'      || true
        '_format.name'    | '_format'     || false
        '__format.name'   | 'format'      || false
        '__format.name'   | '_format'     || true
        '_format'         | 'format'      || false
        'formatted.name'  | 'format'      || false
        'my.format.name'  | 'format'      || false
        '.format'         | 'format'      || false
        '.format'         | ''            || true
        '_.format'        | ''            || true
        '_.format'        | '_'           || false
    }

    void 'a parameter with #description is answered as the params answer it'() {
        given:
        request.setParameter('format', values as String[])

        when:
        def before = webRequest.hasParameter('format')
        def value = webRequest.params.get('format')

        then:
        before == expected
        (value != null) == expected
        webRequest.hasParameter('format') == expected

        where:
        description      | values          || expected
        'no values'      | []              || true
        'several values' | ['json', 'xml'] || true
        'a null value'   | [null]          || false
    }

    void 'a null value is answered as the params answer it for the parameters #parameters'() {
        given:
        parameters.each { name, value -> request.setParameter(name, [value] as String[]) }

        when:
        def before = webRequest.hasParameter('format')
        def value = webRequest.params.get('format')

        then:
        before == expected
        (value != null) == expected
        webRequest.hasParameter('format') == expected

        where:
        parameters                                                   || expected
        ['format.name': 'json', 'format': null]                      || false
        ['_format.name': 'json', 'format': null]                     || false
        ['format': null, 'format.name': 'json']                      || true
        ['format.name': 'json', 'format': null, 'format.ext': 'xml'] || true
        ['format.name': 'json', 'format': 'xml']                     || true
        ['format.name': null]                                        || true
        ['format.name': 'json', 'other': null]                       || true
    }

    void 'a null value is answered as the params answer it for the parameters #parameters, text fields #textFields and files #files'() {
        given:
        def multipartRequest = new MockMultipartHttpServletRequest()
        parameters.each { name, value -> request.setParameter(name, [value] as String[]) }
        textFields.each { name, value -> multipartRequest.setParameter(name, [value] as String[]) }
        files.each { multipartRequest.addFile(new MockMultipartFile(it, 'content'.bytes)) }
        request.setAttribute(WebUtils.MULTIPART_HTTP_SERVLET_REQUEST_ATTRIBUTE, multipartRequest)

        when:
        def before = webRequest.hasParameter('format')
        def value = webRequest.params.get('format')

        then:
        before == expected
        (value != null) == expected
        webRequest.hasParameter('format') == expected

        where:
        parameters                              | textFields              | files           || expected
        ['format': null]                        | ['format': 'json']      | []              || false
        ['format': null]                        | ['format': 'json']      | ['other']       || false
        ['format': null]                        | ['other': 'value']      | ['format']      || true
        ['format': null]                        | ['format.name': 'json'] | []              || true
        ['format': null]                        | [:]                     | ['format.name'] || true
        ['format.name': 'json']                 | ['format': null]        | []              || false
        ['format.name': 'json']                 | ['format': null]        | ['format']      || true
        ['format.name': 'json', 'format': null] | ['format.name': 'xml']  | ['format.name'] || false
        [:]                                     | ['format': null]        | ['format.name'] || true
        [:]                                     | ['format': null]        | []              || false
    }

    void 'asking for the prefix of a nested parameter does not create the params'() {
        given:
        request.addParameter('format.name', 'json')

        when: 'a parameter is added after asking'
        def before = webRequest.hasParameter('format')
        request.addParameter('format.version', '2.0')

        then: 'the params are read from the request as it is now'
        before
        webRequest.params.format.name == 'json'
        webRequest.params.format.version == '2.0'
    }

    void 'the #kind "#name" of the resolved multipart request is found as "format", before and after the params are read'() {
        given:
        def multipartRequest = new MockMultipartHttpServletRequest()
        if (kind == 'file') {
            multipartRequest.addFile(new MockMultipartFile(name, 'content'.bytes))
        }
        else {
            multipartRequest.addParameter(name, 'json')
        }
        request.setAttribute(WebUtils.MULTIPART_HTTP_SERVLET_REQUEST_ATTRIBUTE, multipartRequest)

        when: 'a parameter is added after asking'
        def before = webRequest.hasParameter('format')
        def otherBefore = webRequest.hasParameter('other')
        multipartRequest.addParameter('late', 'value')

        then: 'asking did not create the params'
        before
        !otherBefore
        webRequest.params.late == 'value'

        and:
        webRequest.params.format != null
        webRequest.hasParameter('format')
        !webRequest.hasParameter('other')

        where:
        kind         | name
        'text field' | 'format.name'
        'file'       | 'format.name'
        'file'       | 'format'
    }

    void 'an uploaded file is found where the request itself is the multipart request'() {
        given:
        def multipartRequest = new MockMultipartHttpServletRequest(servletContext)
        multipartRequest.addFile(new MockMultipartFile('format', 'content'.bytes))
        def webRequest = new GrailsWebRequest(multipartRequest, new MockHttpServletResponse(), servletContext)

        expect:
        webRequest.hasParameter('format')
        webRequest.params.format != null
        webRequest.hasParameter('format')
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
