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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 * ({@code dataSources.dataSource.*}) are resolved per setting on top of {@code dataSource.*} so partial overrides
 * preserve the configured destination URL while explicit destination changes do not carry over incompatible JNDI
 * names or credentials. Cross-connection named inheritance is sanitized so default credentials and JNDI destinations
 * never leak across connections, and ancestor maps ({@code dataSources}, {@code dataSources.<name>},
 * {@code dataSources.<name>.dataSource}) are resolved within each property source in precedence order.</p>
 *
 * @since 8.0.3
 */
public final class DataSourceConnectionConfiguration {

    private static final String QUALIFIED_DEFAULT_PREFIX =
            Settings.SETTING_DATASOURCES + '.' + Settings.SETTING_DATASOURCE;
    private static final String DATA_SOURCES_DOT_PREFIX = Settings.SETTING_DATASOURCES + '.';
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
    private static final Set<String> DESTINATION_AND_CREDENTIAL_PROPERTY_KEYS = Set.of(
            "url",
            "jdbcurl",
            "username",
            "user",
            "password",
            "passwd",
            "accesstoken"
    );
    private static final Set<String> URL_CREDENTIAL_PARAM_KEYS = Set.of(
            "user",
            "username",
            "password",
            "passwd",
            "accesstoken"
    );
    private static final Set<String> NESTED_DRIVER_PROPERTY_KEYS = Set.of(
            "datasourceproperties",
            "dbproperties",
            "connectionproperties"
    );
    private static final Set<String> NESTED_LITERAL_PROPERTY_MAP_KEYS = Set.of(
            "datasourceproperties",
            "dbproperties",
            "connectionproperties",
            "healthcheckproperties"
    );

    private DataSourceConnectionConfiguration() {
    }

    /**
     * Returns whether any setting for the default data source is defined under the qualified
     * {@code dataSources.dataSource} prefix, either as a nested {@link Map} (including under a root
     * {@code dataSources} map) or as flattened properties in a {@link PropertyResolver} or
     * {@link ConfigurableEnvironment}.
     */
    public static boolean hasQualifiedDefaultConfiguration(@Nullable PropertyResolver configuration) {
        return hasPrefixConfiguration(configuration, QUALIFIED_DEFAULT_PREFIX);
    }

    /**
     * Returns whether any known {@link DataSourceSettings} entry (or bounded {@code properties.*} entry) is
     * defined under {@code prefix}, either as flattened properties or as a non-empty {@link Map}.
     */
    public static boolean hasPrefixConfiguration(@Nullable PropertyResolver configuration, String prefix) {
        if (configuration == null) {
            return false;
        }
        if (hasFlattenedPrefixProperties(configuration, prefix)) {
            return true;
        }
        PropertyResolver resolver = withAncestorMapSupport(configuration, prefix);
        Map<?, ?> config = resolver.getProperty(prefix, Map.class, Collections.emptyMap());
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
     * override preserves the configured URL while an explicit destination change clears incompatible base JNDI
     * names or credentials.
     */
    public static DataSourceSettings buildDefaultSettings(
            PropertyResolver configuration,
            @Nullable DataSourceSettings fallbackSettings) {
        PropertyResolver effectiveResolver = withAncestorMapSupport(
                configuration, Settings.SETTING_DATASOURCE, QUALIFIED_DEFAULT_PREFIX);
        DataSourceSettings settings = new DataSourceSettingsBuilder(
                effectiveResolver, Settings.SETTING_DATASOURCE, fallbackSettings).build();
        deduplicatePoolProperties(settings);
        applySystemEnvPoolProperties(configuration, Settings.SETTING_DATASOURCE, settings);
        if (hasQualifiedDefaultConfiguration(configuration)) {
            DataSourceSettings qualifiedFallback = prepareQualifiedDefaultFallback(
                    configuration, effectiveResolver, settings);
            Map<?, ?> baseProperties = qualifiedFallback.getProperties();
            settings = new DataSourceSettingsBuilder(
                    effectiveResolver, QUALIFIED_DEFAULT_PREFIX, qualifiedFallback).build();
            deduplicatePoolProperties(settings);
            mergePoolProperties(baseProperties, settings);
            applySystemEnvPoolProperties(configuration, QUALIFIED_DEFAULT_PREFIX, settings);
        }
        return settings;
    }

    /**
     * Builds effective {@link DataSourceSettings} for a named JDBC data source. Cross-connection inheritance
     * (whether from the default configuration or an explicit {@code fallbackSettings}) preserves documented
     * URL, driver, proxy, and ordinary pool/driver property fallbacks while keeping credentials ({@code username},
     * {@code password}, and credential/destination entries in {@code properties}) and {@code jndiName} isolated.
     */
    public static DataSourceSettings buildNamedSettings(
            String name,
            PropertyResolver configuration,
            @Nullable DataSourceSettings fallbackSettings) {
        String namedPrefix = Settings.SETTING_DATASOURCES + '.' + name;
        DataSourceSettings effectiveFallback = restrictNamedFallback(fallbackSettings, configuration);
        return buildPrefixedSettings(namedPrefix, configuration, effectiveFallback);
    }

    /**
     * Builds effective {@link DataSourceSettings} for a named Hibernate connection prefix
     * ({@code dataSources.<name>}). Inherits Hibernate schema/SQL settings along with documented URL, driver,
     * proxy, and ordinary pool/driver property fallbacks (defaulting to the default data source when
     * {@code fallbackSettings} is {@code null}), while keeping default credentials and {@code jndiName} isolated.
     */
    public static DataSourceSettings buildHibernateNamedSettings(
            String prefix,
            PropertyResolver configuration,
            @Nullable DataSourceSettings fallbackSettings) {
        DataSourceSettings effectiveFallback = restrictHibernateNamedFallback(fallbackSettings, configuration);
        return buildPrefixedSettings(prefix, configuration, effectiveFallback);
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
        String nestedPrefix = prefix + '.' + Settings.SETTING_DATASOURCE;
        PropertyResolver effectiveResolver = withAncestorMapSupport(configuration, prefix, nestedPrefix);
        Map<?, ?> fallbackProperties = fallbackSettings != null ? fallbackSettings.getProperties() : null;
        DataSourceSettings settings = new DataSourceSettingsBuilder(
                effectiveResolver, prefix, fallbackSettings).build();
        deduplicatePoolProperties(settings);
        mergePoolProperties(fallbackProperties, settings);
        applySystemEnvPoolProperties(configuration, prefix, settings);
        if (hasPrefixConfiguration(configuration, nestedPrefix)) {
            Map<?, ?> namedProperties = settings.getProperties();
            settings = new DataSourceSettingsBuilder(effectiveResolver, nestedPrefix, settings).build();
            deduplicatePoolProperties(settings);
            mergePoolProperties(namedProperties, settings);
            applySystemEnvPoolProperties(configuration, nestedPrefix, settings);
        }
        return settings;
    }

    /**
     * Wraps {@code configuration} so entries stored in ancestor {@link Map} values ({@code dataSources},
     * {@code dataSources.<name>}, {@code dataSources.<name>.dataSource}, {@code dataSource}) are resolved
     * within each property source in exact precedence order alongside flattened keys.
     */
    public static PropertyResolver withAncestorMapSupport(PropertyResolver configuration) {
        return withAncestorMapSupport(configuration, new String[0]);
    }

    private static PropertyResolver withAncestorMapSupport(PropertyResolver configuration, String... prefixes) {
        if (configuration instanceof AncestorMapPropertyResolver) {
            return configuration;
        }
        if (configuration instanceof ConfigurableEnvironment environment) {
            if (!hasAnyDataSourceMapEntry(environment)) {
                return configuration;
            }
            return new AncestorMapPropertyResolver(environment);
        }
        if (hasNonEnvironmentDataSourceMapEntry(configuration, prefixes)) {
            return new AncestorMapPropertyResolver(configuration);
        }
        return configuration;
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
        PropertyResolver effectiveResolver;
        List<String> defaultPrefixes;
        List<String> ownPrefixes;
        try {
            if (isDefaultDataSource) {
                effectiveResolver = withAncestorMapSupport(
                        configuration, Settings.SETTING_DATASOURCE, QUALIFIED_DEFAULT_PREFIX);
            }
            else {
                String namedPrefix = Settings.SETTING_DATASOURCES + '.' + dataSourceName;
                effectiveResolver = withAncestorMapSupport(
                        configuration,
                        namedPrefix,
                        namedPrefix + '.' + Settings.SETTING_DATASOURCE,
                        QUALIFIED_DEFAULT_PREFIX,
                        Settings.SETTING_DATASOURCE);
            }
            defaultPrefixes = buildDefaultPrefixes(configuration);
            ownPrefixes = isDefaultDataSource ?
                    defaultPrefixes :
                    buildNamedOwnPrefixes(dataSourceName, configuration);
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }

        List<String> proxyAndPoolPrefixes;
        if (isDefaultDataSource) {
            proxyAndPoolPrefixes = defaultPrefixes;
        }
        else {
            proxyAndPoolPrefixes = new ArrayList<>(ownPrefixes.size() + defaultPrefixes.size());
            proxyAndPoolPrefixes.addAll(ownPrefixes);
            proxyAndPoolPrefixes.addAll(defaultPrefixes);
        }

        Boolean transactionAware = readBooleanProperty(effectiveResolver, proxyAndPoolPrefixes, "transactionAware", true);
        if (transactionAware == null) {
            return DataSource.class;
        }
        if (transactionAware) {
            return TransactionAwareDataSourceProxy.class;
        }

        Boolean lazy = readBooleanProperty(effectiveResolver, proxyAndPoolPrefixes, "lazy", true);
        if (lazy == null) {
            return DataSource.class;
        }
        if (lazy) {
            return LazyConnectionDataSourceProxy.class;
        }

        String jndiName;
        try {
            jndiName = resolveEffectiveJndiName(configuration, effectiveResolver, isDefaultDataSource, ownPrefixes);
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
                    effectiveResolver, proxyAndPoolPrefixes, effectiveClassLoader);
        } catch (RuntimeException ignored) {
            return DataSource.class;
        }

        Boolean pooled = readBooleanProperty(effectiveResolver, proxyAndPoolPrefixes, "pooled", true);
        Boolean readOnly = readBooleanProperty(effectiveResolver, proxyAndPoolPrefixes, "readOnly", false);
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

    private static DataSourceSettings prepareQualifiedDefaultFallback(
            PropertyResolver configuration,
            PropertyResolver effectiveResolver,
            DataSourceSettings baseSettings) {
        String qualifiedJndi = effectiveResolver.getProperty(QUALIFIED_DEFAULT_PREFIX + ".jndiName", String.class);
        if (qualifiedJndi != null && !qualifiedJndi.isEmpty()) {
            return baseSettings;
        }
        Set<String> qualifiedUrls = new LinkedHashSet<>();
        boolean hasQualifiedJdbcDestination = collectQualifiedJdbcDestinationUrls(
                configuration, effectiveResolver, qualifiedUrls);
        if (!hasQualifiedJdbcDestination) {
            return baseSettings;
        }
        DataSourceSettings adjusted = cloneDataSourceSettings(baseSettings);
        boolean hadBaseJndi = baseSettings.getJndiName() != null && !baseSettings.getJndiName().isEmpty();
        adjusted.setJndiName(null);
        Set<String> baseUrls = new LinkedHashSet<>();
        if (baseSettings.getUrl() != null && !baseSettings.getUrl().isEmpty()) {
            baseUrls.add(baseSettings.getUrl());
        }
        collectUrlsFromProperties(baseSettings.getProperties(), baseUrls);
        boolean urlChanged = hasDestinationUrlChange(baseUrls, qualifiedUrls);
        if (urlChanged || hadBaseJndi) {
            adjusted.setUsername(null);
            adjusted.setPassword(null);
            adjusted.setProperties(sanitizeDestinationAndCredentialProperties(adjusted.getProperties()));
        }
        return adjusted;
    }

    private static boolean collectQualifiedJdbcDestinationUrls(
            PropertyResolver configuration,
            PropertyResolver effectiveResolver,
            Set<String> qualifiedUrls) {
        String qualifiedUrl = effectiveResolver.getProperty(QUALIFIED_DEFAULT_PREFIX + ".url", String.class);
        String qualifiedDriver = effectiveResolver.getProperty(QUALIFIED_DEFAULT_PREFIX + ".driverClassName", String.class);
        if (qualifiedUrl != null && !qualifiedUrl.isEmpty()) {
            qualifiedUrls.add(qualifiedUrl);
        }
        collectUrlsFromProperties(
                readPropertiesMapSafely(effectiveResolver, QUALIFIED_DEFAULT_PREFIX + ".properties"),
                qualifiedUrls);
        if (configuration instanceof ConfigurableEnvironment environment) {
            collectEnvironmentPoolDestinationUrls(environment, QUALIFIED_DEFAULT_PREFIX, qualifiedUrls);
        }
        return !qualifiedUrls.isEmpty() || (qualifiedDriver != null && !qualifiedDriver.isEmpty());
    }

    private static void collectEnvironmentPoolDestinationUrls(
            ConfigurableEnvironment environment,
            String prefix,
            Set<String> target) {
        String dotPropertiesPrefix = prefix + ".properties.";
        String envDotPrefix = dotPropertiesPrefix.toLowerCase(Locale.ROOT);
        String envUnderscorePrefix = envDotPrefix.replace('.', '_');
        List<PropertySource<?>> orderedSources = new ArrayList<>();
        for (PropertySource<?> propertySource : environment.getPropertySources()) {
            flattenPropertySources(propertySource, orderedSources);
        }
        Set<String> seenNormalizedKeys = new LinkedHashSet<>();
        for (int sourceIndex = 0; sourceIndex < orderedSources.size(); sourceIndex++) {
            PropertySource<?> source = orderedSources.get(sourceIndex);
            if (source instanceof SystemEnvironmentPropertySource systemEnvironment) {
                for (String propertyName : systemEnvironment.getPropertyNames()) {
                    if (propertyName == null) {
                        continue;
                    }
                    String lower = propertyName.toLowerCase(Locale.ROOT);
                    String suffix = extractPoolPropertySuffix(lower, envDotPrefix, envUnderscorePrefix);
                    if (suffix == null || suffix.isEmpty()) {
                        continue;
                    }
                    String normalized = normalizePoolKey(suffix);
                    if (normalized.isEmpty() || seenNormalizedKeys.contains(normalized)) {
                        continue;
                    }
                    Object value = systemEnvironment.getProperty(propertyName);
                    if (value == null || isOverriddenByEarlierSource(
                            orderedSources, sourceIndex, dotPropertiesPrefix, suffix)) {
                        continue;
                    }
                    if (value instanceof String strVal) {
                        try {
                            value = environment.resolveRequiredPlaceholders(strVal);
                        } catch (IllegalArgumentException ignored) {
                            // Retain raw value if placeholders cannot be resolved.
                        }
                    }
                    seenNormalizedKeys.add(normalized);
                    collectUrlFromPoolPropertyEntry(suffix, value, target);
                }
                continue;
            }
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                String[] names;
                try {
                    names = enumerable.getPropertyNames();
                } catch (UnsupportedOperationException | IllegalStateException ignored) {
                    names = null;
                }
                if (names != null) {
                    for (String name : names) {
                        if (name == null || !name.startsWith(dotPropertiesPrefix) ||
                                name.length() <= dotPropertiesPrefix.length()) {
                            continue;
                        }
                        String relative = name.substring(dotPropertiesPrefix.length());
                        String normalized = normalizePoolKey(relative);
                        if (normalized.isEmpty() || seenNormalizedKeys.contains(normalized)) {
                            continue;
                        }
                        Object value = source.getProperty(name);
                        if (value == null) {
                            continue;
                        }
                        if (value instanceof String strVal) {
                            try {
                                value = environment.resolveRequiredPlaceholders(strVal);
                            } catch (IllegalArgumentException ignored) {
                                // Retain raw value if placeholders cannot be resolved.
                            }
                        }
                        seenNormalizedKeys.add(normalized);
                        collectUrlFromPoolPropertyEntry(relative, value, target);
                    }
                }
            }
        }
    }

    private static void collectUrlFromPoolPropertyEntry(String keyStr, Object value, Set<String> target) {
        String normalized = normalizePoolKey(keyStr);
        if ("url".equals(normalized) || "jdbcurl".equals(normalized)) {
            addNonEmptyUrl(value, target);
            return;
        }
        int dot = keyStr.indexOf('.');
        if (dot > 0) {
            String parentNorm = normalizePoolKey(keyStr.substring(0, dot));
            String childNorm = normalizePoolKey(keyStr.substring(dot + 1));
            if (NESTED_DRIVER_PROPERTY_KEYS.contains(parentNorm) &&
                    ("url".equals(childNorm) || "jdbcurl".equals(childNorm))) {
                addNonEmptyUrl(value, target);
            }
            return;
        }
        if (NESTED_DRIVER_PROPERTY_KEYS.contains(normalized)) {
            if (value instanceof Map<?, ?> nestedMap) {
                collectUrlsFromNestedMap(nestedMap, target);
            }
            else if (value instanceof String strVal && "connectionproperties".equals(normalized)) {
                collectUrlsFromConnectionPropertiesString(strVal, target);
            }
        }
    }

    @Nullable
    private static Map<?, ?> readPropertiesMapSafely(PropertyResolver resolver, String key) {
        try {
            return resolver.getProperty(key, Map.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean hasDestinationUrlChange(Set<String> baseUrls, Set<String> qualifiedUrls) {
        if (qualifiedUrls.isEmpty()) {
            return false;
        }
        for (String qualified : qualifiedUrls) {
            if (baseUrls.isEmpty()) {
                return true;
            }
            for (String base : baseUrls) {
                if (!qualified.equals(base)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectUrlsFromProperties(@Nullable Map<?, ?> properties, Set<String> target) {
        if (properties == null || properties.isEmpty()) {
            return;
        }
        for (Map.Entry<?, ?> entry : properties.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String keyStr = entry.getKey().toString();
            String normalized = normalizePoolKey(keyStr);
            Object value = entry.getValue();
            if ("url".equals(normalized) || "jdbcurl".equals(normalized)) {
                addNonEmptyUrl(value, target);
                continue;
            }
            int dot = keyStr.indexOf('.');
            if (dot > 0) {
                String parentNorm = normalizePoolKey(keyStr.substring(0, dot));
                String childNorm = normalizePoolKey(keyStr.substring(dot + 1));
                if (NESTED_DRIVER_PROPERTY_KEYS.contains(parentNorm) &&
                        ("url".equals(childNorm) || "jdbcurl".equals(childNorm))) {
                    addNonEmptyUrl(value, target);
                }
                continue;
            }
            if (NESTED_DRIVER_PROPERTY_KEYS.contains(normalized)) {
                if (value instanceof Map<?, ?> nestedMap) {
                    collectUrlsFromNestedMap(nestedMap, target);
                }
                else if (value instanceof String strVal && "connectionproperties".equals(normalized)) {
                    collectUrlsFromConnectionPropertiesString(strVal, target);
                }
            }
        }
    }

    private static void collectUrlsFromNestedMap(Map<?, ?> nestedMap, Set<String> target) {
        for (Map.Entry<?, ?> entry : nestedMap.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String normalized = normalizePoolKey(entry.getKey().toString());
            if ("url".equals(normalized) || "jdbcurl".equals(normalized)) {
                addNonEmptyUrl(entry.getValue(), target);
            }
        }
    }

    private static void collectUrlsFromConnectionPropertiesString(String raw, Set<String> target) {
        for (String segment : raw.split(";")) {
            String trimmed = segment.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String propKey = normalizePoolKey(trimmed.substring(0, eq).trim());
            if ("url".equals(propKey) || "jdbcurl".equals(propKey)) {
                String val = trimmed.substring(eq + 1).trim();
                if (!val.isEmpty()) {
                    target.add(val);
                }
            }
        }
    }

    private static void addNonEmptyUrl(Object value, Set<String> target) {
        String str = value.toString();
        if (!str.isEmpty()) {
            target.add(str);
        }
    }

    @Nullable
    private static Map<Object, Object> sanitizeDestinationAndCredentialProperties(@Nullable Map<?, ?> properties) {
        if (properties == null || properties.isEmpty()) {
            return properties == null ? null : new LinkedHashMap<>();
        }
        Map<Object, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : properties.entrySet()) {
            Object key = entry.getKey();
            if (key == null) {
                continue;
            }
            String keyStr = key.toString();
            String normalizedKey = normalizePoolKey(keyStr);
            if (DESTINATION_AND_CREDENTIAL_PROPERTY_KEYS.contains(normalizedKey)) {
                continue;
            }
            int dot = keyStr.indexOf('.');
            if (dot > 0) {
                String parentNorm = normalizePoolKey(keyStr.substring(0, dot));
                String childNorm = normalizePoolKey(keyStr.substring(dot + 1));
                if (NESTED_DRIVER_PROPERTY_KEYS.contains(parentNorm) &&
                        DESTINATION_AND_CREDENTIAL_PROPERTY_KEYS.contains(childNorm)) {
                    continue;
                }
            }
            Object value = entry.getValue();
            if (NESTED_DRIVER_PROPERTY_KEYS.contains(normalizedKey)) {
                if (value instanceof Map<?, ?> nestedMap) {
                    Map<Object, Object> sanitizedNested = sanitizeNestedDriverMap(nestedMap);
                    if (!sanitizedNested.isEmpty()) {
                        sanitized.put(key, sanitizedNested);
                    }
                    continue;
                }
                if (value instanceof String strVal && "connectionproperties".equals(normalizedKey)) {
                    String sanitizedConnProps = sanitizeConnectionPropertiesString(strVal);
                    if (!sanitizedConnProps.isEmpty()) {
                        sanitized.put(key, sanitizedConnProps);
                    }
                    continue;
                }
            }
            if (value instanceof Map<?, ?> subMap) {
                sanitized.put(key, new LinkedHashMap<>(subMap));
            }
            else if (value instanceof List<?> subList) {
                sanitized.put(key, new ArrayList<>(subList));
            }
            else {
                sanitized.put(key, value);
            }
        }
        return sanitized;
    }

    private static Map<Object, Object> sanitizeNestedDriverMap(Map<?, ?> nestedMap) {
        Map<Object, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : nestedMap.entrySet()) {
            Object key = entry.getKey();
            if (key == null) {
                continue;
            }
            if (DESTINATION_AND_CREDENTIAL_PROPERTY_KEYS.contains(normalizePoolKey(key.toString()))) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> subMap) {
                Map<Object, Object> sanitizedSub = sanitizeNestedDriverMap(subMap);
                if (!sanitizedSub.isEmpty()) {
                    sanitized.put(key, sanitizedSub);
                }
            }
            else {
                sanitized.put(key, value);
            }
        }
        return sanitized;
    }

    private static String sanitizeConnectionPropertiesString(String raw) {
        StringBuilder result = new StringBuilder();
        for (String segment : raw.split(";")) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            String propKey = eq >= 0 ? trimmed.substring(0, eq).trim() : trimmed;
            if (DESTINATION_AND_CREDENTIAL_PROPERTY_KEYS.contains(normalizePoolKey(propKey))) {
                continue;
            }
            if (!result.isEmpty()) {
                result.append(';');
            }
            result.append(trimmed);
        }
        return result.toString();
    }

    private static DataSourceSettings cloneDataSourceSettings(DataSourceSettings source) {
        try {
            return (DataSourceSettings) source.clone();
        } catch (CloneNotSupportedException ex) {
            throw new IllegalStateException("Failed to clone DataSourceSettings", ex);
        }
    }

    private static DataSourceSettings restrictNamedFallback(
            @Nullable DataSourceSettings fallback,
            PropertyResolver configuration) {
        DataSourceSettings source = fallback != null ? fallback : buildDefaultSettings(configuration, null);
        DataSourceSettings restricted = new DataSourceSettings();
        copyInheritedNamedSettings(source, restricted);
        return restricted;
    }

    private static DataSourceSettings restrictHibernateNamedFallback(
            @Nullable DataSourceSettings fallback,
            PropertyResolver configuration) {
        if (fallback == null) {
            return restrictNamedFallback(null, configuration);
        }
        DataSourceSettings restricted = new DataSourceSettings();
        copyInheritedNamedSettings(fallback, restricted);
        restricted.setDialect(fallback.getDialect());
        restricted.setSchemaHandler(fallback.getSchemaHandler());
        restricted.setLogSql(fallback.isLogSql());
        restricted.setFormatSql(fallback.isFormatSql());
        restricted.setDbCreate(fallback.getDbCreate());
        return restricted;
    }

    private static void copyInheritedNamedSettings(DataSourceSettings source, DataSourceSettings target) {
        target.setUrl(sanitizeJdbcUrlCredentials(source.getUrl()));
        target.setDriverClassName(source.getDriverClassName());
        target.setTransactionAware(source.isTransactionAware());
        target.setLazy(source.isLazy());
        target.setPooled(source.isPooled());
        target.setReadOnly(source.isReadOnly());
        target.setType(source.getType());
        Map<Object, Object> sanitizedProperties = sanitizeDestinationAndCredentialProperties(source.getProperties());
        target.setProperties(sanitizedProperties != null ? sanitizedProperties : new LinkedHashMap<>());
    }

    @Nullable
    private static String sanitizeJdbcUrlCredentials(@Nullable String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String sanitized = stripOracleUrlCredentials(url);
        int schemeSep = sanitized.indexOf("://");
        if (schemeSep >= 0) {
            int authStart = schemeSep + 3;
            int authEnd = sanitized.length();
            for (int i = authStart; i < sanitized.length(); i++) {
                char c = sanitized.charAt(i);
                if (c == '/' || c == '?' || c == ';') {
                    authEnd = i;
                    break;
                }
            }
            int at = sanitized.lastIndexOf('@', authEnd - 1);
            if (at >= authStart) {
                sanitized = sanitized.substring(0, authStart) + sanitized.substring(at + 1);
            }
        }
        int queryIdx = sanitized.indexOf('?');
        if (queryIdx >= 0) {
            String base = sanitized.substring(0, queryIdx);
            String query = sanitized.substring(queryIdx + 1);
            String cleanedQuery = stripUrlCredentialSegments(query, '&');
            sanitized = cleanedQuery.isEmpty() ? base : base + '?' + cleanedQuery;
        }
        int semiIdx = sanitized.indexOf(';');
        if (semiIdx >= 0) {
            String base = sanitized.substring(0, semiIdx);
            String params = sanitized.substring(semiIdx + 1);
            String cleanedParams = stripUrlCredentialSegments(params, ';');
            sanitized = cleanedParams.isEmpty() ? base : base + ';' + cleanedParams;
        }
        return sanitized;
    }

    private static String stripOracleUrlCredentials(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("jdbc:oracle:")) {
            return url;
        }
        int driverEnd = url.indexOf(':', "jdbc:oracle:".length());
        if (driverEnd < 0) {
            return url;
        }
        int at = url.indexOf('@', driverEnd + 1);
        if (at > driverEnd + 1) {
            return url.substring(0, driverEnd + 1) + url.substring(at);
        }
        return url;
    }

    private static String stripUrlCredentialSegments(String raw, char delimiter) {
        StringBuilder result = new StringBuilder();
        String splitPattern = delimiter == ';' ? ";" : "&";
        for (String segment : raw.split(splitPattern, -1)) {
            int eq = segment.indexOf('=');
            if (eq > 0) {
                String paramKey = normalizePoolKey(segment.substring(0, eq).trim());
                if (URL_CREDENTIAL_PARAM_KEYS.contains(paramKey)) {
                    continue;
                }
            }
            if (segment.isEmpty()) {
                continue;
            }
            if (!result.isEmpty()) {
                result.append(delimiter);
            }
            result.append(segment);
        }
        return result.toString();
    }

    private static List<String> buildDefaultPrefixes(PropertyResolver configuration) {
        List<String> prefixes = new ArrayList<>(2);
        if (hasQualifiedDefaultConfiguration(configuration)) {
            prefixes.add(QUALIFIED_DEFAULT_PREFIX);
        }
        prefixes.add(Settings.SETTING_DATASOURCE);
        return prefixes;
    }

    private static List<String> buildNamedOwnPrefixes(String name, PropertyResolver configuration) {
        List<String> prefixes = new ArrayList<>(2);
        String namedPrefix = Settings.SETTING_DATASOURCES + '.' + name;
        String nestedPrefix = namedPrefix + '.' + Settings.SETTING_DATASOURCE;
        if (hasPrefixConfiguration(configuration, nestedPrefix)) {
            prefixes.add(nestedPrefix);
        }
        prefixes.add(namedPrefix);
        return prefixes;
    }

    @Nullable
    private static String resolveEffectiveJndiName(
            PropertyResolver configuration,
            PropertyResolver effectiveResolver,
            boolean isDefaultDataSource,
            List<String> ownPrefixes) {
        for (String prefix : ownPrefixes) {
            String jndiName = effectiveResolver.getProperty(prefix + ".jndiName", String.class);
            if (jndiName != null) {
                return jndiName;
            }
            if (isDefaultDataSource && QUALIFIED_DEFAULT_PREFIX.equals(prefix) &&
                    collectQualifiedJdbcDestinationUrls(configuration, effectiveResolver, new LinkedHashSet<>())) {
                return null;
            }
        }
        return null;
    }

    private static boolean hasAnyDataSourceMapEntry(ConfigurableEnvironment environment) {
        for (PropertySource<?> propertySource : environment.getPropertySources()) {
            if (hasAnyDataSourceMapEntry(propertySource)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnyDataSourceMapEntry(PropertySource<?> propertySource) {
        if (propertySource instanceof CompositePropertySource composite) {
            for (PropertySource<?> nested : composite.getPropertySources()) {
                if (hasAnyDataSourceMapEntry(nested)) {
                    return true;
                }
            }
            return false;
        }
        if (isNonEmptyMap(propertySource.getProperty(Settings.SETTING_DATASOURCES)) ||
                isNonEmptyMap(propertySource.getProperty(Settings.SETTING_DATASOURCE)) ||
                isNonEmptyMap(propertySource.getProperty(QUALIFIED_DEFAULT_PREFIX))) {
            return true;
        }
        if (propertySource instanceof EnumerablePropertySource<?> enumerable &&
                !(propertySource instanceof SystemEnvironmentPropertySource)) {
            try {
                for (String name : enumerable.getPropertyNames()) {
                    if (name != null &&
                            name.startsWith(DATA_SOURCES_DOT_PREFIX) &&
                            isNonEmptyMap(propertySource.getProperty(name))) {
                        return true;
                    }
                }
            } catch (UnsupportedOperationException | IllegalStateException ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean hasNonEnvironmentDataSourceMapEntry(
            PropertyResolver configuration,
            String... prefixes) {
        if (hasMapProperty(configuration, Settings.SETTING_DATASOURCES) ||
                hasMapProperty(configuration, Settings.SETTING_DATASOURCE) ||
                hasMapProperty(configuration, QUALIFIED_DEFAULT_PREFIX)) {
            return true;
        }
        for (String prefix : prefixes) {
            if (prefix == null || prefix.isEmpty()) {
                continue;
            }
            String current = prefix;
            while (current != null && !current.isEmpty()) {
                if (hasMapProperty(configuration, current)) {
                    return true;
                }
                int dot = current.lastIndexOf('.');
                current = dot > 0 ? current.substring(0, dot) : null;
            }
        }
        return false;
    }

    private static boolean hasMapProperty(PropertyResolver configuration, String key) {
        try {
            return isNonEmptyMap(configuration.getProperty(key, Map.class, Collections.emptyMap()));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isNonEmptyMap(@Nullable Object value) {
        return value instanceof Map<?, ?> map && !map.isEmpty();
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
            return hasKnownPrefixSetting(systemEnvironment, prefixDot) ||
                    hasSystemEnvPoolProperties(systemEnvironment, propertiesPrefix);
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

    private static boolean hasSystemEnvPoolProperties(
            SystemEnvironmentPropertySource systemEnvironment,
            String propertiesPrefix) {
        String envDotPrefix = propertiesPrefix.toLowerCase(Locale.ROOT);
        String envUnderscorePrefix = envDotPrefix.replace('.', '_');
        for (String propertyName : systemEnvironment.getPropertyNames()) {
            if (propertyName == null) {
                continue;
            }
            String lower = propertyName.toLowerCase(Locale.ROOT);
            String suffix = extractPoolPropertySuffix(lower, envDotPrefix, envUnderscorePrefix);
            if (suffix != null && !suffix.isEmpty() && systemEnvironment.getProperty(propertyName) != null) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static void applySystemEnvPoolProperties(
            PropertyResolver configuration,
            String prefix,
            DataSourceSettings settings) {
        if (!(configuration instanceof ConfigurableEnvironment environment)) {
            return;
        }
        String dotPropertiesPrefix = prefix + ".properties.";
        String envDotPrefix = dotPropertiesPrefix.toLowerCase(Locale.ROOT);
        String envUnderscorePrefix = envDotPrefix.replace('.', '_');
        List<PropertySource<?>> orderedSources = new ArrayList<>();
        for (PropertySource<?> propertySource : environment.getPropertySources()) {
            flattenPropertySources(propertySource, orderedSources);
        }
        Map<String, Object> envOverrides = new LinkedHashMap<>();
        Set<String> seenNormalizedKeys = new LinkedHashSet<>();
        for (int sourceIndex = 0; sourceIndex < orderedSources.size(); sourceIndex++) {
            PropertySource<?> source = orderedSources.get(sourceIndex);
            if (!(source instanceof SystemEnvironmentPropertySource systemEnvironment)) {
                continue;
            }
            for (String propertyName : systemEnvironment.getPropertyNames()) {
                if (propertyName == null) {
                    continue;
                }
                String lower = propertyName.toLowerCase(Locale.ROOT);
                String suffix = extractPoolPropertySuffix(lower, envDotPrefix, envUnderscorePrefix);
                if (suffix == null || suffix.isEmpty()) {
                    continue;
                }
                String normalizedKey = normalizePoolKey(suffix);
                if (normalizedKey.isEmpty() || seenNormalizedKeys.contains(normalizedKey)) {
                    continue;
                }
                Object value = systemEnvironment.getProperty(propertyName);
                if (value == null || isOverriddenByEarlierSource(
                        orderedSources, sourceIndex, dotPropertiesPrefix, suffix)) {
                    continue;
                }
                if (value instanceof String strVal) {
                    try {
                        value = environment.resolveRequiredPlaceholders(strVal);
                    } catch (IllegalArgumentException ignored) {
                        // Retain raw value if placeholders cannot be resolved.
                    }
                }
                seenNormalizedKeys.add(normalizedKey);
                envOverrides.put(suffix, value);
            }
        }
        if (envOverrides.isEmpty()) {
            return;
        }
        Map<Object, Object> properties = settings.getProperties();
        if (properties == null) {
            properties = new LinkedHashMap<>();
            settings.setProperties(properties);
        }
        else {
            properties = new LinkedHashMap<>(properties);
            settings.setProperties(properties);
        }
        for (Map.Entry<String, Object> entry : envOverrides.entrySet()) {
            String normalizedKey = normalizePoolKey(entry.getKey());
            Object existingKey = findMatchingPoolKey(properties, normalizedKey);
            if (existingKey != null) {
                properties.put(existingKey, entry.getValue());
            }
            else {
                properties.put(entry.getKey(), entry.getValue());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void deduplicatePoolProperties(DataSourceSettings settings) {
        Map<Object, Object> properties = settings.getProperties();
        if (properties == null || properties.size() < 2) {
            return;
        }
        Map<Object, Object> deduplicated = new LinkedHashMap<>();
        Map<String, Object> seenKeyByNormalized = new LinkedHashMap<>();
        boolean modified = false;
        for (Map.Entry<Object, Object> entry : properties.entrySet()) {
            Object key = entry.getKey();
            Object value = entry.getValue();
            if (key == null) {
                continue;
            }
            String normalizedKey = normalizePoolKey(key.toString());
            if (normalizedKey.isEmpty()) {
                deduplicated.put(key, value);
                continue;
            }
            Object existingKey = seenKeyByNormalized.get(normalizedKey);
            if (existingKey == null) {
                seenKeyByNormalized.put(normalizedKey, key);
                deduplicated.put(key, value);
            }
            else {
                modified = true;
                if (NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(normalizedKey) &&
                        deduplicated.get(existingKey) instanceof Map<?, ?> existingNested &&
                        value instanceof Map<?, ?> lowerNested) {
                    Map<Object, Object> mergedNested = new LinkedHashMap<>();
                    flattenLiteralNestedMap(existingNested, "", mergedNested, true);
                    flattenLiteralNestedMap(lowerNested, "", mergedNested, false);
                    deduplicated.put(existingKey, mergedNested);
                }
            }
        }
        if (modified) {
            settings.setProperties(deduplicated);
        }
    }

    @SuppressWarnings("unchecked")
    private static void mergePoolProperties(@Nullable Map<?, ?> baseProperties, DataSourceSettings settings) {
        if (baseProperties == null || baseProperties.isEmpty()) {
            return;
        }
        Map<Object, Object> overlayProperties = settings.getProperties();
        if (overlayProperties == baseProperties || overlayProperties == null || overlayProperties.isEmpty()) {
            return;
        }
        Map<Object, Object> merged = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : baseProperties.entrySet()) {
            Object key = entry.getKey();
            Object value = entry.getValue();
            if (key != null && value instanceof Map<?, ?> nestedMap &&
                    NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(normalizePoolKey(key.toString()))) {
                Map<Object, Object> copiedNested = new LinkedHashMap<>();
                flattenLiteralNestedMap(nestedMap, "", copiedNested, true);
                merged.put(key, copiedNested);
            }
            else {
                merged.put(key, value);
            }
        }
        for (Map.Entry<Object, Object> entry : overlayProperties.entrySet()) {
            Object key = entry.getKey();
            Object value = entry.getValue();
            String keyStr = key != null ? key.toString() : null;
            String normalizedKey = keyStr != null ? normalizePoolKey(keyStr) : null;
            Object existingKey = normalizedKey != null ? findMatchingPoolKey(merged, normalizedKey) : null;
            Object aliasKey = null;
            if (existingKey == null && normalizedKey != null) {
                String aliasNorm = driverPropertyAlias(normalizedKey);
                if (aliasNorm != null) {
                    aliasKey = findMatchingPoolKey(merged, aliasNorm);
                }
            }
            Object targetKey = existingKey != null ? existingKey : aliasKey;
            if (targetKey != null &&
                    normalizedKey != null &&
                    NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(normalizedKey) &&
                    merged.get(targetKey) instanceof Map<?, ?> existingNested &&
                    value instanceof Map<?, ?> overlayNested) {
                Map<Object, Object> mergedNested = new LinkedHashMap<>();
                flattenLiteralNestedMap(existingNested, "", mergedNested, true);
                flattenLiteralNestedMap(overlayNested, "", mergedNested, true);
                if (aliasKey != null) {
                    merged.remove(aliasKey);
                    merged.put(key, mergedNested);
                }
                else {
                    merged.put(targetKey, mergedNested);
                }
            }
            else if (aliasKey != null) {
                merged.remove(aliasKey);
                merged.put(key, value);
            }
            else if (existingKey != null) {
                merged.put(existingKey, value);
            }
            else {
                merged.put(key, value);
            }
        }
        settings.setProperties(merged);
    }

    private static void flattenLiteralNestedMap(
            Map<?, ?> source,
            String prefix,
            Map<Object, Object> target,
            boolean overwriteExisting) {
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            Object rawKey = entry.getKey();
            Object value = entry.getValue();
            if (rawKey == null || value == null) {
                continue;
            }
            String keyStr = rawKey.toString();
            if (keyStr.isEmpty()) {
                continue;
            }
            String literalKey = prefix.isEmpty() ? keyStr : prefix + '.' + keyStr;
            if (value instanceof Map<?, ?> subMap) {
                flattenLiteralNestedMap(subMap, literalKey, target, overwriteExisting);
            }
            else if (overwriteExisting || !target.containsKey(literalKey)) {
                target.put(literalKey, value);
            }
        }
    }

    @Nullable
    private static String driverPropertyAlias(String normalizedKey) {
        if ("datasourceproperties".equals(normalizedKey)) {
            return "dbproperties";
        }
        if ("dbproperties".equals(normalizedKey)) {
            return "datasourceproperties";
        }
        return null;
    }

    private static void flattenPropertySources(PropertySource<?> propertySource, List<PropertySource<?>> target) {
        if (propertySource instanceof CompositePropertySource composite) {
            for (PropertySource<?> nested : composite.getPropertySources()) {
                flattenPropertySources(nested, target);
            }
        }
        else {
            target.add(propertySource);
        }
    }

    private static boolean isOverriddenByEarlierSource(
            List<PropertySource<?>> orderedSources,
            int currentIndex,
            String dotPropertiesPrefix,
            String suffix) {
        String propertiesMapKey = dotPropertiesPrefix.substring(0, dotPropertiesPrefix.length() - 1);
        String dottedPropertyName = dotPropertiesPrefix + suffix;
        String normalizedTarget = normalizePoolKey(suffix);
        for (int i = 0; i < currentIndex; i++) {
            PropertySource<?> earlier = orderedSources.get(i);
            if (earlier.getProperty(dottedPropertyName) != null) {
                return true;
            }
            Object earlierMap = AncestorMapPropertyResolver.lookupInPropertySource(earlier, propertiesMapKey);
            if (earlierMap instanceof Map<?, ?> map && findMatchingPoolKey(map, normalizedTarget) != null) {
                return true;
            }
            if (earlier instanceof EnumerablePropertySource<?> enumerable &&
                    !(earlier instanceof SystemEnvironmentPropertySource)) {
                try {
                    for (String name : enumerable.getPropertyNames()) {
                        if (name != null &&
                                name.startsWith(dotPropertiesPrefix) &&
                                normalizePoolKey(name.substring(dotPropertiesPrefix.length())).equals(normalizedTarget) &&
                                earlier.getProperty(name) != null) {
                            return true;
                        }
                    }
                } catch (UnsupportedOperationException | IllegalStateException ignored) {
                    // Fall through to check remaining earlier sources.
                }
            }
        }
        return false;
    }

    @Nullable
    private static String extractPoolPropertySuffix(
            String lowerPropertyName,
            String envDotPrefix,
            String envUnderscorePrefix) {
        if (lowerPropertyName.startsWith(envUnderscorePrefix)) {
            return lowerPropertyName.substring(envUnderscorePrefix.length());
        }
        if (lowerPropertyName.startsWith(envDotPrefix)) {
            return lowerPropertyName.substring(envDotPrefix.length());
        }
        return null;
    }

    @Nullable
    private static Object findMatchingPoolKey(Map<?, ?> properties, String normalizedTarget) {
        for (Object existingKey : properties.keySet()) {
            if (existingKey != null && normalizePoolKey(existingKey.toString()).equals(normalizedTarget)) {
                return existingKey;
            }
        }
        return null;
    }

    private static String normalizePoolKey(String key) {
        StringBuilder normalized = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c != '_' && c != '-' && c != '.') {
                normalized.append(Character.toLowerCase(c));
            }
        }
        return normalized.toString();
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
            PropertyResolver resolver,
            List<String> prefixes,
            String settingName,
            boolean defaultValue) {
        try {
            for (String prefix : prefixes) {
                Boolean value = resolver.getProperty(prefix + '.' + settingName, Boolean.class);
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
    private static Class<? extends DataSource> resolveConfiguredDataSourceType(
            PropertyResolver resolver,
            List<String> prefixes,
            ClassLoader classLoader) {
        for (String prefix : prefixes) {
            Class<? extends DataSource> resolved =
                    resolveConfiguredDataSourceType(resolver, prefix + ".type", classLoader);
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

    private static final class AncestorMapPropertyResolver implements PropertyResolver {

        private final PropertyResolver delegate;
        private final ConversionService conversionService;

        private AncestorMapPropertyResolver(PropertyResolver delegate) {
            this.delegate = delegate;
            this.conversionService = delegate instanceof ConfigurablePropertyResolver configurable ?
                    configurable.getConversionService() :
                    DefaultConversionService.getSharedInstance();
        }

        @Override
        public boolean containsProperty(String key) {
            if (this.delegate instanceof ConfigurableEnvironment environment) {
                return lookupInEnvironment(environment, key) != null;
            }
            return this.delegate.containsProperty(key) || lookupInNonEnvironmentAncestors(key) != null;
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
            if (this.delegate instanceof ConfigurableEnvironment environment) {
                if (Map.class.equals(targetType) && key.endsWith(".properties")) {
                    Object resolvedProperties = lookupPropertiesMapInEnvironment(environment, key);
                    if (resolvedProperties != null) {
                        return convertResolvedValue(resolvedProperties, targetType);
                    }
                    return null;
                }
                Object rawValue = lookupInEnvironment(environment, key);
                return convertResolvedValue(rawValue, targetType);
            }
            T delegateValue = this.delegate.getProperty(key, targetType);
            if (delegateValue != null) {
                return delegateValue;
            }
            return convertResolvedValue(lookupInNonEnvironmentAncestors(key), targetType);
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
                resolved = this.delegate.resolveRequiredPlaceholders(strVal);
            }
            if (targetType.isInstance(resolved)) {
                return targetType.cast(resolved);
            }
            return this.conversionService.convert(resolved, targetType);
        }

        @Nullable
        private Object lookupInEnvironment(ConfigurableEnvironment environment, String key) {
            for (PropertySource<?> propertySource : environment.getPropertySources()) {
                Object value = lookupInPropertySource(propertySource, key);
                if (value != null) {
                    return value;
                }
            }
            return null;
        }

        @Nullable
        private static Object lookupInPropertySource(PropertySource<?> propertySource, String key) {
            if (propertySource instanceof CompositePropertySource composite) {
                for (PropertySource<?> nested : composite.getPropertySources()) {
                    Object value = lookupInPropertySource(nested, key);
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
            int dot = key.lastIndexOf('.');
            while (dot > 0) {
                String ancestorKey = key.substring(0, dot);
                Object ancestor = propertySource.getProperty(ancestorKey);
                if (ancestor instanceof Map<?, ?> map) {
                    Object nested = lookupInMap(map, key.substring(dot + 1));
                    if (nested != null) {
                        return nested;
                    }
                }
                dot = key.lastIndexOf('.', dot - 1);
            }
            return null;
        }

        @Nullable
        private Object lookupInNonEnvironmentAncestors(String key) {
            int dot = key.lastIndexOf('.');
            while (dot > 0) {
                String ancestorKey = key.substring(0, dot);
                try {
                    Map<?, ?> ancestor = this.delegate.getProperty(ancestorKey, Map.class);
                    if (ancestor != null) {
                        Object nested = lookupInMap(ancestor, key.substring(dot + 1));
                        if (nested != null) {
                            return nested;
                        }
                    }
                } catch (RuntimeException ignored) {
                    // Continue checking remaining ancestors.
                }
                dot = key.lastIndexOf('.', dot - 1);
            }
            return null;
        }

        @Nullable
        private Object lookupPropertiesMapInEnvironment(
                ConfigurableEnvironment environment,
                String propertiesKey) {
            List<PropertySource<?>> sources = new ArrayList<>();
            for (PropertySource<?> propertySource : environment.getPropertySources()) {
                flattenPropertySources(propertySource, sources);
            }
            String prefix = propertiesKey + '.';
            Set<String> discoveredRelatives = discoverFlattenedPropertyRelatives(sources, propertiesKey, prefix);
            Map<String, Object> merged = new LinkedHashMap<>();
            Set<String> seenNormalizedKeys = new LinkedHashSet<>();
            Map<String, Set<String>> committedDriverKeys = new LinkedHashMap<>();
            Object firstNonMapValue = null;
            for (PropertySource<?> source : sources) {
                for (String relative : discoveredRelatives) {
                    Object value = source.getProperty(prefix + relative);
                    if (value != null) {
                        mergePropertyEntry(merged, seenNormalizedKeys, committedDriverKeys, relative, value);
                    }
                }
                Object candidate = lookupInPropertySource(source, propertiesKey);
                if (candidate instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getKey() == null || entry.getValue() == null) {
                            continue;
                        }
                        mergePropertyEntry(
                                merged, seenNormalizedKeys, committedDriverKeys,
                                entry.getKey().toString(), entry.getValue());
                    }
                }
                else if (candidate != null && firstNonMapValue == null) {
                    firstNonMapValue = candidate;
                }
                snapshotCommittedDriverKeys(merged, committedDriverKeys);
            }
            return !merged.isEmpty() ? merged : firstNonMapValue;
        }

        private static void snapshotCommittedDriverKeys(
                Map<String, Object> merged,
                Map<String, Set<String>> committedDriverKeys) {
            for (Map.Entry<String, Object> entry : merged.entrySet()) {
                String normalizedKey = normalizePoolKey(entry.getKey());
                if (NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(normalizedKey) &&
                        entry.getValue() instanceof Map<?, ?> nestedMap) {
                    Set<String> committed = committedDriverKeys.computeIfAbsent(
                            normalizedKey, ignored -> new LinkedHashSet<>());
                    for (Object nestedKey : nestedMap.keySet()) {
                        if (nestedKey != null) {
                            committed.add(nestedKey.toString());
                        }
                    }
                }
            }
        }

        private static Set<String> discoverFlattenedPropertyRelatives(
                List<PropertySource<?>> sources,
                String propertiesKey,
                String prefix) {
            Set<String> discovered = new LinkedHashSet<>();
            for (PropertySource<?> source : sources) {
                if (source instanceof EnumerablePropertySource<?> enumerable) {
                    String[] names;
                    try {
                        names = enumerable.getPropertyNames();
                    } catch (UnsupportedOperationException | IllegalStateException ignored) {
                        names = null;
                    }
                    if (names != null) {
                        for (String name : names) {
                            if (name != null && name.startsWith(prefix) && name.length() > prefix.length()) {
                                String relative = name.substring(prefix.length());
                                discovered.add(relative);
                                int dot = relative.indexOf('.');
                                if (dot > 0) {
                                    String parentKey = relative.substring(0, dot);
                                    if (NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(normalizePoolKey(parentKey))) {
                                        discovered.add(parentKey);
                                    }
                                }
                            }
                        }
                    }
                }
                Object candidate = lookupInPropertySource(source, propertiesKey);
                if (candidate instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getKey() == null) {
                            continue;
                        }
                        String keyStr = entry.getKey().toString();
                        if (keyStr.isEmpty()) {
                            continue;
                        }
                        if (NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(normalizePoolKey(keyStr)) &&
                                entry.getValue() instanceof Map<?, ?> nestedMap) {
                            collectNestedLiteralRelativeKeys(keyStr, nestedMap, discovered);
                        }
                        discovered.add(keyStr);
                    }
                }
            }
            return discovered;
        }

        private static void collectNestedLiteralRelativeKeys(
                String prefix,
                Map<?, ?> nestedMap,
                Set<String> target) {
            for (Map.Entry<?, ?> entry : nestedMap.entrySet()) {
                Object nestedKey = entry.getKey();
                if (nestedKey == null) {
                    continue;
                }
                String keyStr = nestedKey.toString();
                if (keyStr.isEmpty()) {
                    continue;
                }
                String combined = prefix + '.' + keyStr;
                target.add(combined);
                if (entry.getValue() instanceof Map<?, ?> subMap) {
                    collectNestedLiteralRelativeKeys(combined, subMap, target);
                }
            }
        }

        @SuppressWarnings("unchecked")
        private void mergePropertyEntry(
                Map<String, Object> merged,
                Set<String> seenNormalizedKeys,
                Map<String, Set<String>> committedDriverKeys,
                String keyStr,
                Object value) {
            String normalizedKey = normalizePoolKey(keyStr);
            if (normalizedKey.isEmpty()) {
                return;
            }
            if (NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(normalizedKey) && value instanceof Map<?, ?> nestedMap) {
                Map<Object, Object> container = getOrCreateNestedDriverContainer(
                        merged, seenNormalizedKeys, keyStr, normalizedKey);
                if (container == null) {
                    return;
                }
                Set<String> committed = committedDriverKeys.getOrDefault(normalizedKey, Collections.emptySet());
                mergeNestedLiteralEntries(container, committed, nestedMap, "");
                return;
            }
            int dot = keyStr.indexOf('.');
            if (dot > 0) {
                String parentKey = keyStr.substring(0, dot);
                String childKey = keyStr.substring(dot + 1);
                String parentNorm = normalizePoolKey(parentKey);
                if (NESTED_LITERAL_PROPERTY_MAP_KEYS.contains(parentNorm) && !childKey.isEmpty()) {
                    Map<Object, Object> container = getOrCreateNestedDriverContainer(
                            merged, seenNormalizedKeys, parentKey, parentNorm);
                    if (container != null) {
                        Set<String> committed = committedDriverKeys.getOrDefault(parentNorm, Collections.emptySet());
                        if (value instanceof Map<?, ?> nestedValueMap) {
                            mergeNestedLiteralEntries(container, committed, nestedValueMap, childKey);
                        }
                        else if (!container.containsKey(childKey) &&
                                !isBlockedByEarlierDriverEntry(committed, childKey)) {
                            container.put(childKey, resolvePlaceholderIfString(value));
                        }
                    }
                    return;
                }
            }
            if (seenNormalizedKeys.add(normalizedKey)) {
                merged.put(keyStr, resolvePlaceholderIfString(value));
            }
        }

        private void mergeNestedLiteralEntries(
                Map<Object, Object> container,
                Set<String> committedKeys,
                Map<?, ?> nestedMap,
                String keyPrefix) {
            for (Map.Entry<?, ?> entry : nestedMap.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                String rawKey = entry.getKey().toString();
                if (rawKey.isEmpty()) {
                    continue;
                }
                String childKey = keyPrefix.isEmpty() ? rawKey : keyPrefix + '.' + rawKey;
                Object entryValue = entry.getValue();
                if (entryValue instanceof Map<?, ?> subMap) {
                    mergeNestedLiteralEntries(container, committedKeys, subMap, childKey);
                    continue;
                }
                if (!container.containsKey(childKey) && !isBlockedByEarlierDriverEntry(committedKeys, childKey)) {
                    container.put(childKey, resolvePlaceholderIfString(entryValue));
                }
            }
        }

        private static boolean isBlockedByEarlierDriverEntry(Set<String> committedKeys, String childKey) {
            if (committedKeys.isEmpty()) {
                return false;
            }
            int dot = childKey.indexOf('.');
            while (dot > 0) {
                if (committedKeys.contains(childKey.substring(0, dot))) {
                    return true;
                }
                dot = childKey.indexOf('.', dot + 1);
            }
            String prefix = childKey + '.';
            for (String committed : committedKeys) {
                if (committed.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        @Nullable
        @SuppressWarnings("unchecked")
        private static Map<Object, Object> getOrCreateNestedDriverContainer(
                Map<String, Object> merged,
                Set<String> seenNormalizedKeys,
                String keyStr,
                String normalizedKey) {
            Object existingKey = findMatchingPoolKey(merged, normalizedKey);
            if (existingKey != null) {
                if (merged.get(existingKey) instanceof Map<?, ?> existingMap) {
                    return (Map<Object, Object>) existingMap;
                }
                return null;
            }
            if (!seenNormalizedKeys.add(normalizedKey)) {
                return null;
            }
            Map<Object, Object> container = new LinkedHashMap<>();
            merged.put(keyStr, container);
            return container;
        }

        private Object resolvePlaceholderIfString(Object value) {
            if (value instanceof String strVal) {
                return this.delegate.resolveRequiredPlaceholders(strVal);
            }
            return value;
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
