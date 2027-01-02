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

package org.grails.orm.hibernate.connections;

import java.io.Serializable;
import java.util.Collections;
import java.util.Map;

import javax.sql.DataSource;

import org.hibernate.SessionFactory;

import org.springframework.core.env.PropertyResolver;

import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory;
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory;
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettings;
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettingsBuilder;
import org.grails.datastore.mapping.core.connections.AbstractConnectionSourceFactory;
import org.grails.datastore.mapping.core.connections.ConnectionSource;
import org.grails.datastore.mapping.core.connections.ConnectionSourceSettings;
import org.grails.orm.hibernate.cfg.Settings;

/**
 * Constructs a Hibernate {@link SessionFactory}
 *
 * @author Graeme Rocher
 * @since 6.0
 */
public abstract class AbstractHibernateConnectionSourceFactory extends AbstractConnectionSourceFactory<SessionFactory, HibernateConnectionSourceSettings> {

    private static final String ASYNC_BOOTSTRAP_SETTING = Settings.PREFIX + ".hibernate.asyncBootstrap";
    private static final String PROXY_CLASS_WARMUP_SETTING = Settings.PREFIX + ".hibernate.proxyClassWarmup";

    protected DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory = new CachedDataSourceConnectionSourceFactory();

    /**
     * Sets the factory for creating SQL {@link DataSource} connection sources
     *
     * @param dataSourceConnectionSourceFactory
     */
    public void setDataSourceConnectionSourceFactory(DataSourceConnectionSourceFactory dataSourceConnectionSourceFactory) {
        this.dataSourceConnectionSourceFactory = dataSourceConnectionSourceFactory;
    }

    public ConnectionSource<SessionFactory, HibernateConnectionSourceSettings> create(String name, HibernateConnectionSourceSettings settings) {
        DataSourceSettings dataSourceSettings = settings.getDataSource();
        ConnectionSource<DataSource, DataSourceSettings> dataSourceConnectionSource = dataSourceConnectionSourceFactory.create(name, dataSourceSettings);
        return create(name, dataSourceConnectionSource, settings);
    }

    @Override
    public Serializable getConnectionSourcesConfigurationKey() {
        return Settings.SETTING_DATASOURCES;
    }

    @Override
    public <F extends ConnectionSourceSettings> HibernateConnectionSourceSettings buildRuntimeSettings(String name, PropertyResolver configuration, F fallbackSettings) {
        return buildSettingsWithPrefix(configuration, fallbackSettings, "");
    }

    /**
     * Creates a ConnectionSource for the given DataSource
     *
     * @param name The name
     * @param dataSourceConnectionSource The data source connection source
     * @param settings The settings
     * @return The ConnectionSource
     */
    public abstract ConnectionSource<SessionFactory, HibernateConnectionSourceSettings> create(String name, ConnectionSource<DataSource, DataSourceSettings> dataSourceConnectionSource, HibernateConnectionSourceSettings settings);

    protected <F extends ConnectionSourceSettings> HibernateConnectionSourceSettings buildSettings(String name, PropertyResolver configuration, F fallbackSettings, boolean isDefaultDataSource) {
        HibernateConnectionSourceSettingsBuilder builder;
        HibernateConnectionSourceSettings settings;
        if (isDefaultDataSource) {
            String qualified = Settings.SETTING_DATASOURCES + '.' + Settings.SETTING_DATASOURCE;
            builder = new HibernateConnectionSourceSettingsBuilder(configuration, "", fallbackSettings);
            Map config = configuration.getProperty(qualified, Map.class, Collections.emptyMap());
            settings = withAsyncBootstrap(builder.build(), configuration, fallbackSettings, "");
            if (!config.isEmpty()) {

                DataSourceSettings dsfallbackSettings = null;
                if (fallbackSettings instanceof HibernateConnectionSourceSettings) {
                    dsfallbackSettings = ((HibernateConnectionSourceSettings) fallbackSettings).getDataSource();
                }
                else if (fallbackSettings instanceof DataSourceSettings) {
                    dsfallbackSettings = (DataSourceSettings) fallbackSettings;
                }
                DataSourceSettingsBuilder dataSourceSettingsBuilder = new DataSourceSettingsBuilder(configuration, qualified, dsfallbackSettings);
                DataSourceSettings dataSourceSettings = dataSourceSettingsBuilder.build();
                settings.setDataSource(dataSourceSettings);
            }
        }
        else {
            String prefix = Settings.SETTING_DATASOURCES + "." + name;
            settings = buildSettingsWithPrefix(configuration, fallbackSettings, prefix);
        }
        return settings;
    }

    /**
     * Reads {@code grails.gorm.hibernate.asyncBootstrap} and {@code grails.gorm.hibernate.proxyClassWarmup}, which a
     * named data source overrides with {@code dataSources.<name>.hibernate.asyncBootstrap} and
     * {@code dataSources.<name>.hibernate.proxyClassWarmup}. A connection source added at runtime with a
     * configuration that does not set one keeps the value of the settings it falls back to.
     *
     * @param prefix the prefix the settings of the data source are read from, empty for the default data source
     *               and for a connection source added at runtime
     */
    private HibernateConnectionSourceSettings withAsyncBootstrap(
            HibernateConnectionSourceSettings settings, PropertyResolver configuration,
            ConnectionSourceSettings fallbackSettings, String prefix) {
        HibernateConnectionSourceSettings fallback = fallbackSettings instanceof HibernateConnectionSourceSettings ?
                (HibernateConnectionSourceSettings) fallbackSettings : null;
        settings.setAsyncBootstrap(readSetting(configuration, prefix, ASYNC_BOOTSTRAP_SETTING, "asyncBootstrap",
                fallback != null && fallback.isAsyncBootstrap()));
        settings.setProxyClassWarmup(readSetting(configuration, prefix, PROXY_CLASS_WARMUP_SETTING, "proxyClassWarmup",
                fallback != null && fallback.isProxyClassWarmup()));
        return settings;
    }

    /**
     * Reads a {@code grails.gorm.hibernate} setting, which a named data source overrides under
     * {@code dataSources.<name>.hibernate}.
     */
    private static boolean readSetting(
            PropertyResolver configuration, String prefix, String globalName, String name, boolean inherited) {
        boolean global = configuration.getProperty(globalName, Boolean.class, inherited);
        return prefix.isEmpty() ? global :
                configuration.getProperty(prefix + ".hibernate." + name, Boolean.class, global);
    }

    private <F extends ConnectionSourceSettings> HibernateConnectionSourceSettings buildSettingsWithPrefix(PropertyResolver configuration, F fallbackSettings, String prefix) {
        HibernateConnectionSourceSettingsBuilder builder;
        HibernateConnectionSourceSettings settings;
        builder = new HibernateConnectionSourceSettingsBuilder(configuration, prefix, fallbackSettings);

        DataSourceSettings dsfallbackSettings = null;
        if (fallbackSettings instanceof HibernateConnectionSourceSettings) {
            dsfallbackSettings = ((HibernateConnectionSourceSettings) fallbackSettings).getDataSource();
        }
        else if (fallbackSettings instanceof DataSourceSettings) {
            dsfallbackSettings = (DataSourceSettings) fallbackSettings;
        }

        settings = builder.build();
        if (prefix.length() == 0) {
            // if the prefix is zero length then this is a datasource added at runtime using ConnectionSources.addConnectionSource
            DataSourceSettingsBuilder dataSourceSettingsBuilder = new DataSourceSettingsBuilder(configuration, prefix, dsfallbackSettings);
            DataSourceSettings dataSourceSettings = dataSourceSettingsBuilder.build();
            settings.setDataSource(dataSourceSettings);
        }
        else {
            if (configuration.getProperty(prefix + ".dataSource", Map.class, Collections.emptyMap()).isEmpty()) {
                DataSourceSettingsBuilder dataSourceSettingsBuilder = new DataSourceSettingsBuilder(configuration, prefix, dsfallbackSettings);
                DataSourceSettings dataSourceSettings = dataSourceSettingsBuilder.build();
                settings.setDataSource(dataSourceSettings);
            }
        }
        return withAsyncBootstrap(settings, configuration, fallbackSettings, prefix);
    }
}
