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

import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function

import javax.sql.DataSource

import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.springframework.beans.BeansException
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.context.ApplicationContext

import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.connections.HibernateConnectionSource
import org.grails.plugins.databasemigration.liquibase.BackgroundChangeLog
import org.grails.plugins.databasemigration.liquibase.GrailsLiquibase

/**
 * Starts reading the change logs of the data sources the database migration plugin updates on start, each on a
 * thread of its own, as soon as the data source exists, when the {@code parseChangeLogsInBackground} setting of the
 * data source is on, so that the update takes them read once the application context is refreshed (see
 * {@link BackgroundChangeLog}).
 *
 * <p>A data source exists once the GORM datastore that connects to it is created, or once its bean is, whichever is
 * first. The plugin registers this post-processor when the setting is on for a data source it updates on start,
 * waits for each reading before the update, and gives up those it did not take once it has updated the data
 * sources, as the post-processor does when the application context is closed, also when it fails to start.</p>
 *
 * @since 10.0
 */
@CompileStatic
class BackgroundChangeLogs implements BeanPostProcessor, DisposableBean {

    /** The name it is registered under. */
    static final String BEAN_NAME = 'databaseMigrationBackgroundChangeLogs'

    private static final Logger LOG = LoggerFactory.getLogger(BackgroundChangeLogs)

    private final ApplicationContext applicationContext

    private final ClassLoader classLoader

    /** Configures an update as the update on start of each data source whose change logs are read in the background, by the name of the data source. */
    private final Map<String, Function<DataSource, GrailsLiquibase>> updates

    private final Map<String, BackgroundChangeLog> started = new ConcurrentHashMap<>()

    /** The data sources whose update has begun, whose change logs are no longer to be read in the background. */
    private final Set<String> updating = ConcurrentHashMap.newKeySet()

    private volatile boolean closed

    /**
     * @param applicationContext the application context, which the change logs are read with
     * @param classLoader the context class loader the change logs are read with, that of the thread that starts the application
     * @param updates configures an update as the update on start of each data source whose change logs are to be read
     *                in the background, for the data source given, by the name of the data source in the configuration
     */
    BackgroundChangeLogs(ApplicationContext applicationContext, ClassLoader classLoader, Map<String, Function<DataSource, GrailsLiquibase>> updates) {
        this.applicationContext = applicationContext
        this.classLoader = classLoader
        this.updates = new LinkedHashMap<>(updates)
    }

    @Override
    Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof DataSource) {
            String dataSourceName = updates.keySet().find { String name -> DatabaseMigrationGrailsPlugin.getDataSourceName(name) == beanName }
            if (dataSourceName != null) {
                start(dataSourceName, (DataSource) bean)
            }
        }
        else if (bean instanceof HibernateDatastore) {
            for (String dataSourceName : updates.keySet()) {
                DataSource dataSource = dataSourceOf((HibernateDatastore) bean, dataSourceName)
                if (dataSource != null) {
                    start(dataSourceName, dataSource)
                }
            }
        }
        bean
    }

    /**
     * Waits until the change log of the given data source is read, when it is being read, reported as a wait for its
     * reading.
     *
     * @param dataSourceName the name of the data source in the configuration
     * @return the change log being read, or {@code null} when it is not
     */
    BackgroundChangeLog await(String dataSourceName) {
        updating.add(dataSourceName)
        BackgroundChangeLog background = started.get(dataSourceName)
        if (background == null) {
            LOG.debug('The change log of data source {} is read by its update: the data source was not created before the update', dataSourceName)
            return null
        }
        background.await()
        background
    }

    /**
     * Gives up the change logs read in the background that were not taken, and waits for their threads to end. No
     * change log is read in the background once it is closed.
     */
    void close() {
        closed = true
        for (BackgroundChangeLog background : started.values()) {
            background.close()
        }
    }

    @Override
    void destroy() {
        close()
    }

    private void start(String dataSourceName, DataSource dataSource) {
        if (closed || updating.contains(dataSourceName) || started.containsKey(dataSourceName)) {
            return
        }
        GrailsLiquibase reading = updates.get(dataSourceName).apply(dataSource)
        started.computeIfAbsent(dataSourceName) { String name -> BackgroundChangeLog.start(reading, applicationContext, classLoader) }
    }

    /** The data source the datastore connects to for the given data source, or {@code null} if it has none by its name. */
    private static DataSource dataSourceOf(HibernateDatastore datastore, String dataSourceName) {
        ConnectionSource connectionSource = DatabaseMigrationGrailsPlugin.isDefaultDataSource(dataSourceName) ?
                datastore.connectionSources.defaultConnectionSource :
                datastore.connectionSources.getConnectionSource(dataSourceName)
        connectionSource instanceof HibernateConnectionSource ? ((HibernateConnectionSource) connectionSource).dataSource : null
    }
}
