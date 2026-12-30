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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.ConfigurablePropertyResolver;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.util.ClassUtils;

import org.grails.datastore.gorm.jdbc.DataSourceBuilder;
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettings;
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettingsBuilder;
import org.grails.datastore.mapping.config.Settings;
import org.grails.datastore.mapping.core.connections.ConnectionSource;

/**
 * <p><strong>Internal API. Do not use it from application or plugin code.</strong> It is public only because the
 * datastore modules that share it are separate artifacts, and Java cannot restrict a type to a set of artifacts. It is
 * not part of the supported Grails API: it carries no compatibility promise, and it can change or be removed in any
 * release, including a patch release, without a deprecation period.</p>
 *
 * <p>Shared JDBC data source configuration and product-type resolution used by connection source creation,
 * Hibernate connection configuration, and Spring bean-definition metadata prediction. Qualified default overrides
 * ({@code dataSources.dataSource.*}) are resolved per setting on top of {@code dataSource.*} so that a partial
 * override never discards the configured destination URL, and named connection inheritance is restricted to proxy
 * and pool settings so default credentials and JNDI destinations never leak across connections.</p>
 *
 * @since 8.0.3
 */
public final class DataSourceConnectionConfiguration {

    private static final String QUALIFIED_DEFAULT_PREFIX =
            Settings.SETTING_DATASOURCES + '.' + Settings.SETTING_DATASOURCE;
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
    private static final Set<String> DATA_SOURCE_SETTING_KEY_SET = Set.of(DATA_SOURCE_SETTING_KEYS);

    private DataSourceConnectionConfiguration() {
    }

    /**
     * Returns whether any setting for the default data source is defined under the qualified
     * {@code dataSources.dataSource} prefix, either as a nested {@link Map} or as flattened properties
     * in a {@link PropertyResolver} or {@link ConfigurableEnvironment}.
     */
    public static boolean hasQualifiedDefaultConfiguration(@Nullable PropertyResolver configuration) {
        return hasPrefixConfiguration(configuration, QUALIFIED_DEFAULT_PREFIX);
    }

    /**
     * Returns whether any known {@link DataSourceSettings} entry is defined under {@code prefix},
     * either as flattened properties or as a non-empty {@link Map}.
     */
    public static boolean hasPrefixConfiguration(@Nullable PropertyResolver configuration, String prefix) {
        if (configuration == null) {
            return false;
        }
        if (hasFlattenedPrefixProperties(configuration, prefix)) {
            return true;
        }
        Map<?, ?> config = configuration.getProperty(prefix, Map.class, Collections.emptyMap());
        return config != null && !config.isEmpty();
    }

    /**
     * Resolves the configuration prefix for a data source connection.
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
     * Builds effective {@link DataSourceSettings} for the default data source by reading {@code dataSource.*}
     * first and overlaying any {@code dataSources.dataSource.*} settings per property so a partial qualified
     * override preserves the configured URL and other unspecified settings.
     */
    public static DataSourceSettings buildDefaultSettings(
            PropertyResolver configuration,
            @Nullable DataSourceSettings fallbackSettings) {
        PropertyResolver baseResolver = withDirectMapFallback(configuration, Settings.SETTING_DATASOURCE);
        DataSourceSettings settings = new DataSourceSettingsBuilder(
                baseResolver, Settings.SETTING_DATASOURCE, fallbackSettings).build();
        if (hasQualifiedDefaultConfiguration(configuration)) {
            PropertyResolver qualifiedResolver = withDirectMapFallback(configuration, QUALIFIED_DEFAULT_PREFIX);
            settings = new DataSourceSettingsBuilder(
                    qualifiedResolver, QUALIFIED_DEFAULT_PREFIX, settings).build();
        }
        return settings;
    }

    /**
     * Builds effective {@link DataSourceSettings} for a named data source. When no explicit
     * {@code fallbackSettings} is provided, only proxy and pool settings ({@code transactionAware}, {@code lazy},
     * {@code pooled}, {@code readOnly}, {@code type}) are inherited from the default data source so credentials,
     * URLs, and JNDI names never leak across connections. Nested {@code dataSources.<name>.dataSource.*} settings
     * override {@code dataSources.<name>.*} when configured.
     */
    public static DataSourceSettings buildNamedSettings(
            String name,
            PropertyResolver configuration,
            @Nullable DataSourceSettings fallbackSettings) {
        String namedPrefix = Settings.SETTING_DATASOURCES + '.' + name;
        DataSourceSettings effectiveFallback = fallbackSettings != null ?
                fallbackSettings :
                createProxyAndPoolFallback(configuration);
        return buildPrefixedSettings(namedPrefix, configuration, effectiveFallback);
    }

    /**
     * Builds effective {@link DataSourceSettings} for a named connection prefix ({@code dataSources.<name>}),
     * overlaying any nested {@code dataSources.<name>.dataSource.*} settings on top of the flat named settings
     * so mixed flat and nested definitions never discard each other.
     */
    public static DataSourceSettings buildPrefixedSettings(
            String prefix,
            PropertyResolver configuration,
            @Nullable DataSourceSettings fallbackSettings) {
        PropertyResolver namedResolver = withDirectMapFallback(configuration, prefix);
        DataSourceSettings settings = new DataSourceSettingsBuilder(
                namedResolver, prefix, fallbackSettings).build();
        String nestedPrefix = prefix + '.' + Settings.SETTING_DATASOURCE;
        if (hasPrefixConfiguration(namedResolver, nestedPrefix)) {
            PropertyResolver nestedResolver = withDirectMapFallback(namedResolver, nestedPrefix);
            settings = new DataSourceSettingsBuilder(nestedResolver, nestedPrefix, settings).build();
        }
        return settings;
    }

    /**
     * Wraps {@code configuration} so entries stored directly in a {@link Map} at {@code prefix} (for example in a
     * Spring {@code MapPropertySource}) are resolved in exact property-source precedence order alongside flattened
     * properties beneath {@code prefix.<key>}.
     */
    public static PropertyResolver withDirectMapFallback(PropertyResolver configuration, String prefix) {
        if (configuration instanceof ConfigurableEnvironment environment) {
            if (!hasMapPropertySourceEntry(environment, prefix)) {
                return configuration;
            }
            return new DirectMapFallbackPropertyResolver(configuration, prefix, null);
        }
        Map<?, ?> directMap;
        try {
            directMap = configuration.getProperty(prefix, Map.class, Collections.emptyMap());
        } catch (RuntimeException ignored) {
            return configuration;
        }
        if (directMap == null || directMap.isEmpty() || !hasUnflattenedEntries(configuration, prefix, directMap)) {
            return configuration;
        }
        return new DirectMapFallbackPropertyResolver(configuration, prefix, directMap);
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
        List<PrefixResolver> defaultChain;
        List<PrefixResolver> ownChain;
        try {
            defaultChain = buildDefaultPrefixChain(configuration);
            ownChain = isDefaultDataSource ?
                    defaultChain :
                    buildNamedOwnPrefixChain(dataSourceName, configuration);
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }

        List<PrefixResolver> proxyAndPoolChain;
        if (isDefaultDataSource) {
            proxyAndPoolChain = defaultChain;
        }
        else {
            proxyAndPoolChain = new ArrayList<>(ownChain.size() + defaultChain.size());
            proxyAndPoolChain.addAll(ownChain);
            proxyAndPoolChain.addAll(defaultChain);
        }

        Boolean transactionAware = readBooleanProperty(proxyAndPoolChain, "transactionAware", true);
        if (transactionAware == null) {
            return DataSource.class;
        }
        if (transactionAware) {
            return TransactionAwareDataSourceProxy.class;
        }

        Boolean lazy = readBooleanProperty(proxyAndPoolChain, "lazy", true);
        if (lazy == null) {
            return DataSource.class;
        }
        if (lazy) {
            return LazyConnectionDataSourceProxy.class;
        }

        String jndiName;
        try {
            jndiName = readStringProperty(ownChain, "jndiName");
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
            configuredType = resolveConfiguredDataSourceType(proxyAndPoolChain, effectiveClassLoader);
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }

        Boolean pooled = readBooleanProperty(proxyAndPoolChain, "pooled", true);
        Boolean readOnly = readBooleanProperty(proxyAndPoolChain, "readOnly", false);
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

    private static DataSourceSettings createProxyAndPoolFallback(PropertyResolver configuration) {
        DataSourceSettings defaultSettings = buildDefaultSettings(configuration, null);
        DataSourceSettings inherited = new DataSourceSettings();
        inherited.setTransactionAware(defaultSettings.isTransactionAware());
        inherited.setLazy(defaultSettings.isLazy());
        inherited.setPooled(defaultSettings.isPooled());
        inherited.setReadOnly(defaultSettings.isReadOnly());
        inherited.setType(defaultSettings.getType());
        return inherited;
    }

    private static List<PrefixResolver> buildDefaultPrefixChain(PropertyResolver configuration) {
        List<PrefixResolver> chain = new ArrayList<>(2);
        if (hasQualifiedDefaultConfiguration(configuration)) {
            chain.add(new PrefixResolver(
                    withDirectMapFallback(configuration, QUALIFIED_DEFAULT_PREFIX),
                    QUALIFIED_DEFAULT_PREFIX));
        }
        chain.add(new PrefixResolver(
                withDirectMapFallback(configuration, Settings.SETTING_DATASOURCE),
                Settings.SETTING_DATASOURCE));
        return chain;
    }

    private static List<PrefixResolver> buildNamedOwnPrefixChain(String name, PropertyResolver configuration) {
        List<PrefixResolver> chain = new ArrayList<>(2);
        String namedPrefix = Settings.SETTING_DATASOURCES + '.' + name;
        PropertyResolver namedResolver = withDirectMapFallback(configuration, namedPrefix);
        String nestedPrefix = namedPrefix + '.' + Settings.SETTING_DATASOURCE;
        if (hasPrefixConfiguration(namedResolver, nestedPrefix)) {
            chain.add(new PrefixResolver(
                    withDirectMapFallback(namedResolver, nestedPrefix),
                    nestedPrefix));
        }
        chain.add(new PrefixResolver(namedResolver, namedPrefix));
        return chain;
    }

    private static boolean hasMapPropertySourceEntry(ConfigurableEnvironment environment, String prefix) {
        for (PropertySource<?> propertySource : environment.getPropertySources()) {
            if (hasMapPropertySourceEntry(propertySource, prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMapPropertySourceEntry(PropertySource<?> propertySource, String prefix) {
        if (propertySource instanceof CompositePropertySource composite) {
            for (PropertySource<?> nested : composite.getPropertySources()) {
                if (hasMapPropertySourceEntry(nested, prefix)) {
                    return true;
                }
            }
            return false;
        }
        Object value = propertySource.getProperty(prefix);
        return value instanceof Map<?, ?> map && !map.isEmpty();
    }

    private static boolean hasUnflattenedEntries(
            PropertyResolver configuration,
            String prefix,
            Map<?, ?> directMap) {
        String prefixDot = prefix + '.';
        for (Map.Entry<?, ?> entry : directMap.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                String fullKey = prefixDot + entry.getKey();
                if (!configuration.containsProperty(fullKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasFlattenedPrefixProperties(PropertyResolver configuration, String prefix) {
        String prefixDot = prefix + '.';
        String propertiesPrefix = prefixDot + "properties.";
        if (configuration instanceof ConfigurableEnvironment environment) {
            for (PropertySource<?> propertySource : environment.getPropertySources()) {
                if (hasFlattenedPrefixProperties(propertySource, prefixDot, propertiesPrefix)) {
                    return true;
                }
            }
            return false;
        }
        for (String key : DATA_SOURCE_SETTING_KEYS) {
            if (configuration.containsProperty(prefixDot + key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasFlattenedPrefixProperties(
            PropertySource<?> propertySource,
            String prefixDot,
            String propertiesPrefix) {
        if (propertySource instanceof CompositePropertySource composite) {
            for (PropertySource<?> nested : composite.getPropertySources()) {
                if (hasFlattenedPrefixProperties(nested, prefixDot, propertiesPrefix)) {
                    return true;
                }
            }
            return false;
        }
        if (propertySource instanceof SystemEnvironmentPropertySource systemEnvironment) {
            return hasKnownPrefixSetting(systemEnvironment, prefixDot);
        }
        if (propertySource instanceof EnumerablePropertySource<?> enumerable) {
            try {
                for (String propertyName : enumerable.getPropertyNames()) {
                    if (propertyName != null &&
                            matchesFlattenedSettingName(propertyName, prefixDot, propertiesPrefix) &&
                            propertySource.getProperty(propertyName) != null) {
                        return true;
                    }
                }
                return false;
            } catch (UnsupportedOperationException | IllegalStateException ignored) {
                return hasKnownPrefixSetting(propertySource, prefixDot);
            }
        }
        return hasKnownPrefixSetting(propertySource, prefixDot);
    }

    private static boolean matchesFlattenedSettingName(
            String propertyName,
            String prefixDot,
            String propertiesPrefix) {
        if (!propertyName.startsWith(prefixDot)) {
            return false;
        }
        String suffix = propertyName.substring(prefixDot.length());
        return DATA_SOURCE_SETTING_KEY_SET.contains(suffix) || propertyName.startsWith(propertiesPrefix);
    }

    private static boolean hasKnownPrefixSetting(PropertySource<?> propertySource, String prefixDot) {
        for (String key : DATA_SOURCE_SETTING_KEYS) {
            if (propertySource.getProperty(prefixDot + key) != null) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static Boolean readBooleanProperty(
            List<PrefixResolver> chain,
            String settingName,
            boolean defaultValue) {
        try {
            for (PrefixResolver entry : chain) {
                Boolean value = entry.resolver.getProperty(entry.prefix + '.' + settingName, Boolean.class);
                if (value != null) {
                    return value;
                }
            }
            return defaultValue;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static String readStringProperty(List<PrefixResolver> chain, String settingName) {
        for (PrefixResolver entry : chain) {
            String value = entry.resolver.getProperty(entry.prefix + '.' + settingName, String.class);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    @Nullable
    private static Class<? extends DataSource> resolveConfiguredDataSourceType(
            List<PrefixResolver> chain,
            ClassLoader classLoader) {
        for (PrefixResolver entry : chain) {
            Class<? extends DataSource> resolved =
                    resolveConfiguredDataSourceType(entry.resolver, entry.prefix + ".type", classLoader);
            if (resolved != null) {
                return resolved;
            }
        }
        return null;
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

    private static final class PrefixResolver {

        private final PropertyResolver resolver;
        private final String prefix;

        private PrefixResolver(PropertyResolver resolver, String prefix) {
            this.resolver = resolver;
            this.prefix = prefix;
        }
    }

    private static final class DirectMapFallbackPropertyResolver implements PropertyResolver {

        private final PropertyResolver delegate;
        private final String prefix;
        private final String prefixDot;
        @Nullable
        private final Map<?, ?> directMap;
        private final ConversionService conversionService;

        private DirectMapFallbackPropertyResolver(
                PropertyResolver delegate,
                String prefix,
                @Nullable Map<?, ?> directMap) {
            this.delegate = delegate;
            this.prefix = prefix;
            this.prefixDot = prefix + '.';
            this.directMap = directMap;
            this.conversionService = delegate instanceof ConfigurablePropertyResolver configurable ?
                    configurable.getConversionService() :
                    DefaultConversionService.getSharedInstance();
        }

        @Override
        public boolean containsProperty(String key) {
            if (this.delegate instanceof ConfigurableEnvironment environment && key.startsWith(this.prefixDot)) {
                return lookupInEnvironment(environment, key) != null;
            }
            return this.delegate.containsProperty(key) || lookupDirectMapValue(key) != null;
        }

        @Override
        @Nullable
        public String getProperty(String key) {
            return getProperty(key, String.class);
        }

        @Override
        public String getProperty(String key, String defaultValue) {
            String value = getProperty(key, String.class);
            return value != null ? value : defaultValue;
        }

        @Override
        @Nullable
        public <T> T getProperty(String key, Class<T> targetType) {
            if (this.delegate instanceof ConfigurableEnvironment environment && key.startsWith(this.prefixDot)) {
                Object rawValue = lookupInEnvironment(environment, key);
                return convertResolvedValue(rawValue, targetType);
            }
            T delegateValue = this.delegate.getProperty(key, targetType);
            if (delegateValue != null) {
                return delegateValue;
            }
            return convertResolvedValue(lookupDirectMapValue(key), targetType);
        }

        @Override
        public <T> T getProperty(String key, Class<T> targetType, T defaultValue) {
            T value = getProperty(key, targetType);
            return value != null ? value : defaultValue;
        }

        @Override
        public String getRequiredProperty(String key) throws IllegalStateException {
            String value = getProperty(key);
            if (value == null) {
                throw new IllegalStateException("Required key '" + key + "' not found");
            }
            return value;
        }

        @Override
        public <T> T getRequiredProperty(String key, Class<T> targetType) throws IllegalStateException {
            T value = getProperty(key, targetType);
            if (value == null) {
                throw new IllegalStateException("Required key '" + key + "' not found");
            }
            return value;
        }

        @Override
        public String resolvePlaceholders(String text) {
            return this.delegate.resolvePlaceholders(text);
        }

        @Override
        public String resolveRequiredPlaceholders(String text) throws IllegalArgumentException {
            return this.delegate.resolveRequiredPlaceholders(text);
        }

        @Nullable
        private <T> T convertResolvedValue(@Nullable Object rawValue, Class<T> targetType) {
            if (rawValue == null) {
                return null;
            }
            Object resolved = rawValue;
            if (resolved instanceof String strVal) {
                resolved = this.delegate.resolvePlaceholders(strVal);
            }
            if (targetType.isInstance(resolved)) {
                return targetType.cast(resolved);
            }
            return this.conversionService.convert(resolved, targetType);
        }

        @Nullable
        private Object lookupInEnvironment(ConfigurableEnvironment environment, String key) {
            String relative = key.substring(this.prefixDot.length());
            if (relative.isEmpty()) {
                return null;
            }
            for (PropertySource<?> propertySource : environment.getPropertySources()) {
                Object value = lookupInPropertySource(propertySource, key, relative);
                if (value != null) {
                    return value;
                }
            }
            return null;
        }

        @Nullable
        private Object lookupInPropertySource(PropertySource<?> propertySource, String key, String relative) {
            if (propertySource instanceof CompositePropertySource composite) {
                for (PropertySource<?> nested : composite.getPropertySources()) {
                    Object value = lookupInPropertySource(nested, key, relative);
                    if (value != null) {
                        return value;
                    }
                }
                return null;
            }
            Object direct = propertySource.getProperty(key);
            if (direct != null) {
                return direct;
            }
            Object parent = propertySource.getProperty(this.prefix);
            if (parent instanceof Map<?, ?> map) {
                return lookupInMap(map, relative);
            }
            return null;
        }

        @Nullable
        private Object lookupDirectMapValue(String key) {
            if (this.directMap == null || !key.startsWith(this.prefixDot)) {
                return null;
            }
            String relative = key.substring(this.prefixDot.length());
            if (relative.isEmpty()) {
                return null;
            }
            return lookupInMap(this.directMap, relative);
        }

        @Nullable
        private static Object lookupInMap(Map<?, ?> map, String relative) {
            if (map.containsKey(relative)) {
                return map.get(relative);
            }
            String[] segments = relative.split("\\.");
            Object current = map;
            for (String segment : segments) {
                if (!(current instanceof Map<?, ?> currentMap)) {
                    return null;
                }
                current = currentMap.get(segment);
                if (current == null) {
                    return null;
                }
            }
            return current;
        }
    }
}
