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

/**
 * A test that sends a second body on the same request, as a feature making two calls does, is read that body.
 * XML bodies ({@code request.XML} and {@code XML.parse(request)}) are verified in {@code grails-xml},
 * where the optional XML module is on the runtime classpath.
 */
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
