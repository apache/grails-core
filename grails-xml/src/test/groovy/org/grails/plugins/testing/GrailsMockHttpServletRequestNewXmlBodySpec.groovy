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

import grails.converters.XML

/** A test that sends a second XML body on the same request is read that body through {@code request.XML} and {@code XML.parse}. */
class GrailsMockHttpServletRequestNewXmlBodySpec extends Specification {

    GrailsMockHttpServletRequest request = new GrailsMockHttpServletRequest().tap {
        method = 'POST'
    }

    void 'a second xml body is the one request.XML reads'() {
        given:
        request.xml = '<book><title>first</title></book>'
        assert request.XML.title.text() == 'first'

        when:
        request.xml = '<book><title>second</title></book>'

        then:
        request.XML.title.text() == 'second'
    }

    void 'a second xml body is the one XML.parse(request) reads, as a controller binding the body does'() {
        given:
        request.xml = '<book><title>first</title></book>'
        assert XML.parse(request).title.text() == 'first'

        when:
        request.xml = '<book><title>second</title></book>'

        then:
        XML.parse(request).title.text() == 'second'
    }
}
