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
package org.grails.datastore.mapping.simple;

import java.io.Closeable;
import java.io.IOException;
import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import groovy.lang.Closure;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.PropertyResolver;
import org.springframework.transaction.PlatformTransactionManager;

import org.apache.grails.data.simple.querytail.SimpleMapQueryTail;
import org.apache.grails.datastore.core.json.JsonValueCodec;
import org.grails.datastore.gorm.GormEnhancer;
import org.grails.datastore.gorm.GormInstanceApi;
import org.grails.datastore.gorm.GormStaticApi;
import org.grails.datastore.gorm.GormValidationApi;
import org.grails.datastore.gorm.events.AutoTimestampEventListener;
import org.grails.datastore.gorm.events.AutoTimestampingDatastore;
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher;
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher;
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher;
import org.grails.datastore.gorm.events.DomainEventListener;
import org.grails.datastore.gorm.multitenancy.MultiTenantEventListener;
import org.grails.datastore.gorm.utils.ClasspathEntityScanner;
import org.grails.datastore.mapping.config.Settings;
import org.grails.datastore.mapping.core.AbstractDatastore;
import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.core.DatastoreUtils;
import org.grails.datastore.mapping.core.Session;
import org.grails.datastore.mapping.core.connections.ConnectionSource;
import org.grails.datastore.mapping.core.connections.ConnectionSourceFactory;
import org.grails.datastore.mapping.core.connections.ConnectionSourceSettings;
import org.grails.datastore.mapping.core.connections.ConnectionSources;
import org.grails.datastore.mapping.core.connections.ConnectionSourcesInitializer;
import org.grails.datastore.mapping.core.connections.ConnectionSourcesProvider;
import org.grails.datastore.mapping.core.connections.ConnectionSourcesSupport;
import org.grails.datastore.mapping.core.connections.DefaultConnectionSource;
import org.grails.datastore.mapping.core.connections.InMemoryConnectionSources;
import org.grails.datastore.mapping.core.connections.SingleSessionCapableDatastore;
import org.grails.datastore.mapping.core.connections.SingletonConnectionSources;
import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings;
import org.grails.datastore.mapping.multitenancy.SchemaMultiTenantCapableDatastore;
import org.grails.datastore.mapping.multitenancy.TenantResolver;
import org.grails.datastore.mapping.simple.connections.SimpleMapConnectionSourceFactory;
import org.grails.datastore.mapping.transactions.DatastoreTransactionManager;
import org.grails.datastore.mapping.transactions.TransactionCapableDatastore;

/**
 * A simple implementation of the {@link org.grails.datastore.mapping.core.Datastore} interface that backs onto an in-memory map.
 * Mainly used for mocking and testing scenarios.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@SuppressWarnings("rawtypes")
public class SimpleMapDatastore extends AbstractDatastore implements Closeable, TransactionCapableDatastore, SingleSessionCapableDatastore, SchemaMultiTenantCapableDatastore<Map<String, Map>, ConnectionSourceSettings>, ConnectionSourcesProvider<Map<String, Map>, ConnectionSourceSettings>, AutoTimestampingDatastore, BeanFactoryAware {
    private final Map<String, Map> inmemoryData;
    private final TenantResolver tenantResolver;
    protected final GormEnhancer gormEnhancer;
    private final ConfigurableApplicationEventPublisher eventPublisher;
    private Map indices = new ConcurrentHashMap();
    private final Map<String, AtomicLong> lastIdentifiers = new ConcurrentHashMap<>();
    private final PlatformTransactionManager transactionManager;
    private final ConnectionSources<Map<String, Map>, ConnectionSourceSettings> connectionSources;
    private final MultiTenancySettings.MultiTenancyMode multiTenancyMode;
    protected final Map<String, SimpleMapDatastore> datastoresByConnectionSource = new LinkedHashMap<>();
    protected final boolean failOnError;
    private final SimpleMapQueryTail queryTail;
    private final AutoTimestampEventListener autoTimestampEventListener;
    private final JsonValueCodec jsonValueCodec = new JsonValueCodec(this::applicationBeanFactory);
    private volatile BeanFactory beanFactory;

    public SimpleMapDatastore(ConnectionSources<Map<String, Map>, ConnectionSourceSettings> connectionSources, MappingContext mappingContext, ConfigurableApplicationEventPublisher eventPublisher) {
        super(mappingContext);
        this.connectionSources = connectionSources;
        ConnectionSource<Map<String, Map>, ConnectionSourceSettings> defaultConnectionSource = connectionSources.getDefaultConnectionSource();
        this.inmemoryData = defaultConnectionSource.getSource();
        this.queryTail = SimpleMapQueryTail.create(defaultConnectionSource.getName(), defaultConnectionSource.getSettings().getQueryTail());
        DatastoreTransactionManager dtm = new DatastoreTransactionManager();
        dtm.setDatastore(this);
        this.transactionManager = dtm;
        MultiTenancySettings multiTenancy = defaultConnectionSource.getSettings().getMultiTenancy();
        this.multiTenancyMode = multiTenancy.getMode();
        this.tenantResolver = multiTenancy.getTenantResolver();
        PropertyResolver config = connectionSources.getBaseConfiguration();
        this.failOnError = config.getProperty(Settings.SETTING_FAIL_ON_ERROR, Boolean.class, false);
        // Created ahead of the datastores of the other connections, so that it stays the first one the shared mapping
        // context lists, as it was when only this datastore had a listener.
        this.autoTimestampEventListener = new AutoTimestampEventListener(this);
        if (!(connectionSources instanceof SingletonConnectionSources)) {

            Iterable<ConnectionSource<Map<String, Map>, ConnectionSourceSettings>> allConnectionSources = connectionSources.getAllConnectionSources();
            for (ConnectionSource<Map<String, Map>, ConnectionSourceSettings> connectionSource : allConnectionSources) {
                SingletonConnectionSources singletonConnectionSources = new SingletonConnectionSources(connectionSource, connectionSources.getBaseConfiguration());
                SimpleMapDatastore childDatastore;

                if (ConnectionSource.DEFAULT.equals(connectionSource.getName())) {
                    childDatastore = this;
                }
                else {
                    childDatastore = new SimpleMapDatastore(singletonConnectionSources, mappingContext, eventPublisher) {
                        @Override
                        protected GormEnhancer initialize(ConnectionSourceSettings settings) {
                            // The parent's enhancer serves this connection's entities, but the sessions of this
                            // connection publish their events with this datastore as the source, and only
                            // listeners of its own handle those.
                            registerEntityEventListeners(eventPublisher);
                            return null;
                        }

                        @Override
                        void openQueryTails() {
                            // The parent opens the capture of a child, once neither can fail to build.
                        }

                        @Override
                        public JsonValueCodec getJsonValueCodec() {
                            // The parent's codec, which finds the application's JsonMapper in the parent's bean factory.
                            return SimpleMapDatastore.this.getJsonValueCodec();
                        }
                    };
                }
                datastoresByConnectionSource.put(connectionSource.getName(), childDatastore);
            }
        }
        this.eventPublisher = eventPublisher;
        this.gormEnhancer = initialize(defaultConnectionSource.getSettings());
        openQueryTails();
    }

    public SimpleMapDatastore(ConnectionSources<Map<String, Map>, ConnectionSourceSettings> connectionSources, ConfigurableApplicationEventPublisher eventPublisher, Class... classes) {
        this(connectionSources, createMappingContext(connectionSources, classes), eventPublisher);
    }

    public SimpleMapDatastore(PropertyResolver configuration, ConfigurableApplicationEventPublisher eventPublisher, Class... classes) {
        this(ConnectionSourcesInitializer.create(new SimpleMapConnectionSourceFactory(), configuration), eventPublisher, classes);
    }

    public SimpleMapDatastore() {
        this(DatastoreUtils.createPropertyResolver(null), new DefaultApplicationEventPublisher());
    }

    public SimpleMapDatastore(final Iterable<String> dataSourceNames, Class... classes) {
        this(createMultipleDataSources(dataSourceNames, DatastoreUtils.createPropertyResolver(null)), new DefaultApplicationEventPublisher(), classes);
    }

    public SimpleMapDatastore(Class... classes) {
        this(DatastoreUtils.createPropertyResolver(null), new DefaultApplicationEventPublisher(), classes);
    }

    public SimpleMapDatastore(PropertyResolver configuration, final Iterable<String> dataSourceNames, Class... classes) {
        this(createMultipleDataSources(dataSourceNames, configuration), new DefaultApplicationEventPublisher(), classes);
    }

    public SimpleMapDatastore(PropertyResolver configuration, final Iterable<String> dataSourceNames, Package... packages) {
        this(createMultipleDataSources(dataSourceNames, configuration), new DefaultApplicationEventPublisher(), new ClasspathEntityScanner().scan(packages));
    }

    public SimpleMapDatastore(Map configuration, final Iterable<String> dataSourceNames, Package... packages) {
        this(createMultipleDataSources(dataSourceNames, DatastoreUtils.createPropertyResolver(configuration)), new DefaultApplicationEventPublisher(), new ClasspathEntityScanner().scan(packages));
    }

    public SimpleMapDatastore(Map configuration, Package... packages) {
        this(DatastoreUtils.createPropertyResolver(configuration), new DefaultApplicationEventPublisher(), new ClasspathEntityScanner().scan(packages));
    }

    public SimpleMapDatastore(PropertyResolver configuration, final Iterable<String> dataSourceNames, Package packageToScan) {
        this(createMultipleDataSources(dataSourceNames, configuration), new DefaultApplicationEventPublisher(), new ClasspathEntityScanner().scan(packageToScan));
    }

    /**
     * Creates a map based datastore backing onto the specified map
     *
     * @param datastore The datastore to back on to
     * @param ctx the application context
     */
    @Deprecated
    public SimpleMapDatastore(Map<String, Map> datastore, ConfigurableApplicationContext ctx) {
        this(new SingletonConnectionSources<>(new DefaultConnectionSource<>(ConnectionSource.DEFAULT, datastore, new ConnectionSourceSettings()), DatastoreUtils.createPropertyResolver(null)), new ConfigurableApplicationContextEventPublisher(ctx));
        setApplicationContext(ctx);
    }

    private static PropertyResolver getConfiguration(ConfigurableApplicationContext ctx) {
        PropertyResolver propertyResolver;
        try {
            propertyResolver = ctx.getBean(PropertyResolver.class);
        } catch (Exception e) {
            propertyResolver = DatastoreUtils.createPropertyResolver(null);
        }
        return propertyResolver;
    }

    @Deprecated
    public SimpleMapDatastore(ConfigurableApplicationContext ctx) {
        this(getConfiguration(ctx), new ConfigurableApplicationContextEventPublisher(ctx));
        setApplicationContext(ctx);
    }

    /**
     * Creates a map based datastore for the specified mapping context
     *
     * @param mappingContext The mapping context
     */
    @Deprecated
    public SimpleMapDatastore(MappingContext mappingContext, ConfigurableApplicationContext ctx) {
        this(ConnectionSourcesInitializer.create(new SimpleMapConnectionSourceFactory(), DatastoreUtils.createPropertyResolver(null)), mappingContext, new ConfigurableApplicationContextEventPublisher(ctx));
    }

    protected static KeyValueMappingContext createMappingContext(ConnectionSources<Map<String, Map>, ConnectionSourceSettings> connectionSources, Class... classes) {
        KeyValueMappingContext ctx = new KeyValueMappingContext("test", connectionSources.getDefaultConnectionSource().getSettings());
        ctx.addPersistentEntities(classes);
        return ctx;
    }

    protected static InMemoryConnectionSources<Map<String, Map>, ConnectionSourceSettings> createMultipleDataSources(final Iterable<String> dataSourceNames, PropertyResolver propertyResolver) {
        SimpleMapConnectionSourceFactory simpleMapConnectionSourceFactory = new SimpleMapConnectionSourceFactory();
        return new InMemoryConnectionSources<>(
                simpleMapConnectionSourceFactory.create(ConnectionSource.DEFAULT, propertyResolver),
                simpleMapConnectionSourceFactory,
                propertyResolver
        ) {
            @Override
            protected Iterable<String> getConnectionSourceNames(ConnectionSourceFactory<Map<String, Map>, ConnectionSourceSettings> connectionSourceFactory, PropertyResolver configuration) {
                return dataSourceNames;
            }
        };
    }

    protected GormEnhancer initialize(ConnectionSourceSettings settings) {
        registerEventListeners(this.eventPublisher);

        this.mappingContext.addMappingContextListener(new MappingContext.Listener() {
            @Override
            public void persistentEntityAdded(PersistentEntity entity) {
                gormEnhancer.registerEntity(entity);
            }
        });

        return new GormEnhancer(this, transactionManager, settings) {

            @Override
            protected <D> GormStaticApi<D> getStaticApi(Class<D> cls, String qualifier) {
                SimpleMapDatastore datastore = getDatastoreForQualifier(cls, qualifier);
                return new GormStaticApi<>(cls, datastore, createDynamicFinders(datastore), datastore.getTransactionManager());
            }

            @Override
            protected <D> GormValidationApi<D> getValidationApi(Class<D> cls, String qualifier) {
                SimpleMapDatastore datastore = getDatastoreForQualifier(cls, qualifier);
                return new GormValidationApi<>(cls, datastore);
            }

            @Override
            protected <D> GormInstanceApi<D> getInstanceApi(Class<D> cls, String qualifier) {
                SimpleMapDatastore datastore = getDatastoreForQualifier(cls, qualifier);
                GormInstanceApi<D> instanceApi = new GormInstanceApi<>(cls, datastore);
                instanceApi.setFailOnError(failOnError);
                return instanceApi;
            }

            private <D> SimpleMapDatastore getDatastoreForQualifier(Class<D> cls, String qualifier) {
                String defaultConnectionSourceName = ConnectionSourcesSupport.getDefaultConnectionSourceName(getMappingContext().getPersistentEntity(cls.getName()));
                boolean isDefaultQualifier = qualifier.equals(ConnectionSource.DEFAULT);
                if (isDefaultQualifier && defaultConnectionSourceName.equals(ConnectionSource.DEFAULT)) {
                    return SimpleMapDatastore.this;
                }
                else {
                    if (isDefaultQualifier) {
                        qualifier = defaultConnectionSourceName;
                    }
                    ConnectionSource<Map<String, Map>, ConnectionSourceSettings> connectionSource = connectionSources.getConnectionSource(qualifier);
                    if (connectionSource == null) {
                        throw new ConfigurationException("Invalid connection [" + defaultConnectionSourceName + "] configured for class [" + cls + "]");
                    }
                    return SimpleMapDatastore.this.datastoresByConnectionSource.get(qualifier);
                }
            }
        };
    }

    protected void registerEventListeners(ConfigurableApplicationEventPublisher eventPublisher) {
        registerEntityEventListeners(eventPublisher);
        if (multiTenancyMode == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            eventPublisher.addApplicationListener(new MultiTenantEventListener(this));
        }
    }

    /**
     * Registers the listeners that run the domain class events and set the timestamps of the entities saved through
     * this datastore. The datastore of another connection, or of a schema, registers only these: the tenant of a
     * discriminator column is bound for the datastore of the default connection, and a tenant filter of its own
     * would not see it.
     *
     * @param eventPublisher The publisher of this datastore's events
     * @since 9.0
     */
    protected void registerEntityEventListeners(ConfigurableApplicationEventPublisher eventPublisher) {
        eventPublisher.addApplicationListener(new DomainEventListener(this));
        eventPublisher.addApplicationListener(autoTimestampEventListener);
    }

    public Map getIndices() {
        return indices;
    }

    @Override
    protected Session createSession(PropertyResolver connectionDetails) {
        return new SimpleMapSession(this, getMappingContext(), eventPublisher);
    }

    @Override
    public ApplicationEventPublisher getApplicationEventPublisher() {
        return this.eventPublisher;
    }

    @Override
    public AutoTimestampEventListener getAutoTimestampEventListener() {
        return autoTimestampEventListener;
    }

    /**
     * @return the query-tail capture of this datastore's connection source, or null when capture is not enabled
     * @since 9.0
     */
    public SimpleMapQueryTail getQueryTail() {
        return queryTail;
    }

    public Map<String, Map> getBackingMap() {
        return inmemoryData;
    }

    /**
     * The codec that writes the value of a property stored as JSON to the document an entry of this datastore
     * holds, and reads it back. It writes and reads with the application's {@code JsonMapper} when this datastore is
     * a bean of an application, or publishes its events to an application context, and with a mapper of its own
     * otherwise. It is kept, with the serializers its mapper builds, for the life of the datastore, and the datastores
     * of the other connections and schemas use it too.
     *
     * @return the codec of this datastore
     * @since 10.0.0
     */
    public JsonValueCodec getJsonValueCodec() {
        return jsonValueCodec;
    }

    /**
     * Receives the bean factory of the application this datastore is a bean of, in which the values of properties
     * stored as JSON find the application's {@code JsonMapper}.
     *
     * @param beanFactory the bean factory
     * @since 10.0.0
     */
    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        this.beanFactory = beanFactory;
    }

    /**
     * The bean factory to find the application's {@code JsonMapper} in: the one this datastore is a bean of, or else
     * the application context its event publisher publishes to, or {@code null}.
     */
    private BeanFactory applicationBeanFactory() {
        BeanFactory factory = beanFactory;
        if (factory == null && eventPublisher instanceof ConfigurableApplicationContextEventPublisher publisher) {
            factory = publisher.getApplicationContext();
        }
        return factory;
    }

    public void clearData() {
        inmemoryData.clear();
        indices.clear();
        lastIdentifiers.clear();
    }

    /**
     * Hands out the next generated identifier for the given family. The count is shared by every
     * session of this datastore, so an identifier is not handed out twice by sessions open at the
     * same time, whose inserts are not yet written, or reused after a delete. It continues from the
     * family's size when that is higher, as when entries are put in the backing map directly, and
     * starts again once {@link #clearData()} empties the datastore.
     *
     * @param family the family of the root entity the identifier is for
     * @return the identifier
     */
    public long nextIdentifier(String family) {
        Map entries = inmemoryData.get(family);
        long size = entries != null ? entries.size() : 0;
        return lastIdentifiers.computeIfAbsent(family, f -> new AtomicLong())
                .updateAndGet(last -> Math.max(last, size) + 1);
    }

    @Override
    public PlatformTransactionManager getTransactionManager() {
        return this.transactionManager;
    }

    @Override
    public ConnectionSources<Map<String, Map>, ConnectionSourceSettings> getConnectionSources() {
        return this.connectionSources;
    }

    @Override
    public MultiTenancySettings.MultiTenancyMode getMultiTenancyMode() {
        return this.multiTenancyMode == MultiTenancySettings.MultiTenancyMode.SCHEMA ? MultiTenancySettings.MultiTenancyMode.DATABASE : this.multiTenancyMode;
    }

    @Override
    public TenantResolver getTenantResolver() {
        return this.tenantResolver;
    }

    @Override
    public Datastore getDatastoreForTenantId(Serializable tenantId) {
        if (multiTenancyMode == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            return this;
        }
        if (tenantId != null) {
            return getDatastoreForConnection(tenantId.toString());
        }
        return this;
    }

    @Override
    public <T1> T1 withNewSession(Serializable tenantId, Closure<T1> callable) {
        Datastore datastore = getDatastoreForTenantId(tenantId);
        org.grails.datastore.mapping.core.Session session = datastore.connect();
        try {
            DatastoreUtils.bindNewSession(session);
            return callable.call(session);
        }
        finally {
            DatastoreUtils.unbindSession(session);
        }
    }

    @Override
    public Datastore getDatastoreForConnection(String connectionName) {

        SimpleMapDatastore childDatastore = datastoresByConnectionSource.get(connectionName);
        if (childDatastore != null) {
            return childDatastore;
        }
        // A leaf datastore (one created for a single connection/tenant, e.g. a per-tenant child)
        // has no children of its own, but it IS the datastore for its own connection. Resolving its
        // own name to itself keeps nested tenant resolution idempotent: an API already bound to the
        // tenant's datastore can still be wrapped in Tenants.withId(tenantId) without failing. This
        // mirrors ChildHibernateDatastore, which delegates the same lookup back through its parent.
        if (connectionName != null &&
                connectionName.equals(connectionSources.getDefaultConnectionSource().getName())) {
            return this;
        }
        throw new ConfigurationException("No datastore found for connection named [" + connectionName + "]");
    }

    @Override
    public void close() throws IOException {
        try {
            destroy();
        } catch (Exception e) {
            throw new IOException(e);
        } finally {
            closeQueryTails();
        }
        gormEnhancer.close();
    }

    /**
     * Opens the query-tail captures of this datastore and of the datastores of its other connection sources, once it
     * is built, so that one that fails to build leaves every capture file as it was. The datastore of another
     * connection source it is built with leaves its capture to it, which opens it along with its own.
     */
    void openQueryTails() {
        for (SimpleMapDatastore child : datastoresByConnectionSource.values()) {
            if (child != this && child.queryTail != null) {
                child.queryTail.open();
            }
        }
        if (queryTail != null) {
            queryTail.open();
        }
    }

    /**
     * Closes the query-tail captures of this datastore and of the datastores of its other connection sources,
     * which close with it.
     */
    private void closeQueryTails() {
        for (SimpleMapDatastore child : datastoresByConnectionSource.values()) {
            if (child != this && child.queryTail != null) {
                child.queryTail.close();
            }
        }
        if (queryTail != null) {
            queryTail.close();
        }
    }

    @Override
    public void addTenantForSchema(String schemaName) {
        ConnectionSource<Map<String, Map>, ConnectionSourceSettings> connectionSource = this.connectionSources.addConnectionSource(schemaName, Collections.<String, Object>emptyMap());
        SingletonConnectionSources singletonConnectionSources = new SingletonConnectionSources(connectionSource, connectionSources.getBaseConfiguration());
        SimpleMapDatastore childDatastore;

        if (ConnectionSource.DEFAULT.equals(connectionSource.getName())) {
            childDatastore = this;
        }
        else {
            childDatastore = new SimpleMapDatastore(singletonConnectionSources, mappingContext, eventPublisher) {
                @Override
                protected GormEnhancer initialize(ConnectionSourceSettings settings) {
                    // As for a connection's datastore, the schema's sessions publish their events with this
                    // datastore as the source.
                    registerEntityEventListeners(eventPublisher);
                    return null;
                }

                @Override
                public JsonValueCodec getJsonValueCodec() {
                    return SimpleMapDatastore.this.getJsonValueCodec();
                }
            };
        }
        datastoresByConnectionSource.put(connectionSource.getName(), childDatastore);

        for (PersistentEntity persistentEntity : mappingContext.getPersistentEntities()) {
            gormEnhancer.registerEntity(persistentEntity);
        }
    }
}
