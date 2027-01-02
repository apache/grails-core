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
package org.grails.plugins.databasemigration

import java.sql.Connection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import javax.sql.DataSource

import liquibase.Liquibase
import liquibase.change.core.CreateTableChange
import liquibase.changelog.ChangeSet
import liquibase.database.Database
import liquibase.parser.ChangeLogParserFactory
import org.h2.jdbcx.JdbcDataSource
import spock.lang.Specification
import spock.lang.Unroll

import org.springframework.aot.AotDetector
import org.springframework.beans.factory.config.AbstractFactoryBean
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.boot.context.metrics.buffering.StartupTimeline.TimelineEvent
import org.springframework.context.ApplicationContext
import org.springframework.context.aot.AbstractAotProcessor
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.SpringProperties
import org.springframework.core.metrics.ApplicationStartup
import org.springframework.core.metrics.StartupStep
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.PlatformTransactionManager

import grails.boot.StartupTask
import grails.core.GrailsApplication
import org.grails.config.PropertySourcesConfig
import org.grails.plugins.databasemigration.liquibase.BackgroundChangeLog
import org.grails.plugins.databasemigration.liquibase.GrailsLiquibase
import org.grails.plugins.databasemigration.liquibase.GroovyChangeLogParser

/**
 * With {@code parseChangeLogsInBackground}, the database migration plugin parses the change logs of a data source
 * it updates on start on a thread of its own from when the data source is created, while the application context
 * creates its other beans, and the update on start takes them once the context is refreshed, in place of parsing them
 * on the thread that starts the application. The update, the migration callbacks and whatever fails are as without
 * the setting, and so is the update of an application processed ahead of time or running on what that generated.
 */
class BackgroundChangeLogParsingSpec extends Specification {

    static final String SETTING = 'grails.plugin.databasemigration.parseChangeLogsInBackground'
    static final String PARSING = 'Parsing the change logs'
    static final String BACKGROUND_THREAD = BackgroundChangeLog.THREAD_NAME_PREFIX + 'dataSource'

    WatchingStartup startup = new WatchingStartup()

    GenericApplicationContext context

    DataSource dataSource = newDatabase()

    void setup() {
        ChangeLogReads.reset()
        if (!ChangeLogParserFactory.instance.parsers.find { it instanceof GroovyChangeLogParser }) {
            ChangeLogParserFactory.instance.register(new GroovyChangeLogParser())
        }
    }

    void cleanup() {
        ChangeLogReads.hold?.countDown()
        ChangeLogReads.reset()
        context?.close()
        System.clearProperty('author.table')
    }

    void 'with the setting the change logs are parsed on a thread of their own while the context starts, which the update waits for and takes'() {
        given: 'a parsing of the change logs that goes on until the update waits for it'
        ChangeLogReads.hold = new CountDownLatch(1)
        Thread release = Thread.start {
            startup.waitBegun.await(30, TimeUnit.SECONDS)
            ChangeLogReads.hold.countDown()
        }

        when:
        start([(SETTING): true]).doWithApplicationContext()
        release.join(30_000)

        then: 'the change logs were parsed once, on a thread of their own, reported as a task of that thread'
        ChangeLogReads.threads == [BACKGROUND_THREAD]
        TimelineEvent parsing = only(StartupTask.TASK_STEP, PARSING)
        tags(parsing)[StartupTask.THREAD_TAG] == BACKGROUND_THREAD
        !tags(parsing).containsKey(StartupTask.EXCEPTION_TAG)

        and: 'the thread that updates the database waited for them, reported as a wait for that task'
        TimelineEvent wait = only(StartupTask.WAIT_STEP, PARSING)
        tags(wait)[StartupTask.THREAD_TAG] == Thread.currentThread().name
        !wait.endTime.isBefore(parsing.endTime)

        and: 'then updated the database on its own thread, as without the setting'
        TimelineEvent update = only(StartupTask.TASK_STEP, 'Running database migrations')
        tags(update)[StartupTask.THREAD_TAG] == Thread.currentThread().name
        !update.startTime.isBefore(parsing.endTime)
        tables() == ['AUTHOR', 'BOOK']
        changeSetsRun() == ['create-book', 'create-author']

        and: 'the thread that parsed them has ended'
        !running(BACKGROUND_THREAD)
    }

    @Unroll
    void 'a migration callback is given the change logs parsed in the background, on the thread that updates the database, and the update runs the change sets as the callback rewrote them (start recorded: #recorded)'() {
        given: 'migration callbacks that rename the table of a change set'
        RewritingCallbacks callbacks = new RewritingCallbacks()

        when:
        start([(SETTING): true], { GenericApplicationContext ctx ->
            ctx.beanFactory.registerSingleton('migrationCallbacks', callbacks)
        }, recorded).doWithApplicationContext()

        then: 'the change logs were parsed once, in the background, before the callbacks ran'
        ChangeLogReads.threads == [BACKGROUND_THREAD]

        and: 'each callback ran on the thread that updates the database'
        callbacks.calls == ['beforeStartMigration', 'onStartMigration', 'afterMigrations'].collect { "${it} on ${Thread.currentThread().name}".toString() }

        and: 'the update ran the change set as the callback rewrote it'
        tables() == ['BOOK', 'WRITER']
        changeSetsRun() == ['create-book', 'create-author']

        where:
        recorded << [true, false]
    }

    void 'a change log that cannot be parsed in the background fails the update as it does without the setting'() {
        when: 'the database is updated without the setting'
        Throwable without = failure {
            start([(CHANGELOG): 'background-failing-changelog.groovy']).doWithApplicationContext()
        }
        List<String> readWithout = new ArrayList<>(ChangeLogReads.threads)
        restart()

        and: 'with it'
        Throwable with = failure {
            start([(CHANGELOG): 'background-failing-changelog.groovy', (SETTING): true]).doWithApplicationContext()
        }

        then: 'without the setting the update failed with the exception of the change log, parsing it on its own thread'
        !readWithout.empty
        readWithout.every { it == Thread.currentThread().name }
        rootCause(without) instanceof IllegalStateException
        rootCause(without).message == 'This change log cannot be read'

        and: 'with the setting the parsing in the background failed, and says so'
        tags(only(StartupTask.TASK_STEP, PARSING))[StartupTask.EXCEPTION_TAG]

        and: 'the update parsed the change log again, as it did without the setting, and failed with the same exception'
        ChangeLogReads.threads == [BACKGROUND_THREAD] + readWithout
        with.getClass() == without.getClass()
        with.message == without.message
        rootCause(with).getClass() == rootCause(without).getClass()
        rootCause(with).message == rootCause(without).message

        and: 'the thread that parsed it has ended'
        !running(BACKGROUND_THREAD)
        tables().empty
    }

    void 'without the setting the update parses the change logs on the thread that updates the database'() {
        when:
        start([:]).doWithApplicationContext()

        then: 'the change logs were parsed once, by the update'
        ChangeLogReads.threads == [Thread.currentThread().name]

        and: 'every task ran on the thread that updates the database, which waited for nothing'
        !startup.events(StartupTask.TASK_STEP).empty
        startup.events(StartupTask.TASK_STEP).every { TimelineEvent task -> tags(task)[StartupTask.THREAD_TAG] == Thread.currentThread().name }
        startup.events(StartupTask.TASK_STEP).every { TimelineEvent task -> tags(task)[StartupTask.DESCRIPTION_TAG] != PARSING }
        startup.events(StartupTask.WAIT_STEP).empty

        and: 'nothing was set up to parse them in the background'
        !context.containsBean(BackgroundChangeLogs.BEAN_NAME)
        !running(BACKGROUND_THREAD)

        and: 'the database was updated'
        tables() == ['AUTHOR', 'BOOK']
    }

    @Unroll
    void 'with the setting the update parses the change logs on the thread that updates the database when the application #how'() {
        given:
        SpringProperties.setProperty(flag, 'true')

        when:
        start([(SETTING): true]).doWithApplicationContext()

        then: 'the change logs were parsed once, by the update, and no task parsed them in the background'
        ChangeLogReads.threads == [Thread.currentThread().name]
        startup.events(StartupTask.TASK_STEP).every { TimelineEvent task -> tags(task)[StartupTask.DESCRIPTION_TAG] != PARSING }
        startup.events(StartupTask.WAIT_STEP).empty

        and: 'nothing was set up to parse them in the background'
        !context.containsBean(BackgroundChangeLogs.BEAN_NAME)
        !running(BACKGROUND_THREAD)

        and: 'the database was updated'
        tables() == ['AUTHOR', 'BOOK']

        cleanup:
        SpringProperties.setProperty(flag, null)

        where:
        how                                                    | flag
        'is processed ahead of time'                           | AbstractAotProcessor.AOT_PROCESSING
        'runs on the bean definitions generated ahead of time' | AotDetector.AOT_ENABLED
    }

    void 'the update parses the change logs again when a system property they looked up changed once they were parsed'() {
        given: 'a system property that names a table of the change log'
        System.setProperty('author.table', 'author')

        when: 'the change logs are parsed in the background, after which the property changes'
        DatabaseMigrationGrailsPlugin plugin = start([(SETTING): true], null, true, false)
        awaitEnd(BACKGROUND_THREAD)
        System.setProperty('author.table', 'writer')
        plugin.doWithApplicationContext()

        then: 'the update parsed them again, with the property as it is now'
        ChangeLogReads.threads == [BACKGROUND_THREAD, Thread.currentThread().name]
        tables() == ['BOOK', 'WRITER']
    }

    void 'an update of a class of the application parses the change logs itself'() {
        when: 'the application declares its own update'
        start([(SETTING): true]) { GenericApplicationContext ctx ->
            ctx.registerBean('grailsLiquibaseFactory', ApplicationLiquibaseFactory, ctx)
        }.doWithApplicationContext()

        then: 'the change logs parsed in the background were not used, and the update parsed them'
        ChangeLogReads.threads == [BACKGROUND_THREAD, Thread.currentThread().name]
        tables() == ['AUTHOR', 'BOOK']
        !running(BACKGROUND_THREAD)
    }

    void 'the update parses the change logs itself when its data source is only created for the update'() {
        when: 'the data source is created lazily, when the update asks for it'
        start([(SETTING): true]) { GenericApplicationContext ctx ->
            ctx.getBeanDefinition('dataSource').lazyInit = true
        }.doWithApplicationContext()

        then: 'nothing was parsed in the background'
        ChangeLogReads.threads == [Thread.currentThread().name]
        startup.events(StartupTask.TASK_STEP).every { TimelineEvent task -> tags(task)[StartupTask.DESCRIPTION_TAG] != PARSING }
        tables() == ['AUTHOR', 'BOOK']
    }

    void 'a start that fails before the update waits for the thread parsing the change logs to end'() {
        given: 'a parsing of the change logs that goes on until a bean created after the data source has failed'
        CountDownLatch failed = new CountDownLatch(1)
        FailingBean.failed = failed
        ChangeLogReads.hold = new CountDownLatch(1)
        Thread release = Thread.start {
            failed.await(30, TimeUnit.SECONDS)
            Thread.sleep(200)
            ChangeLogReads.hold.countDown()
        }

        when:
        start([(SETTING): true]) { GenericApplicationContext ctx ->
            ctx.registerBean('failingBean', FailingBean)
        }
        release.join(30_000)

        then: 'the start failed'
        thrown(Exception)

        and: 'the thread parsing the change logs had ended by then, and nothing was updated'
        ChangeLogReads.threads == [BACKGROUND_THREAD]
        !running(BACKGROUND_THREAD)
        tables().empty

        cleanup:
        FailingBean.failed = null
    }

    private static final String CHANGELOG = 'grails.plugin.databasemigration.updateOnStartFileName'

    /**
     * Starts an application context with the database migration plugin, whose data source is created while the
     * context is refreshed, and returns the plugin, whose update on start is then to be run.
     */
    private DatabaseMigrationGrailsPlugin start(Map<String, Object> settings, Closure customizer = null, boolean recorded = true,
                                                boolean authorTableProperty = true) {
        Map<String, Object> config = [
                'grails.plugin.databasemigration.updateOnStart': true,
                (CHANGELOG)                                    : 'background-changelog.groovy'
        ] + settings
        if (authorTableProperty) {
            config.put('changelogProperties', ['author.table': 'author'])
        }
        DatabaseMigrationGrailsPlugin plugin = new DatabaseMigrationGrailsPlugin()
        GrailsApplication application = Stub(GrailsApplication) {
            getConfig() >> new PropertySourcesConfig(config)
        }
        plugin.grailsApplication = application
        context = new GenericApplicationContext()
        if (recorded) {
            context.applicationStartup = startup
        }
        plugin.applicationContext = context
        def registrar = plugin.beanRegistrar()
        new BeanRegistryAdapter(context.defaultListableBeanFactory, context.environment, registrar.getClass()).register(registrar)
        DataSource database = dataSource
        context.registerBean('dataSource', DataSource, { -> database })
        context.registerBean('transactionManager', PlatformTransactionManager, { -> new DataSourceTransactionManager(database) })
        customizer?.call(context)
        context.refresh()
        plugin
    }

    private void restart() {
        context.close()
        context = null
        ChangeLogReads.reset()
        startup = new WatchingStartup()
        dataSource = newDatabase()
    }

    private static Throwable failure(Closure work) {
        try {
            work.call()
        }
        catch (Throwable failure) {
            return failure
        }
        throw new AssertionError('expected a failure')
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure
        while (cause.cause != null && cause.cause != cause) {
            cause = cause.cause
        }
        cause
    }

    private TimelineEvent only(String name, String description) {
        List<TimelineEvent> found = startup.events(name).findAll { TimelineEvent event -> tags(event)[StartupTask.DESCRIPTION_TAG] == description }
        assert found.size() == 1
        found[0]
    }

    private static Map<String, String> tags(TimelineEvent event) {
        event.startupStep.tags.collectEntries { StartupStep.Tag tag -> [(tag.key): tag.value] }
    }

    private static boolean running(String threadName) {
        Thread.allStackTraces.keySet().any { Thread thread -> thread.name == threadName && thread.alive }
    }

    private static void awaitEnd(String threadName) {
        Thread thread = Thread.allStackTraces.keySet().find { Thread candidate -> candidate.name == threadName }
        thread?.join(30_000)
    }

    private static DataSource newDatabase() {
        JdbcDataSource dataSource = new JdbcDataSource()
        dataSource.setURL("jdbc:h2:mem:background-changelog-${UUID.randomUUID()};DB_CLOSE_DELAY=-1")
        dataSource.user = 'sa'
        dataSource
    }

    private List<String> tables() {
        Connection connection = dataSource.connection
        try {
            List<String> names = []
            def rows = connection.metaData.getTables(null, 'PUBLIC', '%', ['TABLE'] as String[])
            while (rows.next()) {
                names << rows.getString('TABLE_NAME')
            }
            names.findAll { !it.startsWith('DATABASECHANGELOG') }.sort()
        }
        finally {
            connection.close()
        }
    }

    private List<String> changeSetsRun() {
        Connection connection = dataSource.connection
        try {
            List<String> ids = []
            def rows = connection.createStatement().executeQuery('SELECT ID FROM DATABASECHANGELOG ORDER BY ORDEREXECUTED')
            while (rows.next()) {
                ids << rows.getString('ID')
            }
            ids
        }
        finally {
            connection.close()
        }
    }

    /** Records the start, and says when a thread begins to wait for a task. */
    static class WatchingStartup implements ApplicationStartup {

        final BufferingApplicationStartup recorder = new BufferingApplicationStartup(10_000)

        final CountDownLatch waitBegun = new CountDownLatch(1)

        @Override
        StartupStep start(String name) {
            StartupStep step = recorder.start(name)
            if (name == StartupTask.WAIT_STEP) {
                waitBegun.countDown()
            }
            step
        }

        List<TimelineEvent> events(String name) {
            recorder.bufferedTimeline.events.findAll { TimelineEvent event -> event.startupStep.name == name }
        }
    }

    /** Migration callbacks, duck-typed as the plugin calls them, that rename the table the author change set creates. */
    static class RewritingCallbacks {

        List<String> calls = []

        void beforeStartMigration(Database database) {
            calls << "beforeStartMigration on ${Thread.currentThread().name}".toString()
        }

        void onStartMigration(Database database, Liquibase liquibase, String changeLog) {
            calls << "onStartMigration on ${Thread.currentThread().name}".toString()
            ChangeSet author = liquibase.databaseChangeLog.changeSets.find { ChangeSet changeSet -> changeSet.id == 'create-author' }
            ((CreateTableChange) author.changes[0]).tableName = 'writer'
        }

        void afterMigrations(Database database) {
            calls << "afterMigrations on ${Thread.currentThread().name}".toString()
        }
    }

    /** An update of a class of the application. */
    static class ApplicationLiquibase extends GrailsLiquibase {

        ApplicationLiquibase(ApplicationContext applicationContext) {
            super(applicationContext)
        }
    }

    static class ApplicationLiquibaseFactory extends AbstractFactoryBean<GrailsLiquibase> {

        private final ApplicationContext applicationContext

        ApplicationLiquibaseFactory(ApplicationContext applicationContext) {
            setSingleton(false)
            this.applicationContext = applicationContext
        }

        @Override
        Class<?> getObjectType() {
            GrailsLiquibase
        }

        @Override
        protected GrailsLiquibase createInstance() {
            new ApplicationLiquibase(applicationContext)
        }
    }

    /** A bean that fails to be created, after saying so. */
    static class FailingBean {

        static volatile CountDownLatch failed

        FailingBean() {
            failed?.countDown()
            throw new IllegalStateException('This bean cannot be created')
        }
    }
}
