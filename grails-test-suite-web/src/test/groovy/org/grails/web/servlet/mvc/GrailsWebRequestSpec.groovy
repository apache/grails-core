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

import jakarta.servlet.ServletContext
import jakarta.servlet.http.HttpServletRequestWrapper

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.support.StaticWebApplicationContext

import org.grails.web.util.GrailsApplicationAttributes

import spock.lang.Issue
import spock.lang.Specification

class GrailsWebRequestSpec extends Specification {

    MockServletContext servletContext = new MockServletContext()

    void 'the application attributes are resolved once per servlet context, not once per request'() {
        given: 'a servlet context bound to an application context'
        def applicationContext = applicationContext()

        when: 'several requests are handled, as they would be at runtime'
        def first = newWebRequest()
        def second = newWebRequest()
        def third = newWebRequest()

        then: 'they share one attributes instance, so the beans it caches survive between requests'
        first.attributes.is(second.attributes)
        second.attributes.is(third.attributes)

        and: 'and it is the one resolved against the current application context'
        first.attributes.applicationContext.is(applicationContext)
    }

    void 'the application attributes are rebuilt when the application context is replaced'() {
        given: 'a request handled against one application context'
        applicationContext()
        def before = newWebRequest().attributes

        when: 'the context is replaced, as it is between tests or after a restart'
        def replacement = applicationContext()
        def after = newWebRequest().attributes

        then: 'a stale attributes instance is not served'
        !after.is(before)
        after.applicationContext.is(replacement)
    }

    void 'a null servlet context still yields usable attributes'() {
        expect: 'no caching is attempted, and construction does not blow up'
        new GrailsWebRequest(new MockHttpServletRequest(), new MockHttpServletResponse(),
                (ServletContext) null).attributes != null
    }

    void 'the current request is an alias for the request the web request was built with'() {
        given: 'a request already wrapped by a filter, as the outermost request usually is'
        def wrapped = new HttpServletRequestWrapper(new MockHttpServletRequest(servletContext))

        when: 'a web request is bound to it'
        def webRequest = new GrailsWebRequest(wrapped, new MockHttpServletResponse(), servletContext)

        then: 'the wrapper is what both accessors hand back'
        webRequest.getRequest().is(wrapped)
        webRequest.getCurrentRequest().is(wrapped)
    }

    void 'resolving a multipart request no longer substitutes the request Grails exposes'() {
        given: 'a web request bound to an ordinary request'
        def request = new MockHttpServletRequest(servletContext)
        def webRequest = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)
        webRequest.params.put('name', 'unresolved')

        when: 'the dispatcher reports that multipart resolution has happened'
        webRequest.multipartRequestResolved()

        then: 'only the cached params are discarded - the request itself is untouched'
        webRequest.getRequest().is(request)
        webRequest.getCurrentRequest().is(request)
        !webRequest.params.containsKey('name')
    }

    void 'the two request accessors answer with the same object'() {
        given: 'getCurrentRequest used to hand back the resolved multipart request instead'
        def webRequest = newWebRequest()

        expect: 'that substitution is gone, so either accessor may be called'
        webRequest.getCurrentRequest().is(webRequest.getRequest())
    }

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'lookup finds the bound web request until it is detached'() {
        given:
        boolean detached = false
        GrailsWebRequest webRequest = new GrailsWebRequest(new MockHttpServletRequest(servletContext),
                new MockHttpServletResponse(), servletContext) {
            @Override
            protected boolean isDetached() {
                return detached
            }
        }
        RequestContextHolder.requestAttributes = webRequest

        expect:
        GrailsWebRequest.lookup().is(webRequest)

        when: 'the request it stands for completes while it is still bound, as for a task that outlives it'
        detached = true

        then: 'code that runs on finds no web request, as outside a request'
        GrailsWebRequest.lookup() == null
        RequestContextHolder.requestAttributes.is(webRequest)
    }

    void 'looking up the web request of a request finds the one bound to the thread for that very request'() {
        given: 'a request that holds the web request of another thread, as one processed alongside a task does'
        def request = new MockHttpServletRequest(servletContext)
        def stored = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)
        request.setAttribute(GrailsApplicationAttributes.WEB_REQUEST, stored)
        def bound = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)
        RequestContextHolder.setRequestAttributes(bound)

        expect: 'this thread finds its own web request from the request'
        GrailsWebRequest.lookup(request).is(bound)

        and: 'from a wrapper of the request, however deep, such as the multipart request the dispatcher resolves'
        GrailsWebRequest.lookup(new HttpServletRequestWrapper(request)).is(bound)
        GrailsWebRequest.lookup(new HttpServletRequestWrapper(new HttpServletRequestWrapper(request))).is(bound)

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'looking up the web request of a request a thread bound to a wrapper of it finds the one bound to the thread'() {
        given: 'a web request built with a wrapper of the request, as the outermost request usually is'
        def request = new MockHttpServletRequest(servletContext)
        def wrapper = new HttpServletRequestWrapper(request)
        def stored = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)
        request.setAttribute(GrailsApplicationAttributes.WEB_REQUEST, stored)
        def bound = new GrailsWebRequest(wrapper, new MockHttpServletResponse(), servletContext)
        RequestContextHolder.setRequestAttributes(bound)

        expect: 'the request it wraps finds it too'
        GrailsWebRequest.lookup(request).is(bound)

        and: 'another wrapper of that request is still the same request'
        GrailsWebRequest.lookup(new HttpServletRequestWrapper(request)).is(bound)

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'looking up the web request of another request finds the one stored on it'() {
        given: 'a thread bound to the web request of one request'
        def bound = newWebRequest()
        RequestContextHolder.setRequestAttributes(bound)

        and: 'another request, such as the request of a forward, that holds a web request of its own'
        def other = new MockHttpServletRequest(servletContext)
        def stored = new GrailsWebRequest(other, new MockHttpServletResponse(), servletContext)
        other.setAttribute(GrailsApplicationAttributes.WEB_REQUEST, stored)

        expect:
        GrailsWebRequest.lookup(other).is(stored)

        and: 'a request without one falls back to the web request bound to the thread'
        GrailsWebRequest.lookup(new MockHttpServletRequest(servletContext)).is(bound)

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'looking up the web request of a request outside any web request finds the one stored on it'() {
        given:
        def request = new MockHttpServletRequest(servletContext)
        def stored = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)
        request.setAttribute(GrailsApplicationAttributes.WEB_REQUEST, stored)

        expect:
        GrailsWebRequest.lookup(request).is(stored)
        GrailsWebRequest.lookup(new MockHttpServletRequest(servletContext)) == null
    }

    void 'a web request created from another shares its encoding state registry, without reading the request'() {
        given: 'the web request of a request that can no longer be read once the container has recycled it, as with Tomcat'
        boolean recycled = false
        def request = new MockHttpServletRequest(servletContext) {
            @Override
            Object getAttribute(String name) {
                if (recycled) {
                    throw new IllegalStateException('The request object has been recycled and is no longer associated with this facade')
                }
                return super.getAttribute(name)
            }
        }
        def other = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)

        when: 'a subclass creates a web request from it once the request has been recycled, as the web request of a task is'
        recycled = true
        def webRequest = new GrailsWebRequest(other) {}

        then:
        webRequest.encodingStateRegistry.is(other.encodingStateRegistry)
        webRequest.currentRequest.is(request)
        webRequest.currentResponse.is(other.currentResponse)
        webRequest.attributes.is(other.attributes)
    }

    void 'a web request created from another takes the encoding state registry of the other, not that of the web request the request holds'() {
        given: 'a web request of a request, such as that of a task, and another one that the request holds'
        def request = new MockHttpServletRequest(servletContext)
        def other = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)
        def stored = new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext)
        request.setAttribute(GrailsApplicationAttributes.WEB_REQUEST, stored)

        expect: 'a web request created from the request takes the registry of the web request the request holds'
        new GrailsWebRequest(request, new MockHttpServletResponse(), servletContext).encodingStateRegistry.is(stored.encodingStateRegistry)
        !other.encodingStateRegistry.is(stored.encodingStateRegistry)

        when: 'a subclass creates a web request from the other one'
        def webRequest = new GrailsWebRequest(other) {}

        then: 'it takes the registry of that one'
        webRequest.encodingStateRegistry.is(other.encodingStateRegistry)
    }

    private GrailsWebRequest newWebRequest() {
        new GrailsWebRequest(new MockHttpServletRequest(servletContext), new MockHttpServletResponse(), servletContext)
    }

    private StaticWebApplicationContext applicationContext() {
        def applicationContext = new StaticWebApplicationContext()
        applicationContext.servletContext = servletContext
        applicationContext.refresh()
        servletContext.setAttribute(GrailsApplicationAttributes.APPLICATION_CONTEXT, applicationContext)
        applicationContext
    }
}
