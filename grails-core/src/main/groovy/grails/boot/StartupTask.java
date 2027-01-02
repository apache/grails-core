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
package grails.boot;

import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.metrics.StartupStep;

/**
 * Reports the progress of a piece of work an application or plugin does while the application starts,
 * such as running database migrations or loading reference data, so that whatever follows the start can
 * show how far it has got: the startup progress page and report, or the {@code startup} endpoint of
 * Spring Boot Actuator.
 *
 * <p>A task has a description and, when it is known, the number of items of work it will do, which a task that
 * only finds out once it has begun gives with {@link #setTotal(int)}. Each item is begun with a name and ended when it
 * is done:</p>
 *
 * <pre>
 * try (StartupTask task = StartupTask.start(applicationContext, 'Loading reference data', files.size())) {
 *     for (File file in files) {
 *         task.startItem(file.name)
 *         load(file)
 *         task.endItem()
 *     }
 * }
 * </pre>
 *
 * <p>The task and its items are recorded as steps of the context's {@link ApplicationStartup}, named
 * {@value #TASK_STEP} and {@value #ITEM_STEP}, so a task costs nothing when nothing records the start.
 * Work done only to report a task, such as counting its items, can be skipped then, which
 * {@link #isRecorded(ApplicationContext)} tells.</p>
 *
 * <p>A task is reported from the thread that does its work, which need not be the thread that starts the
 * application: work handed to another thread, so that the start goes on while it runs, is reported from that
 * thread, and its step is tagged with the name of the thread. A task that fails says so with
 * {@link #failed(Throwable)} before it is closed. A thread that has to wait for such a task before it can go
 * on reports the wait with {@link StartupWait}, naming the task by its description:</p>
 *
 * <pre>
 * executor.execute {
 *     try (StartupTask task = StartupTask.start(applicationContext, 'Warming the price cache', -1)) {
 *         try {
 *             warm()
 *         }
 *         catch (Exception e) {
 *             task.failed(e)
 *             throw e
 *         }
 *     }
 * }
 * </pre>
 *
 * @since 8.1
 */
public final class StartupTask implements AutoCloseable {

    /** The name of the startup step that records a task. */
    public static final String TASK_STEP = "grails.startup.task";

    /** The name of the startup step that records one item of a task's work. */
    public static final String ITEM_STEP = "grails.startup.task.item";

    /**
     * The name of the startup step that records a thread waiting for a task another thread does.
     *
     * @since 10.0
     * @see StartupWait
     */
    public static final String WAIT_STEP = "grails.startup.task.wait";

    /** The tag of a task's step that describes the task, and of a wait's step that describes the task waited for. */
    public static final String DESCRIPTION_TAG = "description";

    /** The tag of a task's step that says how many items the task will do, when that is known. */
    public static final String TOTAL_TAG = "total";

    /** The tag of an item's step that names the item. */
    public static final String ITEM_TAG = "item";

    /**
     * The tag of a task's step, and of a wait's step, that names the thread it runs on.
     *
     * @since 10.0
     */
    public static final String THREAD_TAG = "thread";

    /**
     * The tag of a failed task's step that names the class of the exception it failed with, as Spring tags the step
     * of a bean that could not be created.
     *
     * @since 10.0
     */
    public static final String EXCEPTION_TAG = "exception";

    /**
     * The tag of a failed task's step that holds the message of the exception it failed with.
     *
     * @since 10.0
     */
    public static final String MESSAGE_TAG = "message";

    private final ApplicationStartup startup;

    private final StartupStep step;

    private StartupStep item;

    private boolean closed;

    /** Whether the step says how many items the task will do, which it says once. */
    private boolean totalled;

    private StartupTask(ApplicationStartup startup, String description, int total) {
        this.startup = startup;
        StartupStep taskStep = startup.start(TASK_STEP)
                .tag(DESCRIPTION_TAG, description)
                .tag(THREAD_TAG, Thread.currentThread().getName());
        if (total >= 0) {
            taskStep.tag(TOTAL_TAG, String.valueOf(total));
            totalled = true;
        }
        this.step = taskStep;
    }

    /**
     * Begins a task, recorded by the application startup of the given context.
     *
     * @param context the context that is starting
     * @param description what the task does, such as {@code Running database migrations}
     * @param total how many items the task will do, or a negative number when that is not known
     */
    public static StartupTask start(ApplicationContext context, String description, int total) {
        return start(applicationStartup(context), description, total);
    }

    /**
     * Begins a task, recorded by the given application startup.
     *
     * @param startup the application startup recording the start
     * @param description what the task does, such as {@code Running database migrations}
     * @param total how many items the task will do, or a negative number when that is not known
     */
    public static StartupTask start(ApplicationStartup startup, String description, int total) {
        return new StartupTask(startup, description, total);
    }

    /**
     * Whether anything records the start of the given context, without which a task can skip work done
     * only to report it.
     */
    public static boolean isRecorded(ApplicationContext context) {
        return applicationStartup(context) != ApplicationStartup.DEFAULT;
    }

    /**
     * Says how many items the task will do, for a task started without a total because it could not be known then,
     * such as one that finds out what it has to do only once it has begun. The step of the task is tagged with the
     * total as if the task had been started with it. A task says how many items it will do once: a task started with
     * a total, or given one already, keeps the one it has, and so does a task that is closed.
     *
     * @param total how many items the task will do; a negative number says nothing
     * @since 10.0
     */
    public void setTotal(int total) {
        if (closed || totalled || total < 0) {
            return;
        }
        totalled = true;
        step.tag(TOTAL_TAG, String.valueOf(total));
    }

    /** Begins the next item of work, ending the one before if it has not been ended. */
    public void startItem(String name) {
        endItem();
        item = startup.start(ITEM_STEP).tag(ITEM_TAG, name);
    }

    /** Ends the item of work in progress, if there is one. */
    public void endItem() {
        if (item != null) {
            item.end();
            item = null;
        }
    }

    /**
     * Records that the task failed with the given exception. The task is still closed as any other, and what
     * failed is recorded with it; a task that is already closed records nothing more.
     *
     * @param failure the exception the task failed with
     * @since 10.0
     */
    public void failed(Throwable failure) {
        if (closed || failure == null) {
            return;
        }
        step.tag(EXCEPTION_TAG, failure.getClass().getName());
        step.tag(MESSAGE_TAG, String.valueOf(failure.getMessage()));
    }

    /** Ends the task, and the item of work in progress if there is one. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        endItem();
        step.end();
    }

    static ApplicationStartup applicationStartup(ApplicationContext context) {
        return context instanceof ConfigurableApplicationContext configurable ? configurable.getApplicationStartup() : ApplicationStartup.DEFAULT;
    }
}
