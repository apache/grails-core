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

package org.grails.orm.hibernate.support

import javax.sql.DataSource

import groovy.transform.CompileStatic

import org.hibernate.engine.spi.SessionFactoryImplementor

import org.springframework.beans.BeansException
import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.HierarchicalBeanFactory
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.AliasRegistry
import org.springframework.core.Ordered
import org.springframework.core.ResolvableType
import org.springframework.core.SimpleAliasRegistry
import org.springframework.core.env.EnvironmentCapable
import org.springframework.core.env.PropertyResolver
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy

import org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean
import org.grails.datastore.gorm.jdbc.connections.CachedDataSourceConnectionSourceFactory
import org.grails.datastore.gorm.jdbc.connections.DataSourceConnectionSourceFactory
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.grailsversion.GrailsVersion
import org.grails.orm.hibernate.GrailsHibernateTransactionManager

/**
 * Registers {@link InstanceFactoryBean} definitions for Hibernate connection sources, exposing
 * their product types on each definition so Spring can match both broad interfaces and specific
 * subtypes without eagerly instantiating the factory beans or {@code hibernateDatastore}.
 *
 * <p>Additional connections always expose {@link SessionFactoryImplementor} and
 * {@link GrailsHibernateTransactionManager}. For registrar-created {@link DataSource} beans, the
 * declared product type reflects the configured {@link DataSourceConnectionSourceFactory} proxy
 * behavior ({@link TransactionAwareDataSourceProxy}, {@link LazyConnectionDataSourceProxy}, or
 * {@link DataSource}) from the environment active when definitions are registered (including
 * ahead-of-time processing) when the standard factory is in use, and falls back to
 * {@link DataSource} otherwise.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.6
 */
@CompileStatic
class HibernateDatastoreConnectionSourcesRegistrar implements BeanDefinitionRegistryPostProcessor, Ordered {

    private static final String DATA_SOURCE_CONNECTION_SOURCE_FACTORY_BEAN = 'dataSourceConnectionSourceFactory'

    final Iterable<String> dataSourceNames

    HibernateDatastoreConnectionSourcesRegistrar(Iterable<String> dataSourceNames) {
        this.dataSourceNames = dataSourceNames
    }

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        for (String dataSourceName in dataSourceNames) {
            boolean isDefault = dataSourceName == ConnectionSource.DEFAULT || dataSourceName == Settings.SETTING_DATASOURCE
            boolean shouldConfigureDataSourceBean = GrailsVersion.isAtLeastMajorMinor(3, 3)
            String dataSourceBeanName = isDefault ? Settings.SETTING_DATASOURCE : "${Settings.SETTING_DATASOURCE}_$dataSourceName"

            // A data source registered by other means, also as a singleton, is the one to keep
            if (!registry.isBeanNameInUse(dataSourceBeanName) && shouldConfigureDataSourceBean) {
                Class<? extends DataSource> dataSourceType = resolveDataSourceType(registry, dataSourceName)
                def dataSourceBean = new RootBeanDefinition()
                dataSourceBean.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, dataSourceType))
                dataSourceBean.setBeanClass(InstanceFactoryBean)
                def args = new ConstructorArgumentValues()
                String spel = "#{dataSourceConnectionSourceFactory.create('$dataSourceName', environment).source}".toString()
                args.addGenericArgumentValue(spel)
                dataSourceBean.setConstructorArgumentValues(
                        args
                )
                dataSourceBean.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, dataSourceType)
                registry.registerBeanDefinition(dataSourceBeanName, dataSourceBean)
            }

            if (!isDefault) {
                String suffix = '_' + dataSourceName
                String sessionFactoryName = "sessionFactory$suffix"
                String transactionManagerBeanName = "transactionManager$suffix"

                def sessionFactoryBean = new RootBeanDefinition()
                sessionFactoryBean.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, SessionFactoryImplementor))
                sessionFactoryBean.setBeanClass(InstanceFactoryBean)
                def args = new ConstructorArgumentValues()
                args.addGenericArgumentValue("#{hibernateDatastore.getDatastoreForConnection('$dataSourceName').sessionFactory}".toString())
                sessionFactoryBean.setConstructorArgumentValues(
                        args
                )
                sessionFactoryBean.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, SessionFactoryImplementor)
                registry.registerBeanDefinition(
                        sessionFactoryName,
                        sessionFactoryBean
                )

                def transactionManagerBean = new RootBeanDefinition()
                transactionManagerBean.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, GrailsHibernateTransactionManager))
                transactionManagerBean.setBeanClass(InstanceFactoryBean)
                def txMgrArgs = new ConstructorArgumentValues()
                txMgrArgs.addGenericArgumentValue("#{hibernateDatastore.getDatastoreForConnection('$dataSourceName').transactionManager}".toString())
                transactionManagerBean.setConstructorArgumentValues(
                        txMgrArgs
                )
                transactionManagerBean.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, GrailsHibernateTransactionManager)
                registry.registerBeanDefinition(
                        transactionManagerBeanName,
                        transactionManagerBean
                )
            }
        }
    }

    @Override
    void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        // no-op
    }

    @Override
    int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100
    }

    private static Class<? extends DataSource> resolveDataSourceType(BeanDefinitionRegistry registry, String dataSourceName) {
        if (!usesStandardDataSourceFactory(registry)) {
            return DataSource
        }
        PropertyResolver environment = resolveEnvironment(registry)
        if (environment == null) {
            return DataSource
        }
        String prefix = resolveDataSourceConfigurationPrefix(dataSourceName, environment)
        if (prefix == null) {
            return DataSource
        }
        Boolean transactionAware = readBooleanProperty(environment, "${prefix}.transactionAware", true)
        if (transactionAware == null) {
            return DataSource
        }
        if (transactionAware) {
            return TransactionAwareDataSourceProxy
        }
        Boolean lazy = readBooleanProperty(environment, "${prefix}.lazy", true)
        if (lazy == null) {
            return DataSource
        }
        return lazy ? LazyConnectionDataSourceProxy : DataSource
    }

    private static boolean usesStandardDataSourceFactory(BeanDefinitionRegistry registry) {
        Object candidate = registry instanceof ConfigurableApplicationContext
                ? ((ConfigurableApplicationContext) registry).beanFactory
                : registry
        String factoryBeanName = DATA_SOURCE_CONNECTION_SOURCE_FACTORY_BEAN
        while (candidate != null) {
            factoryBeanName = resolveCanonicalBeanName(candidate, factoryBeanName)
            if (factoryBeanName == null) {
                return false
            }
            if (candidate instanceof SingletonBeanRegistry &&
                    ((SingletonBeanRegistry) candidate).containsSingleton(factoryBeanName)) {
                Object factory = ((SingletonBeanRegistry) candidate).getSingleton(factoryBeanName)
                return factory != null && isStandardDataSourceFactoryClass(factory.getClass().name)
            }
            if (candidate instanceof BeanDefinitionRegistry &&
                    ((BeanDefinitionRegistry) candidate).containsBeanDefinition(factoryBeanName)) {
                BeanDefinition definition = ((BeanDefinitionRegistry) candidate).getBeanDefinition(factoryBeanName)
                if (definition.factoryMethodName != null) {
                    return false
                }
                return isStandardDataSourceFactoryClass(definition.beanClassName)
            }
            candidate = candidate instanceof HierarchicalBeanFactory
                    ? ((HierarchicalBeanFactory) candidate).getParentBeanFactory()
                    : null
        }
        return true
    }

    private static boolean isStandardDataSourceFactoryClass(String className) {
        return className == DataSourceConnectionSourceFactory.name ||
                className == CachedDataSourceConnectionSourceFactory.name
    }

    private static PropertyResolver resolveEnvironment(BeanDefinitionRegistry registry) {
        if (registry instanceof EnvironmentCapable) {
            return ((EnvironmentCapable) registry).getEnvironment()
        }
        Object candidate = resolveSingletonBeanRegistry(registry)
        String environmentBeanName = ConfigurableApplicationContext.ENVIRONMENT_BEAN_NAME
        while (candidate != null) {
            environmentBeanName = resolveCanonicalBeanName(candidate, environmentBeanName)
            if (environmentBeanName == null) {
                return null
            }
            if (candidate instanceof SingletonBeanRegistry &&
                    ((SingletonBeanRegistry) candidate).containsSingleton(environmentBeanName)) {
                Object environment = ((SingletonBeanRegistry) candidate).getSingleton(environmentBeanName)
                if (environment instanceof PropertyResolver) {
                    return (PropertyResolver) environment
                }
            }
            candidate = candidate instanceof HierarchicalBeanFactory
                    ? ((HierarchicalBeanFactory) candidate).getParentBeanFactory()
                    : null
        }
        return null
    }

    private static String resolveCanonicalBeanName(Object candidate, String beanName) {
        if (candidate instanceof SimpleAliasRegistry) {
            return ((SimpleAliasRegistry) candidate).canonicalName(beanName)
        }
        if (candidate instanceof AliasRegistry && ((AliasRegistry) candidate).isAlias(beanName)) {
            return null
        }
        return beanName
    }

    private static SingletonBeanRegistry resolveSingletonBeanRegistry(BeanDefinitionRegistry registry) {
        if (registry instanceof SingletonBeanRegistry) {
            return (SingletonBeanRegistry) registry
        }
        if (registry instanceof ConfigurableApplicationContext) {
            return ((ConfigurableApplicationContext) registry).beanFactory
        }
        return null
    }

    private static String resolveDataSourceConfigurationPrefix(String dataSourceName, PropertyResolver environment) {
        if (ConnectionSource.DEFAULT == dataSourceName) {
            String qualified = "${Settings.SETTING_DATASOURCES}.${Settings.SETTING_DATASOURCE}"
            try {
                Map<?, ?> config = environment.getProperty(qualified, Map, Collections.emptyMap())
                if (config != null && !config.isEmpty()) {
                    return qualified
                }
            } catch (RuntimeException ignored) {
                return null
            }
            return Settings.SETTING_DATASOURCE
        }
        return "${Settings.SETTING_DATASOURCES}.${dataSourceName}"
    }

    private static Boolean readBooleanProperty(PropertyResolver environment, String propertyName, boolean defaultValue) {
        try {
            Boolean value = environment.getProperty(propertyName, Boolean)
            return value != null ? value : defaultValue
        } catch (RuntimeException ignored) {
            return null
        }
    }
}
