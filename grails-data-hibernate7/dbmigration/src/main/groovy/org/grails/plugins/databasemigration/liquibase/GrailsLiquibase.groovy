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
import java.util.function.Function

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import liquibase.Contexts
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.Scope
import liquibase.changelog.ChangeLogParameters
import liquibase.changelog.DatabaseChangeLog
import liquibase.database.Database
import liquibase.exception.DatabaseException
import liquibase.exception.LiquibaseException
import liquibase.integration.commandline.LiquibaseCommandLineConfiguration
import liquibase.integration.spring.SpringLiquibase
import liquibase.parser.ChangeLogParser
import liquibase.parser.ChangeLogParserFactory
import liquibase.parser.core.xml.XMLChangeLogSAXParser
import liquibase.resource.ResourceAccessor

import org.springframework.context.ApplicationContext
import org.springframework.core.io.DefaultResourceLoader

import grails.boot.StartupTask

import static org.grails.plugins.databasemigration.PluginConstants.DATA_SOURCE_NAME_KEY

/**
 * Updates the database of a data source as {@link SpringLiquibase} does, with the migration callbacks of the
 * application. When anything records the application's start, as the startup progress page and the {@code startup}
 * endpoint of Spring Boot Actuator do, the update reports its progress as a {@link StartupTask} from the moment it
 * begins until it ends: reading the change logs and working out which change sets are left to run, as a task of its
 * own within the update's, then each change set it runs as an item, and the exception the update failed with, which
 * only the update's task records.
 */
@CompileStatic
class GrailsLiquibase extends SpringLiquibase {

    private ApplicationContext applicationContext

    /** The task the update in progress reports itself as, while one is in progress and the start is recorded. */
    private StartupTask task

    String dataSourceName

    String databaseChangeLogTableName

    String databaseChangeLogLockTableName

    /**
     * The change log the update takes in place of reading the one {@link #getChangeLog()} names, as the database
     * migration plugin hands it the change log it read on a thread of its own with the
     * {@code parseChangeLogsInBackground} setting, or {@code null}, as by default, for the update to read it. A change
     * log handed to the update is to be read as the update would read it, with its parameters, contexts and labels.
     *
     * @since 10.0
     */
    DatabaseChangeLog parsedChangeLog

    GrailsLiquibase(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext
        this.resourceLoader = new DefaultResourceLoader()
    }

    @Override
    protected Liquibase createLiquibase(Connection connection) throws LiquibaseException {
        // every change listener set on it is kept, so the one that reports the update and any a migration callback sets both run
        Liquibase liquibase = parsedChangeLog != null ?
                new MultiListenerLiquibase(getChangeLog(), parsedChangeLog, createResourceOpener(), createDatabase(connection, null)) :
                new MultiListenerLiquibase(getChangeLog(), createResourceOpener(), createDatabase(connection, null))
        if (parameters != null) {
            for (Map.Entry<String, String> entry : parameters.entrySet()) {
                liquibase.setChangeLogParameter(entry.getKey(), entry.getValue())
            }
        }
        liquibase.setChangeLogParameter(DATA_SOURCE_NAME_KEY, dataSourceName)
        if (isDropFirst()) {
            liquibase.dropAll()
        }

        return liquibase
    }

    @Override
    protected Database createDatabase(Connection connection, ResourceAccessor accessor) throws DatabaseException {
        Database database = super.createDatabase(connection, accessor)

        if (databaseChangeLogTableName) {
            database.databaseChangeLogTableName = databaseChangeLogTableName
        }
        if (databaseChangeLogLockTableName) {
            database.databaseChangeLogLockTableName = databaseChangeLogLockTableName
        }

        database
    }

    /**
     * Reads the change log on the calling thread as the update reads it when it reads it before the migration
     * callbacks run: with the database of a connection of the data source, which is held while the change log is read,
     * the parameters of the update, and its contexts and labels. The parameters are those {@code newParameters}
     * creates for that database, as Liquibase creates them for the update, with those of the update set on them.
     * No table of the database, Liquibase's included, is read or changed.
     */
    @PackageScope
    DatabaseChangeLog parseChangeLog(Function<Database, ChangeLogParameters> newParameters) throws Exception {
        Connection connection = dataSource.connection
        Database database
        try {
            database = createDatabase(connection, null)
        }
        catch (Throwable failure) {
            connection.close()
            throw failure
        }
        try {
            ChangeLogParameters changeLogParameters = newParameters.apply(database)
            if (parameters != null) {
                for (Map.Entry<String, String> entry : parameters.entrySet()) {
                    changeLogParameters.set(entry.key, entry.value)
                }
            }
            changeLogParameters.set(DATA_SOURCE_NAME_KEY, dataSourceName)
            changeLogParameters.contexts = new Contexts(contexts)
            changeLogParameters.labels = new LabelExpression(labelFilter)
            ResourceAccessor resourceAccessor = createResourceOpener()
            String changeLogFile = getChangeLog().replace('\\', '/')
            Map<String, Object> scope = [(Scope.Attr.ui.name()): uiService.uiServiceClass.getDeclaredConstructor().newInstance(),
                                         (Scope.Attr.database.name()): database,
                                         (Scope.Attr.resourceAccessor.name()): resourceAccessor] as Map<String, Object>
            // as Liquibase reads the change log for the update, which keeps it for the update
            Scope.ScopedRunnerWithReturn<DatabaseChangeLog> reading = { ->
                ChangeLogParser parser = ChangeLogParserFactory.instance.getParser(changeLogFile, resourceAccessor)
                if (parser instanceof XMLChangeLogSAXParser) {
                    ((XMLChangeLogSAXParser) parser).shouldWarnOnMismatchedXsdVersion = false
                }
                DatabaseChangeLog changeLog = parser.parse(changeLogFile, changeLogParameters, resourceAccessor)
                Scope.currentScope.getLog(Liquibase).info("Parsed changelog file '${changeLogFile}'".toString())
                changeLog
            }
            return Scope.child(scope, reading)
        }
        finally {
            database.close()
        }
    }

    /**
     * What differs between how this update and the given one read the change log, or {@code null} when the given
     * update reads it as this one does: the same class, data source, file, parameters, contexts, labels, schemas and
     * tables of Liquibase, and class loader of its resources.
     */
    @PackageScope
    String parseDifference(GrailsLiquibase other) {
        if (other.getClass() != GrailsLiquibase) {
            return "the update is a ${other.getClass().name}".toString()
        }
        if (!other.dataSource.is(dataSource)) {
            return 'the update uses another data source'
        }
        if (other.resourceLoader.getClass() != resourceLoader.getClass() || !other.resourceLoader.classLoader.is(resourceLoader.classLoader)) {
            return 'the update reads its resources with another class loader'
        }
        Map<String, Object> read = parseSettings()
        Map<String, Object> update = other.parseSettings()
        String differing = read.keySet().find { String name -> read[name] != update[name] }
        differing ? "the ${differing} of the update differ".toString() : null
    }

    private Map<String, Object> parseSettings() {
        [changeLog: changeLog,
         parameters: parameters,
         contexts: contexts,
         labels: labelFilter,
         defaultSchema: defaultSchema,
         liquibaseSchema: liquibaseSchema,
         liquibaseTablespace: liquibaseTablespace,
         databaseChangeLogTable: databaseChangeLogTable,
         databaseChangeLogLockTable: databaseChangeLogLockTable,
         databaseChangeLogTableName: databaseChangeLogTableName,
         databaseChangeLogLockTableName: databaseChangeLogLockTableName,
         dataSourceName: dataSourceName,
         uiService: uiService] as Map<String, Object>
    }

    /**
     * Updates the database, reported as a {@link StartupTask} that spans the whole update, from taking a connection to
     * releasing Liquibase's lock, when the application's start is recorded and the update is to run. A failure of the
     * update is recorded with the task before it is thrown.
     */
    @Override
    void afterPropertiesSet() throws LiquibaseException {
        task = startTask()
        try {
            super.afterPropertiesSet()
        }
        catch (Throwable failure) {
            task?.failed(failure)
            throw failure
        }
        finally {
            task?.close()
            task = null
        }
    }

    @Override
    protected void performUpdate(Liquibase liquibase) throws LiquibaseException {
        if (task != null) {
            // what the update will run is known once the change logs are read, if they can be read before the migration
            // callbacks run, and the update is otherwise reported without a total; the listener that reports each
            // change set is set before the callbacks run, and a change listener a callback sets of its own is added to
            // it, so the callback works as it did before the update was reported
            task.setTotal(readChangeLogs(liquibase))
            liquibase.changeExecListener = new StartupTaskChangeExecListener(task)
        }
        if (!applicationContext.containsBean('migrationCallbacks')) {
            super.performUpdate(liquibase)
            return
        }

        def database = liquibase.database
        def migrationCallbacks = applicationContext.getBean('migrationCallbacks')

        if (migrationCallbacks.metaClass.respondsTo(migrationCallbacks, 'beforeStartMigration')) {
            migrationCallbacks.invokeMethod('beforeStartMigration', [database] as Object[])
        }
        if (migrationCallbacks.metaClass.respondsTo(migrationCallbacks, 'onStartMigration')) {
            migrationCallbacks.invokeMethod('onStartMigration', [database, liquibase, changeLog] as Object[])
        }

        super.performUpdate(liquibase)

        if (migrationCallbacks.metaClass.respondsTo(migrationCallbacks, 'afterMigrations')) {
            migrationCallbacks.invokeMethod('afterMigrations', [database] as Object[])
        }
    }

    /**
     * Begins the {@link StartupTask} of the update when the update is to run and anything records the application's
     * start, such as the startup progress page. Returns {@code null} otherwise: nothing is done to report an update
     * nothing records, since reading the change logs before the update to tell how many change sets it will run
     * takes one more read of the database.
     */
    private StartupTask startTask() {
        if (!shouldRun || !LiquibaseCommandLineConfiguration.SHOULD_RUN.currentValue || !StartupTask.isRecorded(applicationContext)) {
            return null
        }
        StartupTask.start(applicationContext, migrationDescription(), -1)
    }

    /**
     * Reads the change logs and works out which of their change sets the update will run, reported as a task of its
     * own within the update's, and returns how many there are, or {@code -1} when that cannot be told. Liquibase keeps
     * the change logs it has read for the update. Liquibase's own tables are left alone, so they are only ever created
     * by the update, which holds Liquibase's lock while it does so.
     *
     * <p>The reading is done before the migration callbacks run, so what stops it is no failure of the update: a
     * change set whose checksum no longer matches the one the database holds fails validation here, and a callback
     * may put that right before the update validates the change logs again. The reading therefore ends as any other
     * task does, whatever stopped it, and the task of the update says whether the update failed. How many change sets
     * the update runs is then not known before it runs them, so its task is given no total, and reports each change
     * set it runs as before: counting them once the callbacks have run would take another reading of the change logs
     * and of the database.</p>
     */
    private int readChangeLogs(Liquibase liquibase) {
        StartupTask reading = StartupTask.start(applicationContext, readingDescription(), -1)
        try {
            return liquibase.listUnrunChangeSets(new Contexts(contexts), new LabelExpression(labelFilter), false).size()
        }
        catch (LiquibaseException | RuntimeException ignored) {
            // unless a migration callback puts it right first, the update meets the same problem, and its task records it
            return -1
        }
        finally {
            reading.close()
        }
    }

    private String migrationDescription() {
        !dataSourceName || dataSourceName == 'dataSource' ? 'Running database migrations' : "Running database migrations on ${dataSourceName}".toString()
    }

    private String readingDescription() {
        !dataSourceName || dataSourceName == 'dataSource' ? 'Reading the change logs' : "Reading the change logs of ${dataSourceName}".toString()
    }
}
