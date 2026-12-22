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

import org.springframework.core.task.TaskDecorator
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder

import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Propagates the current Grails web request through a Spring-managed task executor.
 *
 * <p>The task is bound to a web request of its own for the request it was started during. That web request is
 * bound to the task's thread only, not stored on the request, which the request thread is still processing, so
 * {@link GrailsWebRequest#lookup(jakarta.servlet.http.HttpServletRequest)} finds the request thread's own web
 * request there and the task's in the task.</p>
 *
 * <p>When the async plugin is active, the task's web request is detached once the container is done with the request:
 * {@link GrailsWebRequest#lookup()} returns {@code null} in the task, so code that finds the request through it, such
 * as data binding, behaves as it does outside a request. A task that starts after that runs without a web request,
 * provided it was decorated while the request was live. Without the plugin, as with standalone
 * {@link grails.async.web.WebPromises}, nothing tells the task that the container is done with the request, so it
 * keeps its web request then.</p>
 *
 * @since 8.0
 */
@CompileStatic
class GrailsWebRequestTaskDecorator implements TaskDecorator {

    @Override
    Runnable decorate(Runnable task) {
        return decorate(task, GrailsWebRequest.lookup())
    }

    /**
     * Decorates a task with the web request of the request it is started during. Decorate it while that request is
     * live: decorating it reads the request, which can fail once the container has recycled the request. Running the
     * decorated task doesn't read the request.
     *
     * @param task the task
     * @param captured the web request the task is started with, or {@code null} when it is started outside a request
     * @return the decorated task
     */
    Runnable decorate(Runnable task, GrailsWebRequest captured) {
        if (captured == null) {
            return task
        }

        TaskRequestCompletion completion = TaskRequestCompletion.of(captured)
        // Created while the request is live, as creating a web request reads the request. When the task starts, the
        // container may have recycled the request, even right after the task found it not yet completed
        TaskWebRequest taskWebRequest = new TaskWebRequest(captured, completion)
        return () -> {
            RequestAttributes previous = RequestContextHolder.getRequestAttributes()
            if (completion.completed) {
                RequestContextHolder.resetRequestAttributes()
            }
            else {
                // Bound to the task's thread only: the request is still shared with the request thread, which
                // would find the task's web request on it from then on, and a task that outlives the response,
                // such as a fire-and-forget task, would write it to a request the container may have recycled
                RequestContextHolder.setRequestAttributes(taskWebRequest)
            }
            try {
                task.run()
            }
            finally {
                if (previous == null) {
                    RequestContextHolder.resetRequestAttributes()
                }
                else {
                    RequestContextHolder.setRequestAttributes(previous)
                }
            }
        }
    }
}
