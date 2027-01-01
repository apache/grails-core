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

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.ApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.PropertyResolver

import grails.spring.BeanBuilder
import org.grails.datastore.gorm.bootstrap.AbstractDatastoreInitializer
import org.grails.datastore.gorm.support.AbstractDatastorePersistenceContextInterceptor
import org.grails.datastore.mapping.core.connections.AbstractConnectionSources
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.support.HibernateDatastoreConnectionSourcesRegistrar
import org.grails.plugin.hibernate.HibernateDatastoreConfigurationPostProcessor
import org.grails.plugin.hibernate.HibernateDatastoreSetup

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

    /**
     * Registers the beans of GORM for Hibernate with the registry: the post-processor that reads the configuration the
     * Hibernate plugin reads in a Grails application, built from the configuration, the persistent classes and the data
     * sources of this initializer, and the post-processor that registers the {@code dataSource} bean of the default
     * data source, together with the {@link #beanDefinitions} of this initializer.
     *
     * <p>The configuration registers each bean only when the registry has no bean of its name, so a bean the registry
     * already has, or that {@link #beanDefinitions} defines, is the one it keeps. A context that has already been
     * started runs no post-processor registered with it, so the configuration is read into such a context here.</p>
     *
     * @param beanDefinitionRegistry the registry, usually an application context
     */
    void configureForBeanDefinitionRegistry(BeanDefinitionRegistry beanDefinitionRegistry) {
        def definitions = getBeanDefinitions(beanDefinitionRegistry)
        BeanBuilder beanBuilder = new BeanBuilder()
        beanBuilder.beans(definitions)
        if (this.beanDefinitions != null) {
            beanBuilder.beans(this.beanDefinitions)
        }
        beanBuilder.registerBeans(beanDefinitionRegistry)
        boolean readsConfiguration = beanDefinitionRegistry.containsBeanDefinition(HibernateDatastoreConfigurationPostProcessor.BEAN_NAME)
        if (!readsConfiguration && !beanDefinitionRegistry.containsBeanDefinition('hibernateDatastore')) {
            throw new IllegalStateException('Failed to register hibernateDatastore bean!')
        }
        ConfigurableListableBeanFactory beanFactory = startedBeanFactory(beanDefinitionRegistry)
        if (readsConfiguration && beanFactory != null) {
            beanFactory.getBean(HibernateDatastoreConfigurationPostProcessor.BEAN_NAME, HibernateDatastoreConfigurationPostProcessor)
                    .read(beanDefinitionRegistry)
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
     * The bean definitions of GORM for Hibernate, in the bean builder DSL: the post-processor that reads, when the
     * context is started, the configuration the Hibernate plugin reads in a Grails application, built from the
     * configuration, the persistent classes and the data sources of this initializer, and the post-processor that then
     * registers the {@code dataSource} bean of the default data source. Each bean of the configuration is registered
     * only when the context has no bean of its name.
     *
     * @param beanDefinitionRegistry the registry the definitions are registered with
     * @return the bean definitions
     */
    Closure getBeanDefinitions(BeanDefinitionRegistry beanDefinitionRegistry) {
        HibernateDatastoreSetup setup = new HibernateDatastoreSetup(configuration, persistentClasses, dataSources)
        return { ->
            def common = getCommonConfiguration(beanDefinitionRegistry, 'hibernate')
            common.delegate = delegate
            common.call()

            "${HibernateDatastoreConfigurationPostProcessor.BEAN_NAME}"(HibernateDatastoreConfigurationPostProcessor, setup)
            hibernateDatastoreConnectionSourcesRegistrar(HibernateDatastoreConnectionSourcesRegistrar, [ConnectionSource.DEFAULT])
        }
    }

    /**
     * The bean factory of a registry whose post-processors have already run, as those of a started context have,
     * or {@code null}.
     */
    @CompileStatic
    private static ConfigurableListableBeanFactory startedBeanFactory(BeanDefinitionRegistry registry) {
        ConfigurableListableBeanFactory beanFactory = null
        if (registry instanceof GenericApplicationContext) {
            beanFactory = ((GenericApplicationContext) registry).beanFactory
        }
        else if (registry instanceof ConfigurableListableBeanFactory) {
            beanFactory = (ConfigurableListableBeanFactory) registry
        }
        beanFactory?.configurationFrozen ? beanFactory : null
    }

    protected GenericApplicationContext createApplicationContext() {
        GenericApplicationContext applicationContext = new GenericApplicationContext()
        if (configuration instanceof ConfigurableEnvironment) {
            applicationContext.environment = (ConfigurableEnvironment) configuration
        }
        applicationContext
    }

}
