/* Copyright (C) 2010-2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.grails.datastore.mapping.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import groovy.lang.Closure;
import groovy.util.ConfigObject;
import groovy.util.ConfigSlurper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.NamedThreadLocal;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.ConfigurablePropertyResolver;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;
import org.springframework.util.ClassUtils;

import org.grails.datastore.mapping.config.DatastoreEnvironment;
import org.grails.datastore.mapping.transactions.SessionHolder;
import org.grails.datastore.mapping.transactions.support.SpringSessionSynchronization;

/**
 * Helper class for obtaining Datastore sessions. Based on similar work
 * for Hibernate such as SessionFactoryUtils
 *
 * @author Juergen Hoeller
 * @author Graeme Rocher
 */
@SuppressWarnings("rawtypes")
public abstract class DatastoreUtils {

    private static final Logger logger = LoggerFactory.getLogger(DatastoreUtils.class);
    private static final String DATASTORE_CONFIG_FLAT = "datastoreConfigFlat";
    private static final ThreadLocal<Map<Datastore, Set<Session>>> deferredCloseHolder =
            new NamedThreadLocal<>(
                    "Datastore Sessions registered for deferred close");
    private static final String DATASTORE_CONFIG = "datastoreConfig";

    /**
     * Get a Datastore Session for the given Datastore. Is aware of and will
     * return any existing corresponding Session bound to the current thread, for
     * example when using {@link org.grails.datastore.mapping.transactions.DatastoreTransactionManager}. Will create a new
     * Session otherwise, if "allowCreate" is <code>true</code>.
     * <p>This is the <code>getSession</code> method used by typical data access code,
     * in combination with <code>releaseSession</code> called when done with
     * the Session.
     *
     * @param datastore Datastore to create the session with
     * @param allowCreate whether a non-transactional Session should be created
     * when no transactional Session can be found for the current thread
     * @return the Datastore Session
     * @throws org.springframework.dao.DataAccessResourceFailureException if the Session couldn't be created
     * @throws IllegalStateException if no thread-bound Session found and
     * "allowCreate" is <code>false</code>
     */
    public static Session getSession(Datastore datastore, boolean allowCreate)
            throws DataAccessResourceFailureException, IllegalStateException {

        try {
            return doGetSession(datastore, allowCreate);
        }
        catch (Exception ex) {
            throw new DataAccessResourceFailureException("Could not open Datastore Session", ex);
        }
    }

    /**
     * Get a Datastore Session for the given Datastore. Is aware of and will
     * return any existing corresponding Session bound to the current thread, for
     * example when using {@link org.grails.datastore.mapping.transactions.DatastoreTransactionManager}. Will create a new
     * Session otherwise, if "allowCreate" is <code>true</code>.
     *
     * @param datastore Datastore to create the session with
     * Session on transaction synchronization (may be <code>null</code>)
     * @param allowCreate whether a non-transactional Session should be created
     * when no transactional Session can be found for the current thread
     * @return the Datastore Session
     * @throws IllegalStateException if no thread-bound Session found and
     * "allowCreate" is <code>false</code>
     */
    public static Session doGetSession(Datastore datastore, boolean allowCreate) {

        Assert.notNull(datastore, "No Datastore specified");

        SessionHolder sessionHolder = (SessionHolder) TransactionSynchronizationManager.getResource(datastore);

        if (sessionHolder != null && !sessionHolder.isEmpty()) {
            // pre-bound Datastore Session
            Session session;
            if (TransactionSynchronizationManager.isSynchronizationActive() &&
                    sessionHolder.doesNotHoldNonDefaultSession()) {
                // Spring transaction management is active ->
                // register pre-bound Session with it for transactional flushing.
                session = sessionHolder.getValidatedSession();
                if (session != null && !sessionHolder.isSynchronizedWithTransaction()) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Registering Spring transaction synchronization for existing Datastore Session");
                    }
                    TransactionSynchronizationManager.registerSynchronization(
                            new SpringSessionSynchronization(sessionHolder, datastore, false));
                    sessionHolder.setSynchronizedWithTransaction(true);

                }
                if (session != null) {
                    return session;
                }
            }
            else {
                session = sessionHolder.getValidatedSession();
                if (session != null) {
                    return session;
                }
            }
        }

        if (logger.isDebugEnabled()) {
            logger.debug("Opening Datastore Session");
        }
        Session session = datastore.connect();

        // Use same Session for further Datastore actions within the transaction.
        // Thread object will get removed by synchronization at transaction completion.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // We're within a Spring-managed transaction, possibly from JtaTransactionManager.
            if (logger.isDebugEnabled()) {
                logger.debug("Registering Spring transaction synchronization for new Datastore Session");
            }
            SessionHolder holderToUse = sessionHolder;
            if (holderToUse == null) {
                holderToUse = new SessionHolder(session);
            }
            else {
                holderToUse.addSession(session);
            }
            TransactionSynchronizationManager.registerSynchronization(
                    new SpringSessionSynchronization(holderToUse, datastore, true));
            holderToUse.setSynchronizedWithTransaction(true);
            if (holderToUse != sessionHolder) {
                TransactionSynchronizationManager.bindResource(datastore, holderToUse);
            }
        }

        // Check whether we are allowed to return the Session.
        if (!allowCreate && !isSessionTransactional(session, datastore)) {
            closeSession(session);
            throw new IllegalStateException("No Datastore Session bound to thread, " +
                "and configuration does not allow creation of non-transactional one here");
        }

        return session;
    }

    /**
     * Return whether the given Datastore Session is transactional, that is,
     * bound to the current thread by Spring's transaction facilities.
     * @param session the Datastore Session to check
     * @param datastore Datastore that the Session was created with
     * (may be <code>null</code>)
     * @return whether the Session is transactional
     */
    public static boolean isSessionTransactional(Session session, Datastore datastore) {
        if (datastore == null) {
            return false;
        }
        SessionHolder sessionHolder =
                (SessionHolder) TransactionSynchronizationManager.getResource(datastore);
        return (sessionHolder != null && sessionHolder.containsSession(session));
    }

    /**
     * Perform actual closing of the Session,
     * catching and logging any cleanup exceptions thrown.
     * @param session The Session instance
     */
    public static void closeSession(Session session) {
        if (session == null) {
            return;
        }

        logger.debug("Closing Datastore Session");
        try {
            session.disconnect();
        }
        catch (Throwable ex) {
            logger.debug("Unexpected exception on closing Datastore Session", ex);
        }
    }

    /**
     * Close the given Session, created via the given factory,
     * if it is not managed externally (i.e. not bound to the thread).
     * @param session the Datastore Session to close (may be <code>null</code>)
     * @param datastore Datastore that the Session was created with
     * (may be <code>null</code>)
     */
    public static void releaseSession(Session session, Datastore datastore) {
        if (session == null) {
            return;
        }
        // Only close non-transactional Sessions.
        if (!isSessionTransactional(session, datastore)) {
            closeSessionOrRegisterDeferredClose(session, datastore);
        }
    }

    /**
     * Process all Datastore Sessions that have been registered for deferred close
     * for the given SessionFactory.
     * @param datastore the Datastore to process deferred close for
     * @see #initDeferredClose
     * @see #releaseSession
     */
    public static void processDeferredClose(Datastore datastore) {
        Assert.notNull(datastore, "No Datastore specified");
        Map<Datastore, Set<Session>> holderMap = deferredCloseHolder.get();
        if (holderMap == null || !holderMap.containsKey(datastore)) {
            throw new IllegalStateException("Deferred close not active for Datastore [" + datastore + "]");
        }
        if (logger.isDebugEnabled()) {
            logger.debug("Processing deferred close of Datastore Sessions");
        }
        Set<Session> sessions = holderMap.remove(datastore);
        for (Session session : sessions) {
            closeSession(session);
        }
        if (holderMap.isEmpty()) {
            deferredCloseHolder.remove();
        }
    }

    /**
     * Initialize deferred close for the current thread and the given Datastore.
     * Sessions will not be actually closed on close calls then, but rather at a
     * {@link #processDeferredClose} call at a finishing point (like request completion).
     *
     * @param datastore the Datastore to initialize deferred close for
     * @see #processDeferredClose
     * @see #releaseSession
     */
    public static void initDeferredClose(Datastore datastore) {
        Assert.notNull(datastore, "No Datastore specified");
        logger.debug("Initializing deferred close of Datastore Sessions");
        Map<Datastore, Set<Session>> holderMap = deferredCloseHolder.get();
        if (holderMap == null) {
            holderMap = new HashMap<>();
            deferredCloseHolder.set(holderMap);
        }
        holderMap.put(datastore, new LinkedHashSet<>(4));
    }

    /**
     * Close the given Session or register it for deferred close.
     * @param session the Datastore Session to close
     * @param datastore Datastore that the Session was created with
     * (may be <code>null</code>)
     * @see #initDeferredClose
     * @see #processDeferredClose
     */
    public static void closeSessionOrRegisterDeferredClose(Session session, Datastore datastore) {
        Map<Datastore, Set<Session>> holderMap = deferredCloseHolder.get();
        if (holderMap != null && datastore != null && holderMap.containsKey(datastore)) {
            logger.debug("Registering Datastore Session for deferred close");
            holderMap.get(datastore).add(session);
        }
        else {
            closeSession(session);
        }
    }

    /**
     * Execute the closure in the current session if it exists, or create a new one and close it otherwise.
     * @param datastore the datastore
     * @param c the closure to execute
     * @return the return value from the closure
     */
    public static Object doWithSession(final Datastore datastore, final Closure c) {
        boolean existing = datastore.hasCurrentSession();
        Session session = existing ? datastore.getCurrentSession() : bindNewSession(datastore.connect());
        try {
            return c.call(session);
        }
        finally {
            if (!existing) {
                unbindSession(session);
            }
        }
    }

    /**
     * Execute the callback in the current session if it exists, or create a new one and close it otherwise.
     * @param <T> the return type
     * @param datastore the datastore
     * @param callback the callback to execute
     * @return the return value from the callback
     */
    public static <T> T execute(final Datastore datastore, final SessionCallback<T> callback) {
        boolean existing = datastore.hasCurrentSession();
        Session session = existing ? datastore.getCurrentSession() : bindNewSession(datastore.connect());
        try {
            return callback.doInSession(session);
        }
        finally {
            if (!existing) {
                unbindSession(session);
            }
        }
    }

    /**
     * Execute the callback in the current session if it exists, or create a new one and close it otherwise.
     * @param datastore the datastore
     * @param callback the callback to execute
     */
    public static void execute(final Datastore datastore, final VoidSessionCallback callback) {
        boolean existing = datastore.hasCurrentSession();
        Session session = existing ? datastore.getCurrentSession() : bindNewSession(datastore.connect());
        try {
            callback.doInSession(session);
        }
        finally {
            if (!existing) {
                unbindSession(session);
            }
        }
    }

    /**
     * Execute the given callback with a new session, regardless of whether an existing session is present
     * @param datastore The datastore
     * @param callback The callback
     * @param <T> The return type
     * @return The result of the callback
     */
    public static <T> T executeWithNewSession(Datastore datastore, SessionCallback<T> callback) {
        Session session = bindNewSession(datastore.connect());
        try {
            return callback.doInSession(session);
        }
        finally {
            unbindSession(session);
        }
    }

    /**
     * Execute the given callback with a new session, regardless of whether an existing session is present
     * @param datastore The datastore
     * @param callback The callback
     */
    public static void executeWithNewSession(Datastore datastore, VoidSessionCallback callback) {
        executeWithNewSession(datastore, (SessionCallback<Void>) session -> {
            callback.doInSession(session);
            return null;
        });
    }

    /**
     * Bind the session to the thread with a SessionHolder keyed by its Datastore.
     * @param session the session
     * @return the session (for method chaining)
     */
    public static Session bindSession(final Session session) {
        TransactionSynchronizationManager.bindResource(session.getDatastore(), new SessionHolder(session));
        return session;
    }

    /**
     * Bind the session to the thread with a SessionHolder keyed by its Datastore.
     * @param session the session
     * @return the session (for method chaining)
     */
    public static Session bindSession(final Session session, Object creator) {
        TransactionSynchronizationManager.bindResource(session.getDatastore(), new SessionHolder(session, creator));
        return session;
    }

    /**
     * Adds the session to the current SessionHolder's list of sessions, making it the current session.
     * If there's no current session, calls bindSession.
     * @param session the session
     * @return the session
     */
    public static Session bindNewSession(final Session session) {
        SessionHolder sessionHolder = (SessionHolder) TransactionSynchronizationManager.getResource(session.getDatastore());
        if (sessionHolder == null) {
            return bindSession(session);
        }

        sessionHolder.addSession(session);
        return session;
    }

    /**
     * Unbinds and closes a session. If it's the only session in the SessionHolder, unbinds
     * the SessionHolder, otherwise just removes the session from the holder's list.
     * @param session the session
     */
    public static void unbindSession(final Session session) {
        SessionHolder sessionHolder = (SessionHolder) TransactionSynchronizationManager.getResource(session.getDatastore());
        if (sessionHolder == null) {
            if (logger.isWarnEnabled()) {
                logger.warn("Cannot unbind session, there's no SessionHolder registered");
            }
            return;
        }

        if (!sessionHolder.containsSession(session)) {
            if (logger.isWarnEnabled()) {
                logger.warn("Cannot unbind session, it's not registered in a SessionHolder");
            }
            return;
        }

        if (sessionHolder.size() > 1) {
            sessionHolder.removeSession(session);
        }
        else {
            TransactionSynchronizationManager.unbindResource(session.getDatastore());
        }

        closeSessionOrRegisterDeferredClose(session, session.getDatastore());
    }

    /**
     * Prepares a property resolver and ensures it is suitable for GORM configuration
     *
     * @param propertyResolver The property resolver
     * @return The property resolver
     */
    public static PropertyResolver preparePropertyResolver(PropertyResolver propertyResolver) {
        return preparePropertyResolver(propertyResolver, "grails");
    }

    private static final String DATA_SOURCE_PREFIX = "dataSource";
    private static final String DATA_SOURCES_PREFIX = "dataSources";
    private static final String DATA_SOURCES_DOT_PREFIX = DATA_SOURCES_PREFIX + '.';
    private static final String QUALIFIED_DEFAULT_PREFIX = DATA_SOURCES_DOT_PREFIX + DATA_SOURCE_PREFIX;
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

    /**
     * Prepares a property resolver and ensures it is suitable for GORM configuration
     *
     * @param propertyResolver The property resolver
     * @param keyPrefixes The configuration prefixes
     * @return The property resolver
     */
    public static PropertyResolver preparePropertyResolver(PropertyResolver propertyResolver, String... keyPrefixes) {
        // if it is a map then it is a Grails configuration object, therefore it is already prepared
        if ((propertyResolver instanceof Map) || (propertyResolver instanceof DatastoreEnvironment)) {
            return propertyResolver;
        }
        else if (propertyResolver instanceof ConfigurableEnvironment) {
            // Spring Boot Environment config
            ConfigurableEnvironment env = (ConfigurableEnvironment) propertyResolver;
            List<EnumerablePropertySource<?>> enumerableSources = new ArrayList<>();
            for (PropertySource<?> propertySource : env.getPropertySources()) {
                collectEnumerablePropertySources(propertySource, enumerableSources);
            }
            Set<String> discoveredKeys = new LinkedHashSet<>();
            for (EnumerablePropertySource<?> eps : enumerableSources) {
                String[] propertyNames;
                try {
                    propertyNames = eps.getPropertyNames();
                } catch (UnsupportedOperationException | IllegalStateException ignored) {
                    continue;
                }
                for (String propertyName : propertyNames) {
                    if (propertyName != null && matchesAnyPrefix(propertyName, keyPrefixes)) {
                        discoveredKeys.add(propertyName);
                    }
                }
            }
            if (matchesAnyPrefix(DATA_SOURCE_PREFIX, keyPrefixes) ||
                    matchesAnyPrefix(DATA_SOURCES_PREFIX, keyPrefixes)) {
                discoverEffectiveDataSourceKeys(env, enumerableSources, discoveredKeys, keyPrefixes);
            }
            Map<String, Object> configuration = new LinkedHashMap<>();
            for (String propertyName : discoveredKeys) {
                Object effectiveValue = readEffectiveProperty(env, propertyName);
                if (effectiveValue != null) {
                    configuration.put(propertyName, effectiveValue);
                }
            }
            flattenCollidingMaps(env, configuration);
            deduplicateDataSourcePoolProperties(env, configuration);
            return populateDatastoreEnvironment(
                    new PreparedDatastoreEnvironment(env), Collections.singletonList(configuration));
        }
        else {
            return propertyResolver;
        }
    }

    private static boolean matchesAnyPrefix(String propertyName, String... keyPrefixes) {
        for (String keyPrefix : keyPrefixes) {
            if (propertyName.startsWith(keyPrefix)) {
                return true;
            }
        }
        return false;
    }

    private static void discoverEffectiveDataSourceKeys(
            ConfigurableEnvironment env,
            List<EnumerablePropertySource<?>> enumerableSources,
            Set<String> discoveredKeys,
            String... keyPrefixes) {
        Set<String> dataSourcePrefixes = new LinkedHashSet<>();
        dataSourcePrefixes.add(DATA_SOURCE_PREFIX);
        dataSourcePrefixes.add(QUALIFIED_DEFAULT_PREFIX);
        for (String key : discoveredKeys) {
            if (key.startsWith(DATA_SOURCES_DOT_PREFIX) && key.length() > DATA_SOURCES_DOT_PREFIX.length()) {
                int nextDot = key.indexOf('.', DATA_SOURCES_DOT_PREFIX.length());
                String name = nextDot > 0 ?
                        key.substring(DATA_SOURCES_DOT_PREFIX.length(), nextDot) :
                        key.substring(DATA_SOURCES_DOT_PREFIX.length());
                if (!name.isEmpty()) {
                    dataSourcePrefixes.add(DATA_SOURCES_DOT_PREFIX + name);
                }
            }
        }
        if (matchesAnyPrefix(DATA_SOURCES_PREFIX, keyPrefixes)) {
            Object rawDataSources = readEffectiveProperty(env, DATA_SOURCES_PREFIX);
            if (rawDataSources instanceof Map<?, ?> dataSourcesMap) {
                for (Object key : dataSourcesMap.keySet()) {
                    if (key != null) {
                        String name = key.toString();
                        if (!name.isEmpty()) {
                            dataSourcePrefixes.add(DATA_SOURCES_DOT_PREFIX + name);
                        }
                    }
                }
            }
        }
        for (EnumerablePropertySource<?> eps : enumerableSources) {
            if (eps instanceof SystemEnvironmentPropertySource) {
                collectSystemEnvNamedDataSourcePrefixes(eps, dataSourcePrefixes);
            }
        }
        for (String dsPrefix : dataSourcePrefixes) {
            probeDataSourceSettingKeys(env, dsPrefix, discoveredKeys, keyPrefixes);
            probeSystemEnvPoolProperties(enumerableSources, dsPrefix, discoveredKeys, keyPrefixes);
            if (dsPrefix.startsWith(DATA_SOURCES_DOT_PREFIX) && !QUALIFIED_DEFAULT_PREFIX.equals(dsPrefix)) {
                String nestedPrefix = dsPrefix + '.' + DATA_SOURCE_PREFIX;
                probeDataSourceSettingKeys(env, nestedPrefix, discoveredKeys, keyPrefixes);
                probeSystemEnvPoolProperties(enumerableSources, nestedPrefix, discoveredKeys, keyPrefixes);
            }
        }
    }

    private static void probeDataSourceSettingKeys(
            ConfigurableEnvironment env,
            String dsPrefix,
            Set<String> discoveredKeys,
            String... keyPrefixes) {
        for (String settingKey : DATA_SOURCE_SETTING_KEYS) {
            String candidateKey = dsPrefix + '.' + settingKey;
            if (matchesAnyPrefix(candidateKey, keyPrefixes) &&
                    !discoveredKeys.contains(candidateKey) &&
                    readEffectiveProperty(env, candidateKey) != null) {
                discoveredKeys.add(candidateKey);
            }
        }
    }

    private static void probeSystemEnvPoolProperties(
            List<EnumerablePropertySource<?>> enumerableSources,
            String dsPrefix,
            Set<String> discoveredKeys,
            String... keyPrefixes) {
        String dotPropertiesPrefix = dsPrefix + ".properties.";
        if (!matchesAnyPrefix(dotPropertiesPrefix, keyPrefixes)) {
            return;
        }
        String envDotPrefix = dotPropertiesPrefix.toLowerCase(Locale.ROOT);
        String envUnderscorePrefix = envDotPrefix.replace('.', '_');
        Set<String> seenNormalizedEnvSuffixes = new LinkedHashSet<>();
        for (EnumerablePropertySource<?> eps : enumerableSources) {
            if (!(eps instanceof SystemEnvironmentPropertySource)) {
                continue;
            }
            String[] propertyNames;
            try {
                propertyNames = eps.getPropertyNames();
            } catch (UnsupportedOperationException | IllegalStateException ignored) {
                continue;
            }
            for (String propertyName : propertyNames) {
                if (propertyName == null) {
                    continue;
                }
                String lower = propertyName.toLowerCase(Locale.ROOT);
                String suffix = null;
                if (lower.startsWith(envUnderscorePrefix)) {
                    suffix = lower.substring(envUnderscorePrefix.length());
                }
                else if (lower.startsWith(envDotPrefix)) {
                    suffix = lower.substring(envDotPrefix.length());
                }
                if (suffix == null || suffix.isEmpty() || eps.getProperty(propertyName) == null) {
                    continue;
                }
                String normalizedSuffix = normalizePoolKey(suffix);
                if (normalizedSuffix.isEmpty() || !seenNormalizedEnvSuffixes.add(normalizedSuffix)) {
                    continue;
                }
                String candidateKey = dotPropertiesPrefix + suffix;
                if (!containsIgnoreCase(discoveredKeys, candidateKey)) {
                    discoveredKeys.add(candidateKey);
                }
            }
        }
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

    private static void collectSystemEnvNamedDataSourcePrefixes(
            EnumerablePropertySource<?> eps,
            Set<String> dataSourcePrefixes) {
        String[] propertyNames;
        try {
            propertyNames = eps.getPropertyNames();
        } catch (UnsupportedOperationException | IllegalStateException ignored) {
            return;
        }
        for (String propertyName : propertyNames) {
            if (propertyName == null) {
                continue;
            }
            String lower = propertyName.toLowerCase(Locale.ROOT);
            String remainder = null;
            if (lower.startsWith("datasources_")) {
                remainder = lower.substring("datasources_".length());
            }
            else if (lower.startsWith("datasources.")) {
                remainder = lower.substring("datasources.".length());
            }
            if (remainder == null || remainder.isEmpty()) {
                continue;
            }
            for (String settingKey : DATA_SOURCE_SETTING_KEYS) {
                String suffixLower = settingKey.toLowerCase(Locale.ROOT);
                String rawName = null;
                if (remainder.endsWith("_" + suffixLower)) {
                    rawName = remainder.substring(0, remainder.length() - suffixLower.length() - 1);
                }
                else if (remainder.endsWith("." + suffixLower)) {
                    rawName = remainder.substring(0, remainder.length() - suffixLower.length() - 1);
                }
                if (rawName != null && !rawName.isEmpty() && rawName.indexOf('_') < 0 && rawName.indexOf('.') < 0) {
                    String candidatePrefix = DATA_SOURCES_DOT_PREFIX + rawName;
                    if (!containsIgnoreCase(dataSourcePrefixes, candidatePrefix)) {
                        dataSourcePrefixes.add(candidatePrefix);
                    }
                    break;
                }
            }
        }
    }

    private static boolean containsIgnoreCase(Set<String> values, String candidate) {
        for (String existing : values) {
            if (existing.equalsIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static Object readEffectiveProperty(ConfigurableEnvironment env, String name) {
        for (PropertySource<?> propertySource : env.getPropertySources()) {
            Object value = readFromPropertySource(propertySource, name);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Object readFromPropertySource(PropertySource<?> propertySource, String name) {
        if (propertySource instanceof CompositePropertySource composite) {
            for (PropertySource<?> nested : composite.getPropertySources()) {
                Object value = readFromPropertySource(nested, name);
                if (value != null) {
                    return value;
                }
            }
            return null;
        }
        Object direct = propertySource.getProperty(name);
        if (direct != null) {
            return direct;
        }
        int dot = name.lastIndexOf('.');
        while (dot > 0) {
            String parentKey = name.substring(0, dot);
            Object parent = propertySource.getProperty(parentKey);
            if (parent instanceof Map<?, ?> map) {
                Object nested = lookupInMap(map, name.substring(dot + 1));
                if (nested != null) {
                    return nested;
                }
            }
            dot = name.lastIndexOf('.', dot - 1);
        }
        return null;
    }

    private static Object lookupInMap(Map<?, ?> map, String relativePath) {
        if (map.containsKey(relativePath)) {
            return map.get(relativePath);
        }
        String[] segments = relativePath.split("\\.");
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

    private static void flattenCollidingMaps(ConfigurableEnvironment env, Map<String, Object> configuration) {
        while (true) {
            List<String> collidingParents = new ArrayList<>();
            for (Map.Entry<String, Object> entry : configuration.entrySet()) {
                if (entry.getValue() instanceof Map) {
                    String childPrefix = entry.getKey() + '.';
                    for (String key : configuration.keySet()) {
                        if (key.startsWith(childPrefix)) {
                            collidingParents.add(entry.getKey());
                            break;
                        }
                    }
                }
            }
            if (collidingParents.isEmpty()) {
                return;
            }
            for (String parent : collidingParents) {
                Object raw = configuration.remove(parent);
                if (raw instanceof Map<?, ?> map) {
                    flattenMapEntries(env, parent, map, configuration);
                }
            }
        }
    }

    private static void deduplicateDataSourcePoolProperties(
            ConfigurableEnvironment env,
            Map<String, Object> configuration) {
        Map<String, List<String>> groupedPoolKeys = new LinkedHashMap<>();
        for (String key : configuration.keySet()) {
            String poolGroup = extractTopLevelPoolPropertyGroup(key);
            if (poolGroup != null) {
                groupedPoolKeys.computeIfAbsent(poolGroup, ignored -> new ArrayList<>()).add(key);
            }
        }
        List<PropertySource<?>> orderedSources = null;
        for (List<String> candidates : groupedPoolKeys.values()) {
            if (candidates.size() < 2 || allMapValues(configuration, candidates)) {
                continue;
            }
            if (orderedSources == null) {
                orderedSources = new ArrayList<>();
                for (PropertySource<?> propertySource : env.getPropertySources()) {
                    flattenPropertySources(propertySource, orderedSources);
                }
            }
            String winningKey = candidates.get(0);
            int winningIndex = findEffectiveSourceIndex(orderedSources, winningKey);
            for (int i = 1; i < candidates.size(); i++) {
                String candidate = candidates.get(i);
                int candidateIndex = findEffectiveSourceIndex(orderedSources, candidate);
                if (candidateIndex < winningIndex) {
                    winningIndex = candidateIndex;
                    winningKey = candidate;
                }
            }
            for (String candidate : candidates) {
                if (!candidate.equals(winningKey)) {
                    configuration.remove(candidate);
                }
            }
        }
    }

    private static boolean allMapValues(Map<String, Object> configuration, List<String> keys) {
        for (String key : keys) {
            if (!(configuration.get(key) instanceof Map)) {
                return false;
            }
        }
        return true;
    }

    private static String extractTopLevelPoolPropertyGroup(String key) {
        String propertiesPrefix = null;
        if (key.startsWith("dataSource.properties.")) {
            propertiesPrefix = "dataSource.properties.";
        }
        else if (key.startsWith(DATA_SOURCES_DOT_PREFIX)) {
            int nameEnd = key.indexOf('.', DATA_SOURCES_DOT_PREFIX.length());
            if (nameEnd > DATA_SOURCES_DOT_PREFIX.length()) {
                int afterName = nameEnd + 1;
                if (key.startsWith("properties.", afterName)) {
                    propertiesPrefix = key.substring(0, afterName + "properties.".length());
                }
                else if (key.startsWith("dataSource.properties.", afterName)) {
                    propertiesPrefix = key.substring(0, afterName + "dataSource.properties.".length());
                }
            }
        }
        if (propertiesPrefix == null) {
            return null;
        }
        String propName = key.substring(propertiesPrefix.length());
        if (propName.isEmpty() || propName.indexOf('.') >= 0 || propName.indexOf('[') >= 0) {
            return null;
        }
        String normalized = normalizePoolKey(propName);
        return normalized.isEmpty() ? null : propertiesPrefix + '\0' + normalized;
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

    private static int findEffectiveSourceIndex(List<PropertySource<?>> orderedSources, String name) {
        for (int i = 0; i < orderedSources.size(); i++) {
            if (readFromPropertySource(orderedSources.get(i), name) != null) {
                return i;
            }
        }
        return Integer.MAX_VALUE;
    }

    private static void flattenMapEntries(
            ConfigurableEnvironment env,
            String prefix,
            Map<?, ?> map,
            Map<String, Object> configuration) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String fullKey = prefix + '.' + entry.getKey();
            if (entry.getValue() instanceof Map<?, ?> nested) {
                flattenMapEntries(env, fullKey, nested, configuration);
            }
            else if (!configuration.containsKey(fullKey)) {
                Object effectiveValue = readEffectiveProperty(env, fullKey);
                configuration.put(fullKey, effectiveValue != null ? effectiveValue : entry.getValue());
            }
        }
    }

    private static void collectEnumerablePropertySources(
            PropertySource<?> propertySource,
            List<EnumerablePropertySource<?>> target) {
        if (propertySource instanceof CompositePropertySource composite) {
            for (PropertySource<?> nested : composite.getPropertySources()) {
                collectEnumerablePropertySources(nested, target);
            }
        }
        else if (propertySource instanceof EnumerablePropertySource<?> enumerable) {
            target.add(enumerable);
        }
    }

    /**
     * Creates a {@link PropertyResolver} from the given configuration
     * @param configuration The configuration
     *
     * @return A {@link PropertyResolver} instance
     */
    public static PropertyResolver createPropertyResolver(Map<String, Object> configuration) {
        if (configuration instanceof PropertyResolver) {
            return (PropertyResolver) configuration;
        }
        else {

            Map<String, Object>[] configurations = new Map[1];
            configurations[0] = configuration;
            return createPropertyResolvers(configurations);
        }
    }

    /**
     * Creates a {@link PropertyResolver} from the given configuration
     * @param configurations The configuration
     *
     * @return A {@link PropertyResolver} instance
     */
    public static PropertyResolver createPropertyResolvers(Map<String, Object>... configurations) {
        return createPropertyResolvers(Arrays.asList(configurations));
    }

    /**
     * Creates a {@link PropertyResolver} from the given configuration
     * @param configurations The configuration
     *
     * @return A {@link PropertyResolver} instance
     */
    public static PropertyResolver createPropertyResolvers(Collection<Map<String, Object>> configurations) {
        return populateDatastoreEnvironment(new DatastoreEnvironment(), configurations);
    }

    private static PropertyResolver populateDatastoreEnvironment(
            DatastoreEnvironment env,
            Collection<Map<String, Object>> configurations) {
        env.getConversionService().addConverter(new Converter<String, Class>() {
            @Override
            public Class convert(String source) {
                try {
                    return ClassUtils.forName(source, getClass().getClassLoader());
                } catch (ClassNotFoundException e) {
                    throw new ConversionException("Cannot convert String [" + source + "] to class. The class was not found.", e) {};
                }
            }
        });
        env.getConversionService().addConverter(new Converter<String, Resource>() {
            @Override
            public Resource convert(String source) {
                return new PathMatchingResourcePatternResolver().getResource(source);
            }
        });
        int i = 0;
        for (Map<String, Object> configuration : configurations) {
            i++;
            if (configuration != null) {
                MutablePropertySources propertySources = env.getPropertySources();

                if (configuration instanceof ConfigObject) {
                    ConfigObject existingConfig = (ConfigObject) configuration;
                    ConfigObject cloned = existingConfig.clone();
                    propertySources.addFirst(new ConfigObjectPropertySource(DATASTORE_CONFIG + i, cloned));
                    propertySources.addFirst(new ConfigObjectPropertySource(DATASTORE_CONFIG_FLAT + i, createFlatConfig(cloned)));
                }
                else {
                    ConfigSlurper configSlurper = new ConfigSlurper();
                    Properties properties = new Properties();
                    Map<String, Object> finalConfig = new LinkedHashMap<>();
                    for (String name : configuration.keySet()) {
                        Object value = configuration.get(name);
                        if (value != null) {
                            finalConfig.put(name, value);
                        }
                    }
                    properties.putAll(finalConfig);
                    ConfigObject configObject = configSlurper.parse(properties);
                    ConfigObject flatConfigObject = new ConfigObject();
                    configObject.flatten(flatConfigObject);
                    flatConfigObject.merge(configObject);
                    propertySources.addFirst(new ConfigObjectPropertySource(DATASTORE_CONFIG + i, configObject));
                    propertySources.addFirst(new ConfigObjectPropertySource(DATASTORE_CONFIG_FLAT + i, createFlatConfig(flatConfigObject)));
                }
            }
        }

        return env;
    }

    private static Map<String, Object> createFlatConfig(ConfigObject configuration) {
        Map<String, Object> flatConfig = new LinkedHashMap<>();
        String prefix = "";

        createFlatConfig(configuration, flatConfig, prefix);
        return flatConfig;
    }

    private static void createFlatConfig(ConfigObject currentConfigObject, Map<String, Object> rootConfig, String prefix) {
        Set keySet = currentConfigObject.keySet();
        for (Object key : keySet) {
            Object value = currentConfigObject.get(key);
            if (value instanceof ConfigObject) {
                ConfigObject sub = ((ConfigObject) value).clone();
                String fullPath = prefix + key;
                if (!sub.isEmpty()) {
                    Map flattened = sub.flatten();
                    sub.putAll(flattened);
                    createFlatConfig(sub, rootConfig, fullPath + ".");
                    if (!rootConfig.containsKey(fullPath)) {
                        rootConfig.put(fullPath, sub);
                    }
                }
            }
            else {
                rootConfig.put(prefix + key, value);
            }
        }
    }

    private static final class PreparedDatastoreEnvironment extends DatastoreEnvironment {

        private ConfigurableEnvironment placeholderSource;

        private PreparedDatastoreEnvironment(ConfigurableEnvironment placeholderSource) {
            this.placeholderSource = placeholderSource;
        }

        @Override
        protected ConfigurablePropertyResolver createPropertyResolver(MutablePropertySources propertySources) {
            return new PropertySourcesPropertyResolver(propertySources) {
                @Override
                protected String getPropertyAsRawString(String key) {
                    String value = super.getPropertyAsRawString(key);
                    if (value != null || PreparedDatastoreEnvironment.this.placeholderSource == null) {
                        return value;
                    }
                    Object fallback = readEffectiveProperty(PreparedDatastoreEnvironment.this.placeholderSource, key);
                    return fallback != null ? convertValueIfNecessary(fallback, String.class) : null;
                }
            };
        }
    }

    private static class ConfigObjectPropertySource extends MapPropertySource {
        public ConfigObjectPropertySource(String id, Map configObject) {
            super(id, configObject);
        }

        @Override
        public Object getProperty(String name) {
            Object value = super.getProperty(name);
            if (value instanceof Map) {
                Map map = (Map) value;
                if (map.isEmpty()) {
                    return null;
                }
                else {
                    Map newMap = new LinkedHashMap();
                    for (Object key : map.keySet()) {
                        Object v = map.get(key);
                        if (!(v instanceof ConfigObject)) {
                            newMap.put(key, v);
                        }

                    }
                    return newMap;
                }
            }
            return value;
        }
    }
}
