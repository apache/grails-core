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
package org.grails.orm.hibernate.cfg

import java.util.concurrent.Callable

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.core.metrics.StartupStep

/**
 * Reports the work of GORM for Hibernate while an application starts, the mapping of the domain classes, the
 * build of each session factory and the generation of the proxy classes ahead of it, as a task of the thread that
 * does it, whether that is a thread the work is handed to or the thread that starts the application, and a wait for
 * work handed to another thread as a wait of the thread that waits. Both are steps of the application context's {@link ApplicationStartup}, named and tagged as
 * Grails records a startup task and a wait for one, so the startup progress page and report show the work, next to
 * the start or as part of it, and any other recorder of the start records it. They cost nothing when nothing records
 * the start: the work is then done as it is without them.
 */
@CompileStatic
@PackageScope
final class BackgroundStartupSteps {

    /** What the thread of a {@link BackgroundMappingContext} does. */
    public static final String MAPPING = 'Mapping the domain classes'

    private static final String TASK_STEP = 'grails.startup.task'
    private static final String WAIT_STEP = 'grails.startup.task.wait'
    private static final String ITEM_STEP = 'grails.startup.task.item'
    private static final String DESCRIPTION_TAG = 'description'
    private static final String THREAD_TAG = 'thread'
    private static final String EXCEPTION_TAG = 'exception'
    private static final String MESSAGE_TAG = 'message'
    private static final String ITEM_TAG = 'item'

    private BackgroundStartupSteps() {
    }

    /** What the thread that builds the session factory of the given data source does. */
    static String sessionFactory(String dataSourceName) {
        "Building the session factory of data source [${dataSourceName}]".toString()
    }

    /**
     * The application startup of the given application context, or one that records nothing when it is none, or has
     * none.
     */
    static ApplicationStartup of(Object applicationContext) {
        ApplicationStartup startup = applicationContext instanceof ConfigurableApplicationContext ?
                ((ConfigurableApplicationContext) applicationContext).applicationStartup :
                null
        startup ?: ApplicationStartup.DEFAULT
    }

    /** Whether anything records the start the given application startup records. */
    static boolean isRecorded(ApplicationStartup startup) {
        startup != ApplicationStartup.DEFAULT
    }

    /**
     * Does the work on the calling thread as a task with the given description, recording what it throws, or only
     * does it when nothing records the start.
     */
    static <T> T task(ApplicationStartup startup, String description, Callable<T> work) throws Exception {
        if (!isRecorded(startup)) {
            return work.call()
        }
        StartupStep step = startup.start(TASK_STEP)
                .tag(DESCRIPTION_TAG, description)
                .tag(THREAD_TAG, Thread.currentThread().name)
        try {
            return work.call()
        }
        catch (Throwable failure) {
            step.tag(EXCEPTION_TAG, failure.class.name)
            step.tag(MESSAGE_TAG, String.valueOf(failure.message))
            throw failure
        }
        finally {
            step.end()
        }
    }

    /**
     * Begins a task of the calling thread with the given description, which lasts until the step returned is ended.
     */
    static StartupStep startTask(ApplicationStartup startup, String description) {
        startup.start(TASK_STEP)
                .tag(DESCRIPTION_TAG, description)
                .tag(THREAD_TAG, Thread.currentThread().name)
    }

    /**
     * Begins an item of the work of the task the calling thread has begun, which lasts until the step returned is
     * ended.
     */
    static StartupStep startItem(ApplicationStartup startup, String name) {
        startup.start(ITEM_STEP).tag(ITEM_TAG, name)
    }

    /**
     * Begins a wait of the calling thread for the task with the given description, which lasts until the step
     * returned is ended.
     */
    static StartupStep startWait(ApplicationStartup startup, String description) {
        startup.start(WAIT_STEP)
                .tag(DESCRIPTION_TAG, description)
                .tag(THREAD_TAG, Thread.currentThread().name)
    }
}
