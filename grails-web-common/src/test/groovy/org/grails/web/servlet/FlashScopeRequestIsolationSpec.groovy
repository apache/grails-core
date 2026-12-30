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

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import groovy.transform.CompileStatic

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

    void 'flash.now obtained on another thread is detached by the next request when #scenario'() {
        given:
        ExecutorService executor = Executors.newSingleThreadExecutor()
        FlashScope flash = beginRequest()

        when: 'another thread obtains flash.now, and writes to it once the next request has begun'
        Map obtained = executor.submit({ flash.now } as Callable<Map>).get(10, TimeUnit.SECONDS)
        if (queued) {
            flash.queued = queued
        }
        beginRequest()
        executor.submit({ obtained.note = 'late' } as Runnable).get(10, TimeUnit.SECONDS)

        then:
        flash.note == null
        flash.queued == queued

        cleanup:
        executor.shutdownNow()

        where:
        scenario                    | queued
        'nothing is queued'         | null
        'a flash message is queued' | 'fromA'
    }

    void 'flash.now obtained while a request begins is detached by the one after when #scenario'() {
        expect:
        new ConcurrentNowReader().countLeaks(1_000_000, 3_000, queued) == 0

        where:
        scenario                    | queued
        'nothing is queued'         | null
        'a flash message is queued' | 'fromA'
    }

    void 'the serialized form of the flash scope is the one sessions were stored with'() {
        when:
        def descriptor = ObjectStreamClass.lookup(GrailsFlashScope)

        then:
        descriptor.serialVersionUID == 1457772347769500476L
        descriptor.fields.collectEntries { [it.name, it.type] } == [
                current            : Map,
                next               : Map,
                registerWithSession: boolean
        ]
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

    /**
     * Obtains flash.now on one thread at the moment another begins a request, over and over. The threads hand over by
     * spinning, as the interleavings of interest are a few instructions wide, which a blocking hand-over never hits.
     */
    @CompileStatic
    private static class ConcurrentNowReader {

        private final GrailsFlashScope flash = new GrailsFlashScope(false)
        private volatile int started
        private volatile int finished
        private volatile boolean stopped
        private volatile Map obtained

        /**
         * @return how often a request saw what was written to a flash.now obtained before that request began
         */
        int countLeaks(int rounds, long maxMillis, String queued) {
            Thread reader = Thread.startDaemon('flash-now-reader') { obtainNowEachRound() }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMillis)
            int leaks = 0
            try {
                for (int round = 1; round <= rounds && System.nanoTime() < deadline; round++) {
                    flash.getNow()
                    if (queued != null) {
                        flash.put('queued', queued)
                    }
                    started = round
                    // Varies which of the two threads is ahead
                    for (int i = round & 31; i > 0; i--) {
                        Thread.onSpinWait()
                    }
                    flash.next()
                    while (finished != round) {
                        assert reader.alive
                        Thread.onSpinWait()
                    }

                    // A request that begins after both must not see what is written to the map obtained
                    flash.next()
                    obtained.put('note', 'late')
                    if (flash.get('note') != null) {
                        leaks++
                    }
                    flash.clear()
                }
            }
            finally {
                stopped = true
                reader.join(10_000)
            }
            leaks
        }

        private void obtainNowEachRound() {
            int round = 0
            while (!stopped) {
                if (started == round) {
                    Thread.onSpinWait()
                    continue
                }
                round = started
                obtained = flash.getNow()
                finished = round
            }
        }
    }
}
