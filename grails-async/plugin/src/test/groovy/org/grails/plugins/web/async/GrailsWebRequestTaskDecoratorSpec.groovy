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
package org.grails.plugins.web.async

import java.lang.ref.WeakReference
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import jakarta.servlet.AsyncContext
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.ServletOutputStream
import jakarta.servlet.ServletRequestEvent
import jakarta.servlet.WriteListener
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import jakarta.servlet.http.Part

import org.springframework.mock.web.DelegatingServletInputStream
import org.springframework.mock.web.DelegatingServletOutputStream
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.util.ContentCachingRequestWrapper

import grails.async.web.AsyncController
import grails.async.web.WebPromises
import grails.util.GrailsWebMockUtil
import grails.web.mime.MimeType
import grails.web.mime.MimeTypeUtils
import org.grails.async.factory.future.CachedThreadPoolPromiseFactory
import org.grails.async.factory.future.CompletableFuturePromise
import org.grails.plugins.web.async.mvc.AsyncActionResultTransformer
import org.grails.web.mime.DefaultMimeTypeResolver
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.GrailsApplicationAttributes
import spock.lang.Issue
import spock.lang.Specification

class GrailsWebRequestTaskDecoratorSpec extends Specification {

    private static final String COMPLETED = 'The request has completed, so a task that outlives it can no longer use its'

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'propagates and then clears the current Grails web request'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            assert GrailsWebRequest.lookup().currentRequest.request.is(original.currentRequest)
            assert !GrailsWebRequest.lookup().is(original)
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then:
        GrailsWebRequest.lookup() == null
    }

    void 'a task leaves the request thread finding its own web request on the request'() {
        given: 'a request being processed, and a task of it that runs on another thread'
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        HttpServletRequest request = original.currentRequest
        // Stands for the multipart request the dispatcher wraps the request in, which finds the web request
        // through the request attribute
        HttpServletRequest wrapper = new HttpServletRequestWrapper(request)
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {}

        when:
        runOnAnotherThread(decorated)

        then: 'the request still holds the request thread web request'
        request.getAttribute(GrailsApplicationAttributes.WEB_REQUEST).is(original)
        GrailsWebRequest.lookup(request).is(original)
        GrailsWebRequest.lookup(wrapper).is(original)
        GrailsWebRequest.lookup().is(original)
    }

    void 'the request thread web request keeps its state once a task of the request has run'() {
        given: 'params the request thread read before the dispatcher resolved the multipart request'
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        original.params.put('name', 'unresolved')
        HttpServletRequest multipart = new HttpServletRequestWrapper(original.currentRequest)
        runOnAnotherThread(new GrailsWebRequestTaskDecorator().decorate {})

        when: 'the dispatcher reports the multipart request it resolved, as it does after the filters'
        GrailsWebRequest.lookup(multipart).multipartRequestResolved()

        then: 'the params of the request thread are rebuilt, not those of the task'
        !original.params.containsKey('name')
    }

    void 'a task finds its own web request from the request while the request thread is processing it'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        HttpServletRequest request = original.currentRequest
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.bound = GrailsWebRequest.lookup()
            seen.fromRequest = GrailsWebRequest.lookup(request)
        }

        when:
        runOnAnotherThread(decorated)

        then: 'the task is bound to a web request of its own, which it finds from the request it was given'
        !seen.bound.is(original)
        seen.fromRequest.is(seen.bound)
    }

    void 'a task finds its own web request from a wrapper of its request, so its params stay its own'() {
        given: 'a request whose params the request thread has read'
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        HttpServletRequest request = original.currentRequest
        original.params.put('id', 'request')
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            // As data binding looks the web request up from the request it binds, which can be a wrapper
            GrailsWebRequest found = GrailsWebRequest.lookup(new HttpServletRequestWrapper(request))
            found.params.put('id', 'task')
            seen.found = found
            seen.bound = GrailsWebRequest.lookup()
        }

        when:
        runOnAnotherThread(decorated)

        then: 'the task wrote to its own params'
        seen.found.is(seen.bound)
        seen.bound.params.id == 'task'

        and: 'the request thread keeps its own'
        original.params.id == 'request'
    }

    void 'a task given a wrapper of the request finds its own web request from the request it wraps'() {
        given: 'a web request bound to a wrapper of the request, as a filter inside the web request filter makes'
        MockHttpServletRequest request = new MockHttpServletRequest(new MockServletContext())
        HttpServletRequestWrapper wrapper = new HttpServletRequestWrapper(request)
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), request,
                new MockHttpServletResponse())
        GrailsWebRequest wrapped = new GrailsWebRequest(wrapper, original.currentResponse, original.attributes)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate({
            seen.bound = GrailsWebRequest.lookup()
            seen.fromRequest = GrailsWebRequest.lookup(request)
        } as Runnable, wrapped)

        when:
        runOnAnotherThread(decorated)

        then: 'the task is given a wrapper of the wrapper it was started with'
        seen.bound.currentRequest.request.is(wrapper)
        seen.fromRequest.is(seen.bound)
    }

    void 'checked failures retain their identity and restore the previous context'() {
        given:
        def previous = GrailsWebMockUtil.bindMockWebRequest()
        def failure = new IOException('io')
        Runnable work = () -> { throw failure }
        def decorated = new GrailsWebRequestTaskDecorator().decorate(work)

        when:
        decorated.run()

        then:
        def observed = thrown(IOException)
        observed.is(failure)
        GrailsWebRequest.lookup().is(previous)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'while the request is live a task calls the request and response it was started during, and unwrapping them finds them'() {
        given:
        MockHttpServletRequest live = new MockHttpServletRequest('POST', '/books/save')
        live.addParameter('title', 'Grails')
        live.setAttribute('model', 'books')
        ContentCachingRequestWrapper wrapped = new ContentCachingRequestWrapper(live, 1024)
        MockHttpServletResponse liveResponse = new MockHttpServletResponse()
        GrailsWebRequest bound = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, liveResponse)
        GrailsWebRequest original = new GrailsWebRequest(wrapped, liveResponse, bound.attributes)
        RequestContextHolder.requestAttributes = original

        and:
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            HttpServletResponse response = GrailsWebRequest.lookup().currentResponse
            seen.title = request.getParameter('title')
            seen.model = request.getAttribute('model')
            request.setAttribute('task', 'ran')
            response.setHeader('X-Task', 'ran')
            seen.cachingWrapper = org.springframework.web.util.WebUtils.getNativeRequest(request, ContentCachingRequestWrapper)
            seen.mock = org.springframework.web.util.WebUtils.getNativeRequest(request, MockHttpServletRequest)
            seen.mockResponse = org.springframework.web.util.WebUtils.getNativeResponse(response, MockHttpServletResponse)
            seen.wrapperFor = request.isWrapperFor(live) && request.isWrapperFor(MockHttpServletRequest)
            seen.responseWrapperFor = response.isWrapperFor(liveResponse) && response.isWrapperFor(MockHttpServletResponse)
        }

        when:
        decorated.run()

        then:
        seen.title == 'Grails'
        seen.model == 'books'
        live.getAttribute('task') == 'ran'
        liveResponse.getHeader('X-Task') == 'ran'
        seen.cachingWrapper.is(wrapped)
        seen.mock.is(live)
        seen.mockResponse.is(liveResponse)
        seen.wrapperFor
        seen.responseWrapperFor

        and: 'the request keeps its own web request, which the container uses after the tasks are detached'
        live.getAttribute(GrailsApplicationAttributes.WEB_REQUEST).is(bound)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'once the request has completed, a task no longer finds a web request, and what it took from the request throws'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        MockHttpServletRequest live = (MockHttpServletRequest) original.currentRequest
        live.setAttribute('model', 'books')
        CountDownLatch started = new CountDownLatch(1)
        CountDownLatch completed = new CountDownLatch(1)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            HttpServletRequest request = webRequest.currentRequest
            HttpServletResponse response = webRequest.currentResponse
            seen.live = request.getAttribute('model')
            started.countDown()
            completed.await(10, TimeUnit.SECONDS)
            seen.lookup = GrailsWebRequest.lookup()
            seen.lookupOfRequest = GrailsWebRequest.lookup(request)
            seen.attribute = failureOf { request.getAttribute('model') }
            seen.contentType = failureOf { response.contentType }
            seen.committed = failureOf { response.committed }
            seen.webRequestAttribute = failureOf { webRequest.getAttribute('model', 0) }
            seen.unwrapped = request.request
            seen.unwrappedResponse = response.response
            seen.unwrappedCall = failureOf { request.request.getAttribute('model') }
            seen.native = org.springframework.web.util.WebUtils.getNativeRequest(request, MockHttpServletRequest)
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        Thread task = Thread.start { decorated.run() }
        assert started.await(10, TimeUnit.SECONDS)
        original.requestCompleted()
        completed.countDown()
        task.join(10000)

        then:
        seen.live == 'books'
        seen.containsKey('lookup')
        seen.lookup == null
        seen.containsKey('lookupOfRequest')
        seen.lookupOfRequest == null
        [seen.attribute, seen.contentType, seen.committed, seen.webRequestAttribute, seen.unwrappedCall].every {
            it instanceof IllegalStateException && it.message.startsWith(COMPLETED)
        }
        seen.attribute.message == "$COMPLETED request"
        seen.contentType.message == "$COMPLETED response"
        !seen.unwrapped.is(live)
        !(seen.unwrappedResponse instanceof MockHttpServletResponse)
        seen.native == null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task that binds a map after the request completes resolves the format as code outside a request does'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        ((MockHttpServletRequest) original.currentRequest).contentType = 'application/json'

        and:
        MimeType resolved
        MimeType resolvedLive
        Runnable live = new GrailsWebRequestTaskDecorator().decorate {
            resolvedLive = MimeTypeUtils.resolveMimeType([name: 'Grails'], new DefaultMimeTypeResolver())
        }
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            resolved = MimeTypeUtils.resolveMimeType([name: 'Grails'], new DefaultMimeTypeResolver())
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        live.run()
        original.requestCompleted()
        decorated.run()

        then:
        resolvedLive == MimeType.JSON
        resolved == MimeType.ALL
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task that starts after the request has completed runs without a web request'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.lookup = GrailsWebRequest.lookup()
            seen.attributes = RequestContextHolder.requestAttributes
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        original.requestCompleted()
        decorated.run()

        then:
        seen.containsKey('lookup')
        seen.lookup == null
        seen.attributes == null
        ((MockHttpServletRequest) original.currentRequest).getAttribute(GrailsApplicationAttributes.WEB_REQUEST).is(original)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task started from a task has wrappers of its own of the request that task sees, and both are detached when the request completes'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        MockHttpServletRequest live = (MockHttpServletRequest) original.currentRequest
        HttpServletRequestWrapper forward = new HttpServletRequestWrapper(live)
        Map seen = [:]
        Runnable child
        Runnable parent = new GrailsWebRequestTaskDecorator().decorate {
            TaskRequest request = (TaskRequest) GrailsWebRequest.lookup().currentRequest
            seen.parentRequest = request
            // The container wraps the parent's request for a forward while the child is started
            request.request = forward
            child = new GrailsWebRequestTaskDecorator().decorate {
                seen.childRequest = GrailsWebRequest.lookup().currentRequest
                seen.childResponse = GrailsWebRequest.lookup().currentResponse
            }
            request.request = live
        }
        Runnable later
        RequestContextHolder.resetRequestAttributes()

        when:
        parent.run()
        child.run()

        then:
        seen.childRequest instanceof TaskRequest
        !seen.childRequest.is(seen.parentRequest)
        seen.childRequest.request.is(forward)
        seen.parentRequest.request.is(live)
        seen.childResponse instanceof TaskResponse
        seen.childResponse.response.is(original.currentResponse)

        when:
        original.requestCompleted()
        later = new GrailsWebRequestTaskDecorator().decorate({ seen.laterLookup = GrailsWebRequest.lookup() },
                new GrailsWebRequest((HttpServletRequest) seen.childRequest, original.currentResponse, original.attributes))
        later.run()

        then:
        failureOf { seen.childRequest.getAttribute('anything') }.message == "$COMPLETED request"
        failureOf { seen.parentRequest.getAttribute('anything') }.message == "$COMPLETED request"
        seen.containsKey('laterLookup')
        seen.laterLookup == null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the body stream, reader and response output a task took while the request was live throw once it has completed'() {
        given:
        MockHttpServletRequest live = new MockHttpServletRequest('POST', '/books/save')
        live.content = 'first line\nsecond line\n'.bytes
        MockHttpServletRequest liveForReader = new MockHttpServletRequest('POST', '/books/save')
        liveForReader.content = 'first line\nsecond line\n'.bytes
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        GrailsWebRequest other = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), liveForReader, new MockHttpServletResponse())

        and:
        Map taken = [:]
        Runnable streams = new GrailsWebRequestTaskDecorator().decorate({
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            HttpServletResponse response = GrailsWebRequest.lookup().currentResponse
            taken.stream = request.inputStream
            taken.sameStream = request.inputStream.is(taken.stream)
            taken.firstByte = ((ServletInputStream) taken.stream).read()
            taken.output = response.outputStream
            ((ServletOutputStream) taken.output).write('out'.bytes)
        }, original)
        Runnable readers = new GrailsWebRequestTaskDecorator().decorate({
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            HttpServletResponse response = GrailsWebRequest.lookup().currentResponse
            taken.reader = request.reader
            taken.firstLine = ((BufferedReader) taken.reader).readLine()
            taken.writer = response.writer
            ((PrintWriter) taken.writer).print('written')
            ((PrintWriter) taken.writer).flush()
        }, other)
        RequestContextHolder.resetRequestAttributes()

        when:
        streams.run()
        readers.run()
        original.requestCompleted()
        other.requestCompleted()

        then:
        taken.sameStream
        taken.firstByte == ('f' as char) as int
        taken.firstLine == 'first line'
        ((MockHttpServletResponse) original.currentResponse).contentAsString == 'out'
        ((MockHttpServletResponse) other.currentResponse).contentAsString == 'written'

        and: 'each throws once the request has completed'
        failureOf { ((ServletInputStream) taken.stream).read() }.message == "$COMPLETED request body"
        failureOf { ((ServletInputStream) taken.stream).close() }.message == "$COMPLETED request body"
        failureOf { ((BufferedReader) taken.reader).readLine() }.message == "$COMPLETED request body"
        failureOf { ((ServletOutputStream) taken.output).write(1) }.message == "$COMPLETED response output"
        failureOf { ((PrintWriter) taken.writer).print('late') }.message == "$COMPLETED response output"

        and: 'nothing more was read or written'
        live.inputStream.readAllBytes().length == 'irst line\nsecond line\n'.length()
        ((MockHttpServletResponse) other.currentResponse).contentAsString == 'written'
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'what the request returns that the container reuses is a snapshot, which stays readable after the request completes'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        MockHttpServletRequest live = (MockHttpServletRequest) original.currentRequest
        live.addParameter('title', 'Grails')
        live.addHeader('Accept', 'application/json')
        Map taken = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            taken.parameters = request.parameterMap
            taken.headerNames = request.headerNames
            taken.parameterNames = request.parameterNames
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()
        original.requestCompleted()
        live.removeAllParameters()
        live.removeHeader('Accept')

        then:
        taken.parameters.title == ['Grails'] as String[]
        Collections.list((Enumeration) taken.headerNames) == ['Accept']
        Collections.list((Enumeration) taken.parameterNames) == ['title']

        when:
        taken.parameters.put('other', ['x'] as String[])

        then:
        thrown(UnsupportedOperationException)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'nothing is read from the request as it completes, so a body or upload nothing read stays unread'() {
        given:
        ReadCountingRequest live = new ReadCountingRequest()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            GrailsWebRequest.lookup().currentRequest.getAttribute('anything')
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()
        original.requestCompleted()

        then:
        live.reads == []
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a call a task is making on the request finishes before the request completes, and the next one throws'() {
        given:
        BlockingRequest live = new BlockingRequest()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen.during = request.getAttribute('slow')
            seen.after = failureOf { request.getAttribute('slow') }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the request completes while the task is inside a call to it'
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start { original.requestCompleted() }
        waitUntilBlocked(completing)

        then: 'completing waits for the call'
        completing.alive

        when:
        live.release.countDown()
        completing.join(10000)
        task.join(10000)

        then:
        !completing.alive
        seen.during == 'slow value'
        seen.after.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a write a task is making to the response when the request completes finishes first, and the next one throws'() {
        given:
        BlockingResponse liveResponse = new BlockingResponse()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), new MockHttpServletRequest(), liveResponse)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            ServletOutputStream output = GrailsWebRequest.lookup().currentResponse.outputStream
            output.write('during'.bytes)
            seen.after = failureOf { output.write('after'.bytes) }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the request completes while the task is writing'
        Thread task = Thread.start { decorated.run() }
        assert liveResponse.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start { original.requestCompleted() }
        waitUntilBlocked(completing)

        then: 'completing waits for the write'
        completing.alive

        when:
        liveResponse.release.countDown()
        completing.join(10000)
        task.join(10000)

        then:
        !completing.alive
        liveResponse.contentAsString == 'during'
        seen.after.message == "$COMPLETED response output"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a write that fails while the request completes, which waits for it, reports its own failure'() {
        given:
        BlockingResponse liveResponse = new BlockingResponse()
        liveResponse.failure = new IOException('The client went away')
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), new MockHttpServletRequest(), liveResponse)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            ServletOutputStream output = GrailsWebRequest.lookup().currentResponse.outputStream
            seen.failure = failureOf { output.write('during'.bytes) }
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        Thread task = Thread.start { decorated.run() }
        assert liveResponse.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start { original.requestCompleted() }
        waitUntilBlocked(completing)
        liveResponse.release.countDown()
        completing.join(10000)
        task.join(10000)

        then:
        seen.failure.is(liveResponse.failure)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a read listener the container rejected leaves the body read under the lock, so a read is still waited for'() {
        given:
        BlockingBodyRequest live = new BlockingBodyRequest()
        live.rejectListener = true
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            ServletInputStream body = GrailsWebRequest.lookup().currentRequest.inputStream
            seen.rejected = failureOf { body.setReadListener(Mock(ReadListener)) }
            seen.during = body.read(new byte[4], 0, 4)
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start { original.requestCompleted() }
        waitUntilBlocked(completing)

        then: 'completing waits for the read'
        completing.alive

        when:
        live.release.countDown()
        completing.join(10000)
        task.join(10000)

        then:
        !completing.alive
        seen.rejected instanceof IllegalStateException
        seen.during == 4
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a read of the body a task is making when the request completes finishes first, and the next one throws'() {
        given:
        BlockingBodyRequest live = new BlockingBodyRequest()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            ServletInputStream body = GrailsWebRequest.lookup().currentRequest.inputStream
            seen.during = body.read(new byte[4], 0, 4)
            seen.after = failureOf { body.read() }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the request completes while the task is reading'
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start { original.requestCompleted() }
        waitUntilBlocked(completing)

        then: 'completing waits for the read'
        completing.alive

        when:
        live.release.countDown()
        completing.join(10000)
        task.join(10000)

        then:
        !completing.alive
        seen.during == 4
        seen.after.message == "$COMPLETED request body"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'once a read listener was set through a task stream, #call does not hold off the request completing'() {
        given:
        ListeningRequest live = new ListeningRequest()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            ServletInputStream body = GrailsWebRequest.lookup().currentRequest.inputStream
            body.setReadListener(Mock(ReadListener))
            // A nonblocking read asks whether more is ready, which the container answers on the connection's own
            // lock while another thread completes the request
            live.onCall = {
                Thread completing = Thread.start { original.requestCompleted() }
                completing.join(2000)
                live.completedInTime = !completing.alive
            }
            seen.failure = failureOf { calling.call(GrailsWebRequest.lookup().currentRequest, body) }
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then:
        live.completedInTime
        seen.failure.message == "$COMPLETED $failed"

        where:
        call                    | failed         | calling
        'reading the body'      | 'request body' | { HttpServletRequest request, ServletInputStream body -> body.read() }
        'reading the parts'     | 'request'      | { HttpServletRequest request, ServletInputStream body -> request.parts }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'completing the request gives up waiting, after the wait the listener was given, for a call that waits for what the completing thread holds, and the value that call then reads never reaches the task'() {
        given:
        Object containerLock = new Object()
        MockServletContext servletContext = new MockServletContext()
        LockingRequest live = new LockingRequest(containerLock)
        live.setAttribute('locked', 'this request')
        TaskRequestListener listener = new TaskRequestListener(Duration.ofMillis(500))
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen.during = failureOf { seen.value = request.getAttribute('locked') }
            seen.after = failureOf { request.getAttribute('locked') }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the container completes the request holding a lock a call the task is making waits for, and then reuses the request object for the next request'
        Thread completing = Thread.start {
            synchronized (containerLock) {
                live.held.countDown()
                assert live.entered.await(10, TimeUnit.SECONDS)
                listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
                live.clearAttributes()
                live.setAttribute('locked', 'the next request')
            }
        }
        assert live.held.await(10, TimeUnit.SECONDS)
        Thread task = Thread.start { decorated.run() }
        completing.join(10000)
        task.join(10000)

        then: 'completing went on after the wait, and the call, which then read the next request, failed instead'
        !completing.alive
        !task.alive
        live.read == 'the next request'
        seen.during.message == "$COMPLETED request"
        !seen.containsKey('value')
        seen.after.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'what #getter returns as the request completes without waiting for the call never reaches the task, which does not keep the live one'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        BlockingStreams blocking = new BlockingStreams()
        BlockingStreamRequest live = new BlockingStreamRequest(blocking)
        TaskRequestListener listener = new TaskRequestListener(Duration.ofMillis(500))
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new BlockingStreamResponse(blocking))
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.request = GrailsWebRequest.lookup().currentRequest
            seen.response = GrailsWebRequest.lookup().currentResponse
            seen.got = failureOf { seen.stream = seen[target]."$getter"() }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the request completes, giving up waiting for the call, and then the call returns'
        Thread task = Thread.start { decorated.run() }
        assert blocking.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start {
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        completing.join(5000)
        assert !completing.alive
        blocking.release.countDown()
        task.join(10000)
        for (int i = 0; i < 50 && blocking.returned.get() != null; i++) {
            System.gc()
            Thread.sleep(20)
        }

        then: 'the call fails instead of giving the task what it returned, and its request and response do not keep it'
        !task.alive
        blocking.calls == 1
        seen.request != null && seen.response != null
        seen.got.message == "$COMPLETED $target"
        !seen.containsKey('stream')
        blocking.returned.get() == null

        where:
        getter            | target
        'getInputStream'  | 'request'
        'getReader'       | 'request'
        'getOutputStream' | 'response'
        'getWriter'       | 'response'
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task started once asynchronous processing has begun is detached as it completes, even when it completes before the dispatch ends'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        live.startAsync()
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()

        expect:
        taskRequest.getAttribute('anything') == null

        when: 'the asynchronous processing completes, before the container is done with the request'
        live.asyncContext.complete()

        then:
        failureOf { taskRequest.getAttribute('anything') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'with the listener, a request completes when the container is done with it, not when a forward completes its web request'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()
        live.setAttribute('stage', 'after the forward')

        when: 'the web request completes as a forward returns'
        original.requestCompleted()

        then:
        taskRequest.getAttribute('stage') == 'after the forward'

        when: 'the container is done with the request'
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))

        then:
        failureOf { taskRequest.getAttribute('stage') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a request processed asynchronously completes once its asynchronous processing completes'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()
        live.startAsync()

        when: 'the dispatch ends with asynchronous processing started'
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        live.setAttribute('stage', 'async')

        then:
        taskRequest.getAttribute('stage') == 'async'

        when:
        live.asyncContext.complete()

        then:
        failureOf { taskRequest.getAttribute('stage') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a request whose asynchronous processing completed before the dispatch ended completes once the container recycles it, which #recycling'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        RecyclableRequest live = new RecyclableRequest()
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        HttpServletRequest taskRequest
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        Runnable later = new GrailsWebRequestTaskDecorator().decorate {
            seen.lookup = GrailsWebRequest.lookup()
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()

        when: 'the asynchronous processing is started and completed before the dispatch ends, and the container tells the listener afterwards while still reporting it as started, as Tomcat does'
        live.startAsync()
        live.asyncContext.complete()
        live.asyncStarted = true
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        live.setAttribute('stage', 'completing')

        then: 'until the container recycles the request, the task still reaches it'
        taskRequest.getAttribute('stage') == 'completing'

        when:
        recycle.call(live)
        later.run()

        then:
        failureOf { taskRequest.getAttribute('stage') }.message == "$COMPLETED request"
        seen.containsKey('lookup')
        seen.lookup == null

        where:
        recycling                     | recycle
        'clears its attributes'       | { RecyclableRequest request -> request.clearAttributes() }
        'throws as its facade does'   | { RecyclableRequest request -> request.recycled = true }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the work of a third-party promise factory that runs once the container reused the request object for the next request does not reach that request'() {
        given: 'a request, with the listener the plugin registers'
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        CachedThreadPoolPromiseFactory factory = new CachedThreadPoolPromiseFactory()
        WebPromises.promiseFactory = factory
        Map seen = [:]

        when: 'a promise is created, which decorates its work as the factory does, and its work is queued'
        Closure<Object> queued = factory.applyDecorators({
            GrailsWebRequest found = GrailsWebRequest.lookup()
            seen.lookup = found
            seen.owner = found?.currentRequest?.getAttribute('owner')
            return 'ran'
        }, null)

        and: 'the request completes, and the container reuses the request object for the next request'
        original.requestCompleted()
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        live.clearAttributes()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        live.setAttribute('owner', 'the next request')
        RequestContextHolder.resetRequestAttributes()

        and: 'only then the queued work runs'
        Object result = queued.call()

        then: 'it runs without a request, and never sees the next one'
        result == 'ran'
        seen.containsKey('lookup')
        seen.lookup == null
        seen.owner == null

        cleanup:
        WebPromises.promiseFactory = null
        factory.close()
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'unwrapping #first is the first thing a task does once the container recycled a request whose asynchronous processing completed before the dispatch ended, which #recycling'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        RecyclableRequest live = new RecyclableRequest()
        live.asyncSupported = true
        MockHttpServletResponse liveResponse = new MockHttpServletResponse()
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, liveResponse)
        HttpServletRequestWrapper taskRequest
        HttpServletResponseWrapper taskResponse
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = (HttpServletRequestWrapper) GrailsWebRequest.lookup().currentRequest
            taskResponse = (HttpServletResponseWrapper) GrailsWebRequest.lookup().currentResponse
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()

        expect: 'while the request is live, unwrapping gives what the container created'
        taskRequest.request.is(live)
        taskResponse.response.is(liveResponse)

        when: 'the asynchronous processing completes before the dispatch ends, the container tells the listener while still reporting it as started, and then recycles the request'
        live.startAsync()
        live.asyncContext.complete()
        live.asyncStarted = true
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        recycle.call(live)

        then: 'unwrapping it, before anything else asks, no longer gives what the container created'
        !(first == 'the request' ? taskRequest.request.is(live) : taskResponse.response.is(liveResponse))

        and: 'nor does anything after it'
        !taskRequest.request.is(live)
        !taskResponse.response.is(liveResponse)
        !taskRequest.isWrapperFor(live)
        !taskResponse.isWrapperFor(liveResponse)
        failureOf { taskRequest.request.getAttribute('stage') }.message == "$COMPLETED request"
        failureOf { taskResponse.response.contentType }.message == "$COMPLETED response"

        where:
        first          | recycling                     | recycle
        'the request'  | 'clears its attributes'       | { RecyclableRequest request -> request.clearAttributes() }
        'the request'  | 'throws as its facade does'   | { RecyclableRequest request -> request.recycled = true }
        'the response' | 'clears its attributes'       | { RecyclableRequest request -> request.clearAttributes() }
        'the response' | 'throws as its facade does'   | { RecyclableRequest request -> request.recycled = true }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a call a task started before a controller started asynchronous processing is making finishes before that processing completes, even before the dispatch ends'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        BlockingRequest live = new BlockingRequest()
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen.during = request.getAttribute('slow')
            seen.after = failureOf { request.getAttribute('slow') }
        }

        when: 'the task is inside a call to the request when the action starts asynchronous processing'
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        AsyncContext asyncContext = new AsyncStartingController().startAsync()

        and: 'completes it before the dispatch ends, and the container tells the listener afterwards while still reporting it as started, as Tomcat does'
        Thread completing = Thread.start {
            asyncContext.complete()
            live.asyncStarted = true
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        waitUntilBlocked(completing)

        then: 'completing waits for the call'
        completing.alive

        when:
        live.release.countDown()
        completing.join(10000)
        task.join(10000)

        then:
        !completing.alive
        seen.during == 'slow value'
        seen.after.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a call a task started before asynchronous processing was started through the servlet API is making finishes before the container is done with the request, when that processing completes before the dispatch ends'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        BlockingRequest live = new BlockingRequest()
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Map seen = [:]
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
            seen.during = taskRequest.getAttribute('slow')
        }

        when: 'the task is inside a call to the request when asynchronous processing is started through the servlet API'
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        AsyncContext asyncContext = live.startAsync()

        and: 'completed before the dispatch ends, and the container tells the listener afterwards while still reporting it as started, as Tomcat does'
        Thread completing = Thread.start {
            asyncContext.complete()
            live.asyncStarted = true
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        waitUntilBlocked(completing)

        then: 'the container is not told it can go on while the call is in progress'
        completing.alive

        when:
        live.release.countDown()
        completing.join(10000)
        task.join(10000)

        then:
        !completing.alive
        seen.during == 'slow value'

        when: 'the container recycles the request'
        live.clearAttributes()

        then:
        failureOf { taskRequest.getAttribute('anything') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the container is done with a request whose asynchronous processing was started through the servlet API once a call in progress finishes or the wait for it ends, and what that call then reads never reaches the task'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        BlockingRequest live = new BlockingRequest()
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener(Duration.ofMillis(500))
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen.failure = failureOf { seen.value = request.getAttribute('slow') }
        }

        when: 'a call the task is making does not finish'
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        live.startAsync().complete()
        live.asyncStarted = true
        long waited = System.nanoTime()
        Thread completing = Thread.start {
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        // Well before the call would give up waiting on its own
        completing.join(5000)
        waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - waited)

        then: 'the container goes on after the wait, not before'
        !completing.alive
        waited >= 400
        task.alive

        when: 'the container recycles the request, and then the call returns'
        live.clearAttributes()
        live.release.countDown()
        task.join(10000)

        then: 'the call fails instead of giving the task what it read'
        !task.alive
        seen.failure.message == "$COMPLETED request"
        !seen.containsKey('value')

        cleanup:
        live.release.countDown()
        task?.join(10000)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a request whose asynchronous processing the lifecycle listens to is not held at the end of the dispatch by a call in progress'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        BlockingRequest live = new BlockingRequest()
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        live.startAsync()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen.during = request.getAttribute('slow')
            seen.after = failureOf { request.getAttribute('slow') }
        }

        when: 'a task started once asynchronous processing has begun is inside a call when the dispatch ends, as Jetty tells'
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start {
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        // Well before the call would give up waiting on its own
        completing.join(5000)

        then: 'the dispatch ends without waiting, as the processing goes on'
        !completing.alive
        task.alive

        when: 'the call finishes and the processing completes'
        live.release.countDown()
        task.join(10000)
        live.asyncContext.complete()

        then:
        seen.during == 'slow value'
        seen.after == null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task started before an action returned a promise is not held at the end of the dispatch, and is detached once the asynchronous processing completes'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        BlockingRequest live = new BlockingRequest()
        live.asyncSupported = true
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebRequest webRequest = GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Map seen = [:]
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
            seen.during = taskRequest.getAttribute('slow')
        }

        when: 'the task is inside a call to the request when the action returns a promise'
        Thread task = Thread.start { decorated.run() }
        assert live.entered.await(10, TimeUnit.SECONDS)
        new AsyncActionResultTransformer().transformActionResult(webRequest, '/book/index', new CompletableFuturePromise<Object>())

        and: 'the dispatch ends while the processing goes on, as Jetty tells'
        Thread completing = Thread.start {
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        // Well before the call would give up waiting on its own
        completing.join(5000)

        then:
        !completing.alive
        task.alive

        when: 'the call finishes'
        live.release.countDown()
        task.join(10000)

        then: 'the task still reaches the request while the processing goes on'
        seen.during == 'slow value'
        failureOf { taskRequest.getAttribute('anything') } == null

        when: 'the processing completes'
        live.asyncContext.complete()

        then:
        failureOf { taskRequest.getAttribute('anything') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'without the listener, a controller starting asynchronous processing leaves the request to complete with the web request'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        live.asyncSupported = true
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        decorated.run()
        live.setAttribute('stage', 'async')

        when: 'the action starts asynchronous processing and completes it'
        new AsyncStartingController().startAsync().complete()

        then:
        taskRequest.getAttribute('stage') == 'async'

        when:
        original.requestCompleted()

        then:
        failureOf { taskRequest.getAttribute('stage') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the asynchronous context of a controller is created over a context that gives #given'() {
        given:
        AsyncContext context = Stub(AsyncContext) {
            getRequest() >> { answer.call() }
        }

        when:
        new GrailsAsyncContext(context, null)

        then:
        noExceptionThrown()

        where:
        given                             | answer
        'no request'                      | { -> null }
        'no request once its cycle ended' | { -> throw new IllegalStateException('The asynchronous cycle has ended') }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a wrapper the container sets on the task request while live is called, and setting one once the request completed throws'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        MockHttpServletRequest live = (MockHttpServletRequest) original.currentRequest
        TaskRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = (TaskRequest) GrailsWebRequest.lookup().currentRequest
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()
        HttpServletRequestWrapper forward = new HttpServletRequestWrapper(live) {
            @Override
            String getRequestURI() {
                return '/forwarded'
            }
        }

        when:
        taskRequest.request = forward

        then:
        taskRequest.request.is(forward)
        taskRequest.requestURI == '/forwarded'

        when:
        taskRequest.request = live
        original.requestCompleted()
        taskRequest.request = forward

        then:
        IllegalStateException failure = thrown()
        failure.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'once the request has completed, a task that outlives it no longer holds the request or response'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        WeakReference<HttpServletRequest> request = new WeakReference<>(original.currentRequest)
        WeakReference<HttpServletResponse> response = new WeakReference<>(original.currentResponse)
        Map taken = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taken.request = GrailsWebRequest.lookup().currentRequest
            taken.response = GrailsWebRequest.lookup().currentResponse
            taken.stream = GrailsWebRequest.lookup().currentRequest.inputStream
            taken.output = GrailsWebRequest.lookup().currentResponse.outputStream
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()

        when:
        original.requestCompleted()
        original = null
        for (int i = 0; i < 50 && (request.get() != null || response.get() != null); i++) {
            System.gc()
            Thread.sleep(20)
        }

        then:
        taken.request != null && taken.stream != null && taken.output != null
        request.get() == null
        response.get() == null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task first started during an include completes with the request, though the include removes the attributes it added'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Set<String> beforeInclude = Collections.list(live.attributeNames) as Set<String>

        when: 'the first task starts during an include, which then removes the attributes added during it, as Spring does'
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        decorated.run()
        Collections.list(live.attributeNames).findAll { !(it in beforeInclude) }.each { live.removeAttribute(it) }
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))

        then:
        failureOf { taskRequest.getAttribute('anything') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task started once the container is done with the request, such as from an error page rendered after that, runs without it'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))

        and:
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.lookup = GrailsWebRequest.lookup()
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then:
        seen.containsKey('lookup')
        seen.lookup == null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task submitted with a web request whose request the container has recycled runs without it'() {
        given:
        RecyclableRequest live = new RecyclableRequest()
        GrailsWebRequest stale = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        live.recycled = true
        RequestContextHolder.resetRequestAttributes()
        Map seen = [:]
        Runnable task = { seen.lookup = GrailsWebRequest.lookup() }

        when:
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate(task, stale)
        decorated.run()

        then:
        decorated.is(task)
        seen.containsKey('lookup')
        seen.lookup == null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'an attribute value a task reads is the object the request holds, even a reader'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        MockHttpServletRequest live = (MockHttpServletRequest) original.currentRequest
        Map<String, Object> model = [title: 'Grails']
        Set<String> types = ['application/json'] as Set
        LineNumberReader lines = new LineNumberReader(new StringReader('first\nsecond\n'))
        live.setAttribute('model', model)
        live.setAttribute('types', types)
        live.setAttribute('lines', lines)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen.model = request.getAttribute('model')
            seen.types = request.getAttribute('types')
            seen.lines = (LineNumberReader) request.getAttribute('lines')
            ((Map) seen.model).put('author', 'Graeme')
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()
        original.requestCompleted()

        then:
        seen.model.is(model)
        seen.types.is(types)
        seen.lines.is(lines)
        model.author == 'Graeme'

        and: 'a reader of the application, not of the body, stays its own after the request completes'
        lines.readLine() == 'first'
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task finds its own web request through its request, and does not replace the web request the request is bound to'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        MockHttpServletRequest live = (MockHttpServletRequest) original.currentRequest
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen.attribute = request.getAttribute(GrailsApplicationAttributes.WEB_REQUEST)
            seen.names = Collections.list(request.attributeNames)
            seen.lookup = GrailsWebRequest.lookup(request)
            seen.own = GrailsWebRequest.lookup()
            request.setAttribute(GrailsApplicationAttributes.WEB_REQUEST, GrailsWebRequest.lookup())
            request.removeAttribute(GrailsApplicationAttributes.WEB_REQUEST)
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then:
        seen.attribute == null
        !(GrailsApplicationAttributes.WEB_REQUEST in seen.names)
        seen.lookup.is(seen.own)
        !seen.own.is(original)
        live.getAttribute(GrailsApplicationAttributes.WEB_REQUEST).is(original)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a forward or include one task makes through its request does not change the request of another task'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        MockHttpServletRequest live = (MockHttpServletRequest) original.currentRequest
        live.requestURI = '/books'
        List<TaskRequest> requests = []
        List<HttpServletResponse> responses = []
        Closure<Void> take = {
            requests << (TaskRequest) GrailsWebRequest.lookup().currentRequest
            responses << GrailsWebRequest.lookup().currentResponse
            return null
        }
        Runnable first = new GrailsWebRequestTaskDecorator().decorate(take as Runnable)
        Runnable second = new GrailsWebRequestTaskDecorator().decorate(take as Runnable)
        RequestContextHolder.resetRequestAttributes()
        first.run()
        second.run()

        when: 'the container wraps the request of the first task for an include, as it does with the innermost wrapper'
        requests[0].request = new HttpServletRequestWrapper(live) {
            @Override
            String getRequestURI() {
                return '/fragment'
            }
        }

        then:
        requests[0].requestURI == '/fragment'
        requests[1].requestURI == '/books'
        !responses[0].is(responses[1])
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task has an encoding state of its own, whichever thread runs it'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.registry = GrailsWebRequest.lookup().encodingStateRegistry
        }

        when: 'the thread submitting the task runs it, with the web request of the request bound'
        decorated.run()

        then:
        seen.registry != null
        !seen.registry.is(original.encodingStateRegistry)
        GrailsWebRequest.lookup().is(original)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void '#call does not hold off the request completing, which the container may do while it answers'() {
        given:
        ListeningRequest live = new ListeningRequest()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        HttpServletRequest taskRequest
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
            // The container completes the request on another thread before it answers
            live.onCall = {
                Thread completing = Thread.start { original.requestCompleted() }
                completing.join(2000)
                live.completedInTime = !completing.alive
            }
            ServletInputStream body = taskRequest.inputStream
            seen.failure = failureOf { calling.call(taskRequest, body) }
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then: 'the request completed meanwhile, which the call reports'
        live.completedInTime
        seen.failure.message == "$COMPLETED $failed"
        failureOf { taskRequest.getAttribute('anything') }.message == "$COMPLETED request"

        and: 'the container was given a listener when the call sets one'
        (live.listener != null) == setsListener

        when: 'the container calls the listener it was given'
        live.listener?.onDataAvailable()

        then: 'the task is no longer called'
        0 * _

        where:
        call              | failed         | setsListener | calling
        'setReadListener' | 'request body' | true         | { HttpServletRequest request, ServletInputStream body -> body.setReadListener(Mock(ReadListener)) }
        'isReady'         | 'request body' | false        | { HttpServletRequest request, ServletInputStream body -> body.ready }
        'startAsync'      | 'request'      | false        | { HttpServletRequest request, ServletInputStream body -> request.startAsync() }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void '#call on the response does not hold off the request completing, and a write listener is not called once it has'() {
        given:
        ListeningResponse liveResponse = new ListeningResponse()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), new MockHttpServletRequest(), liveResponse)
        WriteListener listener = Mock()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            liveResponse.onCall = {
                Thread completing = Thread.start { original.requestCompleted() }
                completing.join(2000)
                liveResponse.completedInTime = !completing.alive
            }
            HttpServletResponse response = GrailsWebRequest.lookup().currentResponse
            ServletOutputStream output = response.outputStream
            seen.failure = failureOf { calling.call(response, output, listener) }
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then: 'the container was given a listener'
        liveResponse.completedInTime
        seen.failure.message == "$COMPLETED $failed"
        liveResponse.listener != null

        when: 'the container calls it once the request has completed'
        liveResponse.listener.onWritePossible()

        then:
        0 * listener._

        where:
        call               | failed            | calling
        'setWriteListener' | 'response output' | { HttpServletResponse response, ServletOutputStream output, WriteListener given -> output.setWriteListener(given) }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task does not write to the out a view set on the request thread, but to its response, while the request is live'() {
        given: 'a view rendering through a writer it set as the out of the web request, as GSP does'
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        StringWriter rendered = new StringWriter()
        Writer viewOut = new PrintWriter(rendered)
        original.setOut(viewOut)
        Map taken = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            taken.attribute = webRequest.currentRequest.getAttribute(GrailsApplicationAttributes.OUT)
            taken.names = Collections.list(webRequest.currentRequest.attributeNames)
            taken.out = webRequest.out
            ((Writer) taken.out).write('from the task')
            ((Writer) taken.out).flush()
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then: 'the task saw no out of the request thread, and wrote to its response'
        taken.attribute == null
        !taken.names.contains(GrailsApplicationAttributes.OUT)
        ((MockHttpServletResponse) original.currentResponse).contentAsString == 'from the task'
        rendered.toString() == ''

        and: 'the request thread still renders through its own'
        original.out.is(viewOut)

        when:
        original.requestCompleted()

        then: 'a late write fails, and reaches neither'
        failureOf { ((Writer) taken.out).write('late') }.message == "$COMPLETED response output"
        ((MockHttpServletResponse) original.currentResponse).contentAsString == 'from the task'
        rendered.toString() == ''
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a writer a task sets as the out of its web request is its own, which neither the request thread nor another task sees'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        Writer viewOut = new PrintWriter(new StringWriter())
        original.setOut(viewOut)
        Map taken = [:]
        Runnable setting = new GrailsWebRequestTaskDecorator().decorate({
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            taken.own = new StringWriter()
            webRequest.setOut((Writer) taken.own)
            taken.out = webRequest.out
            taken.names = Collections.list(webRequest.currentRequest.attributeNames)
            ((Writer) taken.out).write('buffered')
        }, original)
        Runnable other = new GrailsWebRequestTaskDecorator().decorate({
            taken.otherAttribute = GrailsWebRequest.lookup().currentRequest.getAttribute(GrailsApplicationAttributes.OUT)
        }, original)
        RequestContextHolder.resetRequestAttributes()

        when:
        setting.run()
        other.run()

        then:
        taken.out.is(taken.own)
        taken.own.toString() == 'buffered'
        taken.names.contains(GrailsApplicationAttributes.OUT)
        taken.otherAttribute == null
        original.out.is(viewOut)
        original.currentRequest.getAttribute(GrailsApplicationAttributes.OUT).is(viewOut)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task keeps its own #what, and leaves the one a view rendering on the request thread keeps alone'() {
        given: 'what a view the request thread renders keeps on the request'
        String outputStack = name
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        Object viewStack = new Object()
        original.currentRequest.setAttribute(outputStack, viewStack)
        Map taken = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            taken.request = request
            taken.before = request.getAttribute(outputStack)
            taken.own = new Object()
            request.setAttribute(outputStack, taken.own)
            taken.after = request.getAttribute(outputStack)
            request.removeAttribute(outputStack)
            taken.removed = request.getAttribute(outputStack)
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then:
        taken.before == null
        taken.after.is(taken.own)
        taken.removed == null
        original.currentRequest.getAttribute(outputStack).is(viewStack)

        when: 'the request completes'
        original.requestCompleted()

        then: 'the task can no longer use it either'
        failureOf { ((HttpServletRequest) taken.request).getAttribute(outputStack) }.message == "$COMPLETED request"

        where:
        what                          | name
        'output stack'                | 'org.grails.web.encoder.OUTPUT_ENCODING_STACK'
        'page scope'                  | GrailsApplicationAttributes.PAGE_SCOPE
        'JSP page context'            | 'jakarta.servlet.jsp.jspPageContext'
        'layout writer stack'         | 'be.ixor.grails.gsptaglib.WRITER_STACK'
        'layout page'                 | 'org.apache.grails.web.layout.EmbeddedGrailsLayoutView.GSP_GRAILS_LAYOUT_PAGE'
        'SiteMesh 2 page'             | '__sitemesh__page'
        'SiteMesh 3 captured page'    | 'org.grails.plugins.sitemesh3.Sitemesh3CapturedPage'
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void '#call through a task flushes a response writer that flushes automatically, as it does without the task'() {
        given:
        FlushCountingResponse liveResponse = new FlushCountingResponse()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), new MockHttpServletRequest(), liveResponse)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            PrintWriter writer = GrailsWebRequest.lookup().currentResponse.writer
            printing.call(writer)
            seen.flushes = liveResponse.flushes
            seen.written = liveResponse.written.toString()
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()
        original.requestCompleted()

        then: 'the live writer flushed as the task printed, before any explicit flush'
        seen.flushes > 0
        seen.written == expected

        where:
        call                 | printing                                                     || expected
        'println()'          | { PrintWriter writer -> writer.println() }                   || System.lineSeparator()
        'println(String)'    | { PrintWriter writer -> writer.println('line') }             || 'line' + System.lineSeparator()
        'println(int)'       | { PrintWriter writer -> writer.println(42) }                 || '42' + System.lineSeparator()
        'printf'             | { PrintWriter writer -> writer.printf('%s-%d', 'a', 1) }     || 'a-1'
        'printf with locale' | { PrintWriter writer -> writer.printf(Locale.ROOT, '%.1f', 1.5d) } || '1.5'
        'format'             | { PrintWriter writer -> writer.format('%s', 'formatted') }   || 'formatted'
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a null #listener is rejected before it is wrapped, and the #stream then takes a valid one'() {
        given:
        ListeningRequest live = new ListeningRequest()
        ListeningResponse liveResponse = new ListeningResponse()
        GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, liveResponse)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            // One stream, given the null listener and then the valid one
            Object taken = streamOf.call(GrailsWebRequest.lookup())
            seen.rejected = failureOf { setting.call(taken, null) }
            seen.installedAfterNull = installed.call(live, liveResponse)
            setting.call(taken, Stub(type))
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then: 'the null one never reached the container, and the valid one did'
        seen.rejected instanceof NullPointerException
        seen.installedAfterNull == null
        installed.call(live, liveResponse) != null

        where:
        listener        | stream            | type          | streamOf                                                                  | setting                                                                      | installed
        'ReadListener'  | 'request body'    | ReadListener  | { GrailsWebRequest webRequest -> webRequest.currentRequest.inputStream }  | { Object taken, Object given -> ((ServletInputStream) taken).setReadListener((ReadListener) given) }  | { ListeningRequest request, ListeningResponse response -> request.listener }
        'WriteListener' | 'response output' | WriteListener | { GrailsWebRequest webRequest -> webRequest.currentResponse.outputStream } | { Object taken, Object given -> ((ServletOutputStream) taken).setWriteListener((WriteListener) given) } | { ListeningRequest request, ListeningResponse response -> response.listener }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a read listener a task set is called while the request is live, and no longer once it has completed'() {
        given:
        ListeningRequest live = new ListeningRequest()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        ReadListener listener = Mock()
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            GrailsWebRequest.lookup().currentRequest.inputStream.setReadListener(listener)
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()

        expect: 'the container was given a listener'
        live.listener != null

        when: 'the container calls it while the request is live'
        live.listener.onDataAvailable()
        live.listener.onAllDataRead()
        live.listener.onError(new IOException('broken'))

        then: 'each call reaches the task'
        1 * listener.onDataAvailable()
        1 * listener.onAllDataRead()
        1 * listener.onError({ it.message == 'broken' })

        when: 'the request completes, and the container calls it again'
        original.requestCompleted()
        live.listener.onDataAvailable()
        live.listener.onAllDataRead()
        live.listener.onError(new IOException('late'))

        then:
        0 * listener._
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a write listener a task set is called while the request is live, and no longer once it has completed'() {
        given:
        ListeningResponse liveResponse = new ListeningResponse()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), new MockHttpServletRequest(), liveResponse)
        WriteListener listener = Mock()
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            GrailsWebRequest.lookup().currentResponse.outputStream.setWriteListener(listener)
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()

        expect: 'the container was given a listener'
        liveResponse.listener != null

        when: 'the container calls it while the request is live'
        liveResponse.listener.onWritePossible()
        liveResponse.listener.onError(new IOException('broken'))

        then: 'each call reaches the task'
        1 * listener.onWritePossible()
        1 * listener.onError({ it.message == 'broken' })

        when: 'the request completes, and the container calls it again'
        original.requestCompleted()
        liveResponse.listener.onWritePossible()
        liveResponse.listener.onError(new IOException('late'))

        then:
        0 * listener._
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task an executor runs inline, on the thread rendering the request, renders into the view as that thread does'() {
        given: 'a view rendering into a buffer it set as the out, with GSP keeping its output stack'
        String outputStack = 'org.grails.web.encoder.OUTPUT_ENCODING_STACK'
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        StringWriter rendered = new StringWriter()
        Writer viewOut = new PrintWriter(rendered)
        original.setOut(viewOut)
        Object viewStack = new Object()
        original.currentRequest.setAttribute(outputStack, viewStack)
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            seen.webRequest = webRequest
            seen.out = webRequest.out
            seen.stack = webRequest.currentRequest.getAttribute(outputStack)
            seen.names = Collections.list(webRequest.currentRequest.attributeNames)
            ((Writer) seen.out).write('from the task')
            ((Writer) seen.out).flush()
        }

        when: 'the executor runs it on the request thread, with the request still bound'
        decorated.run()

        then: 'the task rendered into the view, as the request thread renders, and not to the response'
        !seen.webRequest.is(original)
        seen.out.is(viewOut)
        seen.stack.is(viewStack)
        seen.names.contains(GrailsApplicationAttributes.OUT)
        rendered.toString() == 'from the task'
        ((MockHttpServletResponse) original.currentResponse).contentAsString == ''

        and: 'the request thread has its own web request bound again, rendering as before'
        GrailsWebRequest.lookup().is(original)
        original.out.is(viewOut)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'print and println of a value through a task are one call on the live writer, which prints strings and objects in its own way'() {
        given:
        LineRecordingResponse liveResponse = new LineRecordingResponse()
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), new MockHttpServletRequest(), liveResponse)
        StringBuilder printedObject = new StringBuilder('a printed object')
        StringBuilder lineObject = new StringBuilder('an object')
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            PrintWriter writer = GrailsWebRequest.lookup().currentResponse.writer
            writer.println('a line')
            printObject(writer, printedObject)
            printObjectLine(writer, lineObject)
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()
        original.requestCompleted()

        then: 'the live writer was given each line and each object itself'
        liveResponse.lines == ['a line']
        liveResponse.objects.size() == 2
        liveResponse.objects[0].is(printedObject)
        liveResponse.objects[1].is(lineObject)
        liveResponse.written.toString() == 'a line' + System.lineSeparator() + '[a printed object][an object]' + System.lineSeparator()
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task decorated within a task an executor runs inline, on the thread rendering the request, renders into the view too'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        StringWriter rendered = new StringWriter()
        Writer viewOut = new PrintWriter(rendered)
        original.setOut(viewOut)
        Map seen = [:]
        GrailsWebRequestTaskDecorator decorator = new GrailsWebRequestTaskDecorator()
        Runnable decorated = decorator.decorate(decorator.decorate {
            seen.out = GrailsWebRequest.lookup().out
        })

        when: 'the executor runs it on the request thread, with the request still bound'
        decorated.run()

        then:
        seen.out.is(viewOut)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a read into the caller\'s #kind that completing the request stopped waiting for leaves the #kind as it was'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        ArmedBody blocking = new ArmedBody()
        ArmedBodyRequest live = new ArmedBodyRequest(blocking)
        TaskRequestListener listener = new TaskRequestListener(Duration.ofMillis(500))
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            Object taken = take.call(GrailsWebRequest.lookup().currentRequest)
            blocking.armed = true
            seen.failure = failureOf { reading.call(taken, array) }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the request completes, giving up waiting for the read, and then the read returns'
        Thread task = Thread.start { decorated.run() }
        assert blocking.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start {
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        completing.join(5000)
        assert !completing.alive
        blocking.release.countDown()
        task.join(10000)

        then: 'the read failed, and nothing it read reached the caller'
        !task.alive
        seen.failure.message == "$COMPLETED request body"
        !blocking.delivered.empty || kind == 'char array'
        (array as List).every { it == 0 }

        cleanup:
        blocking.release.countDown()

        where:
        kind         | array        | take                                                   | reading
        'byte array' | new byte[4]  | { HttpServletRequest request -> request.inputStream } | { ServletInputStream taken, byte[] into -> taken.read(into, 0, 4) }
        'byte array' | new byte[4]  | { HttpServletRequest request -> request.inputStream } | { ServletInputStream taken, byte[] into -> taken.readLine(into, 0, 4) }
        'char array' | new char[4]  | { HttpServletRequest request -> request.reader }      | { BufferedReader taken, char[] into -> taken.read(into, 0, 4) }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'what the request returns that the container reuses is checked again once copied, so a copy completing the request overtook never reaches the task'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        ArmedBody blocking = new ArmedBody()
        SlowNamesRequest live = new SlowNamesRequest(blocking)
        live.addParameter('name', 'value')
        TaskRequestListener listener = new TaskRequestListener(Duration.ofMillis(500))
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            blocking.armed = true
            seen.failure = failureOf { seen.names = request.parameterNames }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the request completes while the names are copied, giving up waiting for the copy, and then the copy ends'
        Thread task = Thread.start { decorated.run() }
        assert blocking.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start {
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        completing.join(5000)
        assert !completing.alive
        blocking.release.countDown()
        task.join(10000)

        then:
        !task.alive
        seen.failure.message == "$COMPLETED request"
        !seen.containsKey('names')

        cleanup:
        blocking.release.countDown()
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task keeps its request while a dispatch asynchronous processing queued is still to run, as Jetty ends each dispatch, and loses it once the processing completes'() {
        given: 'asynchronous processing that the lifecycle listens to'
        MockServletContext servletContext = new MockServletContext()
        MockHttpServletRequest live = new MockHttpServletRequest(servletContext)
        live.asyncSupported = true
        live.setAttribute('stage', 'live')
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        live.startAsync()
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()

        when: 'the processing queues a dispatch, which the container no longer reports as started, and the container ends the dispatch that queued it'
        live.asyncStarted = false
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))

        then: 'the task still reaches its request'
        taskRequest.getAttribute('stage') == 'live'

        when: 'the queued dispatch ends, and the processing completes'
        live.asyncStarted = true
        live.asyncContext.complete()

        then:
        failureOf { taskRequest.getAttribute('stage') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task kept for a dispatch asynchronous processing queued loses its request once the container recycles it, even when the container never says the processing completed'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        RecyclableRequest live = new RecyclableRequest()
        live.asyncSupported = true
        live.setAttribute('stage', 'live')
        TaskRequestListener listener = new TaskRequestListener()
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new MockHttpServletResponse())
        live.startAsync()
        HttpServletRequest taskRequest
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            taskRequest = GrailsWebRequest.lookup().currentRequest
        }
        RequestContextHolder.resetRequestAttributes()
        decorated.run()
        live.asyncStarted = false
        listener.requestDestroyed(new ServletRequestEvent(servletContext, live))

        expect:
        taskRequest.getAttribute('stage') == 'live'

        when: 'the container recycles the request without telling the listener of the processing'
        live.clearAttributes()

        then:
        failureOf { taskRequest.getAttribute('stage') }.message == "$COMPLETED request"
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a body larger than one read is read whole through a task, in reads of any size'() {
        given:
        byte[] content = (0..<20000).collect { (byte) (it % 251) } as byte[]
        MockHttpServletRequest live = new MockHttpServletRequest()
        live.content = content
        GrailsWebMockUtil.bindMockWebRequest(new MockServletContext(), live, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.read = GrailsWebRequest.lookup().currentRequest.inputStream.readAllBytes()
        }
        RequestContextHolder.resetRequestAttributes()

        when:
        decorated.run()

        then:
        seen.read == content
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void '#call that completing the request stopped waiting for fails once it returns, instead of reaching the task'() {
        given:
        MockServletContext servletContext = new MockServletContext()
        ArmedBody blocking = new ArmedBody()
        ArmedBodyRequest live = new ArmedBodyRequest(blocking)
        TaskRequestListener listener = new TaskRequestListener(Duration.ofMillis(500))
        listener.requestInitialized(new ServletRequestEvent(servletContext, live))
        GrailsWebMockUtil.bindMockWebRequest(servletContext, live, new ArmedBodyResponse(blocking))
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            Object taken = take.call(webRequest)
            blocking.armed = true
            seen.failure = failureOf { seen.value = calling.call(taken) }
        }
        RequestContextHolder.resetRequestAttributes()

        when: 'the request completes, giving up waiting for the call, and then the call returns'
        Thread task = Thread.start { decorated.run() }
        assert blocking.entered.await(10, TimeUnit.SECONDS)
        Thread completing = Thread.start {
            listener.requestDestroyed(new ServletRequestEvent(servletContext, live))
        }
        completing.join(5000)
        assert !completing.alive
        blocking.release.countDown()
        task.join(10000)

        then:
        !task.alive
        seen.failure.message == "$COMPLETED $failed"
        !seen.containsKey('value')

        cleanup:
        blocking.release.countDown()

        where:
        call                     | failed            | take                                                         | calling
        'a read of the body'     | 'request body'    | { GrailsWebRequest webRequest -> webRequest.currentRequest.inputStream } | { Object taken -> ((ServletInputStream) taken).read() }
        'a line of the body'     | 'request body'    | { GrailsWebRequest webRequest -> webRequest.currentRequest.reader }      | { Object taken -> ((BufferedReader) taken).readLine() }
        'a write of the output'  | 'response output' | { GrailsWebRequest webRequest -> webRequest.currentResponse.outputStream } | { Object taken -> ((ServletOutputStream) taken).write(1) }
        'a flush of the writer'  | 'response output' | { GrailsWebRequest webRequest -> webRequest.currentResponse.writer }    | { Object taken -> ((PrintWriter) taken).flush() }
    }

    // Calls the object overloads as Java code does: Groovy binds print and println of an object on a PrintWriter to
    // its own extension methods, which print the object's text
    private static void printObject(PrintWriter writer, Object value) {
        PrintWriter.getMethod('print', Object).invoke(writer, value)
    }

    private static void printObjectLine(PrintWriter writer, Object value) {
        PrintWriter.getMethod('println', Object).invoke(writer, value)
    }

    private static void runOnAnotherThread(Runnable task) {
        Throwable[] failure = new Throwable[1]
        Thread thread = new Thread({
            try {
                task.run()
            }
            catch (Throwable t) {
                failure[0] = t
            }
        })
        thread.start()
        thread.join()
        if (failure[0] != null) {
            throw failure[0]
        }
    }

    private static Throwable failureOf(Closure<?> call) {
        try {
            call.call()
        }
        catch (Throwable failure) {
            return failure
        }
        return null
    }

    private static void waitUntilBlocked(Thread thread) {
        for (int i = 0; i < 500 && thread.state != Thread.State.WAITING && thread.state != Thread.State.TIMED_WAITING; i++) {
            Thread.sleep(10)
        }
    }

    // Records every read of the body or parameters, which the container answers by reading the body
    static class ReadCountingRequest extends MockHttpServletRequest {

        final List<String> reads = []

        ReadCountingRequest() {
            super('POST', '/upload')
            contentType = 'multipart/form-data; boundary=x'
            content = new byte[4096]
        }

        @Override
        ServletInputStream getInputStream() {
            reads << 'inputStream'
            return super.getInputStream()
        }

        @Override
        BufferedReader getReader() {
            reads << 'reader'
            return super.getReader()
        }

        @Override
        Map<String, String[]> getParameterMap() {
            reads << 'parameterMap'
            return super.getParameterMap()
        }

        @Override
        String getParameter(String name) {
            reads << 'parameter'
            return super.getParameter(name)
        }

        @Override
        Collection<Part> getParts() {
            reads << 'parts'
            return super.getParts()
        }
    }

    // Starts asynchronous processing as a controller does
    static class AsyncStartingController implements AsyncController {
    }

    // A request whose attribute 'slow' answers once the test releases it
    static class BlockingRequest extends MockHttpServletRequest {

        final CountDownLatch entered = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)

        @Override
        Object getAttribute(String name) {
            if (name == 'slow') {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
                return 'slow value'
            }
            return super.getAttribute(name)
        }
    }

    // Hands out a body stream, reader, output stream or writer only once released, kept by nothing but the caller
    static class BlockingStreams {

        final CountDownLatch entered = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)
        volatile WeakReference<Object> returned = new WeakReference<>(null)
        volatile int calls

        public <T> T hand(Closure<T> make) {
            calls++
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            T made = make.call()
            returned = new WeakReference<Object>(made)
            return made
        }
    }

    static class BlockingStreamRequest extends MockHttpServletRequest {

        final BlockingStreams blocking

        BlockingStreamRequest(BlockingStreams blocking) {
            this.blocking = blocking
        }

        @Override
        ServletInputStream getInputStream() {
            return blocking.hand { new DelegatingServletInputStream(new ByteArrayInputStream('body'.bytes)) }
        }

        @Override
        BufferedReader getReader() {
            return blocking.hand { new BufferedReader(new StringReader('body')) }
        }
    }

    static class BlockingStreamResponse extends MockHttpServletResponse {

        final BlockingStreams blocking

        BlockingStreamResponse(BlockingStreams blocking) {
            this.blocking = blocking
        }

        @Override
        ServletOutputStream getOutputStream() {
            return blocking.hand { new DelegatingServletOutputStream(new ByteArrayOutputStream()) }
        }

        @Override
        PrintWriter getWriter() {
            return blocking.hand { new PrintWriter(new StringWriter()) }
        }
    }

    // A request that throws as Tomcat's does once it has been recycled
    static class RecyclableRequest extends MockHttpServletRequest {

        boolean recycled

        @Override
        Object getAttribute(String name) {
            if (recycled) {
                throw new IllegalStateException('The request object has been recycled and is no longer associated with this facade')
            }
            return super.getAttribute(name)
        }
    }

    // A request that runs a callback as its body stream reads, answers whether it is ready or is given a read
    // listener, and as it starts asynchronous processing or reads its parts
    static class ListeningRequest extends MockHttpServletRequest {

        Closure<?> onCall
        volatile boolean completedInTime
        ReadListener listener

        ListeningRequest() {
            asyncSupported = true
        }

        @Override
        AsyncContext startAsync() {
            onCall?.call()
            return super.startAsync()
        }

        @Override
        Collection<Part> getParts() {
            onCall?.call()
            return super.getParts()
        }

        @Override
        ServletInputStream getInputStream() {
            ServletInputStream body = super.getInputStream()
            return new ServletInputStream() {
                // As a nonblocking read asks whether more is ready
                @Override
                int read() {
                    onCall?.call()
                    return body.read()
                }

                @Override
                boolean isFinished() {
                    return body.finished
                }

                @Override
                boolean isReady() {
                    onCall?.call()
                    return true
                }

                @Override
                void setReadListener(ReadListener readListener) {
                    listener = readListener
                    onCall?.call()
                }
            }
        }
    }

    // A response whose output runs a callback as it is given a write listener
    static class ListeningResponse extends MockHttpServletResponse {

        Closure<?> onCall
        volatile boolean completedInTime
        WriteListener listener

        @Override
        ServletOutputStream getOutputStream() {
            ServletOutputStream output = super.getOutputStream()
            return new ServletOutputStream() {
                @Override
                void write(int b) {
                    output.write(b)
                }

                @Override
                boolean isReady() {
                    return true
                }

                @Override
                void setWriteListener(WriteListener writeListener) {
                    listener = writeListener
                    onCall?.call()
                }
            }
        }
    }

    // A response whose writer flushes automatically, as an application's response wrapper may give, and counts how
    // often it was flushed
    static class FlushCountingResponse extends MockHttpServletResponse {

        final StringWriter written = new StringWriter()
        int flushes
        private PrintWriter writer

        @Override
        PrintWriter getWriter() {
            if (writer == null) {
                Writer counting = new FilterWriter(written) {
                    @Override
                    void flush() {
                        flushes++
                        super.flush()
                    }
                }
                writer = new PrintWriter(counting, true)
            }
            return writer
        }
    }

    // A response whose writer prints a line through a println(String) of its own, which records it
    static class LineRecordingResponse extends MockHttpServletResponse {

        final List<String> lines = []
        final List<Object> objects = []
        final StringWriter written = new StringWriter()
        private PrintWriter writer

        @Override
        PrintWriter getWriter() {
            if (writer == null) {
                writer = new PrintWriter(written) {
                    @Override
                    void println(String line) {
                        lines << line
                        super.println(line)
                    }

                    // Renders an object in its own way, as a view's writer may
                    @Override
                    void print(Object value) {
                        objects << value
                        super.print("[$value]".toString())
                    }

                    @Override
                    void println(Object value) {
                        objects << value
                        super.print("[$value]".toString())
                        super.println()
                    }
                }
            }
            return writer
        }
    }

    // What a body stream, reader, output stream or writer waits for once armed, until the test releases it
    static class ArmedBody {

        final CountDownLatch entered = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)
        final List<Integer> delivered = Collections.synchronizedList([])
        volatile boolean armed

        void block() {
            if (armed) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
    }

    // A request whose parameter names block as they are copied, once armed
    static class SlowNamesRequest extends MockHttpServletRequest {

        final ArmedBody blocking

        SlowNamesRequest(ArmedBody blocking) {
            this.blocking = blocking
        }

        @Override
        Enumeration<String> getParameterNames() {
            Enumeration<String> names = super.getParameterNames()
            return new Enumeration<String>() {
                @Override
                boolean hasMoreElements() {
                    blocking.block()
                    return names.hasMoreElements()
                }

                @Override
                String nextElement() {
                    return names.nextElement()
                }
            }
        }
    }

    // A request whose body stream and reader block once armed
    static class ArmedBodyRequest extends MockHttpServletRequest {

        final ArmedBody blocking

        ArmedBodyRequest(ArmedBody blocking) {
            this.blocking = blocking
            content = 'a line\n'.bytes
        }

        @Override
        ServletInputStream getInputStream() {
            ServletInputStream body = super.getInputStream()
            return new ServletInputStream() {
                @Override
                int read() {
                    blocking.block()
                    int read = body.read()
                    blocking.delivered << read
                    return read
                }

                @Override
                boolean isFinished() {
                    return body.finished
                }

                @Override
                boolean isReady() {
                    return true
                }

                @Override
                void setReadListener(ReadListener readListener) {
                }
            }
        }

        @Override
        BufferedReader getReader() {
            BufferedReader reader = super.getReader()
            return new BufferedReader(reader) {
                @Override
                String readLine() {
                    blocking.block()
                    return reader.readLine()
                }

                @Override
                int read(char[] destination, int offset, int length) {
                    blocking.block()
                    return reader.read(destination, offset, length)
                }
            }
        }
    }

    // A response whose output stream and writer block once armed
    static class ArmedBodyResponse extends MockHttpServletResponse {

        final ArmedBody blocking
        private PrintWriter writer

        ArmedBodyResponse(ArmedBody blocking) {
            this.blocking = blocking
        }

        @Override
        ServletOutputStream getOutputStream() {
            ServletOutputStream output = super.getOutputStream()
            return new ServletOutputStream() {
                @Override
                void write(int b) {
                    blocking.block()
                    output.write(b)
                }

                @Override
                boolean isReady() {
                    return true
                }

                @Override
                void setWriteListener(WriteListener writeListener) {
                }
            }
        }

        @Override
        PrintWriter getWriter() {
            if (writer == null) {
                writer = new PrintWriter(new StringWriter()) {
                    @Override
                    void flush() {
                        blocking.block()
                        super.flush()
                    }
                }
            }
            return writer
        }
    }

    // A response whose output blocks a write until the test releases it, and then fails it if it was given a failure
    static class BlockingResponse extends MockHttpServletResponse {

        final CountDownLatch entered = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)
        IOException failure

        @Override
        ServletOutputStream getOutputStream() {
            ServletOutputStream output = super.getOutputStream()
            return new ServletOutputStream() {
                @Override
                void write(int b) {
                    output.write(b)
                }

                @Override
                void write(byte[] source, int offset, int length) {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    if (failure != null) {
                        throw failure
                    }
                    output.write(source, offset, length)
                }

                @Override
                boolean isReady() {
                    return true
                }

                @Override
                void setWriteListener(WriteListener writeListener) {
                }
            }
        }
    }

    // A request whose body blocks a read until the test releases it, and rejects a read listener if told to
    static class BlockingBodyRequest extends MockHttpServletRequest {

        final CountDownLatch entered = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)
        boolean rejectListener

        BlockingBodyRequest() {
            content = 'body of the request'.bytes
        }

        @Override
        ServletInputStream getInputStream() {
            ServletInputStream body = super.getInputStream()
            return new ServletInputStream() {
                @Override
                int read() {
                    return body.read()
                }

                @Override
                int read(byte[] destination, int offset, int length) {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return body.read(destination, offset, length)
                }

                @Override
                boolean isFinished() {
                    return body.finished
                }

                @Override
                boolean isReady() {
                    return true
                }

                @Override
                void setReadListener(ReadListener readListener) {
                    if (rejectListener) {
                        throw new IllegalStateException('A read listener is already set')
                    }
                }
            }
        }
    }

    // A request whose attribute 'locked' waits for a lock the container holds as it completes the request
    static class LockingRequest extends MockHttpServletRequest {

        final Object containerLock
        final CountDownLatch held = new CountDownLatch(1)
        final CountDownLatch entered = new CountDownLatch(1)

        LockingRequest(Object containerLock) {
            this.containerLock = containerLock
        }

        volatile Object read

        @Override
        Object getAttribute(String name) {
            if (name == 'locked') {
                entered.countDown()
                synchronized (containerLock) {
                    read = super.getAttribute(name)
                    return read
                }
            }
            return super.getAttribute(name)
        }
    }
}
