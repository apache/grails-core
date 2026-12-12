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

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletRequestEvent
import jakarta.servlet.ServletRequestListener

import grails.async.web.AsyncGrailsWebRequest

/**
 * Tells the tasks started during a request when the container is done with it, before it recycles the request, so
 * their web requests are detached from then on. It puts the completion that the tasks share on the request when the
 * request comes in, so starting a task only reads the request. The async plugin registers it ahead of the other
 * request listeners, so the container tells it last that a dispatch has ended, and work that another listener hands
 * the request to then still has it.
 *
 * <p>Every container notifies it when a dispatch of the request ends. That is the end of the request unless the
 * container dispatches it again, which it may do after asynchronous processing has started, and which Jetty does
 * after it has ended a dispatch that sent an error or that an exception ended: it dispatches the error page. Jetty
 * tells that an error was sent, and {@link JettyExceptionFilter} that an exception ended the dispatch.</p>
 */
@PackageScope
@CompileStatic
class TaskRequestListener implements ServletRequestListener {

    // Jetty sets it when an error is sent, also for an exception that ended a dispatch, and removes it once it has
    // answered the error
    private static final String JETTY_ERROR_CONTEXT = 'org.eclipse.jetty.server.error_context'

    private static final String ERROR_PAGE_DISPATCH = TaskRequestListener.name + '.ERROR_PAGE_DISPATCH'

    @Override
    void requestInitialized(ServletRequestEvent event) {
        ServletRequest request = event.servletRequest
        TaskRequestCompletion.attach(request)
        if (request.getAttribute(JETTY_ERROR_CONTEXT) != null) {
            // Jetty dispatches the error page. When an exception that the exception filter didn't see, as a filter
            // ahead of it can throw, ended the dispatch before it, nothing told that the error page would follow, so
            // the request counted as completed until now
            request.setAttribute(ERROR_PAGE_DISPATCH, Boolean.TRUE)
            TaskRequestCompletion.find(request).reopen()
        }
    }

    @Override
    void requestDestroyed(ServletRequestEvent event) {
        ServletRequest request = event.servletRequest
        TaskRequestCompletion completion = TaskRequestCompletion.find(request)
        if (completion != null && !completion.completed && isDone(request)) {
            completion.complete()
        }
    }

    private static boolean isDone(ServletRequest request) {
        if ((request.getAttribute(JETTY_ERROR_CONTEXT) != null || request.getAttribute(JettyExceptionFilter.EXCEPTION) != null)
                && request.getAttribute(ERROR_PAGE_DISPATCH) == null) {
            // Jetty ended the dispatch that sent an error, or that an exception ended, and has yet to answer the error
            return false
        }
        boolean asyncStarted
        try {
            asyncStarted = request.asyncStarted
        }
        catch (IllegalStateException ignored) {
            // Tomcat no longer tells once an error ended the asynchronous processing, as a timeout does
            return true
        }
        if (!asyncStarted) {
            return true
        }
        // Jetty also ends the dispatch that started asynchronous processing this way, while it is in progress, and
        // Tomcat ends a request whose asynchronous processing completed before that dispatch returned while it still
        // reports it as started. Spring's WebAsyncManager leaves the request once the processing completes, but the
        // async web request of a controller's startAsync() and the processing of a promise leave their completion on
        // it. When nothing says the processing has completed, the tasks keep the request, as before.
        AsyncGrailsWebRequest asyncWebRequest = (AsyncGrailsWebRequest) request.getAttribute(AsyncGrailsWebRequest.WEB_REQUEST)
        return asyncWebRequest?.asyncComplete || AsyncRequestSupport.isComplete(request)
    }
}
