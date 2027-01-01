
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
package grails.neo4j.bootstrap

import grails.neo4j.Neo4jEntity
import groovy.transform.CompileStatic
import groovy.transform.InheritConstructors
import org.apache.grails.common.aot.AheadOfTimeProcessing
import org.grails.datastore.gorm.bootstrap.AbstractDatastoreInitializer
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.Neo4jDatastoreConfigurationPostProcessor
import org.grails.datastore.gorm.neo4j.Neo4jDatastoreSetup
import org.grails.datastore.gorm.support.AbstractDatastorePersistenceContextInterceptor
import org.grails.datastore.gorm.support.DatastorePersistenceContextInterceptor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.support.GenericApplicationContext
import org.springframework.util.ClassUtils

/**
 * An {@link AbstractDatastoreInitializer} used for initializing GORM for Neo4j when using Spring.
 *
 * If you are not using the Spring container then using the constructors of {@link Neo4jDatastore} is preferable
 *
 * @author Graeme Rocher
 * @since 4.0
 */
@InheritConstructors
class Neo4jDataStoreSpringInitializer extends AbstractDatastoreInitializer {

    public static final String DATASTORE_TYPE = 'neo4j'

    protected Closure defaultMapping

    @Override
    protected Class<AbstractDatastorePersistenceContextInterceptor> getPersistenceInterceptorClass() {
        DatastorePersistenceContextInterceptor
    }

    @Override
    protected boolean isMappedClass(String datastoreType, Class cls) {
        return Neo4jEntity.isAssignableFrom(cls) || super.isMappedClass(datastoreType, cls)
    }

    /**
     * Refuses to generate code for a definition that would carry the build machine's settings.
     *
     * <p>Generating code for a definition means writing out what it holds, and what this one holds
     * is a {@code PropertyResolver}: the build machine's environment, its environment variables
     * among them, written into the application's generated source and shipped in it. Refusing is
     * the lesser outcome. An unsupported combination that says so can be worked around; one that
     * quietly ships whatever the machine that built it had cannot be noticed.</p>
     */
    private static void refuseWhereTheConfigurationWouldBeWrittenOut() {
        if (AheadOfTimeProcessing.generatingCode) {
            throw new IllegalStateException('Neo4j cannot yet be processed ahead of time. Its bean ' +
                    'definitions hold the resolved configuration, and generating code for them ' +
                    "would write this machine's environment into the application. Remove Spring " +
                    "Boot's AOT plugin, or the Neo4j datastore, until this is supported.")
        }
    }

    /**
     * Registers the beans of GORM for Neo4j with the registry, as {@link AbstractDatastoreInitializer} does: the
     * post-processor that reads the configuration the Neo4j plugin reads in a Grails application, built from the
     * configuration and the persistent classes of this initializer.
     *
     * <p>The configuration registers each bean only when the registry has no bean of its name, so a bean the
     * registry already has is the one it keeps. A context that has already been started runs no post-processor
     * registered with it, so the configuration is read into such a context here.</p>
     *
     * @param beanDefinitionRegistry the registry, usually an application context
     */
    @Override
    void configureForBeanDefinitionRegistry(BeanDefinitionRegistry beanDefinitionRegistry) {
        super.configureForBeanDefinitionRegistry(beanDefinitionRegistry)
        ConfigurableListableBeanFactory beanFactory = startedBeanFactory(beanDefinitionRegistry)
        if (beanFactory != null && beanDefinitionRegistry.containsBeanDefinition(Neo4jDatastoreConfigurationPostProcessor.BEAN_NAME)) {
            beanFactory.getBean(Neo4jDatastoreConfigurationPostProcessor.BEAN_NAME, Neo4jDatastoreConfigurationPostProcessor)
                    .read(beanDefinitionRegistry)
        }
    }

    /**
     * The bean definitions of GORM for Neo4j, in the bean builder DSL: the post-processor that reads, when the context
     * is started, the configuration the Neo4j plugin reads in a Grails application, built from the configuration and
     * the persistent classes of this initializer. Each bean of the configuration is registered only when the context
     * has no bean of its name.
     *
     * @param beanDefinitionRegistry the registry the definitions are registered with
     * @return the bean definitions
     */
    @Override
    Closure getBeanDefinitions(BeanDefinitionRegistry beanDefinitionRegistry) {
        refuseWhereTheConfigurationWouldBeWrittenOut()
        Neo4jDatastoreSetup setup = new Neo4jDatastoreSetup(configuration, collectMappedClasses(DATASTORE_TYPE), secondaryDatastore)
        return { ->
            def callable = getCommonConfiguration(beanDefinitionRegistry, DATASTORE_TYPE)
            callable.delegate = delegate
            callable.call()

            "${Neo4jDatastoreConfigurationPostProcessor.BEAN_NAME}"(Neo4jDatastoreConfigurationPostProcessor, setup)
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

    /**
     * Determines whether the given registry belongs to a web application. The presence of the
     * {@code dispatcherServlet} bean definition is only a reliable signal after Spring Boot
     * auto-configuration has been processed; Grails 8 registers plugin bean definitions before
     * that, so the type of the registry (the web application context itself) is checked as well.
     *
     * <p>Mirrors {@code AbstractDatastoreInitializer#isWebApplicationRegistry} in
     * grails-datamapping-core; once this build depends on a version that ships it, this
     * override is redundant and can be removed.
     *
     * @param registry The bean definition registry
     * @return true if the registry belongs to a web application
     */
    protected boolean isWebApplicationRegistry(BeanDefinitionRegistry registry) {
        if (registry == null) {
            return false
        }
        if (registry.containsBeanDefinition('dispatcherServlet')) {
            return true
        }
        String webApplicationContextClassName = 'org.springframework.web.context.WebApplicationContext'
        ClassLoader classLoader = getClass().classLoader
        return ClassUtils.isPresent(webApplicationContextClassName, classLoader) &&
                ClassUtils.forName(webApplicationContextClassName, classLoader).isInstance(registry)
    }

    /**
     * Sets the default Neo4j GORM mapping configuration
     */
    @Deprecated
    void setDefaultMapping(Closure defaultMapping) {
        this.defaultMapping = defaultMapping
    }
}
