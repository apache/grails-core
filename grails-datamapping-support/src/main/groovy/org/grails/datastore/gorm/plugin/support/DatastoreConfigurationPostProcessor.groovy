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
package org.grails.datastore.gorm.plugin.support

import groovy.transform.CompileStatic

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanClassLoaderAware
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.EnvironmentAware
import org.springframework.context.ResourceLoaderAware
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import org.springframework.core.env.EnvironmentCapable
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ResourceLoader

/**
 * Reads the configuration class that declares the beans of a GORM datastore into a context that is not a Grails
 * application, building the datastore from a given setup, so that such a context has the beans a Grails application
 * gets from the datastore's plugin, registered under the same rule: each only when the context has no bean of its
 * name.
 *
 * <p>It registers the setup as a singleton and the configuration class as a bean definition, each only when the
 * registry has nothing under its name, and reads the configuration with a configuration class post-processor of its
 * own, which reads only the configuration classes the context has not read yet. It leaves a registry that already
 * has the configuration class, as a Grails application does once it has read the plugin's auto-configuration, as it
 * is.</p>
 *
 * <p>It runs after the context's own configuration class post-processor, so the configuration sees the beans the
 * configuration classes of the context declare. A context that has already been started runs no post-processor
 * registered with it, so {@link #read} reads the configuration into such a context directly.</p>
 *
 * @since 10.0
 */
@CompileStatic
class DatastoreConfigurationPostProcessor implements BeanDefinitionRegistryPostProcessor, Ordered,
        EnvironmentAware, ResourceLoaderAware, BeanClassLoaderAware {

    /** The configuration class that declares the beans of the datastore. */
    final Class<?> configurationClass

    /** The name of the singleton the setup is registered as, which the configuration builds the datastore from. */
    final String setupBeanName

    /** What the datastore is built from. */
    protected final Object datastoreSetup

    private Environment environment
    private ResourceLoader resourceLoader
    private ClassLoader classLoader = DatastoreConfigurationPostProcessor.classLoader

    /**
     * @param configurationClass the configuration class that declares the beans of the datastore
     * @param setupBeanName the name of the singleton the setup is registered as
     * @param datastoreSetup what the datastore is built from
     */
    DatastoreConfigurationPostProcessor(Class<?> configurationClass, String setupBeanName, Object datastoreSetup) {
        this.configurationClass = configurationClass
        this.setupBeanName = setupBeanName
        this.datastoreSetup = datastoreSetup
    }

    /** The name of the bean definition of the configuration class, as an import of the class names it. */
    String getConfigurationBeanName() {
        configurationClass.name
    }

    @Override
    void setEnvironment(Environment environment) {
        this.environment = environment
    }

    @Override
    void setResourceLoader(ResourceLoader resourceLoader) {
        this.resourceLoader = resourceLoader
    }

    @Override
    void setBeanClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader
    }

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        read(registry)
    }

    @Override
    void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
    }

    /**
     * Reads the configuration into the registry, unless the registry already has it. The configuration is read into
     * the bean factory of an application context, which holds its singletons as well as its bean definitions.
     *
     * @param context the registry of the context, or the context
     */
    void read(BeanDefinitionRegistry context) {
        BeanDefinitionRegistry registry = context
        if (context instanceof ConfigurableApplicationContext &&
                ((ConfigurableApplicationContext) context).beanFactory instanceof BeanDefinitionRegistry) {
            registry = (BeanDefinitionRegistry) ((ConfigurableApplicationContext) context).beanFactory
        }
        String configurationBeanName = getConfigurationBeanName()
        if (registry.containsBeanDefinition(configurationBeanName)) {
            return
        }
        if (registry instanceof SingletonBeanRegistry && DatastoreBeanDefinitions.isMissing(registry, setupBeanName)) {
            ((SingletonBeanRegistry) registry).registerSingleton(setupBeanName, datastoreSetup)
        }
        // qualifiers of the parameters of the configuration's bean methods are honoured only by the candidate resolver
        // this installs, each processor being registered only where the context does not have it yet
        AnnotationConfigUtils.registerAnnotationConfigProcessors(registry)
        registry.registerBeanDefinition(configurationBeanName, new RootBeanDefinition(configurationClass))

        ConfigurationClassPostProcessor configurationReader = new ConfigurationClassPostProcessor()
        configurationReader.environment = environmentOf(context)
        if (resourceLoader != null) {
            configurationReader.resourceLoader = resourceLoader
        }
        else if (context instanceof ResourceLoader) {
            configurationReader.resourceLoader = (ResourceLoader) context
        }
        configurationReader.beanClassLoader = classLoader
        configurationReader.processConfigBeanDefinitions(registry)
    }

    /**
     * After the {@code PriorityOrdered} configuration class post-processor of the context, and before a post-processor
     * of the datastore that runs at {@code HIGHEST_PRECEDENCE + 100}, such as the one that registers the
     * {@code dataSource} bean of GORM for Hibernate.
     */
    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE + 50
    }

    private Environment environmentOf(BeanDefinitionRegistry registry) {
        if (environment != null) {
            return environment
        }
        registry instanceof EnvironmentCapable ? ((EnvironmentCapable) registry).environment : new StandardEnvironment()
    }
}
