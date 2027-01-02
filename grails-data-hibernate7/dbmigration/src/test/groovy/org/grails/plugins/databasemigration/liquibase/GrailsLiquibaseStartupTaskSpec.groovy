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

import java.sql.Connection
import java.time.Instant
import javax.sql.DataSource

import liquibase.Contexts
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.changelog.ChangeSet
import liquibase.changelog.DatabaseChangeLog
import liquibase.changelog.visitor.AbstractChangeExecListener
import liquibase.database.Database
import liquibase.exception.UnexpectedLiquibaseException
import liquibase.exception.ValidationFailedException
import org.h2.jdbcx.JdbcDataSource
import spock.lang.Specification

import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.boot.context.metrics.buffering.StartupTimeline.TimelineEvent
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.metrics.StartupStep

import grails.boot.StartupTask

/**
 * A database update reports its progress as a {@link StartupTask} when the application's start is recorded,
 * as it is when the startup progress page is shown, from the moment it begins until it ends, with the reading of the
 * change logs as a task within it, and runs exactly as before when it is not.
 */
class GrailsLiquibaseStartupTaskSpec extends Specification {

    /** How Liquibase is given a listener class from outside, on the command line or in a properties file. */
    private static final String CONFIGURED_LISTENER_PROPERTY = 'liquibase.command.changeExecListenerClass'

    BufferingApplicationStartup recorder = new BufferingApplicationStartup(1000)

    GenericApplicationContext context

    void setup() {
        context = new GenericApplicationContext()
        context.applicationStartup = recorder
        context.refresh()
    }

    void cleanup() {
        context.close()
        System.clearProperty(CONFIGURED_LISTENER_PROPERTY)
        ConfiguredListener.ran.clear()
    }

    void 'an update reports each change set it runs as an item of a startup task'() {
        given:
        DataSource dataSource = newDatabase()

        when: 'the database is updated for the production context'
        update(dataSource, 'dataSource')

        then: 'a task says what it does, the thread it runs on, and how many change sets it will run, leaving out the test-only one'
        StartupStep task = taskStep()
        tags(task) == [(StartupTask.DESCRIPTION_TAG): 'Running database migrations', (StartupTask.THREAD_TAG): Thread.currentThread().name,
                       (StartupTask.TOTAL_TAG): '2']

        and: 'each change set it ran is an item of the task, in the order they ran'
        items(task) == ['create-book', 'create-author']

        and: 'the database was updated'
        tables(dataSource).containsAll(['BOOK', 'AUTHOR'])
        !tables(dataSource).contains('SHELF')
    }

    void 'the task of an update spans the whole update, with the reading of the change logs as a task within it, before the first change set'() {
        given: 'a database that says when the update takes its connection'
        FirstConnectionDataSource dataSource = new FirstConnectionDataSource(target: newDatabase())

        when:
        update(dataSource, 'dataSource')
        TimelineEvent update = event(taskStep())
        TimelineEvent reading = event(readingStep())
        List<TimelineEvent> changeSets = recorder.bufferedTimeline.events.findAll { it.startupStep.name == StartupTask.ITEM_STEP }

        then: 'the task of the update began before the update took its connection, and ended after its last change set'
        !update.startTime.isAfter(dataSource.firstConnection)
        !update.endTime.isBefore(changeSets.last().endTime)

        and: 'reading the change logs is a task of its own within it, with no count of its own, ended before the first change set'
        reading.startupStep.parentId == update.startupStep.id
        tags(reading.startupStep) == [(StartupTask.DESCRIPTION_TAG): 'Reading the change logs', (StartupTask.THREAD_TAG): Thread.currentThread().name]
        items(reading.startupStep).empty
        !reading.startTime.isBefore(update.startTime)
        !reading.endTime.isAfter(changeSets.first().startTime)
    }

    void 'an update with nothing left to run reports a task with no items'() {
        given: 'a database already up to date'
        DataSource dataSource = newDatabase()
        update(dataSource, 'dataSource')
        recorder.drainBufferedTimeline()

        when:
        update(dataSource, 'dataSource')

        then:
        StartupStep task = taskStep()
        tags(task)[StartupTask.TOTAL_TAG] == '0'
        items(task).empty
    }

    void 'an update of another data source says which data source it updates'() {
        when:
        update(newDatabase(), 'dataSource_reports')

        then:
        tags(taskStep())[StartupTask.DESCRIPTION_TAG] == 'Running database migrations on dataSource_reports'
        tags(readingStep())[StartupTask.DESCRIPTION_TAG] == 'Reading the change logs of dataSource_reports'
    }

    void 'an update that is not to run reports no task'() {
        when:
        update(newDatabase(), 'dataSource', context, 'startup-task-changelog.xml', false)

        then:
        recorder.bufferedTimeline.events*.startupStep.every { it.name != StartupTask.TASK_STEP }
    }

    void 'an update whose change log cannot be read fails, which the task of the update says, not the reading of the change logs'() {
        when:
        update(newDatabase(), 'dataSource', context, 'no-such-changelog.xml')

        then: 'the update fails'
        thrown(UnexpectedLiquibaseException)

        and: 'the update failed with what stopped it, without saying how many change sets it would run'
        Map<String, String> update = tags(taskStep())
        update[StartupTask.EXCEPTION_TAG] == UnexpectedLiquibaseException.name
        update[StartupTask.MESSAGE_TAG].contains('no-such-changelog.xml')
        !update.containsKey(StartupTask.TOTAL_TAG)
        items(taskStep()).empty

        and: 'the reading of the change logs, done before the migration callbacks could put anything right, ended as any other task'
        tags(readingStep()) == [(StartupTask.DESCRIPTION_TAG): 'Reading the change logs', (StartupTask.THREAD_TAG): Thread.currentThread().name]
    }

    void 'a change set that fails validation until a migration callback puts it right reports no failed task when the update succeeds'() {
        given: 'a database updated with a change log whose first change set has since been changed'
        DataSource dataSource = newDatabase()
        update(dataSource, 'dataSource')
        recorder.drainBufferedTimeline()

        and: 'migration callbacks that clear the checksums the database holds, as an application does for a change set it changed on purpose'
        ChecksumClearingCallbacks callbacks = new ChecksumClearingCallbacks()
        GenericApplicationContext withCallbacks = contextWith(callbacks, recorder)

        when: 'the database is updated with the changed change log'
        update(dataSource, 'dataSource', withCallbacks, 'startup-task-changed-changelog.xml')

        then: 'the change logs failed validation until the callbacks ran, which read them after the reading of the change logs'
        callbacks.validationBeforeClearing instanceof ValidationFailedException

        and: 'the update succeeded, running the change set that was new'
        tables(dataSource).contains('PUBLISHER')
        items(taskStep()) == ['create-publisher']

        and: 'how many change sets it would run could not be told before the callbacks ran, so its task was given no total'
        !tags(taskStep()).containsKey(StartupTask.TOTAL_TAG)

        and: 'no task says it failed: not the reading of the change logs, which ended as any other, nor the update'
        tags(readingStep()) == [(StartupTask.DESCRIPTION_TAG): 'Reading the change logs', (StartupTask.THREAD_TAG): Thread.currentThread().name]
        recorder.bufferedTimeline.events*.startupStep.every { StartupStep step -> !tags(step).containsKey(StartupTask.EXCEPTION_TAG) }

        cleanup:
        withCallbacks.close()
    }

    void 'a change set that fails validation and that nothing puts right fails the update, which the task of the update says'() {
        given: 'a database updated with a change log whose first change set has since been changed'
        DataSource dataSource = newDatabase()
        update(dataSource, 'dataSource')
        recorder.drainBufferedTimeline()

        when: 'the database is updated with the changed change log, with no migration callbacks to put it right'
        update(dataSource, 'dataSource', context, 'startup-task-changed-changelog.xml')

        then: 'the update fails validation'
        UnexpectedLiquibaseException failure = thrown()
        causes(failure).any { it instanceof ValidationFailedException }

        and: 'the task of the update failed with it, having run no change set'
        Map<String, String> update = tags(taskStep())
        update[StartupTask.EXCEPTION_TAG] == UnexpectedLiquibaseException.name
        update[StartupTask.MESSAGE_TAG].contains('Validation Failed')
        items(taskStep()).empty
        !tables(dataSource).contains('PUBLISHER')

        and: 'the reading of the change logs ended as any other task'
        tags(readingStep()) == [(StartupTask.DESCRIPTION_TAG): 'Reading the change logs', (StartupTask.THREAD_TAG): Thread.currentThread().name]
    }

    void 'an update nothing records reports nothing, and updates the database as before'() {
        given: 'a context whose start nothing records, with migration callbacks that see what listens to the update'
        AuditingCallbacks callbacks = new AuditingCallbacks(recorder: recorder)
        GenericApplicationContext unrecorded = contextWith(callbacks, null)
        DataSource dataSource = newDatabase()

        when:
        update(dataSource, 'dataSource', unrecorded)

        then: 'no task is reported anywhere, and nothing was set to listen to the update on behalf of one'
        taskStep() == null
        callbacks.listenersAlreadySet == 0

        and: 'the database was updated'
        tables(dataSource).containsAll(['BOOK', 'AUTHOR'])

        cleanup:
        unrecorded.close()
    }

    void 'a change listener a migration callback sets of its own hears of every change set, as does the one that reports each'() {
        given: 'migration callbacks that listen to the change sets themselves'
        AuditingCallbacks callbacks = new AuditingCallbacks(recorder: recorder)
        GenericApplicationContext withCallbacks = contextWith(callbacks, recorder)

        when:
        update(newDatabase(), 'dataSource', withCallbacks)

        then: 'the callbacks hear of every change set, as they did before the update was reported'
        callbacks.ran == ['create-book', 'create-author']

        and: 'the listener that reports the update was set before the callbacks ran, and heard of every change set too'
        callbacks.listenersAlreadySet == 1
        StartupStep task = taskStep()
        tags(task)[StartupTask.TOTAL_TAG] == '2'
        items(task) == ['create-book', 'create-author']

        cleanup:
        withCallbacks.close()
    }

    void 'a change listener class configured for Liquibase hears of every change set, whoever else listens'() {
        given: 'a listener class configured for Liquibase, and migration callbacks listening themselves'
        System.setProperty(CONFIGURED_LISTENER_PROPERTY, ConfiguredListener.name)
        AuditingCallbacks callbacks = new AuditingCallbacks(recorder: recorder)
        GenericApplicationContext withCallbacks = contextWith(callbacks, recorder)

        when:
        update(newDatabase(), 'dataSource', withCallbacks)

        then: 'the configured listener, the callbacks and the task all hear of every change set'
        ConfiguredListener.ran == ['create-book', 'create-author']
        callbacks.ran == ['create-book', 'create-author']
        items(taskStep()) == ['create-book', 'create-author']

        and: 'the configured listener was set before the one that reports the update, as it would be with no update reported'
        callbacks.listenersAlreadySet == 2

        cleanup:
        withCallbacks.close()
    }

    void 'an update that fails on a change set ends the task as it fails, at the change set that failed'() {
        given: 'migration callbacks that look at what has been reported when a change set fails'
        AuditingCallbacks callbacks = new AuditingCallbacks(recorder: recorder)
        GenericApplicationContext withCallbacks = contextWith(callbacks, recorder)
        DataSource dataSource = newDatabase()

        when: 'the database is updated with a change log whose second change set fails'
        update(dataSource, 'dataSource', withCallbacks, 'startup-task-failing-changelog.xml')

        then: 'the update fails'
        thrown(UnexpectedLiquibaseException)

        and: 'the task was ended all the same, with the change sets up to and including the one that failed as its items'
        StartupStep task = taskStep()
        tags(task)[StartupTask.TOTAL_TAG] == '3'
        items(task) == ['create-book', 'index-the-shelf']

        and: 'it records what the update failed with'
        tags(task)[StartupTask.EXCEPTION_TAG] == UnexpectedLiquibaseException.name
        tags(task)[StartupTask.MESSAGE_TAG]

        and: 'the failed change set was reported as done when it failed, while the task was still running, after the change logs were read'
        callbacks.stepsEndedAtFailure.count { it == StartupTask.ITEM_STEP } == 2
        callbacks.stepsEndedAtFailure.contains('Reading the change logs')
        !callbacks.stepsEndedAtFailure.contains('Running database migrations')

        and: 'the database was updated up to the change set that failed'
        tables(dataSource).contains('BOOK')
        !tables(dataSource).contains('AUTHOR')

        cleanup:
        withCallbacks.close()
    }

    private void update(DataSource dataSource, String dataSourceName, GenericApplicationContext applicationContext = context,
                        String changeLog = 'startup-task-changelog.xml', boolean shouldRun = true) {
        GrailsLiquibase liquibase = new GrailsLiquibase(applicationContext)
        liquibase.dataSource = dataSource
        liquibase.changeLog = changeLog
        liquibase.contexts = 'production'
        liquibase.dataSourceName = dataSourceName
        liquibase.shouldRun = shouldRun
        liquibase.afterPropertiesSet()
    }

    /**
     * A context with the given migration callbacks, whose start the given recorder records, or nothing does
     * when it is {@code null}.
     */
    private static GenericApplicationContext contextWith(Object callbacks, BufferingApplicationStartup recorder) {
        GenericApplicationContext applicationContext = new GenericApplicationContext()
        if (recorder) {
            applicationContext.applicationStartup = recorder
        }
        applicationContext.beanFactory.registerSingleton('migrationCallbacks', callbacks)
        applicationContext.refresh()
        applicationContext
    }

    /** The step of the task of the update, whose reading of the change logs is a task within it. */
    private StartupStep taskStep() {
        recorder.bufferedTimeline.events*.startupStep.find {
            it.name == StartupTask.TASK_STEP && tags(it)[StartupTask.DESCRIPTION_TAG].startsWith('Running database migrations')
        }
    }

    private StartupStep readingStep() {
        recorder.bufferedTimeline.events*.startupStep.find {
            it.name == StartupTask.TASK_STEP && tags(it)[StartupTask.DESCRIPTION_TAG].startsWith('Reading the change logs')
        }
    }

    private TimelineEvent event(StartupStep step) {
        recorder.bufferedTimeline.events.find { it.startupStep.is(step) }
    }

    private List<String> items(StartupStep task) {
        recorder.bufferedTimeline.events*.startupStep
                .findAll { it.name == StartupTask.ITEM_STEP && it.parentId == task.id }
                .collect { tags(it)[StartupTask.ITEM_TAG] }
    }

    private static Map<String, String> tags(StartupStep step) {
        step.tags.collectEntries { StartupStep.Tag tag -> [(tag.key): tag.value] }
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> causes = []
        for (Throwable cause = failure; cause != null && !causes.contains(cause); cause = cause.cause) {
            causes << cause
        }
        causes
    }

    private static DataSource newDatabase() {
        JdbcDataSource dataSource = new JdbcDataSource()
        dataSource.setURL("jdbc:h2:mem:startup-task-${UUID.randomUUID()};DB_CLOSE_DELAY=-1")
        dataSource.user = 'sa'
        dataSource
    }

    private static List<String> tables(DataSource dataSource) {
        Connection connection = dataSource.connection
        try {
            List<String> names = []
            def rows = connection.metaData.getTables(null, 'PUBLIC', '%', ['TABLE'] as String[])
            while (rows.next()) {
                names << rows.getString('TABLE_NAME')
            }
            names
        }
        finally {
            connection.close()
        }
    }

    /** Migration callbacks, duck-typed as the plugin calls them, that listen to the change sets of an update. */
    static class AuditingCallbacks {

        /** Records the start, so the listener can see what has been reported when a change set fails. */
        BufferingApplicationStartup recorder

        List<String> ran = []

        /** How many listeners the update had before the callbacks set their own. */
        int listenersAlreadySet

        /** The names of the steps that had ended when a change set failed, and for a task, its description. */
        List<String> stepsEndedAtFailure = []

        void onStartMigration(Database database, Liquibase liquibase, String changeLog) {
            listenersAlreadySet = liquibase.defaultChangeExecListener.listeners.size()
            liquibase.changeExecListener = new AbstractChangeExecListener() {
                @Override
                void ran(ChangeSet changeSet, DatabaseChangeLog databaseChangeLog, Database changed, ChangeSet.ExecType execType) {
                    ran << changeSet.id
                }

                @Override
                void runFailed(ChangeSet changeSet, DatabaseChangeLog databaseChangeLog, Database failed, Exception exception) {
                    stepsEndedAtFailure = recorder.bufferedTimeline.events*.startupStep.collect { StartupStep step ->
                        step.name == StartupTask.TASK_STEP ? GrailsLiquibaseStartupTaskSpec.tags(step)[StartupTask.DESCRIPTION_TAG] : step.name
                    }
                }
            }
        }
    }

    /**
     * Migration callbacks, duck-typed as the plugin calls them, that clear the checksums the database holds for the
     * change sets it has run, so that a change set changed since it ran passes validation, having first seen whether
     * the change logs passed it as they were.
     */
    static class ChecksumClearingCallbacks {

        /** What validating the change logs failed with when the callbacks ran, before they cleared the checksums. */
        Throwable validationBeforeClearing

        void onStartMigration(Database database, Liquibase liquibase, String changeLog) {
            try {
                liquibase.databaseChangeLog.validate(database, new Contexts('production'), new LabelExpression())
            }
            catch (ValidationFailedException failure) {
                validationBeforeClearing = failure
            }
            liquibase.clearCheckSums()
        }
    }

    /** A database that says when a connection was first taken from it. */
    static class FirstConnectionDataSource implements DataSource {

        @Delegate
        DataSource target

        volatile Instant firstConnection

        @Override
        Connection getConnection() {
            if (firstConnection == null) {
                firstConnection = Instant.now()
            }
            target.connection
        }
    }

    /** A change listener as one configured for Liquibase by class name, which Liquibase creates itself. */
    static class ConfiguredListener extends AbstractChangeExecListener {

        static List<String> ran = []

        @Override
        void ran(ChangeSet changeSet, DatabaseChangeLog databaseChangeLog, Database database, ChangeSet.ExecType execType) {
            ran << changeSet.id
        }
    }
}
