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
package issue12688

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import groovy.transform.CompileStatic

import jakarta.servlet.ServletRequestEvent
import jakarta.servlet.ServletRequestListener

import org.eclipse.jetty.ee11.servlet.ServletContextHandler
import org.eclipse.jetty.server.Server
import org.springframework.boot.jetty.JettyServerCustomizer

/**
 * Releases the latch a request holds once the container has ended a dispatch of it and has told the other request
 * listeners, such as the one of the async plugin: {@link Registration} adds it to Jetty ahead of the listeners that
 * Spring Boot registers, and Jetty tells the listeners that a dispatch has ended in the reverse order. When the
 * request also holds a latch of a task that waits for that, it holds the container until the task has started, once,
 * and records whether the task started before it let the container go on.
 */
@CompileStatic
class DispatchEndedListener implements ServletRequestListener {

    static final String LATCH = 'dispatchEnded'

    static final String TASK_STARTED = 'taskStarted'

    static final String HELD_UNTIL_TASK_STARTED = 'heldUntilTaskStarted'

    @Override
    void requestDestroyed(ServletRequestEvent event) {
        final request = event.servletRequest
        (request.getAttribute(LATCH) as CountDownLatch)?.countDown()
        final taskStarted = request.getAttribute(TASK_STARTED) as CountDownLatch
        if (taskStarted != null) {
            // Removed first, so the end of a later dispatch, once the task has started, does not record it again
            request.removeAttribute(TASK_STARTED)
            request.setAttribute(HELD_UNTIL_TASK_STARTED, taskStarted.await(10, TimeUnit.SECONDS))
        }
    }

    /**
     * Adds the listener to the context before Jetty starts it, so ahead of the listeners that Spring Boot registers
     * while the context starts.
     */
    static class Registration implements JettyServerCustomizer {

        @Override
        void customize(Server server) {
            server.getDescendant(ServletContextHandler).addEventListener(new DispatchEndedListener())
        }
    }
}
