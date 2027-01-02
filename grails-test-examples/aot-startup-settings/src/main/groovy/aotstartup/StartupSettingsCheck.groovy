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
package aotstartup

import groovy.transform.CompileStatic

import org.springframework.aot.AotDetector
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.boot.context.metrics.buffering.StartupTimeline.TimelineEvent
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.event.EventListenerMethodProcessor
import org.springframework.core.metrics.StartupStep

import grails.boot.StartupTask

/**
 * What the application checks of a start on the bean definitions generated ahead of time, with none of the settings
 * of the faster startup or with the ones {@code aot-startup-check.settings} names:
 *
 * <ul>
 *   <li>the settings that hand work to threads of their own, or leave work out, back off, each with a line that says
 *   why, and no such line is logged for a setting that is off;</li>
 *   <li>the session factory is built on a thread of the {@code bootstrapExecutor} bean with
 *   {@code grails.gorm.hibernate.asyncBootstrap}, the one part of that setting that works on what was generated, and
 *   on the thread that starts the application without it, while the domain classes are mapped on that thread either
 *   way;</li>
 *   <li>a bean marked for background initialization is created on a thread of the {@code bootstrapExecutor} bean;</li>
 *   <li>Spring's own event listener processor registers the {@code @EventListener} methods of a service and of a
 *   controller;</li>
 *   <li>the update on start of the database migration plugin ran the change log, and GORM reads and writes.</li>
 * </ul>
 *
 * <p>What ran on which thread is read from the startup tasks the framework records, as the {@code startup} endpoint of
 * Spring Boot Actuator lists them.</p>
 */
@CompileStatic
class StartupSettingsCheck {

    static final String SETTINGS = 'aot-startup-check.settings'

    static final String AHEAD_OF_TIME = 'the application runs on the bean definitions generated ahead of time'

    static final String BOOTSTRAP_THREAD = 'bootstrap-'

    static final String SESSION_FACTORY = 'Building the session factory of data source [default]'

    static final String MAPPING = 'Mapping the domain classes'

    /** The tasks of the settings that back off, which no thread may have run. */
    static final List<String> TASKS_NOT_RUN = ['Creating the metaclasses of the artefact classes',
                                               'Scanning the class files of the application', 'Parsing the change logs'].asImmutable()

    /** The line each setting logs as it backs off, up to the reason. */
    static final Map<String, String> BACK_OFF_LINES = [
            'grails.gorm.hibernate.asyncBootstrap'                       :
                    'grails.gorm.hibernate.asyncBootstrap is on, but the domain classes are mapped on the thread that creates the datastore',
            'grails.groovy.metaClassWarmup'                              :
                    'grails.groovy.metaClassWarmup is on, but no thread creates the metaclasses of the artefact classes in advance, ' +
                            'and each is created when it is first needed',
            'grails.classScan.parallel'                                  :
                    'grails.classScan.parallel is on, but no thread of its own reads the class files of the application',
            'grails.plugin.databasemigration.parseChangeLogsInBackground':
                    'grails.plugin.databasemigration.parseChangeLogsInBackground is on, but the update on start parses the change ' +
                            'logs itself, on the thread that starts the application',
            'grails.spring.eventListeners.preCheck'                      :
                    'grails.spring.eventListeners.preCheck is on, but Spring\'s own processor looks for the @EventListener methods ' +
                            'of every bean and registers them all, those of the artefact types ' +
                            'grails.spring.eventListeners.excludedArtefactTypes lists included'
    ].asImmutable()

    private final ConfigurableApplicationContext context

    private final BufferingApplicationStartup startup

    private final String startingThread

    private final List<String> settingsOn

    StartupSettingsCheck(ConfigurableApplicationContext context, BufferingApplicationStartup startup) {
        this.context = context
        this.startup = startup
        this.startingThread = Thread.currentThread().name
        this.settingsOn = context.environment.getProperty(SETTINGS, '').tokenize(',')
    }

    void check() {
        expect(AotDetector.useGeneratedArtifacts(), 'the application did not start on the bean definitions generated ahead of time')
        expect(BACK_OFF_LINES.keySet().containsAll(settingsOn), "unknown settings in ${settingsOn}")
        checkLoggedLines()
        checkTasks()
        checkBackgroundBean()
        checkEventListeners()
        checkDatabase()
    }

    private void checkLoggedLines() {
        String logFile = context.environment.getProperty('logging.file.name')
        expect(logFile != null, 'the application was not told which file to log to')
        List<String> lines = new File(logFile).readLines('UTF-8')
        BACK_OFF_LINES.each { String setting, String line ->
            String onButPrefix = "${setting} is on, but".toString()
            List<String> logged = lines.findAll { String each -> each.contains(onButPrefix) }
            if (setting in settingsOn) {
                String expected = "${line}: ${AHEAD_OF_TIME}".toString()
                // once while the application context is refreshed, and not again
                expect(logged.size() == 1 && logged[0].contains(' INFO ') && logged[0].endsWith(expected),
                        "${setting} is on, so one line at info level should end with\n  ${expected}\nbut these were logged:\n  ${logged.join('\n  ')}")
            }
            else {
                expect(logged.empty, "${setting} is off, but a line says it is on:\n  ${logged.join('\n  ')}")
            }
        }
    }

    private void checkTasks() {
        List<TimelineEvent> tasks = startup.bufferedTimeline.events.findAll { TimelineEvent event ->
            event.startupStep.name == StartupTask.TASK_STEP
        }
        String sessionFactoryThread = threadOf(tasks, SESSION_FACTORY)
        if ('grails.gorm.hibernate.asyncBootstrap' in settingsOn) {
            expect(sessionFactoryThread != null && sessionFactoryThread.startsWith(BOOTSTRAP_THREAD),
                    "the session factory should be built on a thread of the bootstrapExecutor bean, but was on [${sessionFactoryThread}]")
        }
        else {
            expect(sessionFactoryThread == startingThread,
                    "the session factory should be built on the thread that starts the application, but was on [${sessionFactoryThread}]")
        }
        String mappingThread = threadOf(tasks, MAPPING)
        expect(mappingThread == startingThread,
                "the domain classes should be mapped on the thread that starts the application, but were on [${mappingThread}]")
        TASKS_NOT_RUN.each { String description ->
            expect(!tasks.any { TimelineEvent task -> tagsOf(task.startupStep)[StartupTask.DESCRIPTION_TAG]?.startsWith(description) ?: false },
                    "no thread should have run the task [${description}]")
        }
    }

    private void checkBackgroundBean() {
        String createdOn = context.getBean('reportCache', ReportCache).createdOn
        expect(createdOn.startsWith(BOOTSTRAP_THREAD),
                "the bean marked for background initialization should be created on a thread of the bootstrapExecutor bean, but was on [${createdOn}]")
    }

    private void checkEventListeners() {
        Object processor = context.getBean(AnnotationConfigUtils.EVENT_LISTENER_PROCESSOR_BEAN_NAME)
        expect(processor.getClass() == EventListenerMethodProcessor,
                "the event listener processor should be Spring's own, but is a ${processor.getClass().name}")
        CheckEvent event = new CheckEvent()
        context.publishEvent(event)
        expect(event.receivedBy.sort() == ['controller', 'service'],
                "the listeners of the service and of the controller should be registered, but the event reached ${event.receivedBy}")
    }

    private void checkDatabase() {
        Integer port = context.environment.getProperty('local.server.port', Integer)
        expect(port != null, 'the application reported no port, so it is not serving')
        String page = new URI("http://localhost:${port}/book/index").toURL().getText('UTF-8')
        expect(page == 'books: Seeded by the change log',
                "the page should list the book the update on start inserted, but was:\n${page}")
    }

    private static String threadOf(List<TimelineEvent> tasks, String description) {
        List<TimelineEvent> found = tasks.findAll { TimelineEvent task ->
            tagsOf(task.startupStep)[StartupTask.DESCRIPTION_TAG] == description
        }
        expect(found.size() == 1, "one task [${description}] should have been recorded, but ${found.size()} were")
        tagsOf(found[0].startupStep)[StartupTask.THREAD_TAG]
    }

    private static Map<String, String> tagsOf(StartupStep step) {
        Map<String, String> tags = [:]
        for (StartupStep.Tag tag : step.tags) {
            tags[tag.key] = tag.value
        }
        tags
    }

    private static void expect(boolean condition, Object whatItMeans) {
        if (!condition) {
            throw new IllegalStateException("AOT-processed application: ${whatItMeans}")
        }
    }
}
