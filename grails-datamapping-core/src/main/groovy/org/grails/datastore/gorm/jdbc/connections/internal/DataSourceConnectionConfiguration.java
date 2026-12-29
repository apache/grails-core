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
package org.grails.datastore.gorm.jdbc.connections.internal;

import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.util.ClassUtils;

import org.grails.datastore.gorm.jdbc.DataSourceBuilder;
import org.grails.datastore.mapping.config.Settings;
import org.grails.datastore.mapping.core.connections.ConnectionSource;

/**
 * <p><strong>Internal API. Do not use it from application or plugin code.</strong> It is public only because the
 * datastore modules that share it are separate artifacts, and Java cannot restrict a type to a set of artifacts. It is
 * not part of the supported Grails API: it carries no compatibility promise, and it can change or be removed in any
 * release, including a patch release, without a deprecation period.</p>
 *
 * <p>Shared JDBC data source configuration prefix and product-type resolution used by both connection source creation
 * and Spring bean-definition metadata prediction so that flattened Spring {@link ConfigurableEnvironment} properties
 * (such as {@code dataSources.dataSource.*}) and prepared map-backed resolvers agree regardless of initialization
 * order.</p>
 *
 * @since 8.0.3
 */
public final class DataSourceConnectionConfiguration {

    private static final String QUALIFIED_DEFAULT_PREFIX =
            Settings.SETTING_DATASOURCES + '.' + Settings.SETTING_DATASOURCE;
    private static final String QUALIFIED_DEFAULT_DOT_PREFIX = QUALIFIED_DEFAULT_PREFIX + '.';
    private static final String QUALIFIED_DEFAULT_ENV_DOT_PREFIX =
            QUALIFIED_DEFAULT_DOT_PREFIX.toLowerCase(Locale.ROOT);
    private static final String QUALIFIED_DEFAULT_ENV_UNDERSCORE_PREFIX =
            (Settings.SETTING_DATASOURCES + '_' + Settings.SETTING_DATASOURCE + '_').toLowerCase(Locale.ROOT);
    private static final String[] DATA_SOURCE_SETTING_KEYS = {
        "url",
        "driverClassName",
        "username",
        "password",
        "jndiName",
        "pooled",
        "lazy",
        "transactionAware",
        "readOnly",
        "dialect",
        "schemaHandler",
        "logSql",
        "formatSql",
        "dbCreate",
        "properties",
        "type"
    };

    private DataSourceConnectionConfiguration() {
    }

    /**
     * Returns whether configuration for the default data source is defined under the qualified
     * {@code dataSources.dataSource} prefix, either as a nested {@link Map} or as flattened properties
     * in a {@link PropertyResolver} or {@link ConfigurableEnvironment}.
     */
    public static boolean hasQualifiedDefaultConfiguration(@Nullable PropertyResolver configuration) {
        if (configuration == null) {
            return false;
        }
        if (hasFlattenedQualifiedDefaultProperties(configuration)) {
            return true;
        }
        Map<?, ?> config = configuration.getProperty(QUALIFIED_DEFAULT_PREFIX, Map.class, Collections.emptyMap());
        return config != null && !config.isEmpty();
    }

    /**
     * Resolves the configuration prefix for a data source connection, matching the prefix used by
     * {@link org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory}.
     */
    public static String resolveConfigurationPrefix(
            String name,
            @Nullable PropertyResolver configuration,
            boolean isDefaultDataSource) {
        if (isDefaultDataSource) {
            return hasQualifiedDefaultConfiguration(configuration) ?
                    QUALIFIED_DEFAULT_PREFIX :
                    Settings.SETTING_DATASOURCE;
        }
        return Settings.SETTING_DATASOURCES + '.' + name;
    }

    /**
     * Predicts the most specific publicly accessible {@link DataSource} product type that the standard
     * {@link org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory} will create for
     * {@code dataSourceName} under {@code configuration}, without instantiating any {@link DataSource} or opening
     * connections. Falls back safely to {@link DataSource} when configuration is unavailable, indeterminate
     * (such as an unproxied JNDI source), or unresolvable.
     */
    public static Class<? extends DataSource> resolveProductType(
            String dataSourceName,
            @Nullable PropertyResolver configuration,
            @Nullable ClassLoader classLoader) {
        if (configuration == null) {
            return DataSource.class;
        }
        boolean isDefaultDataSource = ConnectionSource.DEFAULT.equals(dataSourceName);
        String prefix;
        String fallbackPrefix = null;
        try {
            prefix = resolveConfigurationPrefix(dataSourceName, configuration, isDefaultDataSource);
            if (!isDefaultDataSource) {
                String defaultPrefix = resolveConfigurationPrefix(ConnectionSource.DEFAULT, configuration, true);
                if (!prefix.equals(defaultPrefix)) {
                    fallbackPrefix = defaultPrefix;
                }
            }
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }

        Boolean transactionAware = readBooleanProperty(configuration, prefix, fallbackPrefix, "transactionAware", true);
        if (transactionAware == null) {
            return DataSource.class;
        }
        if (transactionAware) {
            return TransactionAwareDataSourceProxy.class;
        }

        Boolean lazy = readBooleanProperty(configuration, prefix, fallbackPrefix, "lazy", true);
        if (lazy == null) {
            return DataSource.class;
        }
        if (lazy) {
            return LazyConnectionDataSourceProxy.class;
        }

        String jndiName;
        try {
            jndiName = readStringProperty(configuration, prefix, fallbackPrefix, "jndiName");
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }
        if (jndiName != null && !jndiName.isEmpty()) {
            return DataSource.class;
        }

        ClassLoader effectiveClassLoader = classLoader != null ?
                classLoader :
                DataSourceBuilder.class.getClassLoader();
        Class<? extends DataSource> configuredType;
        try {
            configuredType = resolveConfiguredDataSourceType(
                    configuration, prefix, fallbackPrefix, effectiveClassLoader);
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }

        Boolean pooled = readBooleanProperty(configuration, prefix, fallbackPrefix, "pooled", true);
        Boolean readOnly = readBooleanProperty(configuration, prefix, fallbackPrefix, "readOnly", false);
        if (pooled == null || readOnly == null) {
            return DataSource.class;
        }

        DataSourceBuilder builder = new DataSourceBuilder(effectiveClassLoader);
        builder.setPooled(pooled);
        builder.setReadOnly(readOnly);
        if (configuredType != null) {
            builder.type(configuredType);
        }

        Class<? extends DataSource> resolvedType;
        try {
            resolvedType = builder.findType();
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }
        return nearestPublicDataSourceType(resolvedType);
    }

    private static boolean hasFlattenedQualifiedDefaultProperties(PropertyResolver configuration) {
        if (configuration instanceof ConfigurableEnvironment environment) {
            for (PropertySource<?> propertySource : environment.getPropertySources()) {
                if (hasFlattenedQualifiedDefaultProperties(propertySource)) {
                    return true;
                }
            }
            return false;
        }
        for (String key : DATA_SOURCE_SETTING_KEYS) {
            if (configuration.containsProperty(QUALIFIED_DEFAULT_DOT_PREFIX + key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasFlattenedQualifiedDefaultProperties(PropertySource<?> propertySource) {
        if (propertySource instanceof CompositePropertySource composite) {
            for (PropertySource<?> nested : composite.getPropertySources()) {
                if (hasFlattenedQualifiedDefaultProperties(nested)) {
                    return true;
                }
            }
            return false;
        }
        if (propertySource instanceof SystemEnvironmentPropertySource systemEnvironment) {
            if (hasKnownQualifiedDefaultSetting(systemEnvironment)) {
                return true;
            }
            for (String propertyName : systemEnvironment.getPropertyNames()) {
                if (propertyName == null) {
                    continue;
                }
                String normalized = propertyName.toLowerCase(Locale.ROOT);
                if ((normalized.startsWith(QUALIFIED_DEFAULT_ENV_DOT_PREFIX) ||
                        normalized.startsWith(QUALIFIED_DEFAULT_ENV_UNDERSCORE_PREFIX)) &&
                        systemEnvironment.getProperty(propertyName) != null) {
                    return true;
                }
            }
            return false;
        }
        if (propertySource instanceof EnumerablePropertySource<?> enumerable) {
            try {
                for (String propertyName : enumerable.getPropertyNames()) {
                    if (propertyName != null &&
                            propertyName.startsWith(QUALIFIED_DEFAULT_DOT_PREFIX) &&
                            propertySource.getProperty(propertyName) != null) {
                        return true;
                    }
                }
                return false;
            } catch (UnsupportedOperationException | IllegalStateException ignored) {
                return hasKnownQualifiedDefaultSetting(propertySource);
            }
        }
        return hasKnownQualifiedDefaultSetting(propertySource);
    }

    private static boolean hasKnownQualifiedDefaultSetting(PropertySource<?> propertySource) {
        for (String key : DATA_SOURCE_SETTING_KEYS) {
            if (propertySource.getProperty(QUALIFIED_DEFAULT_DOT_PREFIX + key) != null) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static Boolean readBooleanProperty(
            PropertyResolver configuration,
            String prefix,
            @Nullable String fallbackPrefix,
            String settingName,
            boolean defaultValue) {
        try {
            Boolean value = configuration.getProperty(prefix + '.' + settingName, Boolean.class);
            if (value != null) {
                return value;
            }
            if (fallbackPrefix != null) {
                Boolean fallbackValue = configuration.getProperty(fallbackPrefix + '.' + settingName, Boolean.class);
                if (fallbackValue != null) {
                    return fallbackValue;
                }
            }
            return defaultValue;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static String readStringProperty(
            PropertyResolver configuration,
            String prefix,
            @Nullable String fallbackPrefix,
            String settingName) {
        String value = configuration.getProperty(prefix + '.' + settingName, String.class);
        if (value != null) {
            return value;
        }
        if (fallbackPrefix != null) {
            return configuration.getProperty(fallbackPrefix + '.' + settingName, String.class);
        }
        return null;
    }

    @Nullable
    private static Class<? extends DataSource> resolveConfiguredDataSourceType(
            PropertyResolver configuration,
            String prefix,
            @Nullable String fallbackPrefix,
            ClassLoader classLoader) {
        Class<? extends DataSource> primary =
                resolveConfiguredDataSourceType(configuration, prefix + ".type", classLoader);
        if (primary != null || fallbackPrefix == null) {
            return primary;
        }
        return resolveConfiguredDataSourceType(configuration, fallbackPrefix + ".type", classLoader);
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static Class<? extends DataSource> resolveConfiguredDataSourceType(
            PropertyResolver configuration,
            String propertyName,
            ClassLoader classLoader) {
        Object rawValue = configuration.getProperty(propertyName, Object.class);
        if (rawValue == null) {
            return null;
        }
        if (rawValue instanceof Class<?> clazz) {
            if (!DataSource.class.isAssignableFrom(clazz)) {
                throw new IllegalArgumentException("Configured dataSource type is not a DataSource: " + clazz.getName());
            }
            return (Class<? extends DataSource>) clazz;
        }
        if (rawValue instanceof CharSequence sequence) {
            String className = sequence.toString().trim();
            if (className.isEmpty()) {
                return null;
            }
            Class<?> loaded = loadClass(className, classLoader);
            if (!DataSource.class.isAssignableFrom(loaded)) {
                throw new IllegalArgumentException("Configured dataSource type is not a DataSource: " + loaded.getName());
            }
            return (Class<? extends DataSource>) loaded;
        }
        throw new IllegalArgumentException("Unsupported value for setting [" + propertyName + "]: " + rawValue);
    }

    private static Class<?> loadClass(String className, ClassLoader fallbackClassLoader) {
        ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
        if (contextClassLoader != null && contextClassLoader != fallbackClassLoader) {
            try {
                return ClassUtils.forName(className, contextClassLoader);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Fall back to the provided class loader below.
            }
        }
        try {
            return ClassUtils.forName(className, fallbackClassLoader);
        } catch (ClassNotFoundException | LinkageError ex) {
            throw new IllegalArgumentException("Cannot load configured dataSource type [" + className + "]", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends DataSource> nearestPublicDataSourceType(@Nullable Class<? extends DataSource> type) {
        Class<?> current = type;
        while (current != null && DataSource.class.isAssignableFrom(current)) {
            if (isPubliclyAccessible(current)) {
                return (Class<? extends DataSource>) current;
            }
            current = current.getSuperclass();
        }
        return DataSource.class;
    }

    private static boolean isPubliclyAccessible(Class<?> type) {
        Class<?> current = type;
        while (current != null) {
            if (!Modifier.isPublic(current.getModifiers())) {
                return false;
            }
            current = current.getEnclosingClass();
        }
        return true;
    }
}
