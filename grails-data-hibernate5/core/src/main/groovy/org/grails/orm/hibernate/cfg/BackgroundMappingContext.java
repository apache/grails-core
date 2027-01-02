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
package org.grails.orm.hibernate.cfg;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.metrics.StartupStep;

import org.grails.datastore.mapping.core.connections.ConnectionSourceSettings;
import org.grails.orm.hibernate.connections.HibernateConnectionSourceSettings;

/**
 * A {@link HibernateMappingContext} that is built on a thread of its own, started before the
 * {@link org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory} that is to use it exists, so that the domain classes are mapped while the
 * thread that starts the application goes on.
 *
 * <p>The factory is handed it with {@link org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory#setBackgroundMappingContext}, and
 * {@link #take takes} it in place of building a mapping context of its own only when it builds one from the same
 * inputs: the same persistent classes, the same context object, and settings of the default connection source that
 * agree on everything the mapping context is built from, the multi-tenancy mode, the custom types and the default
 * mapping, constraints and nullability. With any other inputs the factory builds its own, once the thread has ended,
 * so the mapping context is never one built from what the factory was not given. The mapping context is built with
 * the context class loader it is given, and what the build throws is thrown to the factory that takes it.</p>
 *
 * <p>When the context object is an application context whose start is recorded, the build is recorded as a startup
 * task of the thread, and a thread that waits for it, to take it or for the thread to end, as a wait for that
 * task. A mapping context the factory builds itself, with {@link #build}, is recorded as the same task, of the
 * thread that builds it.</p>
 *
 * @since 10.0
 */
public final class BackgroundMappingContext implements AutoCloseable {

    /** The name of the thread the mapping context is built on. */
    public static final String THREAD_NAME = "hibernate-bootstrap-mapping-context";

    private static final Logger LOG = LoggerFactory.getLogger(BackgroundMappingContext.class);

    /** How long a wait for the build goes before it looks whether the build waits for the waiting thread. */
    private static final long WAIT_SLICE_MILLIS = 200;

    /** How long {@link #close()} waits for the thread to end. */
    private static final long CLOSE_TIMEOUT_MILLIS = 60_000;

    private final HibernateConnectionSourceSettings settings;
    private final Object contextObject;
    private final Class<?>[] persistentClasses;
    private final Thread thread;
    private final ApplicationStartup startup;
    private final AtomicBoolean claimed = new AtomicBoolean();
    private volatile FutureTask<HibernateMappingContext> build;

    private BackgroundMappingContext(
            HibernateConnectionSourceSettings settings,
            Object contextObject,
            Class<?>[] persistentClasses,
            FutureTask<HibernateMappingContext> build,
            Thread thread,
            ApplicationStartup startup) {
        this.settings = settings;
        this.contextObject = contextObject;
        this.persistentClasses = persistentClasses;
        this.build = build;
        this.thread = thread;
        this.startup = startup;
    }

    /**
     * Starts building the mapping context of the given classes on a daemon thread named {@value #THREAD_NAME}, as
     * {@link org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory} builds it for the default connection source.
     *
     * @param settings the settings of the default connection source
     * @param contextObject the object the mapping and constraints closures of the classes are called with, the
     *                      application context of an application
     * @param classLoader the context class loader of the thread
     * @param persistentClasses the classes to map
     * @return the mapping context being built
     */
    public static BackgroundMappingContext start(
            HibernateConnectionSourceSettings settings,
            Object contextObject,
            ClassLoader classLoader,
            Class<?>... persistentClasses) {
        Objects.requireNonNull(settings, "The settings of the default connection source are required");
        Class<?>[] classes = persistentClasses != null ? persistentClasses.clone() : new Class<?>[0];
        ApplicationStartup startup = BackgroundStartupSteps.of(contextObject);
        FutureTask<HibernateMappingContext> build = new FutureTask<>(() -> BackgroundStartupSteps.task(
                startup, BackgroundStartupSteps.MAPPING, () -> new HibernateMappingContext(settings, contextObject, classes)));
        Thread thread = new Thread(build, THREAD_NAME);
        thread.setDaemon(true);
        thread.setContextClassLoader(classLoader);
        BackgroundMappingContext background =
                new BackgroundMappingContext(settings, contextObject, classes, build, thread, startup);
        thread.start();
        LOG.debug("Building the mapping context of {} classes on thread [{}]", classes.length, THREAD_NAME);
        return background;
    }

    /**
     * Builds the mapping context of the given classes on the calling thread, as
     * {@link org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory} builds it when none is built on a
     * thread of its own, or the one built there is not used. When the context object is an application context whose
     * start is recorded, the build is recorded as the startup task a build on a thread of its own is, of the calling
     * thread, and otherwise it costs nothing more than the build.
     *
     * @param settings the settings of the default connection source
     * @param contextObject the object the mapping and constraints closures of the classes are called with, the
     *                      application context of an application
     * @param persistentClasses the classes to map
     * @return the mapping context
     * @since 10.0
     */
    public static HibernateMappingContext build(
            HibernateConnectionSourceSettings settings,
            Object contextObject,
            Class<?>... persistentClasses) {
        try {
            return BackgroundStartupSteps.task(BackgroundStartupSteps.of(contextObject), BackgroundStartupSteps.MAPPING,
                    () -> new HibernateMappingContext(settings, contextObject, persistentClasses));
        }
        catch (RuntimeException | Error e) {
            throw e;
        }
        catch (Exception e) {
            throw new IllegalStateException("Failed to map the domain classes", e);
        }
    }

    /**
     * Takes the mapping context when it is built from the given inputs, waiting for the build.
     *
     * @param settings the settings of the default connection source the caller would build its mapping context with
     * @param contextObject the context object the caller would build it with
     * @param persistentClasses the classes the caller would map
     * @return the mapping context, or {@code null} when it is built from other inputs, or was taken or closed before,
     *         in which case the thread has ended and the caller builds its own
     * @throws RuntimeException what the build threw, when it failed
     * @throws IllegalStateException when the build waits for a lock the calling thread holds, as a mapping or
     *         constraints closure that looks up a bean of an application context the calling thread is creating a
     *         bean of does, or when the calling thread is interrupted
     */
    public HibernateMappingContext take(
            HibernateConnectionSourceSettings settings,
            Object contextObject,
            Class<?>... persistentClasses) {
        if (!claimed.compareAndSet(false, true)) {
            return null;
        }
        String difference = difference(settings, contextObject, persistentClasses);
        if (difference != null) {
            LOG.debug("The mapping context built on thread [{}] is not used: {}", THREAD_NAME, difference);
            release();
            return null;
        }
        FutureTask<HibernateMappingContext> taken = build;
        build = null;
        long start = System.nanoTime();
        StartupStep waiting = taken.isDone() ? null : BackgroundStartupSteps.startWait(startup, BackgroundStartupSteps.MAPPING);
        HibernateMappingContext mappingContext;
        try {
            mappingContext = await(taken);
        }
        finally {
            if (waiting != null) {
                waiting.end();
            }
        }
        LOG.debug("Took the mapping context built on thread [{}] after waiting {} ms", THREAD_NAME,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        return mappingContext;
    }

    /**
     * Gives up the mapping context, unless it has been taken, and waits for the thread to end, so that no other
     * mapping context is built while it runs. A mapping context that is given up is never used, and what its build
     * threw is not thrown.
     */
    @Override
    public void close() {
        if (claimed.compareAndSet(false, true)) {
            LOG.debug("The mapping context built on thread [{}] is not used: it was not taken", THREAD_NAME);
            release();
        }
        else {
            awaitEnd();
        }
    }

    private void release() {
        awaitEnd();
        build = null;
    }

    /**
     * Waits for the thread to end, for at most {@link #CLOSE_TIMEOUT_MILLIS}, and no longer once it waits for a
     * lock the waiting thread holds.
     */
    private void awaitEnd() {
        Thread waiting = Thread.currentThread();
        if (waiting == thread) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLOSE_TIMEOUT_MILLIS);
        StartupStep waitingStep = thread.isAlive() ? BackgroundStartupSteps.startWait(startup, BackgroundStartupSteps.MAPPING) : null;
        try {
            while (thread.isAlive()) {
                if (waitsFor(waiting) || System.nanoTime() > deadline) {
                    LOG.warn("Thread [{}] has not ended; the mapping context it builds is not used", THREAD_NAME);
                    return;
                }
                thread.join(WAIT_SLICE_MILLIS);
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        finally {
            if (waitingStep != null) {
                waitingStep.end();
            }
        }
    }

    private HibernateMappingContext await(FutureTask<HibernateMappingContext> taken) {
        Thread waiting = Thread.currentThread();
        try {
            while (true) {
                try {
                    return taken.get(WAIT_SLICE_MILLIS, TimeUnit.MILLISECONDS);
                }
                catch (TimeoutException e) {
                    if (waitsFor(waiting)) {
                        throw new IllegalStateException("The mapping context built on thread [" + THREAD_NAME +
                                "] waits for a lock that thread [" + waiting.getName() + "], which waits for the " +
                                "mapping context, holds. A mapping or constraints closure that looks up a bean " +
                                "while the application context is created does so; with " +
                                "grails.gorm.hibernate.asyncBootstrap, domain classes are mapped before the beans " +
                                "of the application context exist.");
                    }
                }
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "Interrupted while the mapping context was being built on thread [" + THREAD_NAME + "]", e);
        }
        catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(
                    "Failed to build the mapping context on thread [" + THREAD_NAME + "]", cause);
        }
    }

    /**
     * Whether the thread of the build waits for a lock the given thread holds.
     */
    private boolean waitsFor(Thread owner) {
        ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.threadId());
        return info != null && info.getLockOwnerId() == owner.threadId();
    }

    private String difference(
            HibernateConnectionSourceSettings actual, Object actualContextObject, Class<?>[] actualClasses) {
        if (actualContextObject != contextObject) {
            return "it was built with another context object";
        }
        if (!Arrays.equals(actualClasses, persistentClasses)) {
            return "it was built from other persistent classes";
        }
        return settingsDifference(settings, actual);
    }

    /**
     * What differs between two settings of the default connection source in what a mapping context is built from,
     * or {@code null}.
     */
    private static String settingsDifference(ConnectionSourceSettings built, ConnectionSourceSettings actual) {
        if (actual == null) {
            return "no settings were given";
        }
        if (built.getMultiTenancy().getMode() != actual.getMultiTenancy().getMode()) {
            return "the multi-tenancy mode differs";
        }
        if (!Objects.equals(built.getCustom().getTypes(), actual.getCustom().getTypes())) {
            return "the custom types differ";
        }
        if (!Objects.equals(built.getDefault().getMapping(), actual.getDefault().getMapping())) {
            return "the default mapping differs";
        }
        if (!Objects.equals(built.getDefault().getConstraints(), actual.getDefault().getConstraints())) {
            return "the default constraints differ";
        }
        if (built.getDefault().isNullable() != actual.getDefault().isNullable()) {
            return "the default nullability differs";
        }
        return null;
    }
}
