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

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockServletContext
import org.springframework.validation.MapBindingResult
import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Specification

import grails.web.mvc.FlashScope
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Requests sharing a session share one flash scope, so whatever an earlier request obtained from it
 * must not be able to reach the state of a later request.
 */
class FlashScopeRequestIsolationSpec extends Specification {

    MockServletContext servletContext = new MockServletContext()
    MockHttpSession session = new MockHttpSession(servletContext)
    DefaultGrailsApplicationAttributes attributes = new DefaultGrailsApplicationAttributes(servletContext)

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'a late write through flash.now of an earlier request does not reach the next request when #scenario'() {
        given: 'a request that keeps hold of its flash.now'
        FlashScope flashA = beginRequest()
        Map requestANow = flashA.now
        requestANow.note = 'fromA'
        if (queued) {
            flashA.queued = queued
        }

        when: 'the next request of the session sets its own value'
        FlashScope flashB = beginRequest()
        flashB.now.note = 'fromB'

        and: 'the earlier request writes late'
        requestANow.note = 'staleA'

        then:
        flashB.is(flashA)
        flashB.now.note == 'fromB'
        flashB.note == 'fromB'
        flashB.queued == queued

        where:
        scenario                    | queued
        'nothing is queued'         | null
        'a flash message is queued' | 'fromA'
    }

    void 'flash.now is detached again for every request that obtained it when nothing is queued'() {
        given: 'a request following one whose flash.now was already detached'
        beginRequest().now.note = 'fromA'
        Map requestBNow = beginRequest().now

        when:
        FlashScope flashC = beginRequest()
        requestBNow.note = 'staleB'

        then:
        flashC.isEmpty()
        flashC.note == null
    }

    void 'a late write through a flash entry of an earlier request does not reach the next request'() {
        given: 'a request that keeps hold of the entry of a message flashed to it'
        beginRequest().note = 'flashed'
        Map.Entry<String, Object> requestAEntry = beginRequest().entrySet().first()

        when:
        FlashScope flashB = beginRequest()
        requestAEntry.value = 'staleA'

        then:
        flashB.isEmpty()
        flashB.note == null
    }

    void 'a retained now map cannot write into the redirected request after passivation with queued=#queued'() {
        given:
        def flash = new GrailsFlashScope(false)
        Map original = flash.now
        original.failure = new IllegalArgumentException('local')
        def errors = new MapBindingResult([title: ''], 'book')
        errors.rejectValue('title', 'required')
        original.errors = errors
        if (queued) {
            flash.notice = 'saved'
        }

        when:
        def bytes = new ByteArrayOutputStream()
        bytes.withObjectOutputStream { it.writeObject([flash, original]) }
        def state = new ByteArrayInputStream(bytes.toByteArray()).withObjectInputStream(GrailsFlashScope.classLoader) {
            it.readObject()
        }
        GrailsFlashScope restored = state[0]
        Map earlier = state[1]
        restored.next()
        restored.now.status = 'current'
        earlier.status = 'late'

        then:
        restored.status == 'current'
        restored.failure == null
        restored.errors == null
        restored.notice == (queued ? 'saved' : null)

        when:
        restored.next()

        then:
        restored.isEmpty()

        where:
        queued << [false, true]
    }

    /**
     * Begins a request in the shared session the way the Grails web request filter does.
     */
    private FlashScope beginRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest(servletContext)
        request.session = session
        RequestContextHolder.setRequestAttributes(new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext))
        FlashScope flash = attributes.getFlashScope(request)
        flash.next()
        flash
    }
}
