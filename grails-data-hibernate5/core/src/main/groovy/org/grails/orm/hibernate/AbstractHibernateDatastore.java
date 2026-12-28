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

import java.io.Closeable;
import java.io.IOException;
import java.io.Serializable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import groovy.lang.Closure;

import jakarta.annotation.PreDestroy;

import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.dialect.Dialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;

import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceAware;
import org.springframework.core.env.PropertyResolver;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import grails.gorm.multitenancy.Tenants;
import org.grails.datastore.gorm.events.AutoTimestampEventListener;
import org.grails.datastore.gorm.events.AutoTimestampingDatastore;
import org.grails.datastore.gorm.jdbc.schema.DefaultSchemaHandler;
import org.grails.datastore.gorm.jdbc.schema.SchemaHandler;
import org.grails.datastore.gorm.validation.registry.support.ValidatorRegistries;
import org.grails.datastore.mapping.config.NullKeyStrategy;
import org.grails.datastore.mapping.config.Settings;
import org.grails.datastore.mapping.core.AbstractDatastore;
import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.core.DatastoreAware;
import org.grails.datastore.mapping.core.connections.ConnectionSource;
import org.grails.datastore.mapping.core.connections.ConnectionSources;
import org.grails.datastore.mapping.core.connections.MultipleConnectionSourceCapableDatastore;
import org.grails.datastore.mapping.core.connections.SingletonConnectionSources;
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
import org.grails.orm.hibernate.cfg.HibernateMappingContext;
import org.grails.orm.hibernate.connections.HibernateConnectionSource;
import org.grails.orm.hibernate.connections.HibernateConnectionSourceSettings;
import org.grails.orm.hibernate.dialect.UniqueNullsPerDialect;
import org.grails.orm.hibernate.event.listener.AbstractHibernateEventListener;
import org.grails.orm.hibernate.support.hibernate5.SessionHolder;

/**
 * Datastore implementation that uses a Hibernate SessionFactory underneath.
 *
 * @author Graeme Rocher
 * @since 2.0
 */
public abstract class AbstractHibernateDatastore extends AbstractDatastore implements ApplicationContextAware, Settings, SchemaMultiTenantCapableDatastore<SessionFactory, HibernateConnectionSourceSettings>, TransactionCapableDatastore, Closeable, MessageSourceAware, MultipleConnectionSourceCapableDatastore, AutoTimestampingDatastore {

    public static final String CONFIG_PROPERTY_CACHE_QUERIES = "grails.hibernate.cache.queries";
    public static final String CONFIG_PROPERTY_OSIV_READONLY = "grails.hibernate.osiv.readonly";
    public static final String CONFIG_PROPERTY_PASS_READONLY_TO_HIBERNATE = "grails.hibernate.pass.readonly";

    /**
     * Set while the current tenant is resolved for the tenant filter, so that a query the tenant resolver runs on an
     * entity that is not multi-tenant does not resolve the tenant again.
     */
    private static final ThreadLocal<Boolean> RESOLVING_TENANT = new ThreadLocal<>();

    protected final SessionFactory sessionFactory;
    protected volatile UniqueNullsPerDialect uniqueNullsPerDialect;
    protected final ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> connectionSources;
    protected final String defaultFlushModeName;
    protected final MultiTenancySettings.MultiTenancyMode multiTenantMode;
    protected final SchemaHandler schemaHandler;
    protected AbstractHibernateEventListener eventTriggeringInterceptor;
    protected AutoTimestampEventListener autoTimestampEventListener;
    protected final boolean osivReadOnly;
    protected final boolean passReadOnlyToHibernate;
    protected final boolean isCacheQueries;
    protected final int defaultFlushMode;
    protected final boolean failOnError;
    protected final boolean markDirty;
    protected final String dataSourceName;
    protected final TenantResolver tenantResolver;
    private final Map<PersistentEntity, Boolean> multiTenantCollections = new ConcurrentHashMap<>();
    private boolean destroyed;

    protected AbstractHibernateDatastore(ConnectionSources<SessionFactory, HibernateConnectionSourceSettings> connectionSources, HibernateMappingContext mappingContext) {
        super(mappingContext, connectionSources.getBaseConfiguration(), null);
        this.connectionSources = connectionSources;
        final HibernateConnectionSource defaultConnectionSource = (HibernateConnectionSource) connectionSources.getDefaultConnectionSource();
        this.dataSourceName = defaultConnectionSource.getName();
        this.sessionFactory = defaultConnectionSource.getSource();
        HibernateConnectionSourceSettings settings = defaultConnectionSource.getSettings();
        HibernateConnectionSourceSettings.HibernateSettings hibernateSettings = settings.getHibernate();
        this.osivReadOnly = hibernateSettings.getOsiv().isReadonly();
        this.passReadOnlyToHibernate = hibernateSettings.isReadOnly();
        this.isCacheQueries = hibernateSettings.getCache().isQueries();
        this.failOnError = settings.isFailOnError();
        Boolean markDirty = settings.getMarkDirty();
        this.markDirty = markDirty == null ? false : markDirty;
        FlushMode flushMode = FlushMode.valueOf(hibernateSettings.getFlush().getMode().name());
        this.defaultFlushModeName = flushMode.name();
        this.defaultFlushMode = flushMode.getLevel();

        MultiTenancySettings multiTenancySettings = settings.getMultiTenancy();
        final TenantResolver multiTenantResolver = multiTenancySettings.getTenantResolver();

        this.multiTenantMode = multiTenancySettings.getMode();
        Class<? extends SchemaHandler> schemaHandlerClass = settings.getDataSource().getSchemaHandler();
        this.schemaHandler = BeanUtils.instantiateClass(schemaHandlerClass);
        this.tenantResolver = multiTenantResolver;
        if (multiTenantResolver instanceof DatastoreAware) {
            ((DatastoreAware) multiTenantResolver).setDatastore(this);
        }
    }

    protected AbstractHibernateDatastore(MappingContext mappingContext, SessionFactory sessionFactory, PropertyResolver config, ApplicationContext applicationContext, String dataSourceName) {
        super(mappingContext, config, (ConfigurableApplicationContext) applicationContext);
        this.connectionSources = new SingletonConnectionSources<>(new HibernateConnectionSource(dataSourceName, sessionFactory, null, null), config);
        this.sessionFactory = sessionFactory;
        this.dataSourceName = dataSourceName;
        initializeConverters(mappingContext);
        if (applicationContext != null) {
            setApplicationContext(applicationContext);
        }

        osivReadOnly = config.getProperty(CONFIG_PROPERTY_OSIV_READONLY, Boolean.class, false);
        passReadOnlyToHibernate = config.getProperty(CONFIG_PROPERTY_PASS_READONLY_TO_HIBERNATE, Boolean.class, false);
        isCacheQueries = config.getProperty(CONFIG_PROPERTY_CACHE_QUERIES, Boolean.class, false);

        if (config.getProperty(SETTING_AUTO_FLUSH, Boolean.class, false)) {
            this.defaultFlushModeName = FlushMode.AUTO.name();
            defaultFlushMode = FlushMode.AUTO.level;
        }
        else {
            FlushMode flushMode = config.getProperty(SETTING_FLUSH_MODE, FlushMode.class, FlushMode.COMMIT);
            this.defaultFlushModeName = flushMode.name();
            defaultFlushMode = flushMode.level;
        }
        failOnError = config.getProperty(SETTING_FAIL_ON_ERROR, Boolean.class, false);
        markDirty = config.getProperty(SETTING_MARK_DIRTY, Boolean.class, false);
        this.tenantResolver = new FixedTenantResolver();
        this.multiTenantMode = MultiTenancySettings.MultiTenancyMode.NONE;
        this.schemaHandler = new DefaultSchemaHandler();
    }

    public AbstractHibernateDatastore(MappingContext mappingContext, SessionFactory sessionFactory, PropertyResolver config) {
        this(mappingContext, sessionFactory, config, null, ConnectionSource.DEFAULT);
    }

    @Override
    public void setMessageSource(MessageSource messageSource) {
        ValidatorRegistry validatorRegistry = createValidatorRegistry(messageSource);
        this.mappingContext.setValidatorRegistry(
                validatorRegistry
        );
    }

    protected ValidatorRegistry createValidatorRegistry(MessageSource messageSource) {
        return ValidatorRegistries.createValidatorRegistry(mappingContext, getConnectionSources().getDefaultConnectionSource().getSettings(), messageSource);
    }

    @Override
    public MultiTenancySettings.MultiTenancyMode getMultiTenancyMode() {
        return this.multiTenantMode == MultiTenancySettings.MultiTenancyMode.SCHEMA ? MultiTenancySettings.MultiTenancyMode.DATABASE : this.multiTenantMode;
    }

    @Override
    public Datastore getDatastoreForTenantId(Serializable tenantId) {
        if (getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DATABASE) {
            return getDatastoreForConnection(tenantId.toString());
        }
        else {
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

    /**
     * Obtain a child datastore for the given connection name
     *
     * @param connectionName The name of the connection
     * @return The child data store
     */
    public abstract AbstractHibernateDatastore getDatastoreForConnection(String connectionName);

    public Iterable<Serializable> resolveTenantIds() {
        if (this.tenantResolver instanceof AllTenantsResolver) {
            return ((AllTenantsResolver) tenantResolver).resolveTenantIds();
        }
        else if (this.multiTenantMode == MultiTenancySettings.MultiTenancyMode.DATABASE) {
            List<Serializable> tenantIds = new ArrayList<>();
            for (ConnectionSource connectionSource : this.connectionSources.getAllConnectionSources()) {
                if (!ConnectionSource.DEFAULT.equals(connectionSource.getName())) {
                    tenantIds.add(connectionSource.getName());
                }
            }
            return tenantIds;
        }
        else {
            return Collections.emptyList();
        }
    }

    public Serializable resolveTenantIdentifier() throws TenantNotFoundException {
        return Tenants.currentId(this);
    }

    public boolean isAutoFlush() {
        return defaultFlushMode == FlushMode.AUTO.level;
    }

    /**
     * @return Obtains the default flush mode level
     */
    public int getDefaultFlushMode() {
        return defaultFlushMode;
    }

    /**
     * @return The name of the default value flush
     */
    public String getDefaultFlushModeName() {
        return defaultFlushModeName;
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

    /**
     * @return The Hibernate {@link SessionFactory} being used by this datastore instance
     */
    public SessionFactory getSessionFactory() {
        return sessionFactory;
    }

    /**
     * How the unique index Hibernate creates for the database of this datastore treats a {@code null} in a composite
     * key; see {@link UniqueNullsPerDialect}.
     */
    @Override
    public NullKeyStrategy getDatabaseNullKeyStrategy() {
        return getResolvedUniqueNulls().nullKeyStrategy();
    }

    protected UniqueNullsPerDialect getResolvedUniqueNulls() {
        UniqueNullsPerDialect cached = this.uniqueNullsPerDialect;
        if (cached == null) {
            synchronized (this) {
                cached = this.uniqueNullsPerDialect;
                if (cached == null) {
                    Dialect dialect = null;
                    try {
                        if (getSessionFactory() instanceof SessionFactoryImplementor) {
                            dialect = ((SessionFactoryImplementor) getSessionFactory()).getJdbcServices().getDialect();
                        }
                    } catch (Exception ignored) {
                    }
                    String h2Mode = null;
                    if (isH2Dialect(dialect)) {
                        h2Mode = queryH2Mode();
                    }
                    cached = UniqueNullsPerDialect.forDialect(dialect, getJdbcUrl(), h2Mode);
                    if (dialect != null) {
                        this.uniqueNullsPerDialect = cached;
                    }
                }
            }
        }
        return cached;
    }

    protected String queryH2Mode() {
        try {
            // never a second connection while a transaction holds the only one: the one bound to the data source by a
            // JDBC transaction first, then the one of the current session, and only then a new one
            DataSource ds = getDataSource();
            Object resource = TransactionSynchronizationManager.getResource(getSessionFactory());
            if ((ds == null || !TransactionSynchronizationManager.hasResource(ds)) &&
                    resource instanceof SessionHolder sessionHolder && sessionHolder.getSession().isOpen()) {
                return sessionHolder.getSession().doReturningWork(this::readH2Mode);
            }
            if (ds != null) {
                Connection conn = DataSourceUtils.getConnection(ds);
                try {
                    return readH2Mode(conn);
                }
                finally {
                    DataSourceUtils.releaseConnection(conn, ds);
                }
            }
        } catch (Exception e) {
            LOG.debug("Could not determine H2 MODE from INFORMATION_SCHEMA.SETTINGS: {}", e.getMessage());
        }
        return null;
    }

    private String readH2Mode(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                     // upper case and unquoted: found whether the database folds identifiers to upper case, to lower
                     // case or, with DATABASE_TO_UPPER=FALSE, keeps them as written
                     "SELECT SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS WHERE SETTING_NAME = 'MODE'");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static boolean isH2Dialect(Dialect dialect) {
        return dialect != null && (dialect instanceof org.hibernate.dialect.H2Dialect ||
                dialect.getClass().getSimpleName().startsWith("H2"));
    }

    protected String getJdbcUrl() {
        if (this.connectionSources != null) {
            if (this.connectionSources.getDefaultConnectionSource() != null) {
                HibernateConnectionSourceSettings settings = this.connectionSources.getDefaultConnectionSource().getSettings();
                if (settings != null && settings.getDataSource() != null && settings.getDataSource().getUrl() != null) {
                    return settings.getDataSource().getUrl();
                }
            }
            if (this.connectionSources.getBaseConfiguration() != null) {
                String url = this.connectionSources.getBaseConfiguration().getProperty("dataSource.url", String.class);
                if (url != null) {
                    return url;
                }
            }
        }
        return null;
    }

    /**
     * @return The {@link DataSource} being used by this datastore instance
     */
    public DataSource getDataSource() {
        return ((HibernateConnectionSource) this.connectionSources.getDefaultConnectionSource()).getDataSource();
    }

    // for testing
    public AbstractHibernateEventListener getEventTriggeringInterceptor() {
        return eventTriggeringInterceptor;
    }

    /**
     * @return The event listener that populates lastUpdated and dateCreated
     */
    @Override
    public AutoTimestampEventListener getAutoTimestampEventListener() {
        return autoTimestampEventListener;
    }

    /**
     * @return The data source name being used
     */
    public String getDataSourceName() {
        return this.dataSourceName;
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
    public abstract void withFlushMode(FlushMode flushMode, Callable<Boolean> callable);

    /**
     * We use a separate enum here because the classes differ between Hibernate 3 and 4
     *
     * @see org.hibernate.FlushMode
     */
    public enum FlushMode {
        MANUAL(0),
        COMMIT(5),
        AUTO(10),
        ALWAYS(20);

        private final int level;

        FlushMode(int level) {
            this.level = level;
        }

        public int getLevel() {
            return level;
        }
    }

    @Override
    public void destroy() {
        if (!this.destroyed) {
            super.destroy();
            AbstractHibernateGormInstanceApi.resetInsertActive();
            try {
                connectionSources.close();
            } catch (IOException e) {
                LOG.error("There was an error shutting down GORM for an entity: " + e.getMessage(), e);
            }
            destroyed = true;
        }
    }

    @Override
    @PreDestroy
    public void close() {
        try {
            destroy();
        } catch (Exception e) {
            LOG.error("Error closing hibernate datastore: " + e.getMessage(), e);
        }
    }

    /**
     * Obtains a hibernate template for the given flush mode
     *
     * @param flushMode The flush mode, one of the {@code FLUSH_*} constants of {@link GrailsHibernateTemplate}
     * @return The IHibernateTemplate
     */
    public abstract IHibernateTemplate getHibernateTemplate(int flushMode);

    /**
     * @return A hibernate template that uses the default flush mode of this datastore
     */
    public IHibernateTemplate getHibernateTemplate() {
        return getHibernateTemplate(GrailsHibernateTemplate.flushModeNameToConstant(defaultFlushModeName));
    }

    /**
     * @return Opens a session
     */
    public abstract Session openSession();

    @Override
    public <T> T withSession(final Closure<T> callable) {
        Closure<T> multiTenantCallable = prepareMultiTenantClosure(callable);
        return getHibernateTemplate().execute(multiTenantCallable);
    }

    public <T> T withNewSession(final Closure<T> callable) {
        Closure<T> multiTenantCallable = prepareMultiTenantClosure(callable);
        return getHibernateTemplate().executeWithNewSession(multiTenantCallable);
    }

    @Override
    public <T1> T1 withNewSession(Serializable tenantId, Closure<T1> callable) {
        if (getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DATABASE) {
            AbstractHibernateDatastore datastore = getDatastoreForConnection(tenantId.toString());
            SessionFactory sessionFactory = datastore.getSessionFactory();
            return datastore.getHibernateTemplate().executeWithExistingOrCreateNewSession(sessionFactory, callable);
        }
        else {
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
    public void enableMultiTenancyFilter(Session session) {
        Serializable currentId = currentTenantId();
        if (Tenants.isWithoutId(this)) {
            session.disableFilter(GormProperties.TENANT_IDENTITY);
        }
        else {
            session.enableFilter(GormProperties.TENANT_IDENTITY)
                    .setParameter(GormProperties.TENANT_IDENTITY, currentId);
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
     * @since 7.0.18
     */
    public void enableMultiTenancyFilter(PersistentEntity entity) {
        if (entity.isMultiTenant()) {
            enableMultiTenancyFilter();
        }
        else if (RESOLVING_TENANT.get() == null && hasMultiTenantCollection(entity)) {
            try {
                enableMultiTenancyFilter();
            }
            catch (TenantNotFoundException e) {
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
        }
        finally {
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

    /**
     * Disable the tenant id filter for the given datastore and entity
     */
    public void disableMultiTenancyFilter() {
        getHibernateTemplate()
            .getSessionFactory()
            .getCurrentSession()
            .disableFilter(GormProperties.TENANT_IDENTITY);
    }

    protected <T> Closure<T> prepareMultiTenantClosure(final Closure<T> callable) {
        final boolean isMultiTenant = getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR;
        Closure<T> multiTenantCallable;
        if (isMultiTenant) {
            multiTenantCallable = new Closure<>(this) {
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
        else {
            multiTenantCallable = callable;
        }
        return multiTenantCallable;
    }
}
