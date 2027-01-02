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
package grails.plugin.hibernate

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.boot.context.metrics.buffering.StartupTimeline.TimelineEvent
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.core.metrics.StartupStep

import grails.boot.StartupTask
import org.grails.orm.hibernate.cfg.BackgroundMappingContext

import spock.lang.Specification

/**
 * With {@code grails.gorm.hibernate.asyncBootstrap}, the work the Hibernate plugin hands to other threads while an
 * application starts, the mapping of the domain classes and the build of each session factory, is recorded with the
 * start of the application context as a startup task of the thread that does it, and the thread that waits for it as
 * waiting for that task, as {@link StartupTask} and {@link grails.boot.StartupWait} record them, so the startup
 * progress page and report, and the {@code startup} endpoint of Spring Boot Actuator, show it. Without the setting
 * the same work is recorded as startup tasks of the thread that starts the context, which does it while it creates the
 * datastore.
 */
class HibernateAsyncBootstrapStartupSpec extends Specification {

    static final String ASYNC_BOOTSTRAP = 'grails.gorm.hibernate.asyncBootstrap'
    static final String MAPPING = 'Mapping the domain classes'
    static final String SESSION_FACTORY = 'Building the session factory of data source [default]'

    ConfigurableApplicationContext context

    WatchingStartup startup = new WatchingStartup()

    void setup() {
        AsyncMappings.reset()
        WatchingStartup.current = startup
    }

    void cleanup() {
        AsyncMappings.hold?.countDown()
        WatchingStartup.current = null
        HibernatePluginContexts.close(context)
    }

    void 'with the setting the mapping and the build of the session factory are tasks of their threads, which the thread starting the context waits for'() {
        given: 'a mapping that goes on until the thread starting the context waits for it'
        AsyncMappings.hold = new CountDownLatch(1)
        Thread release = Thread.start {
            startup.awaitWait(MAPPING)
            AsyncMappings.hold.countDown()
        }

        when: 'the context starts with an executor that builds the session factory once the thread starting the context waits for it'
        context = start(AsyncStartupApplication, 'withSetting', [(ASYNC_BOOTSTRAP): true])
        release.join(30_000)

        then: 'the mapping is a task of its thread, which the thread starting the context waited for until it was done'
        TimelineEvent mapping = only(StartupTask.TASK_STEP, MAPPING)
        TimelineEvent mappingWait = only(StartupTask.WAIT_STEP, MAPPING)
        tags(mapping)[StartupTask.THREAD_TAG] == BackgroundMappingContext.THREAD_NAME
        tags(mappingWait)[StartupTask.THREAD_TAG] == Thread.currentThread().name
        !mappingWait.startTime.isBefore(mapping.startTime)
        !mappingWait.endTime.isBefore(mapping.endTime)

        and: 'so is the build of the session factory, on the thread of the executor, waited for from before it began'
        TimelineEvent build = only(StartupTask.TASK_STEP, SESSION_FACTORY)
        TimelineEvent buildWait = only(StartupTask.WAIT_STEP, SESSION_FACTORY)
        tags(build)[StartupTask.THREAD_TAG] == 'session-factory-builder'
        tags(buildWait)[StartupTask.THREAD_TAG] == Thread.currentThread().name
        !buildWait.startTime.isAfter(build.startTime)
        !buildWait.endTime.isBefore(build.endTime)

        and: 'neither failed, and the datastore uses what they built'
        !tags(mapping).containsKey(StartupTask.EXCEPTION_TAG)
        !tags(build).containsKey(StartupTask.EXCEPTION_TAG)
        AsyncMappedAuthor.withTransaction { AsyncMappedAuthor.count() } == 0
    }

    void 'without the setting the mapping and the build of the session factory are tasks of the thread starting the context, while it creates the datastore'() {
        when:
        context = start(AsyncStartupApplication, 'withoutSetting', [:])

        then: 'the mapping, then the build of the session factory, are tasks of the thread starting the context'
        TimelineEvent mapping = only(StartupTask.TASK_STEP, MAPPING)
        TimelineEvent build = only(StartupTask.TASK_STEP, SESSION_FACTORY)
        tags(mapping)[StartupTask.THREAD_TAG] == Thread.currentThread().name
        tags(build)[StartupTask.THREAD_TAG] == Thread.currentThread().name
        !build.startTime.isBefore(mapping.endTime)

        and: 'both ran while the datastore was created'
        TimelineEvent datastore = startup.events('spring.beans.instantiate').find { TimelineEvent event ->
            event.startupStep.tags.find { StartupStep.Tag tag -> tag.key == 'beanName' }?.value == 'hibernateDatastore'
        }
        [mapping, build].every { TimelineEvent task -> !task.startTime.isBefore(datastore.startTime) && !task.endTime.isAfter(datastore.endTime) }

        and: 'nothing waited for them, neither failed, and the datastore uses what they built'
        startup.events(StartupTask.WAIT_STEP).empty
        !tags(mapping).containsKey(StartupTask.EXCEPTION_TAG)
        !tags(build).containsKey(StartupTask.EXCEPTION_TAG)
        AsyncMappedAuthor.withTransaction { AsyncMappedAuthor.count() } == 0
    }

    void 'with the setting a failure to map the domain classes is recorded with the task'() {
        when:
        context = start(AsyncMappingUnmappableApplication, 'unmappable', [(ASYNC_BOOTSTRAP): true])

        then:
        thrown(Exception)
        Map<String, String> mapping = tags(only(StartupTask.TASK_STEP, MAPPING))
        mapping[StartupTask.THREAD_TAG] == BackgroundMappingContext.THREAD_NAME
        mapping[StartupTask.EXCEPTION_TAG]
        mapping[StartupTask.MESSAGE_TAG].contains('AsyncUnmappableBook cannot be mapped')
    }

    private ConfigurableApplicationContext start(Class application, String database, Map<String, Object> properties) {
        Map<String, Object> settings = HibernatePluginContexts.dataSourceSettings("asyncStartup${database}", false)
        settings.putAll(properties)
        HibernatePluginContexts.start([HibernateGrailsPlugin], application, settings, false, false, true, startup)
    }

    private TimelineEvent only(String name, String description) {
        List<TimelineEvent> events = startup.events(name).findAll { TimelineEvent event ->
            tags(event)[StartupTask.DESCRIPTION_TAG] == description
        }
        assert events.size() == 1
        events.first()
    }

    private static Map<String, String> tags(TimelineEvent event) {
        event.startupStep.tags.collectEntries { StartupStep.Tag tag -> [(tag.key): tag.value] } as Map<String, String>
    }
}

/** Builds the session factories once the thread starting the context has begun waiting for the one it builds. */
class AsyncStartupApplication extends AsyncMappingApplication {

    @Bean
    Executor bootstrapExecutor() {
        { Runnable build ->
            Thread.start('session-factory-builder') {
                WatchingStartup.current?.awaitWait(HibernateAsyncBootstrapStartupSpec.SESSION_FACTORY)
                build.run()
            }
        } as Executor
    }
}

/**
 * Records the steps of a start as Spring Boot's buffering application startup does, and tells when a wait for a task
 * begins.
 */
class WatchingStartup implements ApplicationStartup {

    static volatile WatchingStartup current

    final BufferingApplicationStartup recorder = new BufferingApplicationStartup(20_000)

    private final Map<String, CountDownLatch> waits = new ConcurrentHashMap<>()

    @Override
    StartupStep start(String name) {
        StartupStep step = recorder.start(name)
        name == StartupTask.WAIT_STEP ? new WaitWatchingStep(step, this) : step
    }

    List<TimelineEvent> events(String name) {
        recorder.bufferedTimeline.events.findAll { TimelineEvent event -> event.startupStep.name == name }
    }

    void waitBegun(String description) {
        latch(description).countDown()
    }

    /** Waits for a wait for the task of the given description to begin, for at most 30 seconds. */
    void awaitWait(String description) {
        latch(description).await(30, TimeUnit.SECONDS)
    }

    private CountDownLatch latch(String description) {
        waits.computeIfAbsent(description) { String ignored -> new CountDownLatch(1) }
    }
}

class WaitWatchingStep implements StartupStep {

    @Delegate
    private final StartupStep step

    private final WatchingStartup startup

    WaitWatchingStep(StartupStep step, WatchingStartup startup) {
        this.step = step
        this.startup = startup
    }

    @Override
    StartupStep tag(String key, String value) {
        step.tag(key, value)
        if (key == StartupTask.DESCRIPTION_TAG) {
            startup.waitBegun(value)
        }
        this
    }
}
