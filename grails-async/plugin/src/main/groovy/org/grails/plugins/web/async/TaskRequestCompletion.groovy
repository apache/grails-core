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

import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Whether the container is done with the request that tasks were started during. {@link TaskRequestListener} puts it
 * on the request when the request comes in, the tasks share it through the request, and the listener completes it, so
 * the web requests of the tasks are detached from then on, unless the container dispatches the request again.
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
     * other tasks of that request. Finding it only reads the request.
     *
     * @param webRequest the web request a task is started with, while its request is live
     * @return the completion of its request, or one that never completes when the listener was not told that the
     *         request came in, as when the async plugin is not active
     */
    static TaskRequestCompletion of(GrailsWebRequest webRequest) {
        if (webRequest instanceof TaskWebRequest) {
            return webRequest.completion
        }
        return find(webRequest.currentRequest) ?: new TaskRequestCompletion()
    }

    /**
     * Puts a completion on a request that comes in, unless an earlier dispatch of the request has put one on it.
     *
     * @param request the request
     */
    static void attach(ServletRequest request) {
        if (find(request) == null) {
            request.setAttribute(ATTRIBUTE, new TaskRequestCompletion())
        }
    }

    /**
     * @param request a request
     * @return the completion of the request, or {@code null} when the listener was not told that it came in
     */
    static TaskRequestCompletion find(ServletRequest request) {
        return (TaskRequestCompletion) request.getAttribute(ATTRIBUTE)
    }

    /**
     * Completes the request, as the container is done with it.
     */
    void complete() {
        completed = true
    }

    /**
     * Takes the completion back, as the container dispatches the request again.
     */
    void reopen() {
        completed = false
    }
}
