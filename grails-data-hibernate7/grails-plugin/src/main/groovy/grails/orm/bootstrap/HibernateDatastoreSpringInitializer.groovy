/* Copyright (C) 2014 SpringSource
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
package grails.orm.bootstrap

import javax.sql.DataSource

import groovy.transform.CompileStatic

import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import grails.spring.BeanBuilder
import org.springframework.context.ApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.support.AbstractApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.Ordered
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.PropertyResolver
import org.springframework.transaction.PlatformTransactionManager

import org.grails.datastore.gorm.bootstrap.AbstractDatastoreInitializer
import org.grails.datastore.gorm.events.GormApplicationEventMulticaster
import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory
import org.grails.datastore.gorm.support.AbstractDatastorePersistenceContextInterceptor
import org.grails.datastore.mapping.config.DatastoreServiceMethodInvokingFactoryBean
import org.grails.datastore.mapping.core.connections.AbstractConnectionSources
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.reflect.ClassUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.orm.hibernate.proxy.GrailsBytecodeProvider
import org.grails.orm.hibernate.proxy.HibernateProxyHandler
import org.grails.orm.hibernate.support.HibernateDatastoreConnectionSourcesRegistrar

/**
 * Class that handles the details of initializing GORM for Hibernate
 *
 * @author Graeme Rocher
 * @since 3.0
 */
class HibernateDatastoreSpringInitializer extends AbstractDatastoreInitializer {

    public static final String DEFAULT_DATA_SOURCE_NAME = Settings.SETTING_DATASOURCE
    public static final String DATA_SOURCES = Settings.SETTING_DATASOURCES
    public static final String TEST_DB_URL = 'jdbc:h2:mem:grailsDb;LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1'

    String defaultDataSourceBeanName = ConnectionSource.DEFAULT
    Set<String> dataSources = new LinkedHashSet<String>([defaultDataSourceBeanName])
    boolean enableReload = false
    Closure beanDefinitions
    protected ApplicationContext applicationContext

    HibernateDatastoreSpringInitializer(PropertyResolver configuration, Collection<Class> persistentClasses) {
        super(configuration, persistentClasses)
        configureDataSources(configuration)
    }

    HibernateDatastoreSpringInitializer(PropertyResolver configuration, Class... persistentClasses) {
        super(configuration, persistentClasses)
        configureDataSources(configuration)
    }

    HibernateDatastoreSpringInitializer(PropertyResolver configuration, String... packages) {
        super(configuration, packages)
        configureDataSources(configuration)
    }

    HibernateDatastoreSpringInitializer(Map configuration, Class... persistentClasses) {
        super(configuration, persistentClasses)
        configureDataSources(this.configuration)
    }

    HibernateDatastoreSpringInitializer(Map configuration, Collection<Class> persistentClasses) {
        super(configuration, persistentClasses)
        configureDataSources(this.configuration)
    }

    @CompileStatic
    void configureDataSources(PropertyResolver config) {

        // The datastore always creates the default connection source, whether or not it is configured
        Set<String> dataSourceNames = new LinkedHashSet<String>([defaultDataSourceBeanName])

        if (config != null) {
            Map dataSources = config.getProperty(DATA_SOURCES, Map, Collections.emptyMap())

            if (dataSources != null && !dataSources.isEmpty()) {
                dataSourceNames.addAll(AbstractConnectionSources.toValidConnectionSourceNames(dataSources))
            }
        }
        this.dataSources = dataSourceNames
    }

    @Override
    protected Class<AbstractDatastorePersistenceContextInterceptor> getPersistenceInterceptorClass() {
        getClass().classLoader.loadClass('org.grails.plugin.hibernate.support.HibernatePersistenceContextInterceptor') as Class<AbstractDatastorePersistenceContextInterceptor>
    }

    /**
     * Configures an in-memory test data source, don't use in production
     */
    @Override
    ApplicationContext configure() {
        GenericApplicationContext applicationContext = createApplicationContext()
        this.applicationContext = applicationContext
        configureForBeanDefinitionRegistry(applicationContext)
        applicationContext.refresh()
        return applicationContext
    }

    void configureForBeanDefinitionRegistry(BeanDefinitionRegistry beanDefinitionRegistry) {
        def definitions = getBeanDefinitions(beanDefinitionRegistry)
        BeanBuilder beanBuilder = new BeanBuilder()
        beanBuilder.beans(definitions)
        if (this.beanDefinitions != null) {
            beanBuilder.beans(this.beanDefinitions)
        }
        beanBuilder.registerBeans(beanDefinitionRegistry)
        if (!beanDefinitionRegistry.containsBeanDefinition('hibernateDatastore')) {
            throw new IllegalStateException('Failed to register hibernateDatastore bean!')
        }
    }

    @CompileStatic
    ApplicationContext configureForDataSource(DataSource dataSource) {
        GenericApplicationContext applicationContext = createApplicationContext()
        applicationContext.beanFactory.registerSingleton(DEFAULT_DATA_SOURCE_NAME, dataSource)
        configureForBeanDefinitionRegistry(applicationContext)
        applicationContext.refresh()
        return applicationContext
    }

    /**
     * Whether a multicaster is already defined, or the context is already running with one. One that is defined later
     * is found by the {@link GormApplicationEventMulticasterRegistrar}.
     */
    @CompileStatic
    private static boolean hasApplicationEventMulticaster(BeanDefinitionRegistry registry) {
        if (registry == null) {
            return false
        }
        String beanName = AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME
        if (registry.containsBeanDefinition(beanName)) {
            return true
        }
        Object singletons = registry instanceof ConfigurableApplicationContext ?
                ((ConfigurableApplicationContext) registry).beanFactory : registry
        singletons instanceof SingletonBeanRegistry && ((SingletonBeanRegistry) singletons).containsSingleton(beanName)
    }

    Closure getBeanDefinitions(BeanDefinitionRegistry beanDefinitionRegistry) {
        return { ->
            def common = getCommonConfiguration(beanDefinitionRegistry, 'hibernate')
            common.delegate = delegate
            common.call()

            // for unwrapping / inspecting proxies
            hibernateProxyHandler(HibernateProxyHandler)

            hibernateBytecodeProvider(GrailsBytecodeProvider)

            def config = this.configuration
            Object configurationReference = configurationReference(beanDefinitionRegistry)
            final boolean isGrailsPresent = isGrailsPresent()
            def appContext = this.applicationContext
            // Registered rather than built here, so what the datastore holds is a reference the
            // container can build. Holding the publisher itself puts a live object in the
            // definition, and generating code for a definition means writing out what it holds --
            // which a publisher bound to a running context is not.
            grailsDatastoreEventPublisher(findEventPublisherClass(beanDefinitionRegistry))
            // Lets GORM skip the load events that nothing receives. An application or a plugin that defines its own
            // multicaster keeps it, and then every load event is published. Those definitions may not be registered
            // yet, so the multicaster is not defined here but once all of them are.
            if (!hasApplicationEventMulticaster(beanDefinitionRegistry)) {
                gormApplicationEventMulticasterRegistrar(GormApplicationEventMulticasterRegistrar) { bean ->
                    bean.role = BeanDefinition.ROLE_INFRASTRUCTURE
                }
            }
            dataSourceConnectionSourceFactory(CachedDataSourceConnectionSourceFactory)
            hibernateConnectionSourceFactory(HibernateConnectionSourceFactory, ref('hibernateBytecodeProvider'), persistentClasses as Class[]) { bean ->
                bean.autowire = true
                dataSourceConnectionSourceFactory = ref('dataSourceConnectionSourceFactory')
                if (appContext != null) {
                    applicationContext = appContext
                }
            }
            hibernateDatastore(HibernateDatastore, configurationReference, hibernateConnectionSourceFactory, ref('grailsDatastoreEventPublisher')) { bean ->
                bean.primary = true
            }
            sessionFactory(hibernateDatastore: 'getSessionFactory') { bean ->
                bean.primary = true
            }
            transactionManager(hibernateDatastore: 'getTransactionManager') { bean ->
                bean.primary = true
            }
            autoTimestampEventListener(hibernateDatastore: 'getAutoTimestampEventListener')
            getBeanDefinition('transactionManager').beanClass = PlatformTransactionManager

            for (String dataSourceName in dataSources) {
                if (dataSourceName == defaultDataSourceBeanName) continue

                "dataSource_$dataSourceName"(hibernateDatastore: 'getDataSource', dataSourceName)
                "sessionFactory_$dataSourceName"(hibernateDatastore: 'getSessionFactory', dataSourceName)
                "transactionManager_$dataSourceName"(hibernateDatastore: 'getTransactionManager', dataSourceName)
            }

            hibernateDatastoreConnectionSourcesRegistrar(HibernateDatastoreConnectionSourcesRegistrar, dataSources)
            // domain model mapping context, used for configuration
            grailsDomainClassMappingContext(hibernateDatastore: 'getMappingContext')

            loadDataServices(null)
                    .each { serviceName, serviceClass ->
                        "$serviceName"(DatastoreServiceMethodInvokingFactoryBean, serviceClass) {
                            targetObject = ref('hibernateDatastore')
                            targetMethod = 'getService'
                            arguments = [serviceClass]
                        }
                    }

            if (isGrailsPresent) {
                if (ClassUtils.isPresent('org.grails.plugin.hibernate.support.AggregatePersistenceContextInterceptor')) {
                    ClassLoader cl = ClassUtils.getClassLoader()
                    persistenceInterceptor(cl.loadClass('org.grails.plugin.hibernate.support.AggregatePersistenceContextInterceptor'), ref('hibernateDatastore'))
                    proxyHandler(cl.loadClass('org.grails.datastore.gorm.proxy.ProxyHandlerAdapter'), ref('hibernateProxyHandler'))
                }

                boolean osivEnabled = config.getProperty('hibernate.osiv.enabled', Boolean, true)
                boolean isWebApplication = isWebApplicationRegistry(beanDefinitionRegistry) ||
                        beanDefinitionRegistry?.containsBeanDefinition('grailsControllerHelper')

                if (isWebApplication && osivEnabled && ClassUtils.isPresent('org.grails.plugin.hibernate.support.GrailsOpenSessionInViewInterceptor')) {
                    ClassLoader cl = ClassUtils.getClassLoader()
                    boolean lazyOsiv = config.getProperty('hibernate.osiv.lazy', Boolean, false)
                    openSessionInViewInterceptor(cl.loadClass('org.grails.plugin.hibernate.support.GrailsOpenSessionInViewInterceptor')) {
                        hibernateDatastore = ref('hibernateDatastore')
                        lazy = lazyOsiv
                    }
                }
            }
        }
    }

    protected GenericApplicationContext createApplicationContext() {
        GenericApplicationContext applicationContext = new GenericApplicationContext()
        if (configuration instanceof ConfigurableEnvironment) {
            applicationContext.environment = (ConfigurableEnvironment) configuration
        }
        applicationContext
    }

    /**
     * Defines the {@link GormApplicationEventMulticaster} unless the context has a multicaster of its own. The context
     * runs it after the configuration classes, the plugins and the application have registered their bean definitions,
     * and before it looks up the multicaster to use.
     *
     * @since 10.0
     */
    @CompileStatic
    static class GormApplicationEventMulticasterRegistrar implements BeanFactoryPostProcessor, Ordered {

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
            String beanName = AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME
            // The check the context itself makes, which includes aliases and leaves out the parent context
            if (beanFactory instanceof BeanDefinitionRegistry && !beanFactory.containsLocalBean(beanName)) {
                ((BeanDefinitionRegistry) beanFactory).registerBeanDefinition(
                        beanName, new RootBeanDefinition(GormApplicationEventMulticaster))
            }
        }

        @Override
        int getOrder() {
            Ordered.LOWEST_PRECEDENCE
        }
    }

}
