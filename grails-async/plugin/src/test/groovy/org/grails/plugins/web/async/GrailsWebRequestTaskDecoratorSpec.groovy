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

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import jakarta.servlet.AsyncEvent
import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletContext
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletRequestEvent
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper

import org.springframework.beans.factory.support.StaticListableBeanFactory
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.core.Ordered
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.async.StandardServletAsyncWebRequest

import grails.async.Promise
import grails.async.web.AsyncGrailsWebRequest
import grails.async.web.WebPromises
import grails.util.GrailsWebMockUtil
import org.grails.async.factory.future.CachedThreadPoolPromiseFactory
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.GrailsApplicationAttributes
import spock.lang.Issue
import spock.lang.Specification

class GrailsWebRequestTaskDecoratorSpec extends Specification {

    // The attribute Jetty sets on a request from the moment an error is sent until it has answered the error
    private static final String JETTY_ERROR_CONTEXT = 'org.eclipse.jetty.server.error_context'

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'propagates and then clears the current Grails web request'() {
        given:
        GrailsWebRequest original = GrailsWebMockUtil.bindMockWebRequest()
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            assert GrailsWebRequest.lookup().currentRequest.is(original.currentRequest)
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

        then:
        seen.bound.currentRequest.is(wrapper)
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
    void 'a task that outlives its request runs outside a request once the container is done with the request'() {
        given: 'a task that runs on while its request completes'
        RecyclableRequest request = bindRecyclableWebRequest()
        CountDownLatch started = new CountDownLatch(1)
        CountDownLatch completed = new CountDownLatch(1)
        Map seen = [:]
        CompletableFuture<Void> running = CompletableFuture.runAsync(new GrailsWebRequestTaskDecorator().decorate {
            seen.live = GrailsWebRequest.lookup()?.currentRequest
            started.countDown()
            completed.await(10, TimeUnit.SECONDS)
            seen.detached = GrailsWebRequest.lookup()
        })
        assert started.await(10, TimeUnit.SECONDS)

        when: 'the container is done with the request and recycles it'
        destroy(request)
        completed.countDown()
        running.get(10, TimeUnit.SECONDS)

        then: 'the task had the request while it was live, and finds no web request once it has completed'
        seen == [live: request, detached: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'starting a task only reads the request, and the task shares the completion the listener put on it'() {
        given: 'a request the container has told the listener of'
        RecyclableRequest request = bindRecyclableWebRequest()
        request.attributesSet.clear()
        Map seen = [:]

        when: 'a task is started during the request, and runs once the container is done with the request'
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.webRequest = GrailsWebRequest.lookup()
        }
        List<String> setByStarting = request.attributesSet.toList()
        destroy(request)
        runOnAnotherThread(decorated)

        then: 'starting it set nothing on the request, so no attribute listener of the application ran'
        setByStarting == []

        and: 'it runs outside the request'
        seen == [webRequest: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task keeps its web request once the request has completed when the listener was not told that it came in, as without the async plugin'() {
        given: 'a task started during a request that the listener was not told of, as when WebPromises are used without the async plugin'
        RecyclableRequest request = new RecyclableRequest(new MockServletContext())
        GrailsWebMockUtil.bindMockWebRequest(request.servletContext, request, new MockHttpServletResponse())
        CountDownLatch started = new CountDownLatch(1)
        CountDownLatch completed = new CountDownLatch(1)
        Map seen = [:]
        CompletableFuture<Void> running = CompletableFuture.runAsync(new GrailsWebRequestTaskDecorator().decorate {
            started.countDown()
            completed.await(10, TimeUnit.SECONDS)
            seen.request = GrailsWebRequest.lookup()?.currentRequest
        })
        assert started.await(10, TimeUnit.SECONDS)

        when: 'the container recycles the request while the task runs'
        request.recycled = true
        completed.countDown()
        running.get(10, TimeUnit.SECONDS)

        then: 'the task still finds its web request, as in Grails 8.0.0'
        seen.request.is(request)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task that starts once its request has completed runs without a web request'() {
        given:
        RecyclableRequest request = bindRecyclableWebRequest()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.webRequest = GrailsWebRequest.lookup()
            seen.attributes = RequestContextHolder.requestAttributes
        }

        when: 'the task starts after the container has recycled the request'
        destroy(request)
        runOnAnotherThread(decorated)

        then: 'it runs as outside a request, without reading the recycled request'
        seen == [webRequest: null, attributes: null]
    }

    void 'a task runs outside a request when the container completes and recycles the request right after the task found it live'() {
        given: 'a task started during a request that the container completes and recycles as soon as the task has found it live'
        RecyclableRequest request = bindRecyclableWebRequest()
        request.setAttribute(TaskRequestCompletion.name, new CompletingOnNextCheck(request, true))
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.webRequest = GrailsWebRequest.lookup()
        }

        when:
        runOnAnotherThread(decorated)

        then: 'starting the task did not read the recycled request, and the task runs outside the request'
        seen == [webRequest: null]
    }

    void 'a task that starts once its request is recycled keeps its web request when the listener was not told that it came in, as without the async plugin'() {
        given: 'a task started during a request that the listener was not told of, as when WebPromises are used without the async plugin'
        RecyclableRequest request = new RecyclableRequest(new MockServletContext())
        GrailsWebMockUtil.bindMockWebRequest(request.servletContext, request, new MockHttpServletResponse())
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.request = GrailsWebRequest.lookup()?.currentRequest
        }

        when: 'the task starts once the container has recycled the request'
        request.recycled = true
        runOnAnotherThread(decorated)

        then: 'starting the task did not read the recycled request, and the task finds its web request, as in Grails 8.0.0'
        seen.request.is(request)
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task started from a task of a request runs outside a request once the request has completed'() {
        given: 'a task started from a task while the request is live'
        RecyclableRequest request = bindRecyclableWebRequest()
        GrailsWebRequestTaskDecorator decorator = new GrailsWebRequestTaskDecorator()
        Map seen = [:]
        Runnable[] inner = new Runnable[1]
        runOnAnotherThread(decorator.decorate {
            inner[0] = decorator.decorate { seen.webRequest = GrailsWebRequest.lookup() }
        })

        when:
        destroy(request)
        runOnAnotherThread(inner[0])

        then:
        seen == [webRequest: null]
    }

    void 'a task started from a task runs outside a request when the container completes and recycles the request right after the task started it'() {
        given: 'a request that the container completes and recycles right after a task, starting a task, found it live'
        RecyclableRequest request = bindRecyclableWebRequest()
        CompletingOnNextCheck completion = new CompletingOnNextCheck(request, false)
        request.setAttribute(TaskRequestCompletion.name, completion)
        GrailsWebRequestTaskDecorator decorator = new GrailsWebRequestTaskDecorator()
        Map seen = [:]
        Runnable[] inner = new Runnable[1]

        when: 'a task of the request starts a task, which runs once the request has been recycled'
        runOnAnotherThread(decorator.decorate {
            completion.armed = true
            inner[0] = decorator.decorate { seen.webRequest = GrailsWebRequest.lookup() }
        })
        runOnAnotherThread(inner[0])

        then: 'starting it did not read the recycled request, and it runs outside the request'
        seen == [webRequest: null]
    }

    void 'a task decorated with the web request of a task once the request has been recycled runs without a web request'() {
        given: 'the web request of a task of a request, captured as WebPromises does to decorate a callback when it runs'
        RecyclableRequest request = bindRecyclableWebRequest()
        GrailsWebRequestTaskDecorator decorator = new GrailsWebRequestTaskDecorator()
        GrailsWebRequest[] captured = new GrailsWebRequest[1]
        runOnAnotherThread(decorator.decorate { captured[0] = GrailsWebRequest.lookup() })
        assert captured[0] != null
        Map seen = [:]

        when: 'a task is decorated with it once the container has recycled the request'
        destroy(request)
        runOnAnotherThread {
            decorator.decorate({ seen.webRequest = GrailsWebRequest.lookup() } as Runnable, captured[0]).run()
        }

        then: 'decorating it did not read the recycled request, and it runs outside the request'
        seen == [webRequest: null]
    }

    void 'a callback that a task registers with a promise factory the application sets runs once the request has been recycled'() {
        given: 'a promise factory the application sets, which decorates a callback only when it runs'
        WebPromises.promiseFactory = new CachedThreadPoolPromiseFactory()
        RecyclableRequest request = bindRecyclableWebRequest()
        CountDownLatch released = new CountDownLatch(1)
        Map seen = [:]
        Promise[] callback = new Promise[1]

        when: 'a task of the request registers a callback'
        WebPromises.promiseFactory.createPromise {
            callback[0] = WebPromises.promiseFactory.createPromise {
                released.await(10, TimeUnit.SECONDS)
            }.then {
                seen.webRequest = GrailsWebRequest.lookup()
                return 'called back'
            }
        }.get(10, TimeUnit.SECONDS)

        and: 'the callback runs once the request thread is done with the request and the container has recycled it'
        RequestContextHolder.resetRequestAttributes()
        destroy(request)
        released.countDown()

        then: 'decorating the callback did not read the recycled request, and it runs outside the request'
        callback[0].get(10, TimeUnit.SECONDS) == 'called back'
        seen == [webRequest: null]

        cleanup:
        released.countDown()
        ((CachedThreadPoolPromiseFactory) WebPromises.promiseFactory).close()
        WebPromises.promiseFactory = null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task keeps its request while the asynchronous processing of the request is in progress'() {
        given: 'a request whose asynchronous processing has started'
        RecyclableRequest request = bindRecyclableWebRequest()
        request.asyncSupported = true
        request.startAsync()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.request = GrailsWebRequest.lookup()?.currentRequest
        }

        when: 'the container ends the dispatch that started the processing, as Jetty does'
        new TaskRequestListener().requestDestroyed(new ServletRequestEvent(request.servletContext, request))
        runOnAnotherThread(decorated)

        then: 'the task still has the request'
        seen.request.is(request)

        when: 'the container ends the request once the processing has completed'
        request.asyncStarted = false
        destroy(request)
        runOnAnotherThread(decorated)

        then:
        seen == [request: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task runs outside a request once the processing of a promise has completed, while the container reports it as started'() {
        given: 'a request whose asynchronous processing Grails started for a promise'
        RecyclableRequest request = bindRecyclableWebRequest()
        request.asyncSupported = true
        StandardServletAsyncWebRequest asyncWebRequest = AsyncRequestSupport.create(GrailsWebRequest.lookup())
        asyncWebRequest.startAsync()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.webRequest = GrailsWebRequest.lookup()
        }

        when: 'the processing completes before the dispatch that started it returns, and Tomcat then ends the request'
        asyncWebRequest.onComplete(new AsyncEvent(request.asyncContext))
        destroy(request)
        runOnAnotherThread(decorated)

        then:
        request.asyncStarted
        seen == [webRequest: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task runs outside a request once the processing a controller started has completed, while the container reports it as started'() {
        given: 'a request whose asynchronous processing a controller started'
        RecyclableRequest request = bindRecyclableWebRequest()
        request.asyncSupported = true
        AsyncGrailsWebRequest asyncWebRequest = new AsyncGrailsWebRequest(request, new MockHttpServletResponse(), request.servletContext)
        asyncWebRequest.startAsync()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.webRequest = GrailsWebRequest.lookup()
        }

        when: 'the processing completes before the dispatch that started it returns, and Tomcat then ends the request'
        asyncWebRequest.onComplete(new AsyncEvent(request.asyncContext))
        destroy(request)
        runOnAnotherThread(decorated)

        then:
        request.asyncStarted
        seen == [webRequest: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task runs outside a request once the container ends it after an error ended its asynchronous processing'() {
        given: 'a request whose asynchronous processing has started'
        RecyclableRequest request = bindRecyclableWebRequest()
        request.asyncSupported = true
        request.startAsync()
        Map seen = [:]
        Runnable decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.webRequest = GrailsWebRequest.lookup()
        }

        when: 'an error ended the processing, and the container no longer tells whether it has started, as Tomcat after a timeout'
        request.asyncStateUnavailable = true
        new TaskRequestListener().requestDestroyed(new ServletRequestEvent(request.servletContext, request))

        and: 'it ends the request a second time, as Tomcat does once the error dispatch has answered'
        destroy(request)
        runOnAnotherThread(decorated)

        then:
        noExceptionThrown()
        seen == [webRequest: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task keeps its request while Jetty answers an error the request sent with the error page'() {
        given: 'a task started before the request sends an error'
        final request = bindRecyclableWebRequest()
        final decorator = new GrailsWebRequestTaskDecorator()
        final seen = [:]
        final beforeError = decorator.decorate { seen.beforeError = GrailsWebRequest.lookup()?.currentRequest }

        when: 'Jetty ends the dispatch that sent the error, before it answers the error'
        request.setAttribute(JETTY_ERROR_CONTEXT, request.servletContext)
        new TaskRequestListener().requestDestroyed(new ServletRequestEvent(request.servletContext, request))
        runOnAnotherThread(beforeError)

        then:
        seen.beforeError.is(request)

        when: 'it dispatches the error page, which starts a task'
        new TaskRequestListener().requestInitialized(new ServletRequestEvent(request.servletContext, request))
        final fromErrorPage = decorator.decorate { seen.fromErrorPage = GrailsWebRequest.lookup()?.currentRequest }
        runOnAnotherThread(beforeError)
        runOnAnotherThread(fromErrorPage)

        then:
        seen.beforeError.is(request)
        seen.fromErrorPage.is(request)

        when: 'Jetty ends the request once the error page has answered'
        destroy(request)
        runOnAnotherThread(beforeError)
        runOnAnotherThread(fromErrorPage)

        then:
        seen == [beforeError: null, fromErrorPage: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task that starts once Jetty has ended a dispatch that an exception ended has its request while the error page answers'() {
        given: 'a task started before an exception ends the dispatch, which only runs its work once the error page answers'
        final request = bindRecyclableWebRequest()
        final seen = [:]
        final started = new CountDownLatch(1)
        final answering = new CountDownLatch(1)
        final decorated = new GrailsWebRequestTaskDecorator().decorate {
            started.countDown()
            answering.await(10, TimeUnit.SECONDS)
            seen.request = GrailsWebRequest.lookup()?.currentRequest
        }

        when: 'the exception leaves the filters, where the exception filter sees it'
        new JettyExceptionFilter().doFilter(request, new MockHttpServletResponse(), { ServletRequest req, ServletResponse res ->
            throw new IllegalArgumentException('failed')
        } as FilterChain)

        then:
        thrown(IllegalArgumentException)

        when: 'Jetty ends the dispatch, and the task starts'
        new TaskRequestListener().requestDestroyed(new ServletRequestEvent(request.servletContext, request))
        final task = new Thread(decorated)
        task.start()

        then: 'it starts before Jetty dispatches the error page'
        started.await(10, TimeUnit.SECONDS)

        when: 'Jetty then sends the error for the exception and dispatches the error page'
        request.setAttribute(JETTY_ERROR_CONTEXT, request.servletContext)
        new TaskRequestListener().requestInitialized(new ServletRequestEvent(request.servletContext, request))
        answering.countDown()
        task.join()

        then:
        seen.request.is(request)

        when: 'Jetty ends the request once the error page has answered'
        destroy(request)
        runOnAnotherThread(decorated)

        then:
        seen == [request: null]
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the exception filter marks a request whose dispatch an exception ends only when Jetty answers it with the error page'() {
        given:
        final request = new MockHttpServletRequest(asyncSupported: true)
        final response = new MockHttpServletResponse()
        final failure = new IllegalArgumentException('failed')

        when:
        Throwable rethrown = null
        try {
            new JettyExceptionFilter().doFilter(request, response, { ServletRequest req, ServletResponse res ->
                if (committed) {
                    res.flushBuffer()
                }
                if (asyncStarted) {
                    req.startAsync()
                }
                throw failure
            } as FilterChain)
        }
        catch (Throwable t) {
            rethrown = t
        }

        then:
        rethrown.is(failure)
        (request.getAttribute(JettyExceptionFilter.EXCEPTION) != null) == marked

        where:
        committed | asyncStarted || marked
        false     | false        || true
        true      | false        || false
        false     | true         || false
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the exception filter leaves a request whose dispatch ends without an exception unmarked'() {
        given:
        final request = new MockHttpServletRequest()

        when:
        new JettyExceptionFilter().doFilter(request, new MockHttpServletResponse(), { ServletRequest req, ServletResponse res -> } as FilterChain)

        then:
        request.getAttribute(JettyExceptionFilter.EXCEPTION) == null
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'the exception filter is registered ahead of the other filters, and only on Jetty'() {
        given:
        final servletContext = new MockServletContext()
        final registration = new JettyExceptionFilter.Registration(
                new StaticListableBeanFactory(servletContext: servletContext).getBeanProvider(ServletContext))

        expect:
        registration.order == Ordered.HIGHEST_PRECEDENCE
        registration.filterName == 'grailsJettyExceptionFilter'
        registration.determineDispatcherTypes() == EnumSet.of(DispatcherType.REQUEST, DispatcherType.ASYNC)

        and: 'the container is not Jetty'
        !registration.enabled

        when: 'the mock servlet context fails any filter added to it'
        registration.onStartup(servletContext)

        then:
        noExceptionThrown()
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task has its request again while Jetty answers an exception that the exception filter did not see with the error page'() {
        given: 'a task started before an exception that a filter ahead of the exception filter throws ends the dispatch'
        final request = bindRecyclableWebRequest()
        final seen = [:]
        final decorated = new GrailsWebRequestTaskDecorator().decorate {
            seen.request = GrailsWebRequest.lookup()?.currentRequest
        }

        when: 'Jetty ends the dispatch, then sends the error for the exception and dispatches the error page'
        new TaskRequestListener().requestDestroyed(new ServletRequestEvent(request.servletContext, request))
        request.setAttribute(JETTY_ERROR_CONTEXT, request.servletContext)
        new TaskRequestListener().requestInitialized(new ServletRequestEvent(request.servletContext, request))
        runOnAnotherThread(decorated)

        then:
        seen.request.is(request)

        when: 'Jetty ends the request once the error page has answered'
        destroy(request)
        runOnAnotherThread(decorated)

        then:
        seen == [request: null]
    }

    // Binds a web request of a request that, like Tomcat's, can no longer be used once it is recycled, once the
    // container has told the listener that the request came in, as it does before the filters bind the web request
    private static RecyclableRequest bindRecyclableWebRequest() {
        RecyclableRequest request = new RecyclableRequest(new MockServletContext())
        new TaskRequestListener().requestInitialized(new ServletRequestEvent(request.servletContext, request))
        GrailsWebMockUtil.bindMockWebRequest(request.servletContext, request, new MockHttpServletResponse())
        return request
    }

    // Ends the request as the container does: the listener is told, then the request is recycled
    private static void destroy(RecyclableRequest request) {
        new TaskRequestListener().requestDestroyed(new ServletRequestEvent(request.servletContext, request))
        request.recycled = true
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

    static class RecyclableRequest extends MockHttpServletRequest {

        boolean recycled
        boolean asyncStateUnavailable
        final List<String> attributesSet = []

        RecyclableRequest(MockServletContext servletContext) {
            super(servletContext)
        }

        @Override
        boolean isAsyncStarted() {
            if (asyncStateUnavailable) {
                throw new IllegalStateException('A non-container (application) thread attempted to use the AsyncContext after an error had occurred')
            }
            return super.isAsyncStarted()
        }

        @Override
        Object getAttribute(String name) {
            checkNotRecycled()
            return super.getAttribute(name)
        }

        @Override
        void setAttribute(String name, Object value) {
            checkNotRecycled()
            attributesSet << name
            super.setAttribute(name, value)
        }

        private void checkNotRecycled() {
            if (recycled) {
                throw new IllegalStateException('The request object has been recycled and is no longer associated with this facade')
            }
        }
    }

    // The completion of a request that the container completes, and then recycles, right after the first check once it
    // is armed found it not yet completed: the request ends right after a task found it live
    static class CompletingOnNextCheck extends TaskRequestCompletion {

        private final RecyclableRequest request
        boolean armed

        CompletingOnNextCheck(RecyclableRequest request, boolean armed) {
            this.request = request
            this.armed = armed
        }

        @Override
        boolean isCompleted() {
            if (!armed) {
                return super.isCompleted()
            }
            armed = false
            complete()
            request.recycled = true
            return false
        }
    }
}
