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
package org.grails.web.servlet

import spock.lang.Specification

class GrailsFlashScopeSpec extends Specification {

    void 'Test accessing flash.now as a property'() {
        given:
        def flash = new GrailsFlashScope()

        when:
        flash.now.title = 'Grails'

        then:
        'Grails' == flash.now.title
    }

    void 'advancing with nothing flashed drops what was available to the previous request'() {
        given:
        def flash = new GrailsFlashScope(false)
        flash.put('message', 'saved')

        when:
        flash.next()

        then:
        flash.get('message') == 'saved'

        when: 'the following request flashed nothing'
        flash.now.title = 'Grails'
        flash.next()

        then:
        flash.isEmpty()
        flash.now.isEmpty()
        flash.get('message') == null
    }

    void 'what is flashed after a request that flashed nothing is carried over to the next one'() {
        given:
        def flash = new GrailsFlashScope(false)
        flash.next()

        when:
        flash.put('message', 'saved')
        flash.next()

        then:
        flash.now.message == 'saved'
        flash.size() == 1
    }
}
