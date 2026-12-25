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
package org.grails.plugins.testing

import spock.lang.Specification

import grails.converters.JSON

/** A test that sends a second body on the same request, as a feature making two calls does, is read that body. */
class GrailsMockHttpServletRequestNewBodySpec extends Specification {

    GrailsMockHttpServletRequest request = new GrailsMockHttpServletRequest()

    void 'a second json body is the one request.JSON reads'() {
        given:
        request.json = '{"name": "first"}'
        assert request.JSON.name == 'first'

        when:
        request.json = '{"name": "second"}'

        then:
        request.JSON.name == 'second'
    }

    void 'a second json body is the one JSON.parse(request) reads, as a controller binding the body does'() {
        given:
        request.json = '{"name": "first"}'
        assert JSON.parse(request).name == 'first'

        when:
        request.json = '{"name": "second"}'

        then:
        JSON.parse(request).name == 'second'
    }

    void 'new content drops the xml parsed from the old, here and in the request attribute XML.parse keeps it in'() {
        given: 'xml parsed from the first body, as request.XML and XML.parse(request) keep it (grails-xml is optional here)'
        request.@cachedXml = 'parsed from the first body'
        request.setAttribute('org.codehaus.groovy.grails.CACHED_XML_REQUEST_CONTENT', 'parsed from the first body')

        when:
        request.xml = '<book><title>second</title></book>'

        then:
        request.@cachedXml == null
        request.getAttribute('org.codehaus.groovy.grails.CACHED_XML_REQUEST_CONTENT') == null
    }

    void 'new content is what the input stream reads, after the first was read'() {
        given:
        request.content = 'first'.bytes
        assert request.inputStream.text == 'first'

        when:
        request.content = 'second'.bytes

        then:
        request.inputStream.text == 'second'
    }
}
