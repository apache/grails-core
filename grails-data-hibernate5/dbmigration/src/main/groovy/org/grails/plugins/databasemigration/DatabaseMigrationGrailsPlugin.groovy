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

import java.util.function.Function

import javax.sql.DataSource

import liquibase.parser.ChangeLogParser
import liquibase.parser.ChangeLogParserFactory
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.context.ApplicationContext
import org.springframework.core.env.Environment

import grails.plugins.Plugin
import org.apache.grails.common.aot.AheadOfTimeProcessing
import org.grails.plugins.databasemigration.liquibase.BackgroundChangeLog
import org.grails.plugins.databasemigration.liquibase.GrailsLiquibase
import org.grails.plugins.databasemigration.liquibase.GrailsLiquibaseFactory
import org.grails.plugins.databasemigration.liquibase.GroovyChangeLogParser

class DatabaseMigrationGrailsPlugin extends Plugin {

    static final String CONFIG_MAIN_PREFIX = 'grails.plugin.databasemigration'

    /**
     * The setting, of a data source updated on start, that reads its change logs on a thread of their own while the
     * application starts.
     *
     * @since 10.0
     */
    static final String PARSE_CHANGE_LOGS_IN_BACKGROUND = 'parseChangeLogsInBackground'

    private static final Logger LOG = LoggerFactory.getLogger(DatabaseMigrationGrailsPlugin)

    /** Starts reading the change logs in the background, when the setting is on for a data source updated on start. */
    private BackgroundChangeLogs backgroundChangeLogs

    def grailsVersion = '8.0.0-SNAPSHOT > *'
    def pluginExcludes = [
            '**/testapp/**',
            'grails-app/views/error.gsp'
    ]

    def title = 'Grails Database Migration Plugin' // Headline display name of the plugin
    def author = 'Apache Grails Team'
    def authorEmail = ''
    def description = 'Grails Database Migration Plugin'
    def documentation = 'https://grails.apache.org/docs/latest/grails-data/hibernate5/manual/index.html#databaseMigration'
    def license = 'APACHE'
    def scm = [url: 'https://github.com/apache/grails-core']

    /**
     * Registers the {@code grailsLiquibaseFactory} bean, and, when the {@code parseChangeLogsInBackground} setting is
     * on for a data source updated on start, a {@link BackgroundChangeLogs} post-processor, which starts reading the
     * change logs of such a data source on a thread of their own once the data source exists. Nothing is read in the
     * background while the application is processed ahead of time or runs on what that generated.
     */
    @Override
    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            configureLiquibase()
            registry.registerBean('grailsLiquibaseFactory', GrailsLiquibaseFactory) {
                it.supplier {
                    new GrailsLiquibaseFactory(applicationContext)
                }
            }
            backgroundChangeLogs = newBackgroundChangeLogs()
            if (backgroundChangeLogs != null) {
                BackgroundChangeLogs postProcessor = backgroundChangeLogs
                registry.registerBean(BackgroundChangeLogs.BEAN_NAME, BackgroundChangeLogs) {
                    it.infrastructure()
                    it.supplier {
                        postProcessor
                    }
                }
            }
        }
    }

    @Override
    void doWithApplicationContext() {
        def mainClassName = deduceApplicationMainClassName()

        def updateAllOnStart = config.getProperty("${CONFIG_MAIN_PREFIX}.updateAllOnStart", Boolean, false)

        try {
            dataSourceNames.each { String dataSourceName ->
                String configPrefix = updateOnStartPrefix(dataSourceName, mainClassName, updateAllOnStart)
                if (configPrefix == null) {
                    return
                }

                // waited for before the update takes a connection, as the reading holds one until it is done
                BackgroundChangeLog background = backgroundChangeLogs?.await(dataSourceName)
                new DatabaseMigrationTransactionManager(applicationContext, dataSourceName).withTransaction {
                    GrailsLiquibase gl = applicationContext.getBean('grailsLiquibaseFactory', GrailsLiquibase)
                    gl.dataSource = getDataSourceBean(applicationContext, dataSourceName)
                    configure(gl, dataSourceName, configPrefix)
                    if (background != null) {
                        gl.parsedChangeLog = background.take(gl)
                    }
                    gl.afterPropertiesSet()
                }
            }
        }
        finally {
            backgroundChangeLogs?.close()
        }
    }

    /**
     * The prefix of the settings of the update on start of the given data source, or {@code null} when it is not
     * updated on start.
     */
    private String updateOnStartPrefix(String dataSourceName, String mainClassName, Boolean updateAllOnStart) {
        String configPrefix = isDefaultDataSource(dataSourceName) ? CONFIG_MAIN_PREFIX : "${CONFIG_MAIN_PREFIX}.${dataSourceName}"
        def skipMainClasses = config.getProperty("${configPrefix}.skipUpdateOnStartMainClasses", List, ['grails.ui.command.GrailsApplicationContextCommandRunner'])
        if (skipMainClasses.contains(mainClassName)) {
            return null
        }

        if (!updateAllOnStart) {
            def updateOnStart = config.getProperty("${configPrefix}.updateOnStart", Boolean, false)
            if (!updateOnStart) {
                return null
            }
        } else {
            configPrefix = CONFIG_MAIN_PREFIX
        }
        configPrefix
    }

    /** Configures the update on start of the given data source, whose data source it has been given. */
    private void configure(GrailsLiquibase gl, String dataSourceName, String configPrefix) {
        gl.dropFirst = config.getProperty("${configPrefix}.dropOnStart", Boolean, false)
        gl.changeLog = config.getProperty("${configPrefix}.updateOnStartFileName", String, isDefaultDataSource(dataSourceName) ? 'changelog.groovy' : "changelog-${dataSourceName}.groovy")
        gl.contexts = config.getProperty("${configPrefix}.updateOnStartContexts", List, []).join(',')
        gl.labels = config.getProperty("${configPrefix}.updateOnStartLabels", List, []).join(',')
        gl.defaultSchema = config.getProperty("${configPrefix}.updateOnStartDefaultSchema", String)
        gl.databaseChangeLogTableName = config.getProperty("${configPrefix}.databaseChangeLogTableName", String)
        gl.databaseChangeLogLockTableName = config.getProperty("${configPrefix}.databaseChangeLogLockTableName", String)
        gl.dataSourceName = getDataSourceName(dataSourceName)
    }

    /**
     * The post-processor that reads the change logs of the data sources updated on start whose
     * {@code parseChangeLogsInBackground} setting is on, or {@code null} when there is none, or the application is
     * processed ahead of time, runs on what that generated or runs in a native image, which a line at info level then
     * says.
     */
    private BackgroundChangeLogs newBackgroundChangeLogs() {
        def updateAllOnStart = config.getProperty("${CONFIG_MAIN_PREFIX}.updateAllOnStart", Boolean, false)
        Set<String> names = dataSourceNames
        List<String> settingsOn = names.collect { String dataSourceName ->
            String configPrefix = updateAllOnStart || isDefaultDataSource(dataSourceName) ? CONFIG_MAIN_PREFIX : "${CONFIG_MAIN_PREFIX}.${dataSourceName}"
            String setting = "${configPrefix}.${PARSE_CHANGE_LOGS_IN_BACKGROUND}"
            config.getProperty(setting, Boolean, false) ? setting : null
        }.findAll().unique()
        if (!settingsOn) {
            return null
        }
        String aheadOfTime = AheadOfTimeProcessing.describeAheadOfTimeStart()
        if (aheadOfTime != null) {
            LOG.info('{} is on, but the update on start parses the change logs itself, on the thread that starts the application: {}',
                    settingsOn.join(', '), aheadOfTime)
            return null
        }
        def mainClassName = deduceApplicationMainClassName()
        Map<String, Function<DataSource, GrailsLiquibase>> updates = [:]
        names.each { String dataSourceName ->
            String configPrefix = updateOnStartPrefix(dataSourceName, mainClassName, updateAllOnStart)
            if (configPrefix != null && config.getProperty("${configPrefix}.${PARSE_CHANGE_LOGS_IN_BACKGROUND}", Boolean, false)) {
                updates.put(dataSourceName, { DataSource dataSource ->
                    GrailsLiquibase gl = new GrailsLiquibase(applicationContext)
                    gl.dataSource = dataSource
                    configure(gl, dataSourceName, configPrefix)
                    gl
                } as Function<DataSource, GrailsLiquibase>)
            }
        }
        updates ? new BackgroundChangeLogs(applicationContext, Thread.currentThread().contextClassLoader, updates) : null
    }

    private def getDataSourceBean(ApplicationContext applicationContext, String dataSourceName) {
        applicationContext.getBean(getDataSourceName(dataSourceName), DataSource)
    }

    private void configureLiquibase() {
        def groovyChangeLogParser = ChangeLogParserFactory.instance.parsers.find { ChangeLogParser changeLogParser -> changeLogParser instanceof GroovyChangeLogParser } as GroovyChangeLogParser
        groovyChangeLogParser.applicationContext = applicationContext
        groovyChangeLogParser.config = config
    }

    private Set<String> getDataSourceNames() {
        def dataSources = config.getProperty('dataSources', Map, [:])
        if (!dataSources) {
            return ['dataSource']
        }
        Set<String> dataSourceNames = dataSources.keySet()
        if (!dataSourceNames.contains('dataSource')) {
            dataSourceNames = ['dataSource'] + dataSourceNames
        }
        dataSourceNames
    }

    private String deduceApplicationMainClassName() {
        new RuntimeException().stackTrace.find { StackTraceElement stackTraceElement -> 'main' == stackTraceElement.methodName }?.className
    }

    static String getDataSourceName(String dataSourceName) {
        isDefaultDataSource(dataSourceName) ? dataSourceName : "dataSource_$dataSourceName"
    }

    static Boolean isDefaultDataSource(String dataSourceName) {
        !dataSourceName || 'dataSource' == dataSourceName
    }
}
