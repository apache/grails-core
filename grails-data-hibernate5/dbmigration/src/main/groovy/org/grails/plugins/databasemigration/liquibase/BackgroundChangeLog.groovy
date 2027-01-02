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
package org.grails.plugins.databasemigration.liquibase

import java.lang.management.ManagementFactory
import java.lang.management.ThreadInfo
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import liquibase.changelog.ChangeLogParameters
import liquibase.changelog.DatabaseChangeLog
import liquibase.database.Database
import liquibase.parser.ChangeLogParser
import liquibase.parser.ChangeLogParserFactory

import org.springframework.context.ApplicationContext

import grails.boot.StartupTask
import grails.boot.StartupWait

/**
 * The change log of a database update on start, read on a thread of its own while the application goes on starting,
 * so that the update takes it in place of reading it on the thread that starts the application.
 *
 * <p>The change log is read as the update reads it, by a {@link GrailsLiquibase} configured as the update is, with
 * a connection of the update's data source that the thread holds while it reads. The update takes the change log only
 * when it would read it the same: when it is configured the same, its thread has the same context class loader, and
 * neither the {@code changelogProperties} of the configuration nor a system property the change log looked up has
 * changed since. Otherwise, and when the reading failed or waits for a lock the thread that waits for it holds, the
 * update reads the change log itself, as it does without a change log read in the background, so that it fails, if
 * it does, as it would have.</p>
 *
 * <p>The reading is reported as a {@link StartupTask} of its thread, and a thread that waits for it as a
 * {@link StartupWait} for that task.</p>
 *
 * @since 10.0
 */
@CompileStatic
final class BackgroundChangeLog implements AutoCloseable {

    /** What the name of the thread that reads the change log of a data source starts with, followed by the name of the data source's bean. */
    static final String THREAD_NAME_PREFIX = 'database-migration-changelog-'

    private static final Logger LOG = LoggerFactory.getLogger(BackgroundChangeLog)

    /** How long a wait for the reading goes before it looks whether the reading waits for the waiting thread. */
    private static final long WAIT_SLICE_MILLIS = 200

    /** How long {@link #close()} waits for the thread to end. */
    private static final long CLOSE_TIMEOUT_MILLIS = 60_000

    private final GrailsLiquibase reading
    private final ApplicationContext applicationContext
    private final ClassLoader classLoader
    private final String description
    private final Thread thread
    private final FutureTask<DatabaseChangeLog> parse
    private final AtomicBoolean claimed = new AtomicBoolean()

    /** The system properties when the reading began, which the change log parameters hold the values of. */
    private final Map<String, String> systemProperties = new HashMap<>()

    /** The names, in lower case, of the change log parameters the change log looked up. */
    private final Set<String> lookedUp = ConcurrentHashMap.newKeySet()

    /** The {@code changelogProperties} of the configuration when the reading began. */
    private volatile Object changelogProperties

    /** Whether the reading was given up because it waits for a lock the thread that waits for it holds. */
    private volatile boolean abandoned

    private BackgroundChangeLog(GrailsLiquibase reading, ApplicationContext applicationContext, ClassLoader classLoader) {
        this.reading = reading
        this.applicationContext = applicationContext
        this.classLoader = classLoader
        this.description = taskDescription(reading.dataSourceName)
        this.parse = new FutureTask<DatabaseChangeLog>({ -> read() } as Callable<DatabaseChangeLog>)
        this.thread = new Thread(parse, THREAD_NAME_PREFIX + (reading.dataSourceName ?: 'dataSource'))
        thread.daemon = true
        thread.contextClassLoader = classLoader
    }

    /**
     * Starts reading the change log the given update would read, on a daemon thread of its own.
     *
     * @param reading an update configured as the update on start is, with its data source, which reads the change log
     * @param applicationContext the application context, whose start the reading is reported with
     * @param classLoader the context class loader of the thread, that of the thread that starts the application
     * @return the change log being read
     */
    static BackgroundChangeLog start(GrailsLiquibase reading, ApplicationContext applicationContext, ClassLoader classLoader) {
        BackgroundChangeLog background = new BackgroundChangeLog(reading, applicationContext, classLoader)
        background.thread.start()
        LOG.debug('Reading the change log of {} on thread [{}]', reading.dataSourceName, background.thread.name)
        background
    }

    /** What the thread that reads the change log of the given data source does, as its startup task says. */
    static String taskDescription(String dataSourceName) {
        !dataSourceName || dataSourceName == 'dataSource' ? 'Parsing the change logs' : "Parsing the change logs of ${dataSourceName}".toString()
    }

    /**
     * Waits until the change log is read, reported as a wait for the reading, or until the reading waits for a lock
     * the calling thread holds, in which case it is given up.
     */
    void await() {
        if (parse.done || abandoned) {
            return
        }
        Thread waiting = Thread.currentThread()
        StartupWait wait = StartupWait.start(applicationContext, description)
        try {
            while (!parse.done) {
                try {
                    parse.get(WAIT_SLICE_MILLIS, TimeUnit.MILLISECONDS)
                }
                catch (TimeoutException ignored) {
                    if (waitsFor(waiting)) {
                        LOG.warn('Thread [{}] waits for a lock that thread [{}] holds, so the change log of {} is read again on thread [{}]',
                                thread.name, waiting.name, reading.dataSourceName, waiting.name)
                        abandoned = true
                        return
                    }
                }
                catch (ExecutionException ignored) {
                    // what the reading threw is left to take, which reads the change log again
                }
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt()
            abandoned = true
        }
        finally {
            wait.close()
        }
    }

    /**
     * Takes the change log for the given update, when the update would read it as it was read, once it is read.
     *
     * @param update the update on start, configured
     * @return the change log, or {@code null} when the update is to read it itself: when it would read it otherwise,
     *         the reading failed, is not done or was given up, or the change log was taken before
     */
    DatabaseChangeLog take(GrailsLiquibase update) {
        if (!claimed.compareAndSet(false, true)) {
            return null
        }
        String unused = unusedBecause(update)
        if (unused != null) {
            LOG.debug('The change log of {} read on thread [{}] is read again: {}', update.dataSourceName, thread.name, unused)
            return null
        }
        parse.get()
    }

    /**
     * Gives up the change log, unless it has been taken, and waits for the thread to end, for at most a minute and no
     * longer once it waits for a lock the calling thread holds.
     */
    @Override
    void close() {
        claimed.set(true)
        Thread waiting = Thread.currentThread()
        if (waiting == thread) {
            return
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLOSE_TIMEOUT_MILLIS)
        try {
            while (thread.alive) {
                if (waitsFor(waiting) || System.nanoTime() > deadline) {
                    LOG.warn('Thread [{}] has not ended; the change log it reads is not used', thread.name)
                    return
                }
                thread.join(WAIT_SLICE_MILLIS)
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt()
        }
    }

    private DatabaseChangeLog read() {
        StartupTask task = StartupTask.start(applicationContext, description, -1)
        try {
            changelogProperties = changelogProperties()
            return reading.parseChangeLog { Database database ->
                System.properties.each { Object key, Object value -> systemProperties.put(String.valueOf(key), String.valueOf(value)) }
                (ChangeLogParameters) new LookupRecordingParameters(database, lookedUp)
            }
        }
        catch (Throwable failure) {
            task.failed(failure)
            throw failure
        }
        finally {
            task.close()
        }
    }

    private String unusedBecause(GrailsLiquibase update) {
        if (abandoned) {
            return 'its reading waits for the thread that starts the application'
        }
        if (!parse.done) {
            return 'it is still being read'
        }
        try {
            parse.get()
        }
        catch (ExecutionException e) {
            return "its reading failed: ${e.cause}".toString()
        }
        String difference = reading.parseDifference(update)
        if (difference != null) {
            return difference
        }
        if (!Thread.currentThread().contextClassLoader.is(classLoader)) {
            return 'the update is run with another context class loader'
        }
        if (changelogProperties() != changelogProperties) {
            return 'the changelogProperties of the configuration have changed'
        }
        String changed = lookedUp.find { String name -> systemPropertiesNamed(systemProperties, name) != systemPropertiesNamed(System.properties, name) }
        changed ? "the system property ${changed} has changed".toString() : null
    }

    /** The system properties whose names are the given name in another case, as a change log parameter names them. */
    private static Map<String, String> systemPropertiesNamed(Map<?, ?> properties, String name) {
        Map<String, String> named = [:]
        properties.each { Object key, Object value ->
            if (String.valueOf(key).equalsIgnoreCase(name)) {
                named.put(String.valueOf(key), String.valueOf(value))
            }
        }
        named
    }

    /** The {@code changelogProperties} the Groovy change log parser reads with the change logs. */
    private static Object changelogProperties() {
        GroovyChangeLogParser parser = (GroovyChangeLogParser) ChangeLogParserFactory.instance.parsers.find { ChangeLogParser candidate ->
            candidate instanceof GroovyChangeLogParser
        }
        parser?.config?.getProperty('changelogProperties', Map)
    }

    /** Whether the thread that reads the change log waits for a lock the given thread holds. */
    private boolean waitsFor(Thread owner) {
        ThreadInfo info = ManagementFactory.threadMXBean.getThreadInfo(thread.threadId())
        info != null && info.lockOwnerId == owner.threadId()
    }

    /** Change log parameters that remember the names the change log looks up. */
    private static final class LookupRecordingParameters extends ChangeLogParameters {

        private final Set<String> lookedUp

        LookupRecordingParameters(Database database, Set<String> lookedUp) {
            super(database)
            this.lookedUp = lookedUp
        }

        @Override
        Object getValue(String key, DatabaseChangeLog changeLog) {
            if (key != null) {
                lookedUp.add(key.toLowerCase(Locale.ROOT))
            }
            super.getValue(key, changeLog)
        }

        @Override
        boolean hasValue(String key, DatabaseChangeLog changeLog) {
            if (key != null) {
                lookedUp.add(key.toLowerCase(Locale.ROOT))
            }
            super.hasValue(key, changeLog)
        }
    }
}
