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

import javax.sql.DataSource;

import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.MappedSuperclass;

import org.hibernate.HibernateException;
import org.hibernate.MappingException;
import org.hibernate.SessionFactory;
import org.hibernate.SessionFactoryObserver;
import org.hibernate.boot.registry.BootstrapServiceRegistry;
import org.hibernate.boot.registry.BootstrapServiceRegistryBuilder;
import org.hibernate.boot.registry.StandardServiceInitiator;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.boot.registry.classloading.internal.ClassLoaderServiceImpl;
import org.hibernate.boot.registry.classloading.spi.ClassLoaderService;
import org.hibernate.boot.registry.selector.spi.StrategySelector;
import org.hibernate.boot.spi.MetadataContributor;
import org.hibernate.bytecode.internal.ProxyFactoryFactoryInitiator;
import org.hibernate.bytecode.spi.BasicProxyFactory;
import org.hibernate.bytecode.spi.ProxyFactoryFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.cfg.Environment;
import org.hibernate.context.spi.CurrentSessionContext;
import org.hibernate.engine.config.spi.ConfigurationService;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.internal.util.config.ConfigurationHelper;
import org.hibernate.property.access.spi.PropertyAccessStrategy;
import org.hibernate.proxy.ProxyFactory;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.service.internal.ProvidedService;
import org.hibernate.service.spi.Configurable;
import org.hibernate.service.spi.ServiceException;
import org.hibernate.service.spi.ServiceRegistryAwareService;
import org.hibernate.service.spi.ServiceRegistryImplementor;
import org.hibernate.service.spi.Startable;
import org.hibernate.service.spi.Stoppable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternUtils;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.util.ClassUtils;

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

    public void setHibernateMappingContext(HibernateMappingContext hibernateMappingContext) {
        this.hibernateMappingContext = hibernateMappingContext;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        resourcePatternResolver = ResourcePatternUtils.getResourcePatternResolver(applicationContext);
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

        setSessionFactoryObserver(new SessionFactoryObserver() {
            private static final long serialVersionUID = 1;

            public void sessionFactoryCreated(SessionFactory factory) {}

            public void sessionFactoryClosed(SessionFactory factory) {
                if (serviceRegistry != null) {
                    ((ServiceRegistryImplementor) serviceRegistry).destroy();
                }
            }
        });

        StandardServiceRegistryBuilder standardServiceRegistryBuilder = createStandardServiceRegistryBuilder(bootstrapServiceRegistry)
                                                                                    .applySettings(getProperties());

        // Groovy-aware entity proxies: without this, any Groovy MOP dispatch through a proxy
        // (proxy.id, getMetaClass(), truthy checks) initializes it. Hibernate 7 gets the same
        // behavior via GrailsBytecodeProvider. PojoEntityTuplizer resolves the ProxyFactoryFactory
        // from the service registry, so a provided service wins over the default initiator, and
        // over one that a library on the classpath contributes when the registry is built. A
        // ProxyFactoryFactory that a subclass registered in createStandardServiceRegistryBuilder
        // is kept, as it was before Grails 8, also over one that a library contributes.
        InitiatedProxyFactoryFactory initiatedProxyFactoryFactory = registerProxyFactoryFactory(standardServiceRegistryBuilder);

        StandardServiceRegistry serviceRegistry = standardServiceRegistryBuilder.build();
        if (initiatedProxyFactoryFactory != null) {
            try {
                initiatedProxyFactoryFactory.initiate((ServiceRegistryImplementor) serviceRegistry);
            }
            catch (RuntimeException e) {
                StandardServiceRegistryBuilder.destroy(serviceRegistry);
                throw e;
            }
        }
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(appClassLoader);
            sessionFactory = super.buildSessionFactory(serviceRegistry);
        }
        finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
        this.serviceRegistry = serviceRegistry;

        return sessionFactory;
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
     * entity proxies in place of GORM's Groovy-aware one, and in place of one that a library on the classpath contributes.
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
     * Registers the {@link ProxyFactoryFactory} that builds the entity proxies: GORM's Groovy-aware one, unless one
     * other than Hibernate's default is registered on the builder. Hibernate does not expose the registrations of a
     * builder, so its fields are read.
     * <p>
     * A provided service is left as it is: it wins over every initiator. An initiator would lose to an initiator that
     * a library contributes when the registry is built, since the later one wins, so the service it initiates is
     * registered as a provided service.
     *
     * @return the provided service to initiate once the registry is built, or {@code null} when there is none
     */
    @SuppressWarnings("unchecked")
    private static InitiatedProxyFactoryFactory registerProxyFactoryFactory(StandardServiceRegistryBuilder builder) {
        StandardServiceInitiator<ProxyFactoryFactory> registeredInitiator = null;
        try {
            for (Object providedService : (List<?>) readBuilderField(builder, "providedServices")) {
                if (ProxyFactoryFactory.class.equals(((ProvidedService<?>) providedService).getServiceRole())) {
                    return null;
                }
            }
            for (Object initiator : (List<?>) readBuilderField(builder, "initiators")) {
                if (initiator != ProxyFactoryFactoryInitiator.INSTANCE &&
                        ProxyFactoryFactory.class.equals(((StandardServiceInitiator<?>) initiator).getServiceInitiated())) {
                    registeredInitiator = (StandardServiceInitiator<ProxyFactoryFactory>) initiator;
                }
            }
        }
        catch (ReflectiveOperationException | RuntimeException e) {
            registeredInitiator = null;
            LOG.warn("Could not read the services registered on the Hibernate service registry builder, so GORM's proxy factory " +
                    "replaces any ProxyFactoryFactory registered there: {}", e.toString());
        }
        if (registeredInitiator == null) {
            builder.addService(ProxyFactoryFactory.class, new GrailsBytecodeProvider().getProxyFactoryFactory());
            return null;
        }
        InitiatedProxyFactoryFactory initiatedProxyFactoryFactory = new InitiatedProxyFactoryFactory(registeredInitiator);
        builder.addService(ProxyFactoryFactory.class, initiatedProxyFactoryFactory);
        return initiatedProxyFactoryFactory;
    }

    private static Object readBuilderField(StandardServiceRegistryBuilder builder, String name) throws ReflectiveOperationException {
        Field field = StandardServiceRegistryBuilder.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(builder);
    }

    /**
     * The {@link ProxyFactoryFactory} of an initiator, as a provided service. The registry does not initiate, inject,
     * configure or start a provided service, so this does it for the initiated one, once the registry is built.
     */
    private static final class InitiatedProxyFactoryFactory implements ProxyFactoryFactory, Stoppable {

        private static final long serialVersionUID = 1L;

        private final transient StandardServiceInitiator<ProxyFactoryFactory> initiator;

        private ProxyFactoryFactory initiated;

        private InitiatedProxyFactoryFactory(StandardServiceInitiator<ProxyFactoryFactory> initiator) {
            this.initiator = initiator;
        }

        private void initiate(ServiceRegistryImplementor serviceRegistry) {
            Map<?, ?> settings = serviceRegistry.getService(ConfigurationService.class).getSettings();
            ProxyFactoryFactory proxyFactoryFactory = initiator.initiateService(settings, serviceRegistry);
            if (proxyFactoryFactory == null) {
                throw new ServiceException("The initiator [" + initiator.getClass().getName() + "] created no ProxyFactoryFactory");
            }
            if (proxyFactoryFactory instanceof ServiceRegistryAwareService serviceRegistryAware) {
                serviceRegistryAware.injectServices(serviceRegistry);
            }
            if (proxyFactoryFactory instanceof Configurable configurable) {
                configurable.configure(settings);
            }
            if (proxyFactoryFactory instanceof Startable startable) {
                startable.start();
            }
            initiated = proxyFactoryFactory;
        }

        @Override
        public ProxyFactory buildProxyFactory(SessionFactoryImplementor sessionFactory) {
            return initiated.buildProxyFactory(sessionFactory);
        }

        @Override
        @SuppressWarnings("rawtypes")
        public BasicProxyFactory buildBasicProxyFactory(Class superClass, Class[] interfaces) {
            return initiated.buildBasicProxyFactory(superClass, interfaces);
        }

        @Override
        @SuppressWarnings("rawtypes")
        public BasicProxyFactory buildBasicProxyFactory(Class superClassOrInterface) {
            return initiated.buildBasicProxyFactory(superClassOrInterface);
        }

        @Override
        public void stop() {
            if (initiated instanceof Stoppable stoppable) {
                stoppable.stop();
            }
        }
    }
}
