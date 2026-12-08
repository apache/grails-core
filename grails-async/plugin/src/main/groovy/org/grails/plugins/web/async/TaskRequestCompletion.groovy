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

import grails.async.web.AsyncGrailsWebRequest
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Whether the container is done with the request that tasks were started during. The tasks share it through the
 * request, and {@link TaskRequestListener} completes it, so the web requests of the tasks are detached from then on.
 */
@PackageScope
@CompileStatic
class TaskRequestCompletion {

    private static final String ATTRIBUTE = TaskRequestCompletion.name

    private volatile boolean completed

    /**
     * @return whether the container is done with the request
     */
    boolean isCompleted() {
        return completed
    }

    /**
     * The completion of the request a web request was created for, which a task started with it shares with the
     * other tasks of that request.
     *
     * @param webRequest the web request a task is started with, while its request is live
     * @return the completion of its request
     */
    static TaskRequestCompletion of(GrailsWebRequest webRequest) {
        if (webRequest instanceof TaskWebRequest) {
            return webRequest.completion
        }
        ServletRequest request = webRequest.currentRequest
        synchronized (TaskRequestCompletion) {
            TaskRequestCompletion completion = (TaskRequestCompletion) request.getAttribute(ATTRIBUTE)
            if (completion == null) {
                completion = new TaskRequestCompletion()
                request.setAttribute(ATTRIBUTE, completion)
            }
            return completion
        }
    }

    /**
     * Completes the request that the container is about to recycle, unless its asynchronous processing may still
     * be in progress.
     *
     * @param request the request the container has finished a dispatch of
     */
    static void destroyed(ServletRequest request) {
        TaskRequestCompletion completion = (TaskRequestCompletion) request.getAttribute(ATTRIBUTE)
        if (completion != null && !completion.completed && isDone(request)) {
            completion.@completed = true
        }
    }

    // Jetty also ends the dispatch that started asynchronous processing this way, while it is in progress, and
    // Tomcat ends a request whose asynchronous processing completed before that dispatch returned while it still
    // reports it as started. Spring's WebAsyncManager leaves the request once the processing completes, but the
    // async web request of a controller's startAsync() and the processing of a promise leave their completion on
    // it. When nothing says the processing has completed, the tasks keep the request, as before.
    private static boolean isDone(ServletRequest request) {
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
        AsyncGrailsWebRequest asyncWebRequest = (AsyncGrailsWebRequest) request.getAttribute(AsyncGrailsWebRequest.WEB_REQUEST)
        return asyncWebRequest?.asyncComplete || AsyncRequestSupport.isComplete(request)
    }
}
