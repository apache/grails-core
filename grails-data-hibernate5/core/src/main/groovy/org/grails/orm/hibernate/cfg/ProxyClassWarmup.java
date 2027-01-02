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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.persistence.Entity;

import org.hibernate.proxy.HibernateProxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.NativeDetector;
import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.metrics.StartupStep;

import org.grails.datastore.mapping.core.connections.ConnectionSourcesSupport;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.orm.hibernate.proxy.GroovyProxyClassBuilder;

/**
 * Generates the proxy classes of the domain classes of a data source on a few threads of their own, from when the
 * session factory of the data source begins to be built, so that Hibernate finds them generated as it creates the
 * persister of each entity.
 *
 * <p>The threads generate each class as Hibernate asks for it, with the {@link GroovyProxyClassBuilder} of the
 * session factory, for the domain classes GORM maps to the data source, and take them in the order the mapping
 * context lists them. Hibernate asks for a class the threads have generated and is given it; for one a thread is
 * generating, it waits for that thread; and one no thread has begun, it generates itself. A class a thread could not
 * generate is not generated again while the threads run: Hibernate is given the exception the thread threw, and
 * handles it as it handles its own failure to generate a proxy class.</p>
 *
 * <p>Generating a proxy class loads and links the proxy classes and the classes their methods name, but initializes
 * none of them. The first thread generates the first class alone, so that the classes of the library that generates
 * them are initialized on one thread, and then starts the others. The threads are daemon threads, in the thread group
 * of the thread that builds the session factory, with the context class loader of the build. They stop once every
 * class is generated, and when the build ends, whether it succeeded or not: each finishes the class it is on, and the
 * thread that stops them waits for that. When the start of the application context is recorded, each thread reports
 * its work as a startup task, with an item for each class.</p>
 *
 * @since 10.0
 */
final class ProxyClassWarmup {

    /** The prefix of the names of the threads, followed by the name of the data source and the number of the thread. */
    static final String THREAD_NAME_PREFIX = "hibernate-proxy-warmup-";

    /** The most threads a warm-up starts. */
    static final int MAX_THREADS = 4;

    private static final Logger LOG = LoggerFactory.getLogger(ProxyClassWarmup.class);

    /** The interfaces of the proxy class of an entity GORM maps, as Hibernate asks for it. */
    private static final Class<?>[] PROXY_INTERFACES = {HibernateProxy.class};

    /** How long a stop waits for the threads to finish the classes they are on. */
    private static final long STOP_TIMEOUT_MILLIS = 10_000;

    /** How long a stop waits for a thread before it looks again. */
    private static final long JOIN_SLICE_MILLIS = 50;

    private final String dataSourceName;
    private final List<Class<?>> entityClasses;
    private final GroovyProxyClassBuilder builder;
    private final ApplicationStartup startup;
    private final boolean recorded;
    private final AtomicInteger next = new AtomicInteger();
    private final List<Thread> threads = new ArrayList<>();
    private final Queue<Class<?>> failed = new ConcurrentLinkedQueue<>();
    private volatile boolean stopped;

    private ProxyClassWarmup(
            String dataSourceName,
            List<Class<?>> entityClasses,
            GroovyProxyClassBuilder builder,
            ApplicationStartup startup) {
        this.dataSourceName = dataSourceName;
        this.entityClasses = entityClasses;
        this.builder = builder;
        this.startup = startup;
        this.recorded = BackgroundStartupSteps.isRecorded(startup);
    }

    /** What each thread does, as its startup task describes it. */
    static String description(String dataSourceName) {
        return "Generating the proxy classes of data source [" + dataSourceName + "]";
    }

    /**
     * The number of threads a warm-up starts: half the processors the JVM may use, between one and
     * {@value #MAX_THREADS}, so that it leaves processors to the thread that builds the session factory and to the
     * other work of the start.
     */
    static int threadCount() {
        return Math.max(1, Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors() / 2));
    }

    /**
     * The domain classes GORM maps to the given data source, whose proxy classes Hibernate asks for: those of the
     * persistent entities that use the data source, other than the classes annotated as JPA entities, which Hibernate
     * maps itself.
     */
    static List<Class<?>> entityClasses(Collection<PersistentEntity> persistentEntities, String dataSourceName) {
        List<Class<?>> classes = new ArrayList<>(persistentEntities.size());
        for (PersistentEntity entity : persistentEntities) {
            Class<?> javaClass = entity.getJavaClass();
            if (javaClass != null && !javaClass.isAnnotationPresent(Entity.class) &&
                    ConnectionSourcesSupport.usesConnectionSource(entity, dataSourceName)) {
                classes.add(javaClass);
            }
        }
        return classes;
    }

    /**
     * Starts generating the proxy classes of the given domain classes on threads of their own.
     *
     * @param dataSourceName the name of the data source whose session factory is being built
     * @param entityClasses the domain classes GORM maps to the data source
     * @param builder the builder of the proxy classes of the session factory
     * @param classLoader the context class loader of the threads
     * @param startup records the work of the threads while the application starts
     * @return the warm-up, or {@code null} when there is nothing to generate or its threads could not be started: the
     *         session factory then generates every proxy class itself
     */
    static ProxyClassWarmup start(
            String dataSourceName,
            List<Class<?>> entityClasses,
            GroovyProxyClassBuilder builder,
            ClassLoader classLoader,
            ApplicationStartup startup) {
        if (entityClasses.isEmpty() || NativeDetector.inNativeImage()) {
            return null;
        }
        ProxyClassWarmup warmup = new ProxyClassWarmup(dataSourceName, List.copyOf(entityClasses), builder, startup);
        ThreadGroup group = Thread.currentThread().getThreadGroup();
        int count = Math.min(threadCount(), entityClasses.size());
        for (int i = 1; i <= count; i++) {
            Runnable work = i == 1 ? warmup::generateFirst : warmup::generate;
            Thread thread = new Thread(group, work, THREAD_NAME_PREFIX + dataSourceName + "-" + i);
            thread.setDaemon(true);
            thread.setContextClassLoader(classLoader);
            warmup.threads.add(thread);
        }
        try {
            warmup.threads.get(0).start();
        }
        catch (RuntimeException | OutOfMemoryError e) {
            // a JVM that cannot start another thread builds the session factory as it would without the setting
            LOG.debug("The proxy class warm-up could not start its threads; the session factory generates the classes", e);
            warmup.stop();
            return null;
        }
        LOG.debug("Generating the proxy classes of {} domain classes of data source [{}] on {} threads",
                entityClasses.size(), dataSourceName, count);
        return warmup;
    }

    /**
     * Stops the threads, once each has finished the class it is on, and waits for that for at most
     * {@value #STOP_TIMEOUT_MILLIS} milliseconds, then forgets the classes the threads could not generate, so that a
     * later session factory generates them itself.
     */
    void stop() {
        synchronized (threads) {
            stopped = true;
        }
        awaitThreads();
        releaseFailures();
    }

    /** Starts the threads other than the first, unless the warm-up has been stopped. */
    private void startOthers() {
        synchronized (threads) {
            for (Thread thread : threads.subList(1, threads.size())) {
                if (stopped) {
                    return;
                }
                try {
                    thread.start();
                }
                catch (RuntimeException | OutOfMemoryError e) {
                    // the threads already started generate the classes
                    LOG.debug("The proxy class warm-up could not start thread [{}]", thread.getName(), e);
                    return;
                }
            }
        }
    }

    private void awaitThreads() {
        Thread current = Thread.currentThread();
        if (threads.contains(current)) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_TIMEOUT_MILLIS);
        StartupStep wait = null;
        try {
            for (Thread thread : threads) {
                while (thread.isAlive()) {
                    if (wait == null && recorded) {
                        wait = BackgroundStartupSteps.startWait(startup, description(dataSourceName));
                    }
                    long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (remaining <= 0) {
                        LOG.debug("Thread [{}] has not finished the proxy class it is generating; it ends once it has",
                                thread.getName());
                        return;
                    }
                    thread.join(Math.min(remaining, JOIN_SLICE_MILLIS));
                }
            }
        }
        catch (InterruptedException e) {
            current.interrupt();
        }
        finally {
            if (wait != null) {
                wait.end();
            }
        }
    }

    private void releaseFailures() {
        Class<?> entityClass;
        while ((entityClass = failed.poll()) != null) {
            GroovyProxyClassBuilder.release(entityClass, PROXY_INTERFACES);
        }
    }

    /** What the first thread does: generates a class alone, then starts the other threads and does as they do. */
    private void generateFirst() {
        generate(true);
    }

    /** What the other threads do: generate the proxy classes of the domain classes no other thread has taken. */
    private void generate() {
        generate(false);
    }

    private void generate(boolean first) {
        StartupStep task = recorded ? BackgroundStartupSteps.startTask(startup, description(dataSourceName)) : null;
        boolean othersToStart = first && threads.size() > 1;
        try {
            int index;
            while (!stopped && (index = next.getAndIncrement()) < entityClasses.size()) {
                Class<?> entityClass = entityClasses.get(index);
                StartupStep item = task != null ? BackgroundStartupSteps.startItem(startup, entityClass.getName()) : null;
                try {
                    if (builder.generateAhead(entityClass.getName(), entityClass, PROXY_INTERFACES)) {
                        failed.add(entityClass);
                        LOG.debug("Could not generate the proxy class of [{}]; Hibernate is given the failure when it asks for the class",
                                entityClass.getName());
                    }
                }
                catch (Throwable e) {
                    LOG.debug("Could not generate the proxy class of [{}]", entityClass.getName(), e);
                }
                finally {
                    if (item != null) {
                        item.end();
                    }
                }
                if (othersToStart) {
                    othersToStart = false;
                    startOthers();
                }
            }
        }
        finally {
            if (stopped) {
                // a failure kept after the stop released the others is released here
                releaseFailures();
            }
            if (task != null) {
                task.end();
            }
        }
    }
}
