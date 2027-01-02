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
package grails.boot

import groovy.transform.CompileStatic

import org.springframework.context.ApplicationContext
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.core.metrics.StartupStep

/**
 * Reports that a thread waits, while the application starts, for a {@link StartupTask} that another thread
 * does, such as the thread that starts the application waiting for work it handed to another thread before it
 * can go on. The wait is what tells whether running the task on another thread made the start any quicker:
 * the time the task took, less the time spent waiting for it, is the time it saved.
 *
 * <p>The wait names the task by the description the task was started with, and lasts until it is closed:</p>
 *
 * <pre>
 * try (StartupWait wait = StartupWait.start(applicationContext, 'Warming the price cache')) {
 *     warming.get()
 * }
 * </pre>
 *
 * <p>A wait may begin before the task does, while the task still waits for a thread to run on. It is recorded
 * as a step of the context's {@link ApplicationStartup} named {@value StartupTask#WAIT_STEP}, tagged with the
 * description of the task and the name of the waiting thread, so like a task it costs nothing when nothing
 * records the start. A wait that would be over at once, because the task has already finished, need not be
 * reported.</p>
 *
 * @since 10.0
 */
@CompileStatic
final class StartupWait implements AutoCloseable {

    private final StartupStep step

    private boolean closed

    private StartupWait(ApplicationStartup startup, String description) {
        step = startup.start(StartupTask.WAIT_STEP)
                .tag(StartupTask.DESCRIPTION_TAG, description)
                .tag(StartupTask.THREAD_TAG, Thread.currentThread().name)
    }

    /**
     * Begins a wait of the calling thread for a task, recorded by the application startup of the given context.
     *
     * @param context the context that is starting
     * @param description the description of the task waited for, as the task was started with
     */
    static StartupWait start(ApplicationContext context, String description) {
        start(StartupTask.applicationStartup(context), description)
    }

    /**
     * Begins a wait of the calling thread for a task, recorded by the given application startup.
     *
     * @param startup the application startup recording the start
     * @param description the description of the task waited for, as the task was started with
     */
    static StartupWait start(ApplicationStartup startup, String description) {
        new StartupWait(startup, description)
    }

    /** Ends the wait. */
    @Override
    void close() {
        if (!closed) {
            closed = true
            step.end()
        }
    }
}
