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
package org.grails.orm.hibernate;

// Multi-datasource support currently uses a parent-child datastore map and child datastore instances.
// A future major release can replace this with a single CompositeDatastore approach.

import java.io.Closeable;
import java.io.IOException;
import java.io.Serializable;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.sql.DataSource;

import groovy.lang.Closure;

import jakarta.annotation.Nullable;
import jakarta.annotation.PreDestroy;

import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.cfg.Environment;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.integrator.spi.Integrator;
import org.hibernate.integrator.spi.IntegratorService;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.tool.schema.Action;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceAware;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.core.env.PropertyResolver;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ReflectionUtils;

import grails.gorm.multitenancy.Tenants;
import org.grails.datastore.gorm.GormRegistry;
import org.grails.datastore.gorm.events.AutoTimestampEventListener;
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory;
import org.grails.datastore.gorm.events.AutoTimestampingDatastore;
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher;
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher;
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher;
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory;
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSource;
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory;
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettings;
import org.grails.datastore.gorm.jdbc.schema.DefaultSchemaHandler;
import org.grails.datastore.gorm.jdbc.schema.SchemaHandler;
import org.grails.datastore.gorm.utils.ClasspathEntityScanner;
import org.grails.datastore.gorm.validation.constraints.MappingContextAwareConstraintFactory;
import org.grails.datastore.gorm.validation.constraints.builtin.UniqueConstraint;
import org.grails.datastore.gorm.validation.constraints.registry.ConstraintRegistry;
import org.grails.datastore.gorm.validation.registry.support.ValidatorRegistries;
import org.grails.datastore.mapping.core.AbstractDatastore;
import org.grails.datastore.mapping.core.ConnectionNotFoundException;
import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.core.DatastoreAware;
import org.grails.datastore.mapping.core.DatastoreUtils;
import org.grails.datastore.mapping.core.Session;
import org.grails.datastore.mapping.core.connections.ConnectionSource;
import org.grails.datastore.mapping.core.connections.ConnectionSourceFactory;
import org.grails.datastore.mapping.core.connections.ConnectionSources;
import org.grails.datastore.mapping.core.connections.ConnectionSourcesInitializer;
import org.grails.datastore.mapping.core.connections.DefaultConnectionSource;
import org.grails.datastore.mapping.core.connections.MultipleConnectionSourceCapableDatastore;
import org.grails.datastore.mapping.core.connections.SingletonConnectionSources;
import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.engine.event.DatastoreInitializedEvent;
import org.grails.datastore.mapping.model.DatastoreConfigurationException;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.config.GormProperties;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.ToMany;
import org.grails.datastore.mapping.multitenancy.AllTenantsResolver;
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings;
import org.grails.datastore.mapping.multitenancy.SchemaMultiTenantCapableDatastore;
import org.grails.datastore.mapping.multitenancy.TenantResolver;
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException;
import org.grails.datastore.mapping.multitenancy.resolvers.FixedTenantResolver;
import org.grails.datastore.mapping.transactions.TransactionCapableDatastore;
import org.grails.datastore.mapping.validation.ValidatorRegistry;
import org.grails.orm.hibernate.cfg.BackgroundSessionFactory;
import org.grails.orm.hibernate.cfg.HibernateMappingContext;
import org.grails.orm.hibernate.cfg.Settings;
import org.grails.orm.hibernate.connections.HibernateConnectionSource;
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory;
import org.grails.orm.hibernate.connections.HibernateConnectionSourceSettings;
import org.grails.orm.hibernate.event.listener.HibernateEventListener;
import org.grails.orm.hibernate.multitenancy.MultiTenantCollectionEventListener;
import org.grails.orm.hibernate.multitenancy.MultiTenantEventListener;
import org.grails.orm.hibernate.query.HibernateQueryArgument;
import org.grails.orm.hibernate.support.ClosureEventTriggeringInterceptor;

/**
 * Datastore implementation that uses a Hibernate SessionFactory underneath.
 *
 * @author Graeme Rocher
 * @since 2.0
 */
@SuppressWarnings({
    "PMD.CloseResource",
    "PMD.DataflowAnomalyAnalysis",
    "PMD.ConstructorCallsOverridableMethod",
    "PMD.AvoidFieldNameMatchingMethodName"
})
public class HibernateDatastore extends AbstractDatastore
        implements ApplicationContextAware,
                Settings,
                SchemaMultiTenantCapableDatastore<SessionFactory, HibernateConnectionSourceSettings>,
                TransactionCapableDatastore,
                Closeable,
                MessageSourceAware,
                MultipleConnectionSourceCapableDatastore,
                AutoTimestampingDatastore,
                SmartInitializingSingleton {
    private static final Logger LOG = LoggerFactory.getLogger(HibernateDatastore.class);

    /**
     * Set while the current tenant is resolved for the tenant filter, so that a query the tenant resolver runs on an
     * entity that is not multi-tenant does not resolve the tenant again.
     */
    private static final ThreadLocal<Boolean> RESOLVING_TENANT = new ThreadLocal<>();

    /** @deprecated Use {@link HibernateQueryArgument#CONFIG_CACHE_QUERIES} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String CONFIG_PROPERTY_CACHE_QUERIES = HibernateQueryArgument.CONFIG_CACHE_QUERIES.value();

    /** @deprecated Use {@link HibernateQueryArgument#CONFIG_OSIV_READONLY} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String CONFIG_PROPERTY_OSIV_READONLY = HibernateQueryArgument.CONFIG_OSIV_READONLY.value();

    /** @deprecated Use {@link HibernateQueryArgument#CONFIG_PASS_READONLY} */
    @Deprecated(since = "8.0", forRemoval = true)
    public static final String CONFIG_PROPERTY_PASS_READONLY_TO_HIBERNATE =
            HibernateQueryArgument.CONFIG_PASS_READONLY.value();

    /** The session factory. */
    public static final String INFORMATION_SCHEMA = "INFORMATION_SCHEMA";
    public static final String PUBLIC_SCHEMA = "PUBLIC";

    protected SessionFactory sessionFactory;

    /** The hibernate template. */
    protected IHibernateTemplate hibernateTemplate;

    /** The instance API helper. */
    protected InstanceApiHelper instanceApiHelper;

    /** The connection sources. */
    protected final ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> connectionSources;

    /** The default flush mode. */
    protected final FlushMode defaultFlushMode;

    /** The multi tenant mode. */
    protected final MultiTenancySettings.MultiTenancyMode multiTenantMode;

    /** The schema handler. */
    protected final SchemaHandler schemaHandler;

    /** The event triggering interceptor. */
    protected final HibernateEventListener eventTriggeringInterceptor;

    /** The auto timestamp event listener. */
    protected final AutoTimestampEventListener autoTimestampEventListener;

    /** Creates the auto timestamp event listener of this datastore and of the datastore of each other connection. */
    protected final AutoTimestampEventListenerFactory autoTimestampEventListenerFactory;

    /** The osiv read only. */
    protected final boolean osivReadOnly;

    /** The pass read only to hibernate. */
    protected final boolean passReadOnlyToHibernate;

    /** The is cache queries. */
    protected final boolean isCacheQueries;

    /** The fail on error. */
    protected final boolean failOnError;

    /** The mark dirty. */
    protected final boolean markDirty;

    /** The data source name. */
    protected final String dataSourceName;

    /** The tenant resolver. */
    protected final TenantResolver tenantResolver;

    protected boolean destroyed;

    protected final GrailsHibernateTransactionManager transactionManager;
    protected final ConfigurableApplicationEventPublisher eventPublisher;
    protected final HibernateGormEnhancer gormEnhancer;
    protected final Map<String, HibernateDatastore> datastoresByConnectionSource = Collections.synchronizedMap(new LinkedHashMap<>());
    private final List<ConnectionSource<SessionFactory, HibernateConnectionSourceSettings>> schemaTenantConnectionSources = new CopyOnWriteArrayList<>();
    private final Map<PersistentEntity, Boolean> multiTenantCollections = new ConcurrentHashMap<>();
    protected final Metadata metadata;
    protected final org.grails.orm.hibernate.proxy.GrailsBytecodeProvider bytecodeProvider;

    /**
     * Create a new HibernateDatastore for the given connection sources and mapping context
     *
     * @param connectionSources The {@link ConnectionSources} instance
     * @param mappingContext The {@link MappingContext} instance
     * @param eventPublisher The {@link ConfigurableApplicationEventPublisher} instance
     */
    public HibernateDatastore(
            final ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> connectionSources,
            final HibernateMappingContext mappingContext,
            final ConfigurableApplicationEventPublisher eventPublisher) {
        this(connectionSources, mappingContext, eventPublisher, (SessionFactory) null);
    }

    /**
     * Create a new HibernateDatastore for the given connection sources and mapping context, whose auto timestamp
     * event listener, and that of the datastore of each other connection, the given factory creates
     *
     * @param connectionSources The {@link ConnectionSources} instance
     * @param mappingContext The {@link MappingContext} instance
     * @param eventPublisher The {@link ConfigurableApplicationEventPublisher} instance
     * @param autoTimestampEventListenerFactory The factory of the auto timestamp event listeners, or {@code null} for
     * a {@link DefaultAutoTimestampEventListenerFactory}
     * @since 10.0
     */
    public HibernateDatastore(
            final ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> connectionSources,
            final HibernateMappingContext mappingContext,
            final ConfigurableApplicationEventPublisher eventPublisher,
            final AutoTimestampEventListenerFactory autoTimestampEventListenerFactory) {
        this(connectionSources, mappingContext, eventPublisher, null, autoTimestampEventListenerFactory);
    }

    protected HibernateDatastore(
            ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> connectionSources,
            HibernateMappingContext mappingContext,
            ConfigurableApplicationEventPublisher eventPublisher,
            SessionFactory sessionFactory) {
        this(connectionSources, mappingContext, eventPublisher, sessionFactory, null);
    }

    /**
     * @param autoTimestampEventListenerFactory The factory of the auto timestamp event listeners, or {@code null} for
     * a {@link DefaultAutoTimestampEventListenerFactory}
     * @since 10.0
     */
    protected HibernateDatastore(
            ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> connectionSources,
            HibernateMappingContext mappingContext,
            ConfigurableApplicationEventPublisher eventPublisher,
            SessionFactory sessionFactory,
            AutoTimestampEventListenerFactory autoTimestampEventListenerFactory) {
        super(mappingContext, connectionSources.getBaseConfiguration(), null);
        this.connectionSources = connectionSources;
        this.autoTimestampEventListenerFactory = autoTimestampEventListenerFactory != null ?
                autoTimestampEventListenerFactory : new DefaultAutoTimestampEventListenerFactory();
        final HibernateConnectionSource defaultConnectionSource =
                (HibernateConnectionSource) connectionSources.getDefaultConnectionSource();
        
        ConnectionSourceFactory<SessionFactory, HibernateConnectionSourceSettings> factory = connectionSources.getFactory();
        if (factory instanceof HibernateConnectionSourceFactory hibernateConnectionSourceFactory) {
            this.bytecodeProvider = hibernateConnectionSourceFactory.getBytecodeProvider();
        } else {
            this.bytecodeProvider = new org.grails.orm.hibernate.proxy.GrailsBytecodeProvider();
        }
        
        this.dataSourceName = ConnectionSource.DEFAULT;
        this.sessionFactory = sessionFactory != null ? sessionFactory : defaultConnectionSource.getSource();
        
        HibernateConnectionSourceSettings settings = defaultConnectionSource.getSettings();
        HibernateConnectionSourceSettings.HibernateSettings hibernateSettings = settings.getHibernate();
        this.osivReadOnly = hibernateSettings.getOsiv().isReadonly();
        this.passReadOnlyToHibernate = hibernateSettings.isReadOnly();
        Boolean cacheQueries = hibernateSettings.getCache().getQueries();
        this.isCacheQueries = cacheQueries != null && cacheQueries;
        this.failOnError = settings.isFailOnError();
        Boolean markDirty = settings.getMarkDirty();
        this.markDirty = markDirty != null && markDirty;
        this.defaultFlushMode = FlushMode.valueOf(hibernateSettings.getFlush().getMode().name());
        
        MultiTenancySettings multiTenancySettings = settings.getMultiTenancy();
        final TenantResolver multiTenantResolver = multiTenancySettings.getTenantResolver();
        this.multiTenantMode = multiTenancySettings.getMode();
        
        Class<? extends SchemaHandler> schemaHandlerClass = settings.getDataSource().getSchemaHandler();
        this.schemaHandler = BeanUtils.instantiateClass(schemaHandlerClass);
        this.tenantResolver = multiTenantResolver;
        if (multiTenantResolver instanceof DatastoreAware) {
            ((DatastoreAware) multiTenantResolver).setDatastore(this);
        }

        this.metadata = getMetadataInternal();

        this.transactionManager = new GrailsHibernateTransactionManager(
                defaultConnectionSource.getSource(), defaultConnectionSource.getDataSource(), defaultFlushMode);
        this.eventPublisher = eventPublisher;
        this.eventTriggeringInterceptor = new HibernateEventListener(this);
        this.autoTimestampEventListener = Objects.requireNonNull(
                this.autoTimestampEventListenerFactory.createAutoTimestampEventListener(this),
                "The AutoTimestampEventListenerFactory of the datastore created no listener");

        ClosureEventTriggeringInterceptor interceptor = hibernateSettings.getEventTriggeringInterceptor();
        interceptor.setDatastore(this);
        interceptor.setEventPublisher(eventPublisher);
        registerEventListeners(this.eventPublisher);
        registerTenantFilterListeners();
        configureValidatorRegistry(mappingContext);
        this.mappingContext.addMappingContextListener(new MappingContext.Listener() {
            @Override
            public void persistentEntityAdded(PersistentEntity entity) {
                if (gormEnhancer != null) {
                    gormEnhancer.registerEntity(entity);
                }
            }
        });
        initializeConverters(this.mappingContext);

        if (!(connectionSources instanceof SingletonConnectionSources)) {
            final HibernateDatastore parent = this;
            Iterable<ConnectionSource<SessionFactory, HibernateConnectionSourceSettings>> allConnectionSources =
                    connectionSources.getAllConnectionSources();
            for (ConnectionSource<SessionFactory, HibernateConnectionSourceSettings> connectionSource :
                    allConnectionSources) {
                SingletonConnectionSources<SessionFactory, HibernateConnectionSourceSettings>
                        singletonConnectionSources = new SingletonConnectionSources<>(
                                connectionSource, connectionSources.getBaseConfiguration());
                HibernateDatastore childDatastore;

                if (ConnectionSource.DEFAULT.equals(connectionSource.getName())) {
                    childDatastore = this;
                } else {
                    childDatastore = createChildDatastore(mappingContext, eventPublisher, parent, singletonConnectionSources);
                }
                datastoresByConnectionSource.put(connectionSource.getName(), childDatastore);
            }

            connectionSources.addListener(connectionSource -> {
                SingletonConnectionSources<SessionFactory, HibernateConnectionSourceSettings>
                        singletonConnectionSources = new SingletonConnectionSources<>(
                                connectionSource, connectionSources.getBaseConfiguration());
                HibernateDatastore childDatastore = createChildDatastore(mappingContext, eventPublisher, parent, singletonConnectionSources);
                datastoresByConnectionSource.put(connectionSource.getName(), childDatastore);
                registerAllEntitiesWithEnhancer();
            });

            if (multiTenantMode == MultiTenancySettings.MultiTenancyMode.SCHEMA) {
                if (this.tenantResolver instanceof AllTenantsResolver allTenantsResolver) {
                    Iterable<Serializable> tenantIds = allTenantsResolver.resolveTenantIds();
                    for (Serializable tenantId : tenantIds) {
                        addTenantForSchemaInternal(tenantId.toString());
                    }
                } else {
                    Collection<String> allSchemas = schemaHandler.resolveSchemaNames(defaultConnectionSource.getDataSource());
                    for (String schema : allSchemas) {
                        addTenantForSchemaInternal(schema);
                    }
                }
            }
        }

        this.gormEnhancer = initialize();
    }

    private HibernateDatastore createChildDatastore(
            HibernateMappingContext mappingContext,
            ConfigurableApplicationEventPublisher eventPublisher,
            HibernateDatastore parent,
            SingletonConnectionSources<SessionFactory, HibernateConnectionSourceSettings> singletonConnectionSources) {
        return new ChildHibernateDatastore(parent, singletonConnectionSources, mappingContext, eventPublisher);
    }

    public HibernateDatastore(
            PropertyResolver configuration,
            HibernateConnectionSourceFactory connectionSourceFactory,
            ConfigurableApplicationEventPublisher eventPublisher) {
        this(configuration, connectionSourceFactory, eventPublisher, (AutoTimestampEventListenerFactory) null);
    }

    /**
     * Create a new HibernateDatastore for the given configuration, whose auto timestamp event listener, and that of
     * the datastore of each other connection, the given factory creates
     *
     * @param configuration The configuration
     * @param connectionSourceFactory The {@link HibernateConnectionSourceFactory} instance
     * @param eventPublisher The {@link ConfigurableApplicationEventPublisher} instance
     * @param autoTimestampEventListenerFactory The factory of the auto timestamp event listeners, or {@code null} for
     * a {@link DefaultAutoTimestampEventListenerFactory}
     * @since 10.0
     */
    public HibernateDatastore(
            PropertyResolver configuration,
            HibernateConnectionSourceFactory connectionSourceFactory,
            ConfigurableApplicationEventPublisher eventPublisher,
            AutoTimestampEventListenerFactory autoTimestampEventListenerFactory) {
        this(
                ConnectionSourcesInitializer.create(
                        connectionSourceFactory,
                        DatastoreUtils.preparePropertyResolver(configuration, "dataSource", "hibernate", "grails")),
                connectionSourceFactory.getMappingContext(),
                eventPublisher,
                autoTimestampEventListenerFactory);
    }

    public HibernateDatastore(
            PropertyResolver configuration, HibernateConnectionSourceFactory connectionSourceFactory) {
        this(
                ConnectionSourcesInitializer.create(
                        connectionSourceFactory,
                        DatastoreUtils.preparePropertyResolver(configuration, "dataSource", "hibernate", "grails")),
                connectionSourceFactory.getMappingContext(),
                new DefaultApplicationEventPublisher());
    }

    public HibernateDatastore(
            PropertyResolver configuration, ConfigurableApplicationEventPublisher eventPublisher, Class<?>... classes) {
        this(configuration, new HibernateConnectionSourceFactory(classes), eventPublisher);
    }

    public HibernateDatastore(
            DataSource dataSource,
            PropertyResolver configuration,
            ConfigurableApplicationEventPublisher eventPublisher,
            Class<?>... classes) {
        this(configuration, createConnectionFactoryForDataSource(dataSource, classes), eventPublisher);
    }

    /**
     * Create a new HibernateDatastore whose default data source is the given one, and whose auto timestamp event
     * listener, and that of the datastore of each other connection, the given factory creates
     *
     * @param dataSource The {@link DataSource} of the default connection
     * @param configuration The configuration
     * @param eventPublisher The {@link ConfigurableApplicationEventPublisher} instance
     * @param autoTimestampEventListenerFactory The factory of the auto timestamp event listeners, or {@code null} for
     * a {@link DefaultAutoTimestampEventListenerFactory}
     * @param classes The persistent classes
     * @since 10.0
     */
    public HibernateDatastore(
            DataSource dataSource,
            PropertyResolver configuration,
            ConfigurableApplicationEventPublisher eventPublisher,
            AutoTimestampEventListenerFactory autoTimestampEventListenerFactory,
            Class<?>... classes) {
        this(configuration, createConnectionFactoryForDataSource(dataSource, classes), eventPublisher,
                autoTimestampEventListenerFactory);
    }

    public HibernateDatastore(
            PropertyResolver configuration,
            ConfigurableApplicationEventPublisher eventPublisher,
            Package... packagesToScan) {
        this(configuration, eventPublisher, new ClasspathEntityScanner().scan(packagesToScan));
    }

    public HibernateDatastore(
            DataSource dataSource,
            PropertyResolver configuration,
            ConfigurableApplicationEventPublisher eventPublisher,
            Package... packagesToScan) {
        this(dataSource, configuration, eventPublisher, new ClasspathEntityScanner().scan(packagesToScan));
    }

    public HibernateDatastore(PropertyResolver configuration, Class<?>... classes) {
        this(configuration, new HibernateConnectionSourceFactory(classes));
    }

    public HibernateDatastore(PropertyResolver configuration, Package... packagesToScan) {
        this(configuration, new ClasspathEntityScanner().scan(packagesToScan));
    }

    public HibernateDatastore(Map<String, Object> configuration, Class<?>... classes) {
        this(DatastoreUtils.createPropertyResolver(configuration), new HibernateConnectionSourceFactory(classes));
    }

    public HibernateDatastore(Map<String, Object> configuration, Package... packagesToScan) {
        this(DatastoreUtils.createPropertyResolver(configuration), packagesToScan);
    }

    public HibernateDatastore(Class<?>... classes) {
        this(
                DatastoreUtils.createPropertyResolver(
                        Collections.singletonMap(Settings.SETTING_DB_CREATE, "create-drop")),
                new HibernateConnectionSourceFactory(classes));
    }

    public HibernateDatastore(Package... packagesToScan) {
        this(new ClasspathEntityScanner().scan(packagesToScan));
    }

    public HibernateDatastore(Package packageToScan) {
        this(new ClasspathEntityScanner().scan(packageToScan));
    }

    @SuppressWarnings("PMD.NullAssignment")
    protected HibernateDatastore(
            MappingContext mappingContext,
            SessionFactory sessionFactory,
            PropertyResolver config,
            ApplicationContext applicationContext,
            String dataSourceName) {
        super(mappingContext, config, (ConfigurableApplicationContext) applicationContext);
        this.connectionSources = new SingletonConnectionSources<>(
                new HibernateConnectionSource(dataSourceName, sessionFactory, null, null), config);
        this.sessionFactory = sessionFactory;
        this.dataSourceName = dataSourceName;
        this.bytecodeProvider = new org.grails.orm.hibernate.proxy.GrailsBytecodeProvider();
        initializeConverters(mappingContext);
        if (applicationContext != null) {
            setApplicationContext(applicationContext);
        }

        this.osivReadOnly =
                config.getProperty(HibernateQueryArgument.CONFIG_OSIV_READONLY.value(), Boolean.class, false);
        this.passReadOnlyToHibernate =
                config.getProperty(HibernateQueryArgument.CONFIG_PASS_READONLY.value(), Boolean.class, false);
        this.isCacheQueries =
                config.getProperty(HibernateQueryArgument.CONFIG_CACHE_QUERIES.value(), Boolean.class, false);

        if (config.getProperty(SETTING_AUTO_FLUSH, Boolean.class, false)) {
            this.defaultFlushMode = FlushMode.AUTO;
        } else {
            this.defaultFlushMode = config.getProperty(SETTING_FLUSH_MODE, FlushMode.class, FlushMode.COMMIT);
        }
        this.failOnError = config.getProperty(SETTING_FAIL_ON_ERROR, Boolean.class, false);
        this.markDirty = config.getProperty(SETTING_MARK_DIRTY, Boolean.class, false);
        this.tenantResolver = new FixedTenantResolver();
        this.multiTenantMode = MultiTenancySettings.MultiTenancyMode.NONE;
        this.schemaHandler = new DefaultSchemaHandler();
        this.transactionManager = null;
        this.eventPublisher = null;
        this.eventTriggeringInterceptor = null;
        this.autoTimestampEventListener = null;
        this.autoTimestampEventListenerFactory = null;
        this.gormEnhancer = null;
        this.metadata = null;
    }

    public HibernateDatastore(MappingContext mappingContext, SessionFactory sessionFactory, PropertyResolver config) {
        this(mappingContext, sessionFactory, config, null, ConnectionSource.DEFAULT);
    }

    @Override
    public ApplicationEventPublisher getApplicationEventPublisher() {
        return this.eventPublisher;
    }

    /**
     * @return The {@link PlatformTransactionManager} instance
     */
    @Override
    public PlatformTransactionManager getTransactionManager() {
        return transactionManager;
    }

    @Override
    public HibernateDatastore getDatastoreForConnection(String connectionName) {
        if (Settings.SETTING_DATASOURCE.equals(connectionName) ||
                ConnectionSource.DEFAULT.equals(connectionName) ||
                ConnectionSource.OLD_DEFAULT.equals(connectionName)) {
            return this;
        } else {
            HibernateDatastore hibernateDatastore = this.datastoresByConnectionSource.get(connectionName);
            if (hibernateDatastore == null) {
                throw new ConfigurationException("DataSource not found for name [" + connectionName +
                        "] in configuration. Please check your multiple data sources configuration and try again.");
            }
            return hibernateDatastore;
        }
    }

    @Override
    public String toString() {
        return "HibernateDatastore: " + getDataSourceName();
    }

    @Override
    public HibernateMappingContext getMappingContext() {
        return (HibernateMappingContext) super.getMappingContext();
    }

    @Override
    public void setMessageSource(@Nullable MessageSource messageSource) {
        HibernateMappingContext mappingContext = getMappingContext();
        ValidatorRegistry validatorRegistry = createValidatorRegistry(messageSource);
        configureValidatorRegistry(mappingContext, validatorRegistry, messageSource);
    }

    protected void registerEventListeners(ConfigurableApplicationEventPublisher eventPublisher) {
        if (autoTimestampEventListener != null) {
            eventPublisher.addApplicationListener(autoTimestampEventListener);
        }
        if (multiTenantMode == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            eventPublisher.addApplicationListener(new MultiTenantEventListener());
        }
        if (eventTriggeringInterceptor != null) {
            eventPublisher.addApplicationListener(eventTriggeringInterceptor);
        }
    }

    /**
     * With DISCRIMINATOR multi-tenancy, registers the Hibernate listener that sets the tenant filter before Hibernate
     * initializes a collection of a multi-tenant entity.
     */
    protected void registerTenantFilterListeners() {
        if (multiTenantMode == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            EventListenerRegistry listenerRegistry = ((SessionFactoryImplementor) getSessionFactory())
                    .getServiceRegistry()
                    .getService(EventListenerRegistry.class);
            if (listenerRegistry != null) {
                listenerRegistry.prependListeners(EventType.INIT_COLLECTION, new MultiTenantCollectionEventListener(this));
            }
        }
    }

    protected void configureValidatorRegistry(HibernateMappingContext mappingContext) {
        StaticMessageSource messageSource = new StaticMessageSource();
        ValidatorRegistry defaultValidatorRegistry = createValidatorRegistry(messageSource);
        configureValidatorRegistry(mappingContext, defaultValidatorRegistry, messageSource);
    }

    protected void configureValidatorRegistry(
            HibernateMappingContext mappingContext, ValidatorRegistry validatorRegistry, MessageSource messageSource) {
        if (validatorRegistry instanceof ConstraintRegistry) {
            ((ConstraintRegistry) validatorRegistry)
                    .addConstraintFactory(new MappingContextAwareConstraintFactory(
                            UniqueConstraint.class, messageSource, mappingContext));
        }
        mappingContext.setValidatorRegistry(validatorRegistry);
    }

    protected HibernateGormEnhancer initialize() {
        final HibernateConnectionSource defaultConnectionSource =
                (HibernateConnectionSource) getConnectionSources().getDefaultConnectionSource();
        if (multiTenantMode == MultiTenancySettings.MultiTenancyMode.SCHEMA) {
            return new SchemaTenantGormEnhancer(
                    this,
                    transactionManager,
                    defaultConnectionSource,
                    tenantResolver,
                    schemaHandler,
                    datastoresByConnectionSource
            );
        } else {
            return new HibernateGormEnhancer(this, transactionManager, defaultConnectionSource.getSettings());
        }
    }

    @Override
    public boolean hasCurrentSession() {
        return TransactionSynchronizationManager.getResource(sessionFactory) != null;
    }

    @Override
    protected Session createSession(PropertyResolver connectionDetails) {
        return new HibernateSession(this, sessionFactory);
    }

    @Override
    public void setApplicationContext(@Nullable ApplicationContext applicationContext) throws BeansException {
        if (applicationContext instanceof ConfigurableApplicationContext configurableApplicationContext) {
            super.setApplicationContext(applicationContext);

            for (HibernateDatastore hibernateDatastore : datastoresByConnectionSource.values()) {
                if (!Objects.equals(hibernateDatastore, this)) {
                    hibernateDatastore.setApplicationContext(applicationContext);
                }
            }
            ConfigurableApplicationContextEventPublisher publisher = new ConfigurableApplicationContextEventPublisher(configurableApplicationContext);
            
            HibernateConnectionSourceSettings settings = getConnectionSources().getDefaultConnectionSource().getSettings();
            HibernateConnectionSourceSettings.HibernateSettings hibernateSettings = settings.getHibernate();
            ClosureEventTriggeringInterceptor interceptor = hibernateSettings.getEventTriggeringInterceptor();
            interceptor.setDatastore(this);
            interceptor.setEventPublisher(publisher);
            
            HibernateMappingContext mappingContext = getMappingContext();
            ValidatorRegistry validatorRegistry = createValidatorRegistry(applicationContext);
            configureValidatorRegistry(mappingContext, validatorRegistry, applicationContext);
            mappingContext.setValidatorRegistry(validatorRegistry);

            registerEventListeners(publisher);
        }
    }

    /**
     * Publishes a {@link DatastoreInitializedEvent} for the datastore of each other connection that was given the
     * application context, and then one for this datastore, once every singleton of the context exists. Published
     * while this datastore was still being created, the event had the context create each listener bean there and
     * then, and a listener bean that needs this datastore, such as the {@code hibernateAutoTimestampEventListener}
     * bean, would need it before it existed.
     */
    @Override
    public void afterSingletonsInstantiated() {
        ConfigurableApplicationContext applicationContext = getApplicationContext();
        if (applicationContext == null) {
            return;
        }
        for (HibernateDatastore childDatastore : childDatastores()) {
            if (childDatastore.getApplicationContext() != null) {
                applicationContext.publishEvent(new DatastoreInitializedEvent(childDatastore));
            }
        }
        applicationContext.publishEvent(new DatastoreInitializedEvent(this));
    }

    public IHibernateTemplate getHibernateTemplate(int flushMode) {
        return new GrailsHibernateTemplate(getSessionFactory(), this, flushMode);
    }

    /**
     * Execute the given operation with the given flush mode. The previous flush mode of the current session is
     * restored afterwards, also when the operation throws, unless the operation returns {@code false}.
     * An exception thrown by the operation is rethrown; a checked exception is wrapped in an
     * {@link java.lang.reflect.UndeclaredThrowableException}.
     *
     * @param flushMode The flush mode to apply while the operation runs
     * @param callable The operation, which returns {@code false} to keep the given flush mode
     */
    public void withFlushMode(FlushMode flushMode, Callable<Boolean> callable) {
        final org.hibernate.Session session = sessionFactory.getCurrentSession();
        org.hibernate.FlushMode previousMode = null;
        boolean reset = true;
        try {
            if (session != null) {
                previousMode = session.getHibernateFlushMode();
                session.setHibernateFlushMode(flushMode);
            }
            reset = !Boolean.FALSE.equals(callable.call());
        } catch (Exception e) {
            ReflectionUtils.rethrowRuntimeException(e);
        } finally {
            if (session != null && previousMode != null && reset) {
                session.setHibernateFlushMode(previousMode);
            }
        }
    }

    public org.hibernate.Session openSession() {
        org.hibernate.Session session = this.sessionFactory.openSession();
        session.setHibernateFlushMode(defaultFlushMode);
        return session;
    }

    @Override
    public Session getCurrentSession() throws ConnectionNotFoundException {
        return new HibernateSession(this, sessionFactory);
    }

    @Override
    public void destroy() {
        if (!this.destroyed) {
            try {
                closeSchemaTenantConnectionSources();
                for (HibernateDatastore childDatastore : childDatastores()) {
                    if (childDatastore.getMappingContext() != getMappingContext()) {
                        childDatastore.destroy();
                    }
                }
                super.destroy();
                HibernateGormInstanceApi.resetInsertActive();
                try {
                    closeConnectionSources();
                } catch (IOException e) {
                    if (LOG.isErrorEnabled()) {
                        LOG.error("There was an error shutting down GORM for an entity: {}", e.getMessage(), e);
                    }
                }
            } finally {
                getMappingContext().getMappingCacheHolder().clear();
                unregisterChildDatastores();
                try {
                    closeGormEnhancer();
                } catch (IOException e) {
                    if (LOG.isErrorEnabled()) {
                        LOG.error("There was an error shutting down GORM enhancer", e);
                    }
                }
                destroyed = true;
            }
        }
    }

    @Override
    public void addTenantForSchema(String schemaName) {
        if (!datastoresByConnectionSource.containsKey(schemaName)) {
            addTenantForSchemaInternal(schemaName);
            registerAllEntitiesWithEnhancer();
        }
        HibernateConnectionSource defaultConnectionSource =
                (HibernateConnectionSource) connectionSources.getDefaultConnectionSource();
        DataSource dataSource = defaultConnectionSource.getDataSource();
        if (dataSource instanceof TransactionAwareDataSourceProxy transactionAwareDataSourceProxy) {
            dataSource = transactionAwareDataSourceProxy.getTargetDataSource();
        }
        if (dataSource == null) return;
        Object existing = TransactionSynchronizationManager.getResource(dataSource);
        if (existing instanceof ConnectionHolder connectionHolder) {
            Connection connection = connectionHolder.getConnection();
            try {
                if (!connection.isClosed() && !connection.isReadOnly()) {
                    schemaHandler.useDefaultSchema(connection);
                }
            } catch (SQLException e) {
                throw new DatastoreConfigurationException("Failed to reset to default schema: " + e.getMessage(), e);
            }
        }
    }

    public final Metadata getMetadata() {
        return metadata;
    }

    /**
     * Waits for the session factories of this datastore that are built in the background, so that an application
     * context does not start with a session factory that failed to build, and has its schema managed before the
     * context is refreshed. Without {@code hibernate.backgroundBootstrap} there is nothing to wait for.
     *
     * @throws RuntimeException what the build of a session factory threw
     * @since 10.0
     */
    @Override
    public void afterSingletonsInstantiated() {
        for (ConnectionSource<SessionFactory, HibernateConnectionSourceSettings> connectionSource :
                connectionSources.getAllConnectionSources()) {
            BackgroundSessionFactory.await(connectionSource.getSource());
        }
    }

    protected void registerAllEntitiesWithEnhancer() {
        for (PersistentEntity persistentEntity : mappingContext.getPersistentEntities()) {
            gormEnhancer.registerEntity(persistentEntity);
        }
    }

    protected void closeConnectionSources() throws IOException {
        connectionSources.close();
    }

    protected void closeGormEnhancer() throws IOException {
        if (this.gormEnhancer != null) {
            this.gormEnhancer.close();
        }
    }

    /**
     * Closes the connection sources created for schema tenants. Each one owns a SessionFactory,
     * but none of them is part of {@link #connectionSources}, so {@link #closeConnectionSources()}
     * does not reach them.
     */
    private void closeSchemaTenantConnectionSources() {
        for (ConnectionSource<SessionFactory, HibernateConnectionSourceSettings> tenantConnectionSource : schemaTenantConnectionSources) {
            try {
                tenantConnectionSource.close();
            } catch (IOException e) {
                if (LOG.isErrorEnabled()) {
                    LOG.error("There was an error closing the connection source of schema tenant [{}]: {}",
                            tenantConnectionSource.getName(), e.getMessage(), e);
                }
            }
        }
        schemaTenantConnectionSources.clear();
    }

    /**
     * Removes the child datastores of this datastore's other connection sources, such as additional
     * data sources and schema tenants, from the GORM registry. They share this datastore's mapping
     * context, so they are not destroyed on their own, and while they stay registered they keep this
     * datastore reachable after it is destroyed.
     */
    private void unregisterChildDatastores() {
        GormRegistry registry = GormRegistry.getInstance();
        for (HibernateDatastore childDatastore : childDatastores()) {
            registry.removeDatastore(childDatastore);
        }
    }

    /**
     * Returns a snapshot of the datastores of this datastore's other connection sources, so that
     * destroying them does not iterate {@link #datastoresByConnectionSource} while a tenant may be added.
     */
    private List<HibernateDatastore> childDatastores() {
        List<HibernateDatastore> childDatastores = new ArrayList<>();
        synchronized (datastoresByConnectionSource) {
            for (HibernateDatastore datastore : datastoresByConnectionSource.values()) {
                if (datastore != this) {
                    childDatastores.add(datastore);
                }
            }
        }
        return childDatastores;
    }

    private void addTenantForSchemaInternal(final String schemaName) {
        if (multiTenantMode != MultiTenancySettings.MultiTenancyMode.SCHEMA) {
            throw new ConfigurationException(
                    "The method [addTenantForSchema] can only be called with multi-tenancy mode SCHEMA. Current mode is: " +
                            multiTenantMode);
        }
        var factory = (HibernateConnectionSourceFactory) connectionSources.getFactory();
        var defaultConnectionSource = (HibernateConnectionSource) connectionSources.getDefaultConnectionSource();
        var settings = connectionSources.getDefaultConnectionSource().getSettings();
        HibernateConnectionSourceSettings tenantSettings;
        try {
            tenantSettings = (HibernateConnectionSourceSettings) settings.clone();
        } catch (CloneNotSupportedException e) {
            throw new ConfigurationException("Couldn't clone default Hibernate settings! " + e.getMessage(), e);
        }
        tenantSettings.getHibernate().put(Environment.DEFAULT_SCHEMA, schemaName);
        // the schemas of the tenants are created and managed on the database of the default session factory, so one
        // after the other and after it, also when session factories are built in the background
        BackgroundSessionFactory.await(defaultConnectionSource.getSource());

        String dbCreate = tenantSettings.getDataSource().getDbCreate();

        Action schemaAutoTooling = Action.interpretHbm2ddlSetting(dbCreate);
        if (schemaAutoTooling != Action.VALIDATE && schemaAutoTooling != Action.NONE) {

            try (Connection connection = defaultConnectionSource.getDataSource().getConnection()) {
                try {
                    schemaHandler.useSchema(connection, schemaName);
                } catch (Exception e) {
                    schemaHandler.createSchema(connection, schemaName);
                }
                schemaHandler.useDefaultSchema(connection);
            } catch (SQLException e) {
                throw new DatastoreConfigurationException(
                        String.format("Failed to create schema for name [%s]", schemaName), e);
            }
        }

        DataSource dataSource = defaultConnectionSource.getDataSource();
        dataSource = new SchemaTenantDataSource(dataSource, schemaName, schemaHandler);
        DefaultConnectionSource<DataSource, DataSourceSettings> dataSourceConnectionSource =
                new DefaultConnectionSource<>(schemaName, dataSource, tenantSettings.getDataSource());
        try {
            ConnectionSource<SessionFactory, HibernateConnectionSourceSettings> connectionSource =
                    factory.create(schemaName, dataSourceConnectionSource, tenantSettings);
            schemaTenantConnectionSources.add(connectionSource);
            BackgroundSessionFactory.await(connectionSource.getSource());
            HibernateDatastore childDatastore = getChildDatastore(connectionSource);
            datastoresByConnectionSource.put(connectionSource.getName(), childDatastore);
        } finally {
            TransactionSynchronizationManager.unbindResourceIfPossible(dataSource);
        }
    }

    private HibernateDatastore getChildDatastore(
            ConnectionSource<SessionFactory, HibernateConnectionSourceSettings> connectionSource) {
        SingletonConnectionSources<SessionFactory, HibernateConnectionSourceSettings> singletonConnectionSources =
                new SingletonConnectionSources<>(connectionSource, connectionSources.getBaseConfiguration());
        return createChildDatastore((HibernateMappingContext) mappingContext, eventPublisher, this, singletonConnectionSources);
    }

    private Metadata getMetadataInternal() {
        BackgroundSessionFactory background = BackgroundSessionFactory.of(sessionFactory);
        if (background != null) {
            // the metadata a session factory still being built is built from, which is what its integrator is given
            return background.getMetadata();
        }
        Metadata m = null;
        if (sessionFactory instanceof SessionFactoryImplementor sfi) {
            ServiceRegistry bootstrapServiceRegistry = sfi.getServiceRegistry().getParentServiceRegistry();
            if (bootstrapServiceRegistry != null) {
                IntegratorService integratorService = bootstrapServiceRegistry.getService(IntegratorService.class);
                if (integratorService != null) {
                    for (Integrator integrator : integratorService.getIntegrators()) {
                        if (integrator instanceof MetadataIntegrator metadataIntegrator) {
                            m = metadataIntegrator.getMetadata();
                        }
                    }
                }
            }
        }
        return m;
    }

    private static HibernateConnectionSourceFactory createConnectionFactoryForDataSource(
            final DataSource dataSource, Class<?>... classes) {
        HibernateConnectionSourceFactory hibernateConnectionSourceFactory =
                new HibernateConnectionSourceFactory(classes);
        hibernateConnectionSourceFactory.setDataSourceConnectionSourceFactory(new DataSourceConnectionSourceFactory() {
            @Override
            public ConnectionSource<DataSource, DataSourceSettings> create(String name, DataSourceSettings settings) {
                if (ConnectionSource.DEFAULT.equals(name)) {
                    return new DataSourceConnectionSource(ConnectionSource.DEFAULT, dataSource, settings);
                } else {
                    return super.create(name, settings);
                }
            }
        });
        return hibernateConnectionSourceFactory;
    }

    protected ValidatorRegistry createValidatorRegistry(MessageSource messageSource) {
        return ValidatorRegistries.createValidatorRegistry(
                mappingContext,
                getConnectionSources().getDefaultConnectionSource().getSettings(),
                messageSource);
    }

    @Override
    public MultiTenancySettings.MultiTenancyMode getMultiTenancyMode() {
        return this.multiTenantMode == MultiTenancySettings.MultiTenancyMode.SCHEMA ?
                MultiTenancySettings.MultiTenancyMode.DATABASE :
                this.multiTenantMode;
    }

    @Override
    public Datastore getDatastoreForTenantId(Serializable tenantId) {
        if (getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DATABASE) {
            return getDatastoreForConnection(tenantId.toString());
        } else {
            return this;
        }
    }

    @Override
    public TenantResolver getTenantResolver() {
        return this.tenantResolver;
    }

    @Override
    public ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> getConnectionSources() {
        return this.connectionSources;
    }

    public Iterable<Serializable> resolveTenantIds() {
        if (this.tenantResolver instanceof AllTenantsResolver allTenantsResolver) {
            return allTenantsResolver.resolveTenantIds();
        } else if (this.multiTenantMode == MultiTenancySettings.MultiTenancyMode.DATABASE) {
            List<Serializable> tenantIds = new ArrayList<>();
            for (ConnectionSource<?, ?> connectionSource : this.connectionSources.getAllConnectionSources()) {
                if (!ConnectionSource.DEFAULT.equals(connectionSource.getName())) {
                    tenantIds.add(connectionSource.getName());
                }
            }
            return tenantIds;
        } else {
            return Collections.emptyList();
        }
    }

    public Serializable resolveTenantIdentifier() throws TenantNotFoundException {
        return Tenants.currentId(this);
    }

    public boolean isAutoFlush() {
        return defaultFlushMode == FlushMode.AUTO;
    }

    public FlushMode getDefaultFlushMode() {
        return defaultFlushMode;
    }

    public String getDefaultFlushModeName() {
        return defaultFlushMode.name();
    }

    public boolean isFailOnError() {
        return failOnError;
    }

    public boolean isOsivReadOnly() {
        return osivReadOnly;
    }

    public boolean isPassReadOnlyToHibernate() {
        return passReadOnlyToHibernate;
    }

    public boolean isCacheQueries() {
        return isCacheQueries;
    }

    public SessionFactory getSessionFactory() {
        return sessionFactory;
    }

    /**
     * @param connectionName The connection name
     * @return The {@link SessionFactory} being used by this datastore instance
     */
    public SessionFactory getSessionFactory(String connectionName) {
        return getDatastoreForConnection(connectionName).getSessionFactory();
    }

    public DataSource getDataSource() {
        return ((HibernateConnectionSource) this.connectionSources.getDefaultConnectionSource()).getDataSource();
    }

    public DataSource getDataSource(String connectionName) {
        return getDatastoreForConnection(connectionName).getDataSource();
    }

    public PlatformTransactionManager getTransactionManager(String connectionName) {
        return getDatastoreForConnection(connectionName).getTransactionManager();
    }

    public HibernateEventListener getEventTriggeringInterceptor() {
        return eventTriggeringInterceptor;
    }

    @Override
    public AutoTimestampEventListener getAutoTimestampEventListener() {
        return autoTimestampEventListener;
    }

    public String getDataSourceName() {
        return this.dataSourceName;
    }

    public IHibernateTemplate getHibernateTemplate() {
        if (this.hibernateTemplate == null) {
            this.hibernateTemplate = new GrailsHibernateTemplate(getSessionFactory(), this);
        }
        return this.hibernateTemplate;
    }

    public InstanceApiHelper getInstanceApiHelper() {
        if (this.instanceApiHelper == null) {
            this.instanceApiHelper = new InstanceApiHelper((GrailsHibernateTemplate) getHibernateTemplate());
        }
        return this.instanceApiHelper;
    }

    @Override
    public <T> T withSession(final Closure<T> callable) {
        Closure<T> multiTenantCallable = prepareMultiTenantClosure(callable);
        return getHibernateTemplate().execute(multiTenantCallable);
    }

    public <T> T withSession(String connectionName, final Closure<T> callable) {
        HibernateDatastore datastore = getDatastoreForConnection(connectionName);
        Closure<T> multiTenantCallable = datastore.prepareMultiTenantClosure(callable);
        return datastore.getHibernateTemplate().execute(multiTenantCallable);
    }

    public <T> T withNewSession(String connectionName, final Closure<T> callable) {
        HibernateDatastore datastore = getDatastoreForConnection(connectionName);
        Closure<T> multiTenantCallable = datastore.prepareMultiTenantClosure(callable);
        return datastore.getHibernateTemplate().executeWithNewSession(multiTenantCallable);
    }

    public <T> T withNewSession(final Closure<T> callable) {
        Closure<T> multiTenantCallable = prepareMultiTenantClosure(callable);
        return getHibernateTemplate().executeWithNewSession(multiTenantCallable);
    }

    @Override
    public <T1> T1 withNewSession(Serializable tenantId, Closure<T1> callable) {
        if (getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DATABASE) {
            HibernateDatastore datastore = getDatastoreForConnection(tenantId.toString());
            SessionFactory sf = datastore.getSessionFactory();
            return datastore.getHibernateTemplate().executeWithExistingOrCreateNewSession(sf, callable);
        } else {
            return withNewSession(callable);
        }
    }

    /**
     * Enable the tenant id filter for the current tenant. Inside {@link Tenants#withoutId(groovy.lang.Closure)} the
     * filter is disabled instead.
     */
    public void enableMultiTenancyFilter() {
        enableMultiTenancyFilter(getHibernateTemplate().getSessionFactory().getCurrentSession());
    }

    /**
     * Enable the tenant id filter for the current tenant on the given session. Inside
     * {@link Tenants#withoutId(groovy.lang.Closure)} the filter is disabled instead.
     *
     * @param session The session
     */
    public void enableMultiTenancyFilter(org.hibernate.Session session) {
        Serializable currentId = currentTenantId();
        if (Tenants.isWithoutId(this)) {
            session.disableFilter(GormProperties.TENANT_IDENTITY);
        } else {
            session.enableFilter(GormProperties.TENANT_IDENTITY).setParameter(GormProperties.TENANT_IDENTITY, currentId);
        }
    }

    /**
     * Enable the tenant id filter before a query on the given entity. For a multi-tenant entity, this is what
     * {@link #enableMultiTenancyFilter()} does. A query on an entity that is not multi-tenant can fetch a collection of
     * a multi-tenant entity by join, directly or through other associations, so for such an entity the filter is
     * enabled as well when there is a current tenant. Without a current tenant, and for a query that the tenant
     * resolver runs, the filter is left as it is.
     *
     * @param entity The entity that is queried
     * @since 8.0.1
     */
    public void enableMultiTenancyFilter(PersistentEntity entity) {
        if (entity.isMultiTenant()) {
            enableMultiTenancyFilter();
        } else if (RESOLVING_TENANT.get() == null && hasMultiTenantCollection(entity)) {
            try {
                enableMultiTenancyFilter();
            } catch (TenantNotFoundException e) {
                LOG.debug("No current tenant for a query on [{}]; the tenant filter is left as it is", entity.getName());
            }
        }
    }

    private Serializable currentTenantId() {
        if (RESOLVING_TENANT.get() != null) {
            return Tenants.currentId(this);
        }
        RESOLVING_TENANT.set(Boolean.TRUE);
        try {
            return Tenants.currentId(this);
        } finally {
            RESOLVING_TENANT.remove();
        }
    }

    private boolean hasMultiTenantCollection(PersistentEntity entity) {
        return multiTenantCollections.computeIfAbsent(entity, e -> reachesMultiTenantCollection(e, new HashSet<>()));
    }

    private static boolean reachesMultiTenantCollection(PersistentEntity entity, Set<PersistentEntity> visited) {
        if (!visited.add(entity)) {
            return false;
        }
        List<Association> associations = entity.getAssociations();
        if (associations != null) {
            for (Association association : associations) {
                PersistentEntity associated = association.getAssociatedEntity();
                if (associated == null) {
                    continue;
                }
                if (association instanceof ToMany && associated.isMultiTenant()) {
                    return true;
                }
                if (reachesMultiTenantCollection(associated, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    public void disableMultiTenancyFilter() {
        getHibernateTemplate().getSessionFactory().getCurrentSession().disableFilter(GormProperties.TENANT_IDENTITY);
    }

    protected <T> Closure<T> prepareMultiTenantClosure(final Closure<T> callable) {
        final boolean isMultiTenant = getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR;
        if (isMultiTenant) {
            return new Closure<>(this) {
                @Override
                public T call(Object... args) {
                    enableMultiTenancyFilter();
                    try {
                        return callable.call(args);
                    } finally {
                        disableMultiTenancyFilter();
                    }
                }
            };
        }
        return callable;
    }

    @Override
    @PreDestroy
    public void close() {
        try {
            destroy();
        } catch (Exception e) {
            if (LOG.isErrorEnabled()) {
                LOG.error("Error closing hibernate datastore: {}", e.getMessage(), e);
            }
        }
    }
}
