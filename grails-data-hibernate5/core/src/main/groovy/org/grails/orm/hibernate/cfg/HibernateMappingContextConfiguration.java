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

package org.grails.orm.hibernate.cfg;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.MappedSuperclass;

import org.hibernate.HibernateException;
import org.hibernate.MappingException;
import org.hibernate.SessionFactory;
import org.hibernate.SessionFactoryObserver;
import org.hibernate.boot.SessionFactoryBuilder;
import org.hibernate.boot.registry.BootstrapServiceRegistry;
import org.hibernate.boot.registry.BootstrapServiceRegistryBuilder;
import org.hibernate.boot.registry.StandardServiceInitiator;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.boot.registry.classloading.internal.ClassLoaderServiceImpl;
import org.hibernate.boot.registry.classloading.spi.ClassLoaderService;
import org.hibernate.boot.registry.selector.spi.StrategySelector;
import org.hibernate.boot.spi.MetadataContributor;
import org.hibernate.boot.spi.MetadataImplementor;
import org.hibernate.boot.spi.SessionFactoryBuilderFactory;
import org.hibernate.boot.spi.SessionFactoryBuilderImplementor;
import org.hibernate.bytecode.internal.ProxyFactoryFactoryInitiator;
import org.hibernate.bytecode.spi.ProxyFactoryFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.cfg.Environment;
import org.hibernate.context.spi.CurrentSessionContext;
import org.hibernate.internal.util.config.ConfigurationHelper;
import org.hibernate.property.access.spi.PropertyAccessStrategy;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.service.internal.ProvidedService;
import org.hibernate.service.spi.ServiceRegistryImplementor;
import org.hibernate.service.spi.SessionFactoryServiceContributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternUtils;
import org.springframework.core.metrics.ApplicationStartup;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.util.ClassUtils;

import org.apache.grails.data.hibernate5.core.querytail.QueryTailSessionFactoryObserver;
import org.grails.datastore.gorm.GormEntity;
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettings;
import org.grails.datastore.mapping.core.connections.ConnectionSource;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.reflect.DevToolsClassLoaders;
import org.grails.orm.hibernate.EventListenerIntegrator;
import org.grails.orm.hibernate.GrailsSessionContext;
import org.grails.orm.hibernate.HibernateEventListeners;
import org.grails.orm.hibernate.MetadataIntegrator;
import org.grails.orm.hibernate.access.TraitPropertyAccessStrategy;
import org.grails.orm.hibernate.proxy.GrailsBytecodeProvider;
import org.grails.orm.hibernate.proxy.GroovyProxyClassBuilder;

/**
 * A Configuration that uses a MappingContext to configure Hibernate
 *
 * @since 5.0
 */
public class HibernateMappingContextConfiguration extends Configuration implements ApplicationContextAware {
    private static final long serialVersionUID = -7115087342689305517L;

    private static final Logger LOG = LoggerFactory.getLogger(HibernateMappingContextConfiguration.class);

    private static final String RESOURCE_PATTERN = "/**/*.class";

    private static final TypeFilter[] ENTITY_TYPE_FILTERS = new TypeFilter[] {
        new AnnotationTypeFilter(Entity.class, false),
        new AnnotationTypeFilter(Embeddable.class, false),
        new AnnotationTypeFilter(MappedSuperclass.class, false)
    };

    protected String sessionFactoryBeanName = "sessionFactory";
    protected String dataSourceName = ConnectionSource.DEFAULT;
    protected HibernateMappingContext hibernateMappingContext;
    private Class<? extends CurrentSessionContext> currentSessionContext = GrailsSessionContext.class;
    private HibernateEventListeners hibernateEventListeners;
    private Map<String, Object> eventListeners;
    private ServiceRegistry serviceRegistry;
    private ResourcePatternResolver resourcePatternResolver = new PathMatchingResourcePatternResolver();
    private MetadataContributor metadataContributor;
    private Set<Class> additionalClasses = new HashSet<>();
    private transient File queryTailFile;
    private transient Executor bootstrapExecutor;
    private transient boolean proxyClassWarmup;
    private transient ApplicationStartup applicationStartup = ApplicationStartup.DEFAULT;

    public void setHibernateMappingContext(HibernateMappingContext hibernateMappingContext) {
        this.hibernateMappingContext = hibernateMappingContext;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        resourcePatternResolver = ResourcePatternUtils.getResourcePatternResolver(applicationContext);
        // records a session factory built in the background, and the waits for it, with the start of the context
        applicationStartup = applicationContext instanceof ConfigurableApplicationContext configurable ?
                configurable.getApplicationStartup() : ApplicationStartup.DEFAULT;
        String dsName = ConnectionSource.DEFAULT.equals(dataSourceName) ?
                Settings.SETTING_DATASOURCE :
                Settings.SETTING_DATASOURCE + "_" + dataSourceName;
        Properties properties = getProperties();

        // A DataSource already configured (by setDataSourceConnectionSource) is the one the
        // datastore's connection source and transaction manager use, so it stays authoritative.
        if (!properties.containsKey(Environment.DATASOURCE) && applicationContext.containsBean(dsName)) {
            properties.put(Environment.DATASOURCE, applicationContext.getBean(dsName));
        }
        properties.put(Environment.CURRENT_SESSION_CONTEXT_CLASS, currentSessionContext.getName());
        ClassLoader applicationClassLoader = applicationContext.getClassLoader();
        // Keep CLASSLOADERS absent when the context loader is null and DevTools restart is not
        // active so buildSessionFactory can fall back to this class's loader.
        if (applicationClassLoader != null ||
                DevToolsClassLoaders.isRestartClassLoaderOrDescendant(Thread.currentThread().getContextClassLoader())) {
            properties.put(AvailableSettings.CLASSLOADERS,
                    DevToolsClassLoaders.preferRestartClassLoader(applicationClassLoader));
        }
    }

    /**
     * Set the target SQL {@link DataSource}
     *
     * @param connectionSource The data source to use
     */
    public void setDataSourceConnectionSource(ConnectionSource<DataSource, DataSourceSettings> connectionSource) {
        this.dataSourceName = connectionSource.getName();
        DataSource source = connectionSource.getSource();
        getProperties().put(Environment.DATASOURCE, source);
        getProperties().put(Environment.CURRENT_SESSION_CONTEXT_CLASS, GrailsSessionContext.class.getName());
        getProperties().put(AvailableSettings.CLASSLOADERS,
                DevToolsClassLoaders.preferRestartClassLoader(connectionSource.getClass().getClassLoader()));
    }

    /**
     * Add the given annotated classes in a batch.
     * @see #addAnnotatedClass
     * @see #scanPackages
     */
    public void addAnnotatedClasses(Class<?>... annotatedClasses) {
        for (Class<?> annotatedClass : annotatedClasses) {
            addAnnotatedClass(annotatedClass);
        }
    }

    @Override
    public Configuration addAnnotatedClass(Class annotatedClass) {
        additionalClasses.add(annotatedClass);
        return super.addAnnotatedClass(annotatedClass);
    }

    /**
     * Add the given annotated packages in a batch.
     * @see #addPackage
     * @see #scanPackages
     */
    public void addPackages(String... annotatedPackages) {
        for (String annotatedPackage :annotatedPackages) {
            addPackage(annotatedPackage);
        }
    }

    /**
     * Perform Spring-based scanning for entity classes, registering them
     * as annotated classes with this {@code Configuration}.
     * @param packagesToScan one or more Java package names
     * @throws HibernateException if scanning fails for any reason
     */
    public void scanPackages(String... packagesToScan) throws HibernateException {
        try {
            for (String pkg : packagesToScan) {
                String pattern = ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX +
                        ClassUtils.convertClassNameToResourcePath(pkg) + RESOURCE_PATTERN;
                Resource[] resources = resourcePatternResolver.getResources(pattern);
                MetadataReaderFactory readerFactory = new CachingMetadataReaderFactory(resourcePatternResolver);
                for (Resource resource : resources) {
                    if (resource.isReadable()) {
                        MetadataReader reader = readerFactory.getMetadataReader(resource);
                        String className = reader.getClassMetadata().getClassName();
                        if (matchesFilter(reader, readerFactory)) {
                            Class<?> loadedClass = resourcePatternResolver.getClassLoader().loadClass(className);
                            addAnnotatedClasses(loadedClass);
                        }
                    }
                }
            }
        }
        catch (IOException ex) {
            throw new MappingException("Failed to scan classpath for unlisted classes", ex);
        }
        catch (ClassNotFoundException ex) {
            throw new MappingException("Failed to load annotated classes from classpath", ex);
        }
    }

    /**
     * Check whether any of the configured entity type filters matches
     * the current class descriptor contained in the metadata reader.
     */
    protected boolean matchesFilter(MetadataReader reader, MetadataReaderFactory readerFactory) throws IOException {
        for (TypeFilter filter : ENTITY_TYPE_FILTERS) {
            if (filter.match(reader, readerFactory)) {
                return true;
            }
        }
        return false;
    }

    public void setSessionFactoryBeanName(String name) {
        sessionFactoryBeanName = name;
    }

    public void setDataSourceName(String name) {
        dataSourceName = name;
    }

    /* (non-Javadoc)
     * @see org.hibernate.cfg.Configuration#buildSessionFactory()
     */
    @Override
    public SessionFactory buildSessionFactory() throws HibernateException {

        // set the class loader to load Groovy classes

        // work around for HHH-2624
        SessionFactory sessionFactory;

        ClassLoader appClassLoader = resolveSessionFactoryClassLoader();

        ConfigurationHelper.resolvePlaceHolders(getProperties());

        final GrailsDomainBinder domainBinder = new GrailsDomainBinder(
                dataSourceName,
                sessionFactoryBeanName,
                hibernateMappingContext
        );

        List<Class> annotatedClasses = new ArrayList<>();
        for (PersistentEntity persistentEntity : hibernateMappingContext.getPersistentEntities()) {
            Class javaClass = persistentEntity.getJavaClass();
            if (javaClass.isAnnotationPresent(Entity.class)) {
                annotatedClasses.add(javaClass);
            }
        }

        if (!additionalClasses.isEmpty()) {
            for (Class additionalClass : additionalClasses) {
                if (GormEntity.class.isAssignableFrom(additionalClass)) {
                    hibernateMappingContext.addPersistentEntity(additionalClass);
                }
            }
        }

        addAnnotatedClasses(annotatedClasses.toArray(new Class[annotatedClasses.size()]));

        // the proxy class warm-up, started once it is known which proxy factory the session factory builds with
        final AtomicReference<ProxyClassWarmup> warmupHolder = new AtomicReference<>();
        ServiceRegistryClosingObserver closing = new ServiceRegistryClosingObserver();
        QueryTailSessionFactoryObserver queryTail = queryTailFile != null ?
                new QueryTailSessionFactoryObserver(dataSourceName, queryTailFile) : null;
        final Executor executor = bootstrapExecutor;
        // without an executor, the session factory is built on this thread, as a startup task of a start that is recorded
        final boolean recordedBuild = BackgroundStartupSteps.isRecorded(applicationStartup);
        final DataSource backgroundDataSource =
                getProperties().get(Environment.DATASOURCE) instanceof DataSource ds ? ds : null;
        ClassLoaderService classLoaderService = new ClassLoaderServiceImpl(appClassLoader) {
            @Override
            public <S> Collection<S> loadJavaServices(Class<S> serviceContract) {
                if (MetadataContributor.class.isAssignableFrom(serviceContract)) {
                    if (metadataContributor != null) {
                        return (Collection<S>) Arrays.asList(domainBinder, metadataContributor);
                    }
                    else {
                        return Collections.singletonList((S) domainBinder);
                    }
                }
                else if (SessionFactoryBuilderFactory.class.isAssignableFrom(serviceContract)) {
                    // These observe the session factory being built, whatever observer the configuration holds.
                    List<S> factories = new ArrayList<>(super.loadJavaServices(serviceContract));
                    factories.add(serviceContract.cast(closing));
                    if (queryTail != null) {
                        factories.add(serviceContract.cast(queryTail.getSessionFactoryBuilderFactory()));
                    }
                    ProxyClassWarmup warmup = warmupHolder.get();
                    if (executor == null && !recordedBuild && warmup == null) {
                        return factories;
                    }
                    // Hibernate builds the metadata on this thread and the session factory from it on the executor,
                    // or without one on this thread, as a startup task; the proxy class warm-up stops once it is built.
                    @SuppressWarnings("unchecked")
                    Collection<SessionFactoryBuilderFactory> discovered = (Collection<SessionFactoryBuilderFactory>) factories;
                    return Collections.singletonList(serviceContract.cast(BackgroundSessionFactory.builderFactory(
                            discovered, executor, appClassLoader, dataSourceName, backgroundDataSource, applicationStartup,
                            warmup != null ? warmup::stop : null)));
                }
                else if (queryTail != null && SessionFactoryServiceContributor.class.isAssignableFrom(serviceContract)) {
                    // The capture records the connections of the session factory, whatever provider hands them out.
                    List<S> contributors = new ArrayList<>(super.loadJavaServices(serviceContract));
                    contributors.add(serviceContract.cast(queryTail.getSessionFactoryServiceContributor()));
                    return contributors;
                }
                else {
                    return super.loadJavaServices(serviceContract);
                }
            }
        };
        EventListenerIntegrator eventListenerIntegrator = new EventListenerIntegrator(hibernateEventListeners, eventListeners);
        BootstrapServiceRegistry bootstrapServiceRegistry = createBootstrapServiceRegistryBuilder()
                                                                    .applyIntegrator(eventListenerIntegrator)
                                                                    .applyIntegrator(new MetadataIntegrator())
                                                                    .applyClassLoaderService(classLoaderService)
                                                                    .build();
        StrategySelector strategySelector = bootstrapServiceRegistry.getService(StrategySelector.class);

        strategySelector.registerStrategyImplementor(
                PropertyAccessStrategy.class, "traitProperty", TraitPropertyAccessStrategy.class
        );

        StandardServiceRegistryBuilder standardServiceRegistryBuilder = createStandardServiceRegistryBuilder(bootstrapServiceRegistry)
                                                                                    .applySettings(getProperties());

        // Groovy-aware entity proxies: without this, any Groovy MOP dispatch through a proxy
        // (proxy.id, getMetaClass(), truthy checks) initializes it. Hibernate 7 gets the same
        // behavior via GrailsBytecodeProvider. PojoEntityTuplizer resolves the ProxyFactoryFactory
        // from the service registry, so a provided service wins over the default initiator, and
        // over one that a library on the classpath contributes when the registry is built. A
        // ProxyFactoryFactory that a subclass registered in createStandardServiceRegistryBuilder
        // is kept, as it was before Grails 8.
        if (!registersProxyFactoryFactory(standardServiceRegistryBuilder)) {
            GrailsBytecodeProvider bytecodeProvider = new GrailsBytecodeProvider();
            standardServiceRegistryBuilder.addService(ProxyFactoryFactory.class, bytecodeProvider.getProxyFactoryFactory());
            // with the setting, threads of their own generate the proxy classes of the domain classes from here,
            // while this thread builds the mapping metadata and the session factory is built
            warmupHolder.set(startProxyClassWarmup(bytecodeProvider, appClassLoader));
        }

        ProxyClassWarmup warmup = warmupHolder.get();
        try {
            StandardServiceRegistry serviceRegistry = standardServiceRegistryBuilder.build();
            closing.registry = serviceRegistry;
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            try {
                Thread.currentThread().setContextClassLoader(appClassLoader);
                sessionFactory = super.buildSessionFactory(serviceRegistry);
            }
            finally {
                Thread.currentThread().setContextClassLoader(previous);
            }
            this.serviceRegistry = serviceRegistry;
        }
        catch (RuntimeException | Error e) {
            if (warmup != null) {
                warmup.stop();
            }
            throw e;
        }
        if (warmup != null && BackgroundSessionFactory.of(sessionFactory) == null) {
            // built on this thread, which stopped the warm-up as the build ended
            warmup.stop();
        }

        return sessionFactory;
    }

    /**
     * Starts generating the proxy classes of the domain classes of this configuration's data source on threads of
     * their own, when the setting asks for it, with the proxy factory of GORM the session factory builds its proxies
     * with.
     */
    private ProxyClassWarmup startProxyClassWarmup(GrailsBytecodeProvider bytecodeProvider, ClassLoader appClassLoader) {
        if (!proxyClassWarmup) {
            return null;
        }
        return ProxyClassWarmup.start(
                dataSourceName,
                ProxyClassWarmup.entityClasses(hibernateMappingContext.getPersistentEntities(), dataSourceName),
                new GroovyProxyClassBuilder(bytecodeProvider.getByteBuddyProxyHelper()),
                appClassLoader,
                applicationStartup);
    }

    ClassLoader resolveSessionFactoryClassLoader() {
        Object classLoaderObject = getProperties().get(AvailableSettings.CLASSLOADERS);
        ClassLoader storedClassLoader = classLoaderObject instanceof ClassLoader ?
                (ClassLoader) classLoaderObject : getClass().getClassLoader();
        // addProperties() or a custom configClass may have replaced CLASSLOADERS after the
        // setters ran. GrailsDomainBinder binds entities by class name and Hibernate resolves
        // them through this loader, so it has to see the restarted application classes.
        return DevToolsClassLoaders.preferRestartClassLoader(storedClassLoader);
    }

    /**
     * Creates the {@link BootstrapServiceRegistryBuilder} to use
     *
     * @return The {@link BootstrapServiceRegistryBuilder}
     */
    protected BootstrapServiceRegistryBuilder createBootstrapServiceRegistryBuilder() {
        return new BootstrapServiceRegistryBuilder();
    }

    /**
     * Creates the standard service registry builder. Subclasses can override to customize the creation of the StandardServiceRegistry.
     * A {@link ProxyFactoryFactory} that a subclass registers on the builder this method returns, with
     * {@link StandardServiceRegistryBuilder#addInitiator} or {@link StandardServiceRegistryBuilder#addService}, builds the
     * entity proxies in place of GORM's Groovy-aware one.
     *
     * @param bootstrapServiceRegistry The {@link BootstrapServiceRegistry}
     * @return The {@link StandardServiceRegistryBuilder}
     */
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        return new StandardServiceRegistryBuilder(bootstrapServiceRegistry);
    }

    /**
     * Default listeners.
     * @param listeners the listeners
     */
    public void setEventListeners(Map<String, Object> listeners) {
        eventListeners = listeners;
    }

    /**
     * User-specifiable extra listeners.
     * @param listeners the listeners
     */
    public void setHibernateEventListeners(HibernateEventListeners listeners) {
        hibernateEventListeners = listeners;
    }

    /**
     * Sets the executor that builds the session factories of this configuration in the background. With one,
     * {@link #buildSessionFactory()} builds the mapping metadata on the calling thread, hands the construction of
     * the session factory from that metadata, including the schema management of {@code hibernate.hbm2ddl.auto},
     * to the executor, and returns a session factory whose first use waits for the build and throws what the
     * build threw. Without one, the default, the session factory is built on the calling thread.
     *
     * @param bootstrapExecutor the executor, or null to build on the calling thread
     * @since 10.0
     * @see BackgroundSessionFactory
     */
    public void setBootstrapExecutor(Executor bootstrapExecutor) {
        this.bootstrapExecutor = bootstrapExecutor;
    }

    /**
     * Sets whether the proxy classes of the domain classes GORM maps to the data source of this configuration are
     * generated on a few threads of their own from when {@link #buildSessionFactory()} has registered GORM's proxy
     * factory, while the mapping metadata and the session factory are built, so that Hibernate finds them generated as
     * it creates the persisters. The threads stop once the session factory is built, whether on the calling thread or
     * in the background. Off by default, when Hibernate generates each proxy class as it creates the persister of the
     * entity. A {@link ProxyFactoryFactory} registered in {@link #createStandardServiceRegistryBuilder} builds the
     * proxies without it.
     *
     * @param proxyClassWarmup whether to generate the proxy classes on threads of their own
     * @since 10.0
     */
    public void setProxyClassWarmup(boolean proxyClassWarmup) {
        this.proxyClassWarmup = proxyClassWarmup;
    }

    public ServiceRegistry getServiceRegistry() {
        return serviceRegistry;
    }

    @Override
    protected void reset() {
        super.reset();
        try {
            GrailsIdentifierGeneratorFactory.applyNewInstance(this);
        }
        catch (Exception e) {
            // ignore exception
        }
    }

    public void setMetadataContributor(MetadataContributor metadataContributor) {
        this.metadataContributor = metadataContributor;
    }

    /**
     * Sets the file query-tail capture records the statements of the session factories this
     * configuration builds to. Each session factory is given an observer, and a capture, of its own,
     * which records the statements run on the connections of its service registry. The observer is
     * added to the session factory as Hibernate builds it, next to the observer the configuration
     * holds, which is left as the application set it.
     *
     * @param queryTailFile the capture file, or null to record nothing
     */
    public void setQueryTailFile(File queryTailFile) {
        this.queryTailFile = queryTailFile;
    }

    /**
     * Whether a {@link ProxyFactoryFactory} other than Hibernate's default is registered on the builder, as an initiator
     * or as a provided service. Hibernate does not expose the registrations of a builder, so its fields are read.
     */
    private static boolean registersProxyFactoryFactory(StandardServiceRegistryBuilder builder) {
        try {
            for (Object initiator : (List<?>) readBuilderField(builder, "initiators")) {
                if (initiator != ProxyFactoryFactoryInitiator.INSTANCE &&
                        ProxyFactoryFactory.class.equals(((StandardServiceInitiator<?>) initiator).getServiceInitiated())) {
                    return true;
                }
            }
            for (Object providedService : (List<?>) readBuilderField(builder, "providedServices")) {
                if (ProxyFactoryFactory.class.equals(((ProvidedService<?>) providedService).getServiceRole())) {
                    return true;
                }
            }
        }
        catch (ReflectiveOperationException | RuntimeException e) {
            LOG.warn("Could not read the services registered on the Hibernate service registry builder, so GORM's proxy factory " +
                    "replaces any ProxyFactoryFactory registered there: {}", e.toString());
        }
        return false;
    }

    private static Object readBuilderField(StandardServiceRegistryBuilder builder, String name) throws ReflectiveOperationException {
        Field field = StandardServiceRegistryBuilder.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(builder);
    }

    /**
     * Destroys the service registry of a session factory once it has closed, so that a session factory
     * closed while another of the configuration runs leaves the registry of the other alone. It is
     * added to the session factory as Hibernate builds it, by the class loader service of its registry,
     * so that it observes whatever observer the configuration holds, which it leaves as the application
     * set it; Hibernate tells that one of the closing first.
     */
    private static class ServiceRegistryClosingObserver implements SessionFactoryObserver, SessionFactoryBuilderFactory {

        private static final long serialVersionUID = 1;

        /** The registry of the session factory, set once it is built. */
        private transient StandardServiceRegistry registry;

        @Override
        public SessionFactoryBuilder getSessionFactoryBuilder(MetadataImplementor metadata, SessionFactoryBuilderImplementor defaultBuilder) {
            defaultBuilder.addSessionFactoryObservers(this);
            // none, so that Hibernate builds with its own builder, or that of another factory, which adds to it
            return null;
        }

        @Override
        public void sessionFactoryCreated(SessionFactory factory) {
        }

        @Override
        public void sessionFactoryClosed(SessionFactory factory) {
            if (registry != null) {
                ((ServiceRegistryImplementor) registry).destroy();
            }
        }
    }
}
