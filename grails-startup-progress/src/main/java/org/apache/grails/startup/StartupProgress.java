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
package org.apache.grails.startup;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * The state of one application start, written by the startup steps and run listener callbacks and read, as
 * JSON, by whichever server is answering the progress page's polls, and once the application is ready, by the
 * startup report.
 *
 * <p>The phases, the bean being created and the counts of beans follow the thread that starts the application,
 * which runs the start from one phase to the next. Work handed to other threads while it does, the tasks
 * reported from them and the beans Spring creates on its bootstrap executor, is recorded next to it with the
 * thread it ran on, as are the waits of one thread for another's task, so the report can show what ran in
 * parallel with the start and what the start had to wait for. Any thread may record; each record is written
 * by the thread whose work it is, and read by the thread answering a poll.</p>
 *
 * <p>What is recorded is the start as Spring Boot times it: nothing is recorded once the application has started,
 * the moment Spring Boot measures its {@code Started ... in} time to, on any thread. Work under way then, such as a
 * bean another thread is still creating, is reported as it was at that moment, running, with the time it had taken so
 * far, and what it does afterwards changes nothing, so the report reads the same however late it is asked for.
 * Before then, every bean created on another thread than the starting one is work of that thread, whether Spring
 * creates it in the background or a thread of the application creates it when it first needs it.</p>
 */
final class StartupProgress {

    /**
     * Response header naming the current phase. The progress page treats any poll answered without it
     * as the application itself answering, which is its signal to reload.
     */
    static final String PHASE_HEADER = "Grails-Startup-Phase";

    /**
     * How recently a status poll must have arrived for a failure to be worth waiting on: a browser
     * showing the progress page polls well inside this window, so a quieter start has nobody watching.
     */
    private static final long WATCHED_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(3);

    /**
     * How long to keep answering after a page has been told about a failure, so the other pages open on the
     * application, which poll on their own schedule, are told too. It is a little over the page's polling
     * interval.
     */
    private static final long FAILURE_LINGER_MILLIS = 750;

    private static final int SLOWEST_BEAN_LIMIT = 10;

    /** How many of the tasks reported during a start are kept, which bounds what a start that reports many keeps. */
    private static final int TASK_LIMIT = 50;

    /** How many of the beans created on other threads than the starting one are kept as work of their own. */
    private static final int BACKGROUND_BEAN_LIMIT = 100;

    /** How many waits of one thread for another's work are kept. */
    private static final int WAIT_LIMIT = 100;

    /** What the starting thread waits for when it waits for the beans Spring initialises in the background. */
    static final String BACKGROUND_BEANS = "The beans initialised in the background";

    private static final int STACK_TRACE_LIMIT = 64 * 1024;

    /** The phases of a start, in order, with the progress reached when each begins. */
    enum Phase {
        PREPARING(2),
        LOADING_DEFINITIONS(5),
        CREATING_BEANS(15),
        STARTING_WEB_SERVER(92),
        INITIALIZING(96),
        READY(100),
        FAILED(100);

        private final int progress;

        Phase(int progress) {
            this.progress = progress;
        }
    }

    private final String runId = UUID.randomUUID().toString();
    private final String applicationName;
    private final String grailsVersion;
    private final long runStartNanos;
    private final AtomicLongArray phaseStarts = new AtomicLongArray(Phase.values().length);
    private final Set<String> createdBeans = ConcurrentHashMap.newKeySet();
    private final AtomicInteger createdExpectedBeans = new AtomicInteger();
    private final List<BeanTiming> slowestBeans = new ArrayList<>();
    private final CountDownLatch failureDelivered = new CountDownLatch(1);
    private final List<Work> tasks = new CopyOnWriteArrayList<>();
    private final List<Work> backgroundBeans = new CopyOnWriteArrayList<>();
    private final List<Wait> waits = new CopyOnWriteArrayList<>();
    private final AtomicInteger workIds = new AtomicInteger();
    private final Thread startingThread = Thread.currentThread();

    /**
     * Shared by every change to what is recorded, and held alone to stop recording, so that no change is still being
     * made, or begins, once the application has started.
     */
    private final ReadWriteLock recordingLock = new ReentrantReadWriteLock();

    /** Whether what happens is still recorded, which it is until the application has started. */
    private volatile boolean recording = true;

    private volatile Phase phase = Phase.PREPARING;
    private volatile Phase failedPhase;
    private volatile String activity;
    private volatile Set<String> expectedBeans;
    private volatile String failureType;
    private volatile String failureMessage;
    private volatile String failureStackTrace;
    private volatile long lastStatusNanos;
    private volatile long startedNanos;

    /** When the starting thread last finished creating a bean of its own, while it has not begun anything since. */
    private volatile long startingThreadIdleSince;

    /**
     * Created on the thread that starts the application, which the phases of the start follow.
     *
     * @param runStartNanos when the run of the application began, so the times reported match the time
     *                      Spring Boot reports the application started in
     */
    StartupProgress(String applicationName, String grailsVersion, long runStartNanos) {
        this.applicationName = applicationName;
        this.grailsVersion = grailsVersion;
        this.runStartNanos = runStartNanos;
        phaseStarts.set(Phase.PREPARING.ordinal(), runStartNanos);
    }

    Phase getPhase() {
        return phase;
    }

    /** Whether the status endpoint still answers, which it stops doing once the application is ready. */
    boolean isReporting() {
        return phase != Phase.READY;
    }

    /** Whether what happens is still recorded, which it is until the application has started. */
    boolean isRecording() {
        return recording && phase != Phase.READY;
    }

    /**
     * Makes a change to what is recorded, unless the application has started, and says whether it was made. A
     * change made here is complete before the application is said to have started, and none is made after.
     */
    private boolean record(Runnable change) {
        Lock lock = recordingLock.readLock();
        lock.lock();
        try {
            if (!recording) {
                return false;
            }
            change.run();
            return true;
        }
        finally {
            lock.unlock();
        }
    }

    /** The moment the times of work still under way are measured to: now, or once the application has started, then. */
    private long measuredTo(long now) {
        return recording ? now : startedNanos;
    }

    void loadingDefinitions() {
        advanceTo(Phase.LOADING_DEFINITIONS);
    }

    /**
     * Moves to bean creation, given the names of the beans the refresh will create eagerly. Beans created
     * before the names were known, such as post-processors, count towards them.
     */
    void creatingBeans(Set<String> expected) {
        int created = 0;
        for (String name : createdBeans) {
            if (expected.contains(name)) {
                created++;
            }
        }
        createdExpectedBeans.set(created);
        expectedBeans = expected;
        advanceTo(Phase.CREATING_BEANS);
    }

    /** Whether the calling thread is the one that starts the application. */
    boolean isStartingThread() {
        return Thread.currentThread() == startingThread;
    }

    /** Names the bean the starting thread is creating, which the page shows as what the start is doing. */
    void beanCreationStarted(String beanName) {
        activity = beanName;
    }

    /**
     * Records a created bean with the time spent creating it, not counting the beans created on its behalf, the
     * tasks run while it was created, which are reported with times of their own, nor the time spent waiting for the
     * work of other threads.
     *
     * @param thread the thread that created it
     */
    void beanCreated(String beanName, long durationNanos, String thread) {
        record(() -> {
            Set<String> expected = expectedBeans;
            if (createdBeans.add(beanName) && expected != null && expected.contains(beanName)) {
                createdExpectedBeans.incrementAndGet();
            }
            synchronized (slowestBeans) {
                if (slowestBeans.size() < SLOWEST_BEAN_LIMIT || durationNanos > slowestBeans.get(slowestBeans.size() - 1).nanos) {
                    slowestBeans.removeIf(timing -> timing.name.equals(beanName));
                    slowestBeans.add(new BeanTiming(beanName, durationNanos, thread));
                    slowestBeans.sort(Comparator.comparingLong(BeanTiming::nanos).reversed());
                    if (slowestBeans.size() > SLOWEST_BEAN_LIMIT) {
                        slowestBeans.remove(slowestBeans.size() - 1);
                    }
                }
            }
        });
    }

    /**
     * Records a task reported with {@link grails.boot.StartupTask} beginning on the calling thread, and returns it
     * to report on.
     *
     * @param parent the task the calling thread is running this one within, or {@code null} when it runs none
     */
    Work taskStarted(Work parent) {
        Work task = new Work(workIds.incrementAndGet(), Kind.TASK, !isStartingThread(), parent);
        record(() -> {
            if (tasks.size() < TASK_LIMIT) {
                tasks.add(task);
            }
        });
        return task;
    }

    /**
     * Records a bean beginning to be created on the calling thread, which is not the starting thread, such as a
     * bean Spring initialises on its bootstrap executor, and returns it to report on.
     */
    Work backgroundBeanStarted() {
        Work bean = new Work(workIds.incrementAndGet(), Kind.BEAN, true, null);
        record(() -> {
            if (backgroundBeans.size() < BACKGROUND_BEAN_LIMIT) {
                backgroundBeans.add(bean);
            }
        });
        return bean;
    }

    /**
     * Records the calling thread beginning to wait for another thread's task, and returns the wait to report on.
     *
     * @param waiter the work the calling thread is doing while it waits, or {@code null} when it does none that is
     *               recorded
     * @param bean the bean the calling thread is creating while it waits, the innermost when it creates one for
     *             another, or {@code null} when it creates none
     */
    Wait waitStarted(Work waiter, String bean) {
        Wait wait = new Wait(Thread.currentThread().getName(), isStartingThread(), waiter, bean, System.nanoTime());
        record(() -> {
            if (waits.size() < WAIT_LIMIT) {
                waits.add(wait);
            }
        });
        return wait;
    }

    /** Records the starting thread finishing a bean it created of its own accord, not on behalf of another. */
    void startingThreadIdle() {
        startingThreadIdleSince = System.nanoTime();
    }

    /**
     * Records the starting thread beginning something once it has finished creating a bean of its own. When the beans
     * Spring initialises in the background ran past that bean and have all been created by now, the starting thread
     * has waited for them, as Spring waits for them once it has created every other bean. No step marks that wait,
     * so it is taken to have lasted from when the starting thread had finished its own beans, or the first of those
     * background beans began if that was later, until the last of them was created. A wait shorter than a
     * millisecond is not recorded, since such a gap is the starting thread going from one bean to the next.
     */
    void startingThreadResumed() {
        long idleSince = startingThreadIdleSince;
        if (idleSince == 0 || backgroundBeans.isEmpty()) {
            return;
        }
        record(() -> recordBackgroundBeansWait(idleSince));
    }

    private void recordBackgroundBeansWait(long idleSince) {
        startingThreadIdleSince = 0;
        List<Work> awaited = new ArrayList<>();
        long firstStart = Long.MAX_VALUE;
        long lastEnd = idleSince;
        for (Work bean : backgroundBeans) {
            long end = bean.endNanos;
            if (end == 0) {
                // one is still being created, so the starting thread has gone on without waiting for them all
                return;
            }
            if (end - idleSince > 0) {
                awaited.add(bean);
                firstStart = Math.min(firstStart, bean.startNanos);
                lastEnd = Math.max(lastEnd, end);
            }
        }
        long start = awaited.isEmpty() ? lastEnd : Math.max(idleSince, firstStart);
        if (lastEnd - start >= TimeUnit.MILLISECONDS.toNanos(1) && waits.size() < WAIT_LIMIT) {
            Wait wait = new Wait(startingThread.getName(), true, null, null, start);
            wait.description = BACKGROUND_BEANS;
            wait.awaited = List.copyOf(awaited);
            wait.endNanos = lastEnd;
            waits.add(wait);
        }
    }

    void startingWebServer() {
        activity = null;
        startingThreadResumed();
        advanceTo(Phase.STARTING_WEB_SERVER);
    }

    void initializing() {
        advanceTo(Phase.INITIALIZING);
    }

    /**
     * Records that the application has started, which is the moment Spring Boot measures the time it
     * reports the application started in to, before the application runners run, and stops recording: it waits for
     * a change being made to what is recorded, and no change is made from then on.
     */
    void started() {
        Lock lock = recordingLock.writeLock();
        lock.lock();
        try {
            if (startedNanos == 0) {
                startedNanos = System.nanoTime();
            }
            recording = false;
        }
        finally {
            lock.unlock();
        }
    }

    void ready() {
        advanceTo(Phase.READY);
    }

    void failed(Throwable exception) {
        if (phase == Phase.FAILED || phase == Phase.READY) {
            return;
        }
        failedPhase = phase;
        failureType = exception.getClass().getName();
        failureMessage = exception.getMessage();
        failureStackTrace = stackTrace(exception);
        phaseStarts.set(Phase.FAILED.ordinal(), System.nanoTime());
        phase = Phase.FAILED;
    }

    /**
     * The status to send to a polling page, taken as one snapshot so the phase header and the body agree.
     * Taking it records that a page is watching, which a failed start waits to tell.
     *
     * @param showDetails whether the page may see the details of the start
     * @param signInForDetails whether there are details the page would see if it signed in
     */
    Status report(boolean showDetails, boolean signInForDetails) {
        lastStatusNanos = System.nanoTime();
        return snapshot(showDetails, signInForDetails);
    }

    /**
     * The status as the startup report shows it. A client reading the report is not a page that would be
     * told about a failure, so a failed start does not wait for it.
     */
    Status snapshot(boolean showDetails, boolean signInForDetails) {
        Phase current = phase;
        return new Status(current, toJson(current, showDetails, signInForDetails));
    }

    /**
     * Records that a status has been written out in full, which for a failure means the page has been
     * told, so the failed start can carry on and release the port without cutting the response short.
     */
    void delivered(Status status) {
        if (status.phase() == Phase.FAILED) {
            failureDelivered.countDown();
        }
    }

    /**
     * Holds a failed start back until a page that is polling has been told about the failure, and briefly
     * after so any other open pages are told as well, or until the timeout passes. Returns at once when no
     * page has polled recently, so a start nobody is watching fails as quickly as it would without the
     * progress page.
     */
    void awaitFailureDelivery(long timeoutMillis) {
        long last = lastStatusNanos;
        if (last == 0 || System.nanoTime() - last > WATCHED_WINDOW_NANOS) {
            return;
        }
        try {
            if (failureDelivered.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                Thread.sleep(FAILURE_LINGER_MILLIS);
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private int progress(Phase current) {
        if (current != Phase.CREATING_BEANS) {
            return current.progress;
        }
        Set<String> expected = expectedBeans;
        int span = Phase.STARTING_WEB_SERVER.progress - Phase.CREATING_BEANS.progress;
        if (expected == null || expected.isEmpty()) {
            return current.progress;
        }
        return current.progress + Math.min(span - 1, createdExpectedBeans.get() * span / expected.size());
    }

    private String toJson(Phase current, boolean showDetails, boolean signInForDetails) {
        long now = measuredTo(System.nanoTime());
        StringBuilder json = new StringBuilder(512).append('{');
        member(json, "runId").append(string(runId)).append(',');
        member(json, "application").append(string(applicationName)).append(',');
        member(json, "phase").append(string(current.name())).append(',');
        member(json, "progress").append(progress(current)).append(',');
        long end = now;
        if (current == Phase.READY && startedNanos != 0) {
            end = startedNanos;
        }
        else if (current == Phase.READY || current == Phase.FAILED) {
            end = phaseStarts.get(current.ordinal());
        }
        member(json, "elapsedMillis").append(TimeUnit.NANOSECONDS.toMillis(end - runStartNanos)).append(',');
        member(json, "showDetails").append(showDetails).append(',');
        member(json, "signInForDetails").append(signInForDetails);
        // how the start is going is for everyone; how the application is put together is a detail
        if (showDetails) {
            json.append(',');
            appendPhases(json, now);
            Set<String> expected = expectedBeans;
            json.append(',');
            member(json, "beansCreated").append(expected != null ? createdExpectedBeans.get() : createdBeans.size()).append(',');
            member(json, "beansExpected").append(expected != null ? expected.size() : -1).append(',');
            member(json, "grailsVersion").append(string(grailsVersion));
            String currentActivity = activity;
            if (current == Phase.CREATING_BEANS && currentActivity != null) {
                json.append(',');
                member(json, "activity").append(string(currentActivity));
            }
            json.append(',');
            appendTasks(json, now);
            json.append(',');
            appendParallel(json, now);
            json.append(',');
            member(json, "slowestBeans").append('[');
            List<BeanTiming> slowest;
            synchronized (slowestBeans) {
                slowest = List.copyOf(slowestBeans);
            }
            for (int i = 0; i < slowest.size(); i++) {
                BeanTiming timing = slowest.get(i);
                if (i > 0) {
                    json.append(',');
                }
                json.append('{');
                member(json, "name").append(string(timing.name)).append(',');
                member(json, "millis").append(TimeUnit.NANOSECONDS.toMillis(timing.nanos));
                if (timing.thread != null) {
                    json.append(',');
                    member(json, "thread").append(string(timing.thread));
                }
                json.append('}');
            }
            json.append(']');
        }
        if (current == Phase.FAILED) {
            json.append(',');
            if (showDetails) {
                member(json, "failedPhase").append(string(failedPhase.name())).append(',');
            }
            member(json, "failure").append('{');
            if (showDetails) {
                member(json, "type").append(string(failureType)).append(',');
                member(json, "message").append(string(failureMessage)).append(',');
                member(json, "stackTrace").append(string(failureStackTrace));
            }
            json.append('}');
        }
        return json.append('}').toString();
    }

    private void advanceTo(Phase next) {
        Phase current = phase;
        if (current != Phase.FAILED && current.ordinal() < next.ordinal()) {
            // the start time is in place before the phase is, so a reader seeing the phase sees when it began
            phaseStarts.set(next.ordinal(), System.nanoTime());
            phase = next;
        }
    }

    /**
     * Each task reported, in the order they began, with how far each has got, how long it took, and when and on
     * which thread it ran.
     */
    private void appendTasks(StringBuilder json, long now) {
        member(json, "tasks").append('[');
        boolean first = true;
        for (Work task : tasks) {
            if (!first) {
                json.append(',');
            }
            first = false;
            appendWork(json, task, now);
        }
        json.append(']');
    }

    /**
     * The work done on other threads than the starting one, the tasks reported there and the beans created there,
     * in the order it began, with the waits of one thread for another's task and what they add up to. Each time is
     * measured from when the run of the application began, as the phases are.
     */
    private void appendParallel(StringBuilder json, long now) {
        List<Work> background = new ArrayList<>();
        for (Work task : tasks) {
            if (task.background) {
                background.add(task);
            }
        }
        background.addAll(backgroundBeans);
        background.sort(Comparator.comparingLong(work -> work.startNanos));
        member(json, "parallel").append('{');
        member(json, "startingThread").append(string(startingThread.getName())).append(',');
        member(json, "tasks").append('[');
        for (int i = 0; i < background.size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            appendWork(json, background.get(i), now);
        }
        json.append("],");
        member(json, "waits").append('[');
        long waitedNanos = 0;
        boolean first = true;
        for (Wait wait : waits) {
            String description = wait.description;
            if (description == null) {
                continue;
            }
            long end = wait.endNanos;
            long waited = (end == 0 ? now : end) - wait.startNanos;
            if (wait.byStartingThread) {
                waitedNanos += waited;
            }
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('{');
            member(json, "thread").append(string(wait.thread)).append(',');
            if (wait.waiter != null) {
                member(json, "waiter").append(wait.waiter.id).append(',');
            }
            if (wait.bean != null) {
                member(json, "bean").append(string(wait.bean)).append(',');
            }
            member(json, "description").append(string(description)).append(',');
            member(json, "tasks").append('[');
            List<Work> awaited = wait.awaited != null ? wait.awaited : awaitedByDescription(description, wait, now);
            for (int i = 0; i < awaited.size(); i++) {
                if (i > 0) {
                    json.append(',');
                }
                json.append(awaited.get(i).id);
            }
            json.append("],");
            member(json, "running").append(end == 0).append(',');
            appendTimes(json, wait.startNanos, end, now);
            json.append('}');
        }
        json.append("],");
        member(json, "threads").append(threadsOf(background)).append(',');
        member(json, "backgroundMillis").append(TimeUnit.NANOSECONDS.toMillis(busyNanos(background, now))).append(',');
        member(json, "waitedMillis").append(TimeUnit.NANOSECONDS.toMillis(waitedNanos));
        json.append('}');
    }

    /**
     * The task a wait is for, which is the one with the description it names that began last before the wait
     * ended, or the first to begin after it when none had, since a wait may begin while the task is still to run.
     */
    private List<Work> awaitedByDescription(String description, Wait wait, long now) {
        long waitEnd = wait.endNanos == 0 ? now : wait.endNanos;
        Work before = null;
        Work after = null;
        for (Work task : tasks) {
            if (!description.equals(task.description)) {
                continue;
            }
            if (task.startNanos <= waitEnd) {
                before = task;
            }
            else if (after == null) {
                after = task;
            }
        }
        Work awaited = before != null ? before : after;
        return awaited != null ? List.of(awaited) : List.of();
    }

    private static long threadsOf(List<Work> work) {
        return work.stream().map(each -> each.thread).distinct().count();
    }

    /**
     * The time the threads other than the starting one spent on the work recorded, counting the time a thread
     * spent on work nested in other work once.
     */
    private static long busyNanos(List<Work> work, long now) {
        Map<String, List<long[]>> byThread = new LinkedHashMap<>();
        for (Work each : work) {
            long end = each.endNanos == 0 ? now : each.endNanos;
            byThread.computeIfAbsent(each.thread, thread -> new ArrayList<>()).add(new long[] {each.startNanos, end});
        }
        long busy = 0;
        for (List<long[]> spans : byThread.values()) {
            spans.sort(Comparator.comparingLong(span -> span[0]));
            long start = spans.get(0)[0];
            long end = spans.get(0)[1];
            for (long[] span : spans) {
                if (span[0] > end) {
                    busy += end - start;
                    start = span[0];
                }
                end = Math.max(end, span[1]);
            }
            busy += end - start;
        }
        return busy;
    }

    /** A task or a bean created on another thread: what it was, how far it got, and when and where it ran. */
    private void appendWork(StringBuilder json, Work work, long now) {
        long end = work.endNanos;
        json.append('{');
        member(json, "id").append(work.id).append(',');
        if (work.kind == Kind.TASK) {
            if (work.parent != null) {
                member(json, "parent").append(work.parent.id).append(',');
            }
            member(json, "description").append(string(work.description)).append(',');
            member(json, "completed").append(work.completed.get()).append(',');
            member(json, "total").append(work.total).append(',');
        }
        else {
            member(json, "description").append(string(work.description)).append(',');
        }
        member(json, "kind").append(string(work.kind.name())).append(',');
        member(json, "thread").append(string(work.thread)).append(',');
        member(json, "running").append(end == 0).append(',');
        if (end == 0 && work.item != null) {
            member(json, "item").append(string(work.item)).append(',');
        }
        String exception = work.exception;
        member(json, "status").append(string(end == 0 ? "RUNNING" : exception != null ? "FAILED" : "DONE")).append(',');
        if (exception != null) {
            member(json, "failure").append('{');
            member(json, "type").append(string(exception)).append(',');
            member(json, "message").append(string(work.message));
            json.append("},");
        }
        appendTimes(json, work.startNanos, end, now);
        json.append('}');
    }

    /**
     * When something began and, once it has, ended, measured from when the run began, and how long it took or has
     * taken so far.
     */
    private void appendTimes(StringBuilder json, long startNanos, long endNanos, long now) {
        member(json, "startMillis").append(TimeUnit.NANOSECONDS.toMillis(startNanos - runStartNanos)).append(',');
        if (endNanos != 0) {
            member(json, "endMillis").append(TimeUnit.NANOSECONDS.toMillis(endNanos - runStartNanos)).append(',');
        }
        member(json, "millis").append(TimeUnit.NANOSECONDS.toMillis((endNanos == 0 ? now : endNanos) - startNanos));
    }

    /** Each phase begun, in order, with how long it took, or has taken so far. */
    private void appendPhases(StringBuilder json, long now) {
        member(json, "phases").append('[');
        boolean first = true;
        for (Phase each : List.of(Phase.PREPARING, Phase.LOADING_DEFINITIONS, Phase.CREATING_BEANS, Phase.STARTING_WEB_SERVER, Phase.INITIALIZING)) {
            long start = phaseStarts.get(each.ordinal());
            if (start == 0) {
                continue;
            }
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('{');
            member(json, "name").append(string(each.name())).append(',');
            member(json, "startMillis").append(TimeUnit.NANOSECONDS.toMillis(start - runStartNanos)).append(',');
            member(json, "millis").append(TimeUnit.NANOSECONDS.toMillis(endOf(each, now) - start));
            json.append('}');
        }
        json.append(']');
    }

    /**
     * When a phase ended, which is when the next phase to have begun began, or now if none has. The last
     * phase ends when the application has started, as Spring Boot measures it.
     */
    private long endOf(Phase phase, long now) {
        if (phase == Phase.INITIALIZING && startedNanos != 0) {
            return startedNanos;
        }
        for (int later = phase.ordinal() + 1; later < Phase.values().length; later++) {
            long start = phaseStarts.get(later);
            if (start != 0) {
                return start;
            }
        }
        return now;
    }

    private static String stackTrace(Throwable exception) {
        StringWriter writer = new StringWriter();
        exception.printStackTrace(new PrintWriter(writer));
        String trace = writer.toString();
        return trace.length() > STACK_TRACE_LIMIT ? trace.substring(0, STACK_TRACE_LIMIT) + "\n\t..." : trace;
    }

    private static StringBuilder member(StringBuilder json, String name) {
        return json.append('"').append(name).append("\":");
    }

    /**
     * A JSON string literal, escaped so it can also sit inside an HTML {@code <script>} element.
     */
    static String string(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 16).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == '\u2028' || c == '\u2029') {
                        escaped.append(String.format("\\u%04x", (int) c));
                    }
                    else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.append('"').toString();
    }

    /** What a piece of work recorded is. */
    enum Kind {

        /** A task reported with {@link grails.boot.StartupTask}. */
        TASK,

        /** A bean created on another thread than the starting one. */
        BEAN
    }

    /**
     * A piece of work recorded: a task reported with {@link grails.boot.StartupTask}, with what it does, the task it
     * was run within, how many items it will do, how many it has done and the one it is doing, or a bean created on
     * another thread than the starting one; with the thread it runs on, and once it has ended, whether it failed. What
     * it does once the application has started is not recorded.
     */
    final class Work {

        private final int id;
        private final Kind kind;
        private final String thread = Thread.currentThread().getName();
        private final boolean background;
        private final Work parent;
        private final long startNanos = System.nanoTime();
        private final AtomicInteger completed = new AtomicInteger();
        private volatile String description;
        private volatile int total = -1;
        private volatile String item;
        private volatile String exception;
        private volatile String message;
        private volatile long endNanos;

        /**
         * @param background whether it runs on another thread than the one that starts the application
         * @param parent the task, run on the same thread, this task was run within, or {@code null} when it was run
         *               within none
         */
        private Work(int id, Kind kind, boolean background, Work parent) {
            this.id = id;
            this.kind = kind;
            this.background = background;
            this.parent = parent;
        }

        void described(String value) {
            record(() -> description = value);
        }

        void totalled(String value) {
            int parsed;
            try {
                parsed = Integer.parseInt(value);
            }
            catch (NumberFormatException ex) {
                parsed = -1;
            }
            int counted = parsed;
            record(() -> total = counted);
        }

        void itemStarted(String name) {
            record(() -> item = name);
        }

        void itemEnded() {
            record(() -> {
                completed.incrementAndGet();
                item = null;
            });
        }

        /**
         * Records the class of the exception it failed with, named as a class name or, as Spring tags a bean that
         * could not be created, as the class's {@code toString()}.
         */
        void failedWith(String type) {
            String name = type != null && type.startsWith("class ") ? type.substring("class ".length()) : type;
            record(() -> exception = name);
        }

        void failureMessage(String value) {
            record(() -> message = value);
        }

        void ended() {
            record(() -> {
                item = null;
                endNanos = System.nanoTime();
            });
        }
    }

    /**
     * A thread waiting for another's task: which thread, the work it was doing and the bean it was creating, what it
     * waited for and for how long. What it does once the application has started is not recorded.
     */
    final class Wait {

        private final String thread;
        private final boolean byStartingThread;
        private final Work waiter;
        private final String bean;
        private final long startNanos;
        private volatile String description;
        private volatile List<Work> awaited;
        private volatile long endNanos;

        private Wait(String thread, boolean byStartingThread, Work waiter, String bean, long startNanos) {
            this.thread = thread;
            this.byStartingThread = byStartingThread;
            this.waiter = waiter;
            this.bean = bean;
            this.startNanos = startNanos;
        }

        void described(String value) {
            record(() -> description = value);
        }

        void ended() {
            record(() -> endNanos = System.nanoTime());
        }
    }

    /** A status report: the phase it was taken in and its JSON body. */
    record Status(Phase phase, String json) {
    }

    /**
     * @param thread the thread the bean was created on, when it was not the starting thread
     */
    private record BeanTiming(String name, long nanos, String thread) {
    }
}
