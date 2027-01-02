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
package grails.boot.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import groovy.lang.Closure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.Ordered;
import org.springframework.core.io.Resource;
import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;

import grails.boot.StartupTask;
import grails.boot.StartupWait;
import grails.boot.config.tools.ClassPathScanner;
import grails.config.Settings;
import org.apache.grails.common.aot.AheadOfTimeProcessing;

/**
 * Scans the class files of an application for its artefact classes on a few threads of their own, when
 * {@link Settings#CLASS_SCAN_PARALLEL} is set, so that the thread that starts the application loads the plugins while
 * the class files are read, and finds the classes found when it asks its application class for them.
 *
 * <p>The plugin lifecycle starts it before it loads the plugins, for each application class among the sources of the
 * context that inherits {@link GrailsAutoConfiguration#classes()} and limits the scan to the application, as it does by
 * default. It asks the application class for its {@code packageNames()} and whether it {@code
 * limitScanningToApplication()} on the starting thread, then and again when it asks for the classes; the threads only
 * read the class files of those packages and load the classes whose annotations {@code classes()} keeps, as the
 * starting thread does without the setting. When the starting thread asks for the classes with the same package names,
 * it waits for the threads to finish and is handed what they found, in the same order as it would have found it, and
 * adds the classes the Grails compiler listed while it compiled in the same JVM itself. An application class that
 * overrides {@code classes()}, or scans more than the application, is scanned as without the setting.</p>
 *
 * <p>Loading a class links it to its superclass and interfaces but initializes none of them, so no static initializer
 * of an application class runs on these threads. Reading the annotations of a class file does initialize the enum types
 * named in the values of the annotations of the class and of its methods, as it does on the starting thread without the
 * setting. A class file that cannot be read, or a class that cannot be loaded, fails the scan on these threads; the
 * starting thread then scans the class files itself, and meets the same failure as it would without the setting.</p>
 *
 * <p>The threads are daemon threads, in the thread group of the starting thread and with its context class loader. The
 * work of each is reported as a {@link StartupTask}, with an item for each class file, and the wait of the starting
 * thread for them as a {@link StartupWait}. They stop once the scan is done, and when the context is refreshed, closes
 * or fails to start. Nothing is started while the application is processed ahead of time, runs on what that generated,
 * or runs in a native image.</p>
 *
 * @since 10.0
 */
final class ParallelClassScan implements ApplicationListener<ContextRefreshedEvent>, DisposableBean, Ordered {

    /** The name the scan is registered under, to be stopped when the context fails to start or closes. */
    static final String BEAN_NAME = "grailsParallelClassScan";

    /** The prefix of the names of the threads, followed by the number of the thread. */
    static final String THREAD_NAME_PREFIX = "grails-class-scan-";

    /** What each thread does, as its startup task describes it. */
    static final String DESCRIPTION = "Scanning the class files of the application";

    /** The most threads the scan starts. */
    static final int MAX_THREADS = 4;

    private static final Logger LOG = LoggerFactory.getLogger(ParallelClassScan.class);

    /** How long a stop waits for the threads to finish the class files they are on. */
    private static final long STOP_TIMEOUT_MILLIS = 10_000;

    /** How long an idle helper thread waits for more class files before it looks again. */
    private static final long IDLE_WAIT_MILLIS = 50;

    private final ConfigurableApplicationContext applicationContext;

    private final ApplicationStartup startup;

    private final boolean recorded;

    private final MetaClassWarmup warmup;

    private final List<Scan> scans = new ArrayList<>();

    private final List<Thread> threads = new ArrayList<>();

    /** The batches of class files the helper threads take a share of. */
    private final BlockingQueue<Batch> batches = new LinkedBlockingQueue<>();

    /** Whether every scan is done, so that the helper threads can end. */
    private volatile boolean finished;

    private volatile boolean stopped;

    private ParallelClassScan(ConfigurableApplicationContext applicationContext, MetaClassWarmup warmup) {
        this.applicationContext = applicationContext;
        this.startup = applicationContext.getApplicationStartup();
        this.recorded = StartupTask.isRecorded(applicationContext);
        this.warmup = warmup;
    }

    /**
     * Whether the given context asks for the scan on threads of its own, and can have it: it is not being processed
     * ahead of time, does not run on what that generated, and does not run in a native image. When it asks for the
     * scan but cannot have it, a line at info level says so.
     */
    static boolean isEnabled(ConfigurableApplicationContext applicationContext) {
        if (!Boolean.TRUE.equals(applicationContext.getEnvironment().getProperty(Settings.CLASS_SCAN_PARALLEL, Boolean.class))) {
            return false;
        }
        String aheadOfTime = AheadOfTimeProcessing.describeAheadOfTimeStart();
        if (aheadOfTime != null) {
            LOG.info("{} is on, but no thread of its own reads the class files of the application: {}",
                    Settings.CLASS_SCAN_PARALLEL, aheadOfTime);
            return false;
        }
        return true;
    }

    /**
     * The number of threads the scan starts: half the processors the JVM may use, between one and
     * {@value #MAX_THREADS}, so that it leaves processors to the starting thread and to the other work of the start.
     */
    static int threadCount() {
        return Math.max(1, Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors() / 2));
    }

    /**
     * Starts scanning, on threads of their own, the class files of each of the given application classes that
     * inherits {@code classes()} and limits its scan to the application, and registers the scan with the context so
     * that it stops when the context is refreshed, closes or fails to start.
     *
     * @param applicationContext the context of the application that is starting
     * @param sources the sources of the context
     * @param warmup the metaclass warm-up to give each class as it is loaded, or {@code null}
     * @return the scan, or {@code null} when no application class could be scanned so, or its threads could not be
     *         started: the application then scans as it does without the setting
     */
    static ParallelClassScan start(ConfigurableApplicationContext applicationContext, Class<?>[] sources, MetaClassWarmup warmup) {
        ApplicationClassScanCache.open(applicationContext.getBeanFactory());
        ApplicationClassScanCache cache = ApplicationClassScanCache.of(applicationContext);
        if (cache == null) {
            return null;
        }
        ParallelClassScan parallelScan = new ParallelClassScan(applicationContext, warmup);
        for (Class<?> source : sources) {
            Scan scan = parallelScan.scanOf(source);
            if (scan != null && parallelScan.scans.stream().noneMatch(each -> each.key.equals(scan.key))) {
                parallelScan.scans.add(scan);
            }
        }
        if (parallelScan.scans.isEmpty()) {
            return null;
        }
        ThreadGroup group = Thread.currentThread().getThreadGroup();
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        int count = threadCount();
        for (int i = 1; i <= count; i++) {
            Thread thread = new Thread(group, i == 1 ? parallelScan::scanAll : parallelScan::help, THREAD_NAME_PREFIX + i);
            thread.setDaemon(true);
            thread.setContextClassLoader(classLoader);
            parallelScan.threads.add(thread);
        }
        try {
            for (Thread thread : parallelScan.threads) {
                thread.start();
            }
        }
        catch (RuntimeException | OutOfMemoryError e) {
            // a JVM that cannot start another thread scans as it would without the setting
            LOG.debug("The class scan could not start its threads; the application scans without them", e);
            parallelScan.stop();
            return null;
        }
        for (Scan scan : parallelScan.scans) {
            cache.scanning(scan.key, scan.applicationClass, scan.task, parallelScan.startup, parallelScan.recorded);
        }
        if (applicationContext.getBeanFactory() instanceof DefaultSingletonBeanRegistry registry) {
            registry.registerDisposableBean(BEAN_NAME, parallelScan);
        }
        applicationContext.addApplicationListener(parallelScan);
        LOG.debug("Scanning the class files of {} application classes on {} threads", parallelScan.scans.size(), count);
        return parallelScan;
    }

    /**
     * The scan of the given source, when it is an application class whose classes() is the one it inherits and scans
     * only the application: its package names and whether it limits the scan are asked here, on the starting thread.
     */
    private Scan scanOf(Class<?> source) {
        if (!GrailsAutoConfiguration.class.isAssignableFrom(source)) {
            return null;
        }
        try {
            if (source.getMethod("classes").getDeclaringClass() != GrailsAutoConfiguration.class) {
                return null;
            }
            GrailsAutoConfiguration application = (GrailsAutoConfiguration) source.getDeclaredConstructor().newInstance();
            application.setApplicationContext(applicationContext);
            if (application.artefactsWrittenDownAheadOfTime() != null || !application.limitScanningToApplication()) {
                return null;
            }
            Collection<String> packageNames = application.packageNames();
            return new Scan(source, new ArrayList<>(packageNames));
        }
        catch (Exception | LinkageError e) {
            // the starting thread meets the same failure when it asks the application class for its classes
            LOG.debug("The classes of [{}] are scanned by the thread that starts the application", source.getName(), e);
            return null;
        }
    }

    /** Stops the threads once the context is refreshed: the scans are done by then. */
    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (event.getApplicationContext() == applicationContext) {
            stop();
        }
    }

    /** Stops the threads when the context closes or fails to start. */
    @Override
    public void destroy() {
        stop();
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * Stops the threads, once each has finished the class file it is on, and waits for that for at most
     * {@value #STOP_TIMEOUT_MILLIS} milliseconds. A scan not done is cancelled, so that the starting thread, if it
     * still asks, scans itself.
     */
    void stop() {
        stopped = true;
        for (Scan scan : scans) {
            scan.task.cancel(false);
        }
        awaitThreads();
    }

    private void awaitThreads() {
        Thread current = Thread.currentThread();
        if (threads.contains(current)) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_TIMEOUT_MILLIS);
        StartupWait wait = null;
        try {
            for (Thread thread : threads) {
                while (thread.isAlive()) {
                    if (wait == null && recorded) {
                        wait = StartupWait.start(startup, DESCRIPTION);
                    }
                    long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (remaining <= 0) {
                        LOG.debug("Thread [{}] has not finished the class file it is reading; it ends once it has", thread.getName());
                        return;
                    }
                    thread.join(Math.min(remaining, IDLE_WAIT_MILLIS));
                }
            }
        }
        catch (InterruptedException e) {
            current.interrupt();
        }
        finally {
            if (wait != null) {
                wait.close();
            }
        }
    }

    /** What the first thread does: runs each scan in turn, sharing the class files with the other threads. */
    private void scanAll() {
        StartupTask task = recorded ? StartupTask.start(startup, DESCRIPTION, -1) : null;
        try {
            for (Scan scan : scans) {
                if (stopped) {
                    break;
                }
                scan.reporting(task);
                scan.task.run();
            }
        }
        finally {
            finished = true;
            if (task != null) {
                task.close();
            }
        }
    }

    /** What the other threads do: take a share of the class files of each batch until every scan is done. */
    private void help() {
        StartupTask task = null;
        try {
            while (!finished && !stopped) {
                Batch batch = batches.poll(IDLE_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                if (batch != null) {
                    if (task == null && recorded) {
                        task = StartupTask.start(startup, DESCRIPTION, -1);
                    }
                    batch.read(task);
                }
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        finally {
            if (task != null) {
                task.close();
            }
        }
    }

    /** The scan of the classes of one application class, with the package names it was asked for. */
    private final class Scan {

        final Class<?> applicationClass;

        final List<Object> key;

        final FutureTask<Set<Class<?>>> task;

        private StartupTask reporting;

        Scan(Class<?> applicationClass, List<String> packageNames) {
            this.applicationClass = applicationClass;
            this.key = ApplicationClassScanCache.keyOf(applicationClass, packageNames, true);
            this.task = new FutureTask<>(() -> new SharedScanner(this).scanClasses(applicationClass, packageNames));
        }

        void reporting(StartupTask task) {
            this.reporting = task;
        }
    }

    /**
     * The scanner of {@code classes()}, whose class files are read by all the threads of the scan. The classes are
     * added in the order of the files, as the scanner adds them on one thread.
     */
    private final class SharedScanner extends ClassPathScanner {

        private final Scan scan;

        SharedScanner(Scan scan) {
            this.scan = scan;
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        Set<Class<?>> scanClasses(Class<?> applicationClass, Collection<String> packageNames) {
            return (Set) scan(applicationClass, packageNames);
        }

        @Override
        @SuppressWarnings("rawtypes")
        protected void readClasses(Resource[] resources, ClassLoader classLoader, Closure<Boolean> annotationFilter, Set<Class> classes) {
            List<Resource> toRead = new ArrayList<>(resources.length);
            for (Resource resource : resources) {
                if (!isExcluded(resource)) {
                    toRead.add(resource);
                }
            }
            Batch batch = new Batch(this, toRead, new SimpleMetadataReaderFactory(classLoader), classLoader, annotationFilter);
            for (int i = 1; i < threads.size(); i++) {
                batches.add(batch);
            }
            batch.read(scan.reporting);
            batch.await();
            for (int i = 0; i < batch.results.length; i++) {
                Object result = batch.results[i];
                if (result instanceof Throwable failure) {
                    throw new IllegalStateException("Could not read the class file [" + toRead.get(i) + "]", failure);
                }
                if (result instanceof Class<?> found) {
                    classes.add(found);
                }
            }
        }

        Class<?> read(SimpleMetadataReaderFactory factory, Resource resource, ClassLoader classLoader, Closure<Boolean> annotationFilter) {
            return readClass(factory, resource, classLoader, annotationFilter);
        }
    }

    /** The class files of one package pattern, which each thread of the scan takes from until there are none left. */
    private final class Batch {

        private final SharedScanner scanner;

        private final List<Resource> resources;

        private final SimpleMetadataReaderFactory factory;

        private final ClassLoader classLoader;

        private final Closure<Boolean> annotationFilter;

        private final AtomicInteger next = new AtomicInteger();

        private final CountDownLatch done;

        /** For each class file: its class, a throwable it failed with, or {@code null} for a class the scan leaves out. */
        final Object[] results;

        Batch(SharedScanner scanner, List<Resource> resources, SimpleMetadataReaderFactory factory, ClassLoader classLoader,
                Closure<Boolean> annotationFilter) {
            this.scanner = scanner;
            this.resources = resources;
            this.factory = factory;
            this.classLoader = classLoader;
            this.annotationFilter = annotationFilter;
            this.results = new Object[resources.size()];
            this.done = new CountDownLatch(resources.size());
        }

        /** Reads class files of the batch until none is left, reporting each as an item of the given task. */
        void read(StartupTask task) {
            int index;
            while ((index = next.getAndIncrement()) < results.length) {
                Resource resource = resources.get(index);
                if (task != null) {
                    task.startItem(String.valueOf(resource.getFilename()));
                }
                try {
                    if (stopped) {
                        results[index] = new IllegalStateException("The class scan was stopped");
                    }
                    else {
                        Class<?> found = scanner.read(factory, resource, classLoader, annotationFilter);
                        results[index] = found;
                        if (found != null && warmup != null) {
                            warmup.addApplicationClass(found);
                        }
                    }
                }
                catch (Throwable failure) {
                    results[index] = failure;
                }
                finally {
                    done.countDown();
                    if (task != null) {
                        task.endItem();
                    }
                }
            }
        }

        /** Waits until every class file of the batch has been read, by whichever thread took it. */
        void await() {
            try {
                done.await();
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while the class files were read", e);
            }
        }
    }
}
