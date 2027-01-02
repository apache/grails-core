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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import groovy.lang.GroovySystem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.Ordered;
import org.springframework.core.metrics.ApplicationStartup;

import grails.boot.StartupTask;
import grails.boot.StartupWait;
import grails.config.Settings;
import org.apache.grails.common.aot.AheadOfTimeProcessing;
import org.grails.core.artefact.DomainClassArtefactHandler;

/**
 * Creates the Groovy metaclasses of an application's artefact classes on a few threads of their own while the
 * application starts, when {@link Settings#GROOVY_METACLASS_WARMUP} is set, so that the thread that starts the
 * application finds them created when it reads the artefacts' static properties and maps the domain classes.
 *
 * <p>The plugin lifecycle starts it before it loads the plugins, gives it the application's artefact classes as they
 * are found, and the artefact classes the plugins provide once it has loaded them. The threads take the classes in the
 * order the starting thread needs them: those the plugins provide first, then the application's classes named as the
 * artefacts whose static properties it reads as it registers them, such as its services and controllers, then the
 * application's other classes, with its domain classes last, since the starting thread does not create their
 * metaclasses until it maps them. Nothing ever waits for the threads to get through the classes: a metaclass the starting thread needs
 * first, it creates itself, as Groovy's registry creates the metaclass of a class once, whichever thread asks for it
 * first, and hands every other thread that asks the same one.</p>
 *
 * <p>Creating a metaclass loads and links the class, its superclasses and interfaces and the types their methods
 * and fields name, and introspects the class as a bean, but does not initialize the class, or any of those: no
 * static initializer of an artefact class runs on these threads. For the application's classes named as the artefacts
 * the starting thread registers, the threads also read the annotations of their public methods, which the starting
 * thread reads to find the actions of a controller or the tags of a tag library. Reading the annotations of the class
 * and of its methods does initialize the enum types named in the annotations' values, as it does on whichever thread
 * creates the metaclass, and so does introspecting a class that has an explicit {@code BeanInfo} class. A class whose
 * constructors, methods or fields cannot be read is left to the starting thread, so that Groovy warns of it only when
 * the application needs its metaclass, and a failure to create a metaclass is logged at debug level only: the
 * starting thread meets the same failure when it creates the metaclass, as it would without the warm-up.</p>
 *
 * <p>The threads are daemon threads, in the thread group of the starting thread, so that the bean information the
 * JDK caches for each thread group is shared with it, and with its context class loader. They stop once the
 * application context is refreshed, or when it closes or fails to start: each finishes the class it is on, and
 * the thread that stops them waits for that. Nothing is started while the application is processed ahead of time,
 * runs on what that generated, or runs in a native image.</p>
 *
 * <p>When the start is recorded, each thread reports its work as a {@link StartupTask}, with an item for each
 * class.</p>
 *
 * @since 10.0
 */
final class MetaClassWarmup implements ApplicationListener<ContextRefreshedEvent>, DisposableBean, Ordered {

    /** The name the warm-up is registered under, to be stopped when the context fails to start or closes. */
    static final String BEAN_NAME = "grailsMetaClassWarmup";

    /** The prefix of the names of the threads, followed by the number of the thread. */
    static final String THREAD_NAME_PREFIX = "grails-metaclass-warmup-";

    /** What each thread does, as its startup task describes it. */
    static final String DESCRIPTION = "Creating the metaclasses of the artefact classes";

    /** The most threads the warm-up starts. */
    static final int MAX_THREADS = 4;

    private static final Logger LOG = LoggerFactory.getLogger(MetaClassWarmup.class);

    /** How long a stop waits for the threads to finish the classes they are on. */
    private static final long STOP_TIMEOUT_MILLIS = 10_000;

    /** How long an idle thread waits for more classes before it looks again. */
    private static final long IDLE_WAIT_MILLIS = 50;

    /**
     * The endings of the names of the framework's artefact types whose classes the starting thread reads the static
     * properties of, and so creates the metaclasses of, as it registers them.
     */
    private static final String[] REGISTERED_ARTEFACT_SUFFIXES = {
        "Service", "Controller", "TagLib", "Codec", "UrlMappings", "Interceptor", "Job", "BootStrap"
    };

    private final ConfigurableApplicationContext applicationContext;

    private final ApplicationStartup startup;

    private final boolean recorded;

    private final Queue<Class<?>> provided = new ConcurrentLinkedQueue<>();

    private final Queue<Class<?>> registeredArtefacts = new ConcurrentLinkedQueue<>();

    private final Queue<Class<?>> application = new ConcurrentLinkedQueue<>();

    private final Queue<Class<?>> domainClasses = new ConcurrentLinkedQueue<>();

    private final Object input = new Object();

    private final List<Thread> threads = new ArrayList<>();

    private final AtomicInteger created = new AtomicInteger();

    private final long startNanos = System.nanoTime();

    /** The application classes given so far, so that a class given twice is taken once. */
    private final Set<Class<?>> applicationGiven = ConcurrentHashMap.newKeySet();

    /** Whether the artefact classes the plugins provide have been given. */
    private volatile boolean providedComplete;

    /** Whether every application class has been given. */
    private volatile boolean applicationComplete;

    private volatile boolean stopped;

    private MetaClassWarmup(ConfigurableApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
        this.startup = applicationContext.getApplicationStartup();
        this.recorded = StartupTask.isRecorded(applicationContext);
    }

    /**
     * Whether the given context asks for the warm-up, and can have it: it is not being processed ahead of time, does
     * not run on what that generated, and does not run in a native image. When it asks for the warm-up but cannot have
     * it, a line at info level says so.
     */
    static boolean isEnabled(ConfigurableApplicationContext applicationContext) {
        if (!Boolean.TRUE.equals(applicationContext.getEnvironment().getProperty(Settings.GROOVY_METACLASS_WARMUP, Boolean.class))) {
            return false;
        }
        String aheadOfTime = AheadOfTimeProcessing.describeAheadOfTimeStart();
        if (aheadOfTime != null) {
            LOG.info("{} is on, but no thread creates the metaclasses of the artefact classes in advance, and each is " +
                    "created when it is first needed: {}", Settings.GROOVY_METACLASS_WARMUP, aheadOfTime);
            return false;
        }
        return true;
    }

    /**
     * The number of threads the warm-up starts: half the processors the JVM may use, between one and
     * {@value #MAX_THREADS}, so that it leaves processors to the starting thread and to the other work of the start.
     */
    static int threadCount() {
        return Math.max(1, Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors() / 2));
    }

    /**
     * Starts the threads, which wait for the classes to create the metaclasses of, and registers the warm-up with the
     * context so that it stops once the context is refreshed, or when it closes or fails to start.
     *
     * @param applicationContext the context of the application that is starting
     * @return the warm-up, to be given the application's artefact classes and the artefact classes the plugins
     *         provide, or {@code null} when its threads could not be started, in which case the application starts
     *         without it
     */
    static MetaClassWarmup start(ConfigurableApplicationContext applicationContext) {
        MetaClassWarmup warmup = new MetaClassWarmup(applicationContext);
        ThreadGroup group = Thread.currentThread().getThreadGroup();
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        int count = threadCount();
        for (int i = 1; i <= count; i++) {
            Thread thread = new Thread(group, warmup::work, THREAD_NAME_PREFIX + i);
            thread.setDaemon(true);
            thread.setContextClassLoader(classLoader);
            warmup.threads.add(thread);
        }
        try {
            for (Thread thread : warmup.threads) {
                thread.start();
            }
        }
        catch (RuntimeException | OutOfMemoryError e) {
            // a JVM that cannot start another thread starts the application as it would without the warm-up
            LOG.debug("The metaclass warm-up could not start its threads; the application starts without it", e);
            warmup.stop();
            return null;
        }
        if (applicationContext.getBeanFactory() instanceof DefaultSingletonBeanRegistry registry) {
            registry.registerDisposableBean(BEAN_NAME, warmup);
        }
        applicationContext.addApplicationListener(warmup);
        LOG.debug("Creating the metaclasses of the artefact classes on {} threads", count);
        return warmup;
    }

    /**
     * Gives the warm-up one of the application's artefact classes, as it is found. A class given before is left out.
     *
     * @param type an artefact class of the application
     */
    void addApplicationClass(Class<?> type) {
        addApplicationClasses(List.of(type));
    }

    /**
     * Gives the warm-up the last of the application's artefact classes. Those given before are left out.
     *
     * @param applicationClasses the application's artefact classes, in the order they are registered
     */
    void completeApplicationClasses(Collection<? extends Class<?>> applicationClasses) {
        addApplicationClasses(applicationClasses);
        synchronized (input) {
            applicationComplete = true;
            input.notifyAll();
        }
        LOG.debug("Creating the metaclasses of {} application classes", applicationClasses.size());
    }

    /**
     * Queues the given classes not given before, those named as artefacts the starting thread registers ahead of the
     * others, so that a thread taking classes while they are queued takes those first.
     */
    private void addApplicationClasses(Collection<? extends Class<?>> applicationClasses) {
        if (stopped) {
            return;
        }
        List<Class<?>> registered = new ArrayList<>();
        List<Class<?>> others = new ArrayList<>();
        for (Class<?> type : applicationClasses) {
            if (applicationGiven.add(type)) {
                if (isRegisteredArtefact(type)) {
                    registered.add(type);
                }
                else {
                    others.add(type);
                }
            }
        }
        synchronized (input) {
            registeredArtefacts.addAll(registered);
            application.addAll(others);
            input.notifyAll();
        }
    }

    /**
     * Gives the warm-up the artefact classes the plugins provide, which the starting thread registers before the
     * application's, so the threads take them before the application's.
     *
     * @param providedClasses the artefact classes the plugins provide, in the order they are registered
     */
    void complete(Collection<? extends Class<?>> providedClasses) {
        if (stopped) {
            return;
        }
        synchronized (input) {
            provided.addAll(providedClasses);
            providedComplete = true;
            input.notifyAll();
        }
        LOG.debug("Creating the metaclasses of {} artefact classes the plugins provide", providedClasses.size());
    }

    /**
     * Stops the threads once the context is refreshed: the metaclasses the starting thread has not needed by then
     * are created when they are first needed.
     */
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

    /** Ahead of the listeners that run the plugins' {@code doWithDynamicMethods} and the application's BootStrap. */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * Stops the threads, once each has finished the class it is on, and waits for that for at most
     * {@value #STOP_TIMEOUT_MILLIS} milliseconds. The classes not yet taken are dropped.
     */
    void stop() {
        stopped = true;
        provided.clear();
        registeredArtefacts.clear();
        application.clear();
        domainClasses.clear();
        wake();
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
                        LOG.debug("Thread [{}] has not finished the metaclass it is creating; it ends once it has", thread.getName());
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

    private void wake() {
        synchronized (input) {
            input.notifyAll();
        }
    }

    private void work() {
        StartupTask task = null;
        try {
            if (recorded) {
                task = StartupTask.start(startup, DESCRIPTION, -1);
            }
            Class<?> type;
            while ((type = next()) != null) {
                if (task != null) {
                    task.startItem(type.getName());
                }
                boolean carryOn = create(type);
                if (task != null) {
                    task.endItem();
                }
                if (!carryOn) {
                    break;
                }
            }
        }
        catch (Throwable failure) {
            // the warm-up never changes how the application starts
            LOG.debug("Thread [{}] stopped creating metaclasses", Thread.currentThread().getName(), failure);
        }
        finally {
            if (task != null) {
                task.close();
            }
            LOG.debug("Thread [{}] has finished; {} metaclasses were created on the warm-up threads in {} ms", Thread.currentThread().getName(),
                    created.get(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
        }
    }

    /**
     * Creates the metaclass of the given class, unless it exists already or the class cannot be read, and tells
     * whether the thread can go on.
     */
    private boolean create(Class<?> type) {
        try {
            if (!readable(type)) {
                return true;
            }
            GroovySystem.getMetaClassRegistry().getMetaClass(type);
            created.incrementAndGet();
            if (isRegisteredArtefact(type)) {
                readMethodAnnotations(type);
            }
            return true;
        }
        catch (VirtualMachineError failure) {
            LOG.debug("Could not create the metaclass of [{}]; this thread creates no more", type.getName(), failure);
            return false;
        }
        catch (Throwable failure) {
            LOG.debug("Could not create the metaclass of [{}]; the thread that starts the application meets the same failure, if any, when it creates it",
                    type.getName(), failure);
            return true;
        }
    }

    /**
     * The next class to create the metaclass of: one the plugins provide, else one of the application's named as an
     * artefact the starting thread reads the static properties of as it registers it, else another of the
     * application's that is not a domain class, else a domain class. Waits while there is none and more are to come,
     * and returns {@code null} once there are no more, or the warm-up is stopped.
     */
    private Class<?> next() throws InterruptedException {
        while (!stopped) {
            Class<?> type;
            boolean fromApplication = false;
            // taken under the lock the classes are given under, so that a thread sees a batch of classes given at once
            // whole, and takes the classes of the batch in the order of the queues
            synchronized (input) {
                boolean allGiven = providedComplete && applicationComplete;
                type = provided.poll();
                if (type == null) {
                    type = registeredArtefacts.poll();
                }
                if (type == null) {
                    type = application.poll();
                    fromApplication = type != null;
                }
                if (type == null) {
                    type = domainClasses.poll();
                }
                if (type == null) {
                    if (allGiven) {
                        return null;
                    }
                    input.wait(IDLE_WAIT_MILLIS);
                    continue;
                }
            }
            if (fromApplication && isDomainClass(type)) {
                domainClasses.add(type);
                continue;
            }
            return type;
        }
        return null;
    }

    /**
     * Reads the annotations of the public methods of an artefact class, which the JDK keeps for each method once read,
     * so that the starting thread finds them read when it registers the class and looks for its actions or tags.
     */
    private static void readMethodAnnotations(Class<?> type) {
        for (Method method : type.getMethods()) {
            method.getDeclaredAnnotations();
        }
    }

    /**
     * Whether the constructors, methods and fields of the class, of its superclasses and of its interfaces can be
     * read, which loads and links them and the types they name without initializing any. Groovy caches a class whose
     * methods cannot be read as a class without methods, and logs a warning, when it creates a metaclass: such a
     * class is left to the starting thread, so that the warning is logged, and the class cached so, only when the
     * application creates its metaclass itself, as without the warm-up.
     */
    private static boolean readable(Class<?> type) {
        try {
            Set<Class<?>> interfaces = new HashSet<>();
            for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                current.getDeclaredConstructors();
                current.getDeclaredMethods();
                current.getDeclaredFields();
                readInterfaces(current, interfaces);
            }
            return true;
        }
        catch (LinkageError e) {
            LOG.debug("The metaclass of [{}] is left to the thread that starts the application: the class cannot be read", type.getName(), e);
            return false;
        }
    }

    private static void readInterfaces(Class<?> type, Set<Class<?>> read) {
        for (Class<?> each : type.getInterfaces()) {
            if (read.add(each)) {
                each.getDeclaredMethods();
                each.getDeclaredFields();
                readInterfaces(each, read);
            }
        }
    }

    /**
     * Whether the class is named as an artefact of a type whose static properties the starting thread reads as it
     * registers it. The name is only a guess at the type, which decides no more than the order the threads take the
     * classes in: a class the guess misses is taken with the others.
     */
    private static boolean isRegisteredArtefact(Class<?> type) {
        String name = type.getSimpleName();
        for (String suffix : REGISTERED_ARTEFACT_SUFFIXES) {
            if (name.endsWith(suffix) && name.length() > suffix.length()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDomainClass(Class<?> type) {
        try {
            return DomainClassArtefactHandler.isDomainClass(type);
        }
        catch (RuntimeException | LinkageError e) {
            return false;
        }
    }
}
