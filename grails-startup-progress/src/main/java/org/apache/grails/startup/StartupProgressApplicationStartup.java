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

import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup;
import org.springframework.boot.context.metrics.buffering.StartupTimeline;
import org.springframework.core.SimpleAliasRegistry;
import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.metrics.StartupStep;

import grails.boot.StartupTask;

/**
 * Reads the context's progress from the startup steps Spring records during a refresh, and from the
 * tasks applications and plugins report with {@link StartupTask} and the waits they report with
 * {@link grails.boot.StartupWait}, while passing every step on to the application startup the context already had, so a
 * recorder such as the one behind the Actuator {@code startup} endpoint sees the same steps it would without
 * the progress page. Once the application has started, as Spring Boot times it, it reads no more, and a step begun
 * before then that ends after changes nothing, so what the application does from then on, on any thread, is no part
 * of the report.
 *
 * <p>Steps are begun and ended on whichever thread does the work, so the steps open on a thread are followed
 * per thread: a bean created, or a task run, on another thread than the one that starts the application is
 * recorded as work of that thread, running next to the start, and never as the bean the start is creating or
 * as a dependency of one.</p>
 */
final class StartupProgressApplicationStartup implements ApplicationStartup {

    private static final String BEAN_POST_PROCESS_STEP = "spring.context.beans.post-process";

    private static final String BEAN_INSTANTIATE_STEP = "spring.beans.instantiate";

    private static final String BEAN_NAME_TAG = "beanName";

    /** The tag Spring gives the step of a bean that could not be created, naming the exception. */
    private static final String EXCEPTION_TAG = "exception";

    /** The tag Spring gives the step of a bean that could not be created, holding the exception's message. */
    private static final String MESSAGE_TAG = "message";

    private final ApplicationStartup delegate;

    private final StartupProgress progress;

    private final ConfigurableListableBeanFactory beanFactory;

    /** The innermost bean being created on each thread, which is what the thread is said to be creating. */
    private final ThreadLocal<BeanCreationStep> creating = new ThreadLocal<>();

    /** The innermost task running on each thread, which the items reported on that thread belong to. */
    private final ThreadLocal<TaskStep> running = new ThreadLocal<>();

    /**
     * The innermost bean creation, task or wait on each thread, whatever its kind, so the time of each can be told
     * apart from the time of what was done inside it.
     */
    private final ThreadLocal<TimedStep> innermost = new ThreadLocal<>();

    private StartupProgressApplicationStartup(ApplicationStartup delegate, StartupProgress progress, ConfigurableListableBeanFactory beanFactory) {
        this.delegate = delegate;
        this.progress = progress;
        this.beanFactory = beanFactory;
    }

    /**
     * The application startup that reads the progress of a start while passing every step on to the given
     * one. When that one is a {@link BufferingApplicationStartup}, so is the result, because Spring Boot
     * Actuator only serves its {@code startup} endpoint for one, and the endpoint reports what the given one
     * recorded.
     */
    static ApplicationStartup create(ApplicationStartup delegate, StartupProgress progress, ConfigurableListableBeanFactory beanFactory) {
        StartupProgressApplicationStartup startup = new StartupProgressApplicationStartup(delegate, progress, beanFactory);
        return delegate instanceof BufferingApplicationStartup buffering ? new Buffering(buffering, startup) : startup;
    }

    @Override
    public StartupStep start(String name) {
        StartupStep step = delegate.start(name);
        if (!progress.isRecording()) {
            return step;
        }
        boolean startingThread = progress.isStartingThread();
        if (startingThread && creating.get() == null) {
            progress.startingThreadResumed();
        }
        return switch (name) {
            case BEAN_INSTANTIATE_STEP -> new BeanCreationStep(step, startingThread);
            case BEAN_POST_PROCESS_STEP -> {
                progress.loadingDefinitions();
                yield new BeanPostProcessStep(step);
            }
            case StartupTask.TASK_STEP -> new TaskStep(step);
            case StartupTask.ITEM_STEP -> running.get() != null ? new ItemStep(step, running.get().task) : step;
            case StartupTask.WAIT_STEP -> new WaitStep(step);
            default -> step;
        };
    }

    /**
     * The work the calling thread is doing that is recorded as work of its own: the innermost task running on it,
     * or else the bean it creates when it is not the starting thread.
     */
    private StartupProgress.Work currentWork() {
        TaskStep task = running.get();
        if (task != null) {
            return task.task;
        }
        BeanCreationStep bean = creating.get();
        while (bean != null && bean.enclosing != null) {
            bean = bean.enclosing;
        }
        return bean != null ? bean.background : null;
    }

    /**
     * The beans the refresh will instantiate eagerly. It runs once the bean factory post-processors have
     * registered every definition, which is when the set stops changing.
     */
    private Set<String> eagerSingletons() {
        Set<String> names = new HashSet<>();
        for (String name : beanFactory.getBeanDefinitionNames()) {
            BeanDefinition definition = beanFactory.getBeanDefinition(name);
            if (definition.isSingleton() && !definition.isAbstract() && !definition.isLazyInit()) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The name a bean is defined under, from the name it was asked for by, which may be an alias or name the
     * factory that makes it.
     */
    private String definedName(String requested) {
        String name = BeanFactoryUtils.transformedBeanName(requested);
        return beanFactory instanceof SimpleAliasRegistry aliases ? aliases.canonicalName(name) : name;
    }

    /**
     * Stands in for a {@link BufferingApplicationStartup} the application configured, recording into it and
     * reporting what it recorded.
     */
    private static final class Buffering extends BufferingApplicationStartup {

        private final BufferingApplicationStartup recording;

        private final StartupProgressApplicationStartup progress;

        Buffering(BufferingApplicationStartup recording, StartupProgressApplicationStartup progress) {
            super(1);
            this.recording = recording;
            this.progress = progress;
        }

        @Override
        public StartupStep start(String name) {
            return progress.start(name);
        }

        @Override
        public void startRecording() {
            recording.startRecording();
        }

        @Override
        public void addFilter(Predicate<StartupStep> filter) {
            recording.addFilter(filter);
        }

        @Override
        public StartupTimeline getBufferedTimeline() {
            return recording.getBufferedTimeline();
        }

        @Override
        public StartupTimeline drainBufferedTimeline() {
            return recording.drainBufferedTimeline();
        }
    }

    private abstract static class ForwardingStep implements StartupStep {

        final StartupStep step;

        ForwardingStep(StartupStep step) {
            this.step = step;
        }

        @Override
        public String getName() {
            return step.getName();
        }

        @Override
        public long getId() {
            return step.getId();
        }

        @Override
        public Long getParentId() {
            return step.getParentId();
        }

        @Override
        public StartupStep tag(String key, String value) {
            step.tag(key, value);
            return this;
        }

        @Override
        public StartupStep tag(String key, Supplier<String> value) {
            step.tag(key, value);
            return this;
        }

        @Override
        public Tags getTags() {
            return step.getTags();
        }

        @Override
        public void end() {
            step.end();
        }
    }

    private final class BeanPostProcessStep extends ForwardingStep {

        BeanPostProcessStep(StartupStep step) {
            super(step);
        }

        @Override
        public void end() {
            super.end();
            progress.creatingBeans(eagerSingletons());
        }
    }

    /**
     * A step timed on the thread it runs on: the creation of a bean, a task or a wait. The time each takes is added
     * to the time of what was done inside the one it was done inside, on the same thread, so that the own time of a
     * bean leaves out the beans created for it, the tasks run and the waits while it was created, which are reported
     * with times of their own.
     */
    private abstract class TimedStep extends ForwardingStep {

        final long startNanos = System.nanoTime();

        /** The step this one was done inside, on the same thread. */
        private final TimedStep outer;

        /** The time of the steps done inside this one, on the same thread, not counting the steps inside those. */
        long nestedNanos;

        TimedStep(StartupStep step) {
            super(step);
            outer = innermost.get();
            innermost.set(this);
        }

        /**
         * Ends the timing of this step, and returns how long it took, with what was done inside it. A step ended
         * while one begun inside it is still open, which a task closed out of turn is, leaves that one the innermost.
         */
        final long timed() {
            long elapsedNanos = System.nanoTime() - startNanos;
            if (outer != null) {
                outer.nestedNanos += elapsedNanos;
            }
            if (innermost.get() == this) {
                if (outer != null) {
                    innermost.set(outer);
                }
                else {
                    innermost.remove();
                }
            }
            return elapsedNanos;
        }
    }

    /**
     * The creation of a bean. On the starting thread, the bean is what the start is doing; on any other thread, the
     * outermost bean created there is work of that thread, with the beans it needs created as part of it.
     */
    private final class BeanCreationStep extends TimedStep {

        private final BeanCreationStep enclosing;

        private final boolean startingThread;

        /** The work this creation is, when it is the outermost on another thread than the starting one. */
        private final StartupProgress.Work background;

        private String beanName;

        BeanCreationStep(StartupStep step, boolean startingThread) {
            super(step);
            this.startingThread = startingThread;
            enclosing = creating.get();
            creating.set(this);
            background = !startingThread && enclosing == null ? progress.backgroundBeanStarted() : null;
        }

        @Override
        public StartupStep tag(String key, String value) {
            if (BEAN_NAME_TAG.equals(key) && value != null) {
                beanName = definedName(value);
                if (startingThread) {
                    progress.beanCreationStarted(beanName);
                }
                if (background != null) {
                    background.described(beanName);
                }
            }
            else if (background != null && EXCEPTION_TAG.equals(key)) {
                background.failedWith(value);
            }
            else if (background != null && MESSAGE_TAG.equals(key)) {
                background.failureMessage(value);
            }
            return super.tag(key, value);
        }

        @Override
        public void end() {
            super.end();
            long elapsedNanos = timed();
            if (beanName != null && beanFactory.containsBeanDefinition(beanName)) {
                progress.beanCreated(beanName, elapsedNanos - nestedNanos, startingThread ? null : Thread.currentThread().getName());
            }
            if (background != null) {
                background.ended();
            }
            if (enclosing != null) {
                creating.set(enclosing);
                // the bean this one was created for is being created again, not the one that has just finished
                if (startingThread && enclosing.beanName != null) {
                    progress.beanCreationStarted(enclosing.beanName);
                }
            }
            else {
                creating.remove();
                if (startingThread) {
                    progress.startingThreadIdle();
                }
            }
        }
    }

    /**
     * A task reported with {@link StartupTask}, recorded as run within the task running on the same thread when it
     * began, if there was one. One run while a bean is created on the same thread is no part of the time the bean took
     * to create: it is reported with its own.
     */
    private final class TaskStep extends TimedStep {

        private final StartupProgress.Work task;

        private final TaskStep enclosing;

        TaskStep(StartupStep step) {
            super(step);
            enclosing = running.get();
            task = progress.taskStarted(enclosing != null ? enclosing.task : null);
            running.set(this);
        }

        @Override
        public StartupStep tag(String key, String value) {
            if (StartupTask.DESCRIPTION_TAG.equals(key)) {
                task.described(value);
            }
            else if (StartupTask.TOTAL_TAG.equals(key)) {
                task.totalled(value);
            }
            else if (StartupTask.EXCEPTION_TAG.equals(key)) {
                task.failedWith(value);
            }
            else if (StartupTask.MESSAGE_TAG.equals(key)) {
                task.failureMessage(value);
            }
            return super.tag(key, value);
        }

        @Override
        public void end() {
            super.end();
            task.ended();
            timed();
            if (enclosing != null) {
                running.set(enclosing);
            }
            else {
                running.remove();
            }
        }
    }

    private static final class ItemStep extends ForwardingStep {

        private final StartupProgress.Work task;

        ItemStep(StartupStep step, StartupProgress.Work task) {
            super(step);
            this.task = task;
        }

        @Override
        public StartupStep tag(String key, String value) {
            if (StartupTask.ITEM_TAG.equals(key)) {
                task.itemStarted(value);
            }
            return super.tag(key, value);
        }

        @Override
        public void end() {
            super.end();
            task.itemEnded();
        }
    }

    /**
     * The bean the calling thread is creating, the innermost when it creates one for another, or {@code null} when it
     * creates none.
     */
    private String currentBean() {
        for (BeanCreationStep bean = creating.get(); bean != null; bean = bean.enclosing) {
            if (bean.beanName != null) {
                return bean.beanName;
            }
        }
        return null;
    }

    /**
     * A thread waiting for another's task, reported with {@link grails.boot.StartupWait}, with the bean the thread was
     * creating when it began to wait. The time it waits while creating a bean is no part of the time the bean took to
     * create.
     */
    private final class WaitStep extends TimedStep {

        private final StartupProgress.Wait wait = progress.waitStarted(currentWork(), currentBean());

        WaitStep(StartupStep step) {
            super(step);
        }

        @Override
        public StartupStep tag(String key, String value) {
            if (StartupTask.DESCRIPTION_TAG.equals(key)) {
                wait.described(value);
            }
            return super.tag(key, value);
        }

        @Override
        public void end() {
            super.end();
            wait.ended();
            timed();
        }
    }
}
