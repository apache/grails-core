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
import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executor;

import javax.sql.DataSource;

import jakarta.annotation.Nullable;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.MappedSuperclass;

import org.hibernate.HibernateException;
import org.hibernate.MappingException;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.BootstrapServiceRegistry;
import org.hibernate.boot.registry.BootstrapServiceRegistryBuilder;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.boot.registry.classloading.internal.ClassLoaderServiceImpl;
import org.hibernate.boot.registry.classloading.spi.ClassLoaderService;
import org.hibernate.boot.spi.AdditionalMappingContributor;
import org.hibernate.boot.spi.SessionFactoryBuilderFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.BytecodeSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.cfg.Environment;
import org.hibernate.cfg.JdbcSettings;
import org.hibernate.cfg.QuerySettings;
import org.hibernate.context.spi.CurrentSessionContext;
import org.hibernate.internal.util.config.ConfigurationHelper;
import org.hibernate.persister.internal.PersisterClassResolverInitiator;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.service.spi.SessionFactoryServiceContributor;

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

import org.apache.grails.data.hibernate7.core.querytail.QueryTailSessionFactoryObserver;
import org.grails.datastore.gorm.GormEntity;
import org.grails.datastore.gorm.jdbc.connections.DataSourceSettings;
import org.grails.datastore.mapping.core.connections.ConnectionSource;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.reflect.DevToolsClassLoaders;
import org.grails.orm.hibernate.EventListenerIntegrator;
import org.grails.orm.hibernate.GrailsSessionContext;
import org.grails.orm.hibernate.HibernateEventListeners;
import org.grails.orm.hibernate.MetadataIntegrator;
import org.grails.orm.hibernate.cfg.domainbinding.binder.GrailsDomainBinder;
import org.grails.orm.hibernate.cfg.domainbinding.util.NamingStrategyProvider;
import org.grails.orm.hibernate.persister.GormPersisterClassResolver;
import org.grails.orm.hibernate.proxy.GrailsBytecodeProvider;
import org.grails.orm.hibernate.proxy.GrailsProxyFactoryFactory;
import org.grails.orm.hibernate.proxy.GroovyProxyClassBuilder;
import org.grails.orm.hibernate.query.RestrictedCollectionSqmTranslatorFactory;

/**
 * A Configuration that uses a MappingContext to configure Hibernate
 *
 * @since 5.0
 */
@SuppressWarnings({"rawtypes", "PMD.UseProperClassLoader", "PMD.DataflowAnomalyAnalysis", "PMD.CloseResource"})
public class HibernateMappingContextConfiguration extends Configuration
        implements ApplicationContextAware, Serializable {

    @Serial
    private static final long serialVersionUID = -7115087342689305517L;

    private static final String RESOURCE_PATTERN = "/**/*.class";

    private static final TypeFilter[] ENTITY_TYPE_FILTERS = new TypeFilter[] {
        new AnnotationTypeFilter(Entity.class, false),
        new AnnotationTypeFilter(Embeddable.class, false),
        new AnnotationTypeFilter(MappedSuperclass.class, false)
    };
    private static final String FALSE_LITERAL = "false";
    private final Class<? extends CurrentSessionContext> currentSessionContext = GrailsSessionContext.class;
    //    private MetadataContributor metadataContributor;
    private final Set<Class> additionalClasses = new HashSet<>();
    protected String sessionFactoryBeanName = "sessionFactory";
    protected String dataSourceName = ConnectionSource.DEFAULT;
    protected transient HibernateMappingContext hibernateMappingContext;
    private transient HibernateEventListeners hibernateEventListeners;
    private Map<String, Object> eventListeners;
    private transient ServiceRegistry serviceRegistry;
    private transient ResourcePatternResolver resourcePatternResolver = new PathMatchingResourcePatternResolver();
    private transient NamingStrategyProvider namingStrategyProvider = new NamingStrategyProvider();
    protected GrailsBytecodeProvider bytecodeProvider;
    private transient File queryTailFile;
    private transient Executor bootstrapExecutor;
    private transient boolean proxyClassWarmup;
    private transient ApplicationStartup applicationStartup = ApplicationStartup.DEFAULT;

    public void setBytecodeProvider(GrailsBytecodeProvider bytecodeProvider) {
        this.bytecodeProvider = bytecodeProvider;
    }

    public NamingStrategyProvider getNamingStrategyProvider() {
        return namingStrategyProvider;
    }

    public void setNamingStrategyProvider(NamingStrategyProvider namingStrategyProvider) {
        this.namingStrategyProvider = namingStrategyProvider;
    }

    public MappingCacheHolder getMappingCacheHolder() {
        return hibernateMappingContext != null ? hibernateMappingContext.getMappingCacheHolder() : null;
    }

    public void setHibernateMappingContext(HibernateMappingContext hibernateMappingContext) {
        this.hibernateMappingContext = hibernateMappingContext;
    }

    @Override
    public void setApplicationContext(@Nullable ApplicationContext applicationContext) throws BeansException {
        resourcePatternResolver = ResourcePatternUtils.getResourcePatternResolver(applicationContext);
        // records a session factory built in the background, and the waits for it, with the start of the context
        applicationStartup = applicationContext instanceof ConfigurableApplicationContext configurable ?
                configurable.getApplicationStartup() : ApplicationStartup.DEFAULT;
        String dsName = ConnectionSource.DEFAULT.equals(dataSourceName) ? "dataSource" : "dataSource_" + dataSourceName;
        Properties properties = getProperties();

        if (applicationContext != null) {
            if (!properties.containsKey(JdbcSettings.JAKARTA_NON_JTA_DATASOURCE) && applicationContext.containsBean(dsName)) {
                properties.put(JdbcSettings.JAKARTA_NON_JTA_DATASOURCE, applicationContext.getBean(dsName));
            }
            properties.put(Environment.CURRENT_SESSION_CONTEXT_CLASS, currentSessionContext.getName());
            properties.put(
                    "hibernate.enhancer.bytecodeprovider.instance",
                getGrailsBytecodeProvider());
            properties.put("hibernate.bytecode.allow_enhancement_as_proxy", FALSE_LITERAL);
            properties.put("hibernate.bytecode.enhancement_metadata_cache", FALSE_LITERAL);
            properties.put("hibernate.enhancer.enableLazyInitialization", FALSE_LITERAL);
            properties.put("hibernate.enhancer.enableDirtyTracking", FALSE_LITERAL);
            properties.put("hibernate.enhancer.enableAssociationManagement", FALSE_LITERAL);
            ClassLoader applicationClassLoader = applicationContext.getClassLoader();
            // Keep CLASSLOADERS absent when the context loader is null and DevTools restart is not
            // active so buildSessionFactory can fall back to this class's loader.
            if (applicationClassLoader != null ||
                    DevToolsClassLoaders.isRestartClassLoaderOrDescendant(Thread.currentThread().getContextClassLoader())) {
                properties.put(AvailableSettings.CLASSLOADERS,
                        DevToolsClassLoaders.preferRestartClassLoader(applicationClassLoader));
            }
        }
    }

    protected GrailsBytecodeProvider getGrailsBytecodeProvider() {
        return bytecodeProvider != null ? bytecodeProvider : new GrailsBytecodeProvider();
    }

    /**
     * Set the target SQL {@link DataSource}
     *
     * @param connectionSource The data source to use
     */
    public void setDataSourceConnectionSource(ConnectionSource<DataSource, DataSourceSettings> connectionSource) {
        this.dataSourceName = connectionSource.getName();
        DataSource source = connectionSource.getSource();
        getProperties().put(JdbcSettings.JAKARTA_NON_JTA_DATASOURCE, source);
        getProperties().put(Environment.CURRENT_SESSION_CONTEXT_CLASS, GrailsSessionContext.class.getName());
        setBytecodeProvider(getGrailsBytecodeProvider());
        getProperties().put(AvailableSettings.CLASSLOADERS,
                DevToolsClassLoaders.preferRestartClassLoader(connectionSource.getClass().getClassLoader()));
    }

    /**
     * Add the given annotated classes in a batch.
     *
     * @return Configuration
     * @see #addAnnotatedClass
     * @see #scanPackages
     */
    @Override
    public Configuration addAnnotatedClasses(Class... annotatedClasses) {
        for (Class<?> annotatedClass : annotatedClasses) {
            addAnnotatedClass(annotatedClass);
        }
        return this;
    }

    @Override
    public Configuration addAnnotatedClass(Class annotatedClass) {
        additionalClasses.add(annotatedClass);
        return super.addAnnotatedClass(annotatedClass);
    }

    @Override
    public HibernateMappingContextConfiguration addPackages(String... annotatedPackages) {
        for (String annotatedPackage : annotatedPackages) {
            addPackage(annotatedPackage);
        }
        return this;
    }

    /**
     * Perform Spring-based scanning for entity classes, registering them as annotated classes with
     * this {@code Configuration}.
     *
     * @param packagesToScan one or more Java package names
     * @throws HibernateException if scanning fails for any reason
     */
    public void scanPackages(String... packagesToScan) throws HibernateException {
        try {
            MetadataReaderFactory readerFactory = new CachingMetadataReaderFactory(resourcePatternResolver);
            for (String pkg : packagesToScan) {
                String pattern = ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX +
                        ClassUtils.convertClassNameToResourcePath(pkg) +
                        RESOURCE_PATTERN;
                Resource[] resources = resourcePatternResolver.getResources(pattern);
                for (Resource resource : resources) {
                    if (resource.isReadable()) {
                        MetadataReader reader = readerFactory.getMetadataReader(resource);
                        String className = reader.getClassMetadata().getClassName();
                        if (matchesFilter(reader, readerFactory)) {
                            ClassLoader classLoader = resourcePatternResolver.getClassLoader();
                            Class<?> loadedClass = classLoader != null ?
                                    classLoader.loadClass(className) :
                                    ClassUtils.forName(className, null);
                            addAnnotatedClasses(loadedClass);
                        }
                    }
                }
            }
        } catch (IOException ex) {
            throw new MappingException("Failed to scan classpath for unlisted classes", ex);
        } catch (ClassNotFoundException ex) {
            throw new MappingException("Failed to load annotated classes from classpath", ex);
        }
    }

    /**
     * Check whether any of the configured entity type filters matches the current class descriptor
     * contained in the metadata reader.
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
        // 1. FORCE the custom bytecode provider instance right before bootstrap
        // This bypasses the ServiceLoader and ensures your GrailsBytecodeProvider is used.
        GrailsBytecodeProvider bytecodeProvider = getGrailsBytecodeProvider();
        getProperties()
                .put(
                        BytecodeSettings.BYTECODE_PROVIDER_INSTANCE,
                        bytecodeProvider);

        // set the class loader to load Groovy classes

        ClassLoader appClassLoader = resolveSessionFactoryClassLoader();

        ConfigurationHelper.resolvePlaceHolders(getProperties());

        // Hibernate 7 tests the emptiness of a collection without its restriction; this translator tests it
        // with a size subquery instead, which applies the restriction (apache/grails-core#16748)
        getProperties().putIfAbsent(QuerySettings.SEMANTIC_QUERY_TRANSLATOR,
                RestrictedCollectionSqmTranslatorFactory.class.getName());

        // Hibernate 7 leaves a nullable element column out of the delete of one row of a set, which then deletes every
        // row of the owner; this resolver gives a set of entities in a join table a persister that deletes by the
        // element too (apache/grails-core#16691)
        getProperties().putIfAbsent(PersisterClassResolverInitiator.IMPL_NAME,
                GormPersisterClassResolver.class.getName());

        final GrailsDomainBinder domainBinder = new GrailsDomainBinder(
                dataSourceName,
                sessionFactoryBeanName,
                hibernateMappingContext,
                namingStrategyProvider,
                hibernateMappingContext.getMappingCacheHolder());

        List<Class> annotatedClasses = new ArrayList<>();
        for (PersistentEntity persistentEntity : hibernateMappingContext.getPersistentEntities()) {
            Class<?> javaClass = persistentEntity.getJavaClass();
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

        addAnnotatedClasses(annotatedClasses.toArray(new Class[0]));

        // with the setting, threads of their own generate the proxy classes of the domain classes from here, while
        // this thread builds the mapping metadata and the session factory is built
        final ProxyClassWarmup warmup = startProxyClassWarmup(bytecodeProvider, appClassLoader);
        try {
            return buildSessionFactoryWith(bytecodeProvider, appClassLoader, domainBinder, warmup);
        }
        catch (RuntimeException | Error e) {
            if (warmup != null) {
                warmup.stop();
            }
            throw e;
        }
    }

    private SessionFactory buildSessionFactoryWith(
            GrailsBytecodeProvider bytecodeProvider,
            ClassLoader appClassLoader,
            GrailsDomainBinder domainBinder,
            ProxyClassWarmup warmup) {
        // work around for HHH-2624
        SessionFactory sessionFactory;
        QueryTailSessionFactoryObserver queryTail = queryTailFile != null ?
                new QueryTailSessionFactoryObserver(dataSourceName, queryTailFile) : null;
        final Executor executor = bootstrapExecutor;
        // without an executor, the session factory is built on this thread, as a startup task of a start that is recorded
        final boolean recordedBuild = BackgroundStartupSteps.isRecorded(applicationStartup);
        final DataSource backgroundDataSource =
                getProperties().get(JdbcSettings.JAKARTA_NON_JTA_DATASOURCE) instanceof DataSource ds ? ds : null;
        ClassLoaderService classLoaderService = new ClassLoaderServiceImpl(appClassLoader) {
            @Override
            public <S> Collection<S> loadJavaServices(Class<S> serviceContract) {
                // Ensure Grails contributes mappings for GORM entities even if they lack JPA @Entity
                if (AdditionalMappingContributor.class.isAssignableFrom(serviceContract)) {
                    // Include the GrailsDomainBinder first, then any other contributors
                    // discovered by the parent classloader (e.g., Envers AdditionalMappingContributorImpl).
                    // Without this, Envers' AdditionalMappingContributor would be excluded,
                    // preventing EnversService from being initialized before EnversIntegrator runs.
                    Collection<S> parentContributors = super.loadJavaServices(serviceContract);
                    @SuppressWarnings("unchecked")
                    S grailsBinder = (S) domainBinder;
                    List<S> allContributors = new ArrayList<>(parentContributors.size() + 1);
                    allContributors.add(grailsBinder);
                    allContributors.addAll(parentContributors);
                    return allContributors;
                }
                if ((queryTail != null || executor != null || recordedBuild || warmup != null) &&
                        SessionFactoryBuilderFactory.class.isAssignableFrom(serviceContract)) {
                    List<S> factories = new ArrayList<>(super.loadJavaServices(serviceContract));
                    if (queryTail != null) {
                        // The capture observes the session factory being built, whatever observer the configuration holds.
                        factories.add(serviceContract.cast(queryTail.getSessionFactoryBuilderFactory()));
                    }
                    if (executor == null && !recordedBuild && warmup == null) {
                        return factories;
                    }
                    // Hibernate builds the metadata on this thread and the session factory from it on the executor,
                    // or without one on this thread, as a startup task; the proxy class warm-up stops once it is built.
                    @SuppressWarnings("unchecked")
                    Collection<SessionFactoryBuilderFactory> discovered =
                            (Collection<SessionFactoryBuilderFactory>) factories;
                    return List.of(serviceContract.cast(BackgroundSessionFactory.builderFactory(
                            discovered, executor, appClassLoader, dataSourceName, backgroundDataSource, applicationStartup,
                            warmup != null ? warmup::stop : null)));
                }
                if (queryTail != null && SessionFactoryServiceContributor.class.isAssignableFrom(serviceContract)) {
                    // The capture records the connections of the session factory, whatever provider hands them out.
                    List<S> contributors = new ArrayList<>(super.loadJavaServices(serviceContract));
                    contributors.add(serviceContract.cast(queryTail.getSessionFactoryServiceContributor()));
                    return contributors;
                }
                return super.loadJavaServices(serviceContract);
            }
        };
        EventListenerIntegrator eventListenerIntegrator =
                new EventListenerIntegrator(hibernateEventListeners, eventListeners);
        BootstrapServiceRegistry bootstrapServiceRegistry = createBootstrapServiceRegistryBuilder()
                .applyIntegrator(eventListenerIntegrator)
                .applyIntegrator(new MetadataIntegrator())
                .applyClassLoaderService(classLoaderService)
                .build();

        StandardServiceRegistryBuilder standardServiceRegistryBuilder =
                createStandardServiceRegistryBuilder(bootstrapServiceRegistry).applySettings((Map) getProperties());

        Object dataSource = getProperties().get(JdbcSettings.JAKARTA_NON_JTA_DATASOURCE);
        if (dataSource instanceof DataSource) {
            standardServiceRegistryBuilder.applySetting(JdbcSettings.JAKARTA_NON_JTA_DATASOURCE, dataSource);
        }

        standardServiceRegistryBuilder.addService(org.hibernate.bytecode.spi.BytecodeProvider.class, bytecodeProvider);

        StandardServiceRegistry ssr = standardServiceRegistryBuilder.build();
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(appClassLoader);
            sessionFactory = super.buildSessionFactory(ssr);
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
        if (warmup != null && BackgroundSessionFactory.of(sessionFactory) == null) {
            // built on this thread, which stopped the warm-up as the build ended
            warmup.stop();
        }
        this.serviceRegistry = ssr;

        return sessionFactory;
    }

    /**
     * Starts generating the proxy classes of the domain classes of this configuration's data source on threads of
     * their own, when the setting asks for it and the session factory builds its proxies with the proxy factory of
     * GORM, which the warm-up generates the classes for.
     */
    private ProxyClassWarmup startProxyClassWarmup(GrailsBytecodeProvider bytecodeProvider, ClassLoader appClassLoader) {
        if (!proxyClassWarmup ||
                bytecodeProvider.getProxyFactoryFactory().getClass() != GrailsProxyFactoryFactory.class) {
            return null;
        }
        return ProxyClassWarmup.start(
                dataSourceName,
                ProxyClassWarmup.entityClasses(hibernateMappingContext.getPersistentEntities(), dataSourceName),
                new GroovyProxyClassBuilder(bytecodeProvider.getProxyHelper(), bytecodeProvider.getByteBuddyState()),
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
     * Creates the standard service registry builder. Subclasses can override to customize the
     * creation of the StandardServiceRegistry
     *
     * @param bootstrapServiceRegistry The {@link BootstrapServiceRegistry}
     * @return The {@link StandardServiceRegistryBuilder}
     */
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(
            BootstrapServiceRegistry bootstrapServiceRegistry) {
        return new StandardServiceRegistryBuilder(bootstrapServiceRegistry);
    }

    /**
     * Default listeners.
     *
     * @param listeners the listeners
     */
    public void setEventListeners(Map<String, Object> listeners) {
        eventListeners = listeners;
    }

    /**
     * User-specifiable extra listeners.
     *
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
     * generated on a few threads of their own from when {@link #buildSessionFactory()} is called, while the mapping
     * metadata and the session factory are built, so that Hibernate finds them generated as it creates the persisters.
     * The threads stop once the session factory is built, whether on the calling thread or in the background. Off by
     * default, when Hibernate generates each proxy class as it creates the persister of the entity.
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
}
