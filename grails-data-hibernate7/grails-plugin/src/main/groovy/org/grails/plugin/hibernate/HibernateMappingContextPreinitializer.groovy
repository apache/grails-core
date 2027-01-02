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
package org.grails.plugin.hibernate

import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import org.springframework.beans.BeansException
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.core.env.PropertyResolver

import org.apache.grails.common.aot.AheadOfTimeProcessing
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.cfg.BackgroundMappingContext
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.orm.hibernate.connections.HibernateConnectionSourceSettings
import org.grails.orm.hibernate.proxy.GrailsBytecodeProvider

/**
 * Starts building the mapping context of the domain classes on a thread of its own as soon as they are known, while
 * the application context goes on reading its bean definitions, when {@code grails.gorm.hibernate.asyncBootstrap} is
 * set. The Hibernate plugin starts it from its {@code beanRegistrar()}, and the {@code hibernateConnectionSourceFactory}
 * bean of {@link HibernateDatastoreConfiguration} takes the mapping context in place of building one, when it builds
 * one from the same inputs (see {@link BackgroundMappingContext}).
 *
 * <p>It is registered as a singleton under {@link #BEAN_NAME}. Once the bean definitions are read, it gives the mapping
 * context up when the {@code hibernateConnectionSourceFactory} or the {@code hibernateDatastore} bean is not the one
 * {@link HibernateDatastoreConfiguration} declares, since then nothing takes it, and waits for its thread to end
 * before any bean is created. It gives up a mapping context nothing has taken once the context is refreshed, and
 * waits for its thread to end when the context is closed, also when it fails to start.</p>
 *
 * @since 10.0
 */
@CompileStatic
class HibernateMappingContextPreinitializer implements BeanFactoryPostProcessor, ApplicationListener<ContextRefreshedEvent>, DisposableBean {

    /** The name it is registered under. */
    static final String BEAN_NAME = 'hibernateMappingContextPreinitializer'

    /** The beans that must be those {@link HibernateDatastoreConfiguration} declares for the mapping context to be taken. */
    static final List<String> REQUIRED_BEANS = ['hibernateConnectionSourceFactory', 'hibernateDatastore'].asImmutable()

    private static final Logger LOG = LoggerFactory.getLogger(HibernateMappingContextPreinitializer)

    private static final String ASYNC_BOOTSTRAP = 'grails.gorm.hibernate.asyncBootstrap'

    /** The mapping context being built. */
    final BackgroundMappingContext backgroundMappingContext

    private final ConfigurableApplicationContext applicationContext

    private HibernateMappingContextPreinitializer(ConfigurableApplicationContext applicationContext, BackgroundMappingContext backgroundMappingContext) {
        this.applicationContext = applicationContext
        this.backgroundMappingContext = backgroundMappingContext
    }

    /**
     * Starts building the mapping context of the given classes, when the settings of the default data source set
     * {@code grails.gorm.hibernate.asyncBootstrap}, and registers the preinitializer with the application context.
     * Nothing is started when there is nothing to map, while the application is being processed ahead of time, runs
     * on what that generated or runs in a native image, which a line at info level then says, or when the context
     * already has a bean under one of the {@link #REQUIRED_BEANS} names.
     *
     * @param applicationContext the application context, which the mapping and constraints closures are called with
     * @param configuration the configuration the datastore is built from
     * @param persistentClasses the domain classes
     * @return the preinitializer, or {@code null} when nothing was started
     */
    static HibernateMappingContextPreinitializer start(ConfigurableApplicationContext applicationContext, PropertyResolver configuration,
                                                       Collection<Class> persistentClasses) {
        if (!persistentClasses) {
            return null
        }
        PropertyResolver datastoreConfiguration = DatastoreUtils.preparePropertyResolver(configuration, 'dataSource', 'hibernate', 'grails')
        // the setting of the default data source, read before the settings are built, so that without it nothing else is done
        if (!datastoreConfiguration.getProperty(ASYNC_BOOTSTRAP, Boolean, false)) {
            return null
        }
        String aheadOfTime = AheadOfTimeProcessing.describeAheadOfTimeStart()
        if (aheadOfTime != null) {
            LOG.info('{} is on, but the domain classes are mapped on the thread that creates the datastore: {}', ASYNC_BOOTSTRAP, aheadOfTime)
            return null
        }
        ConfigurableListableBeanFactory beanFactory = applicationContext.beanFactory
        if (beanFactory.containsLocalBean(BEAN_NAME) || REQUIRED_BEANS.any { String name -> beanFactory.containsLocalBean(name) }) {
            return null
        }
        Class[] classes = persistentClasses as Class[]
        // a factory of the settings only, which needs no bytecode provider
        HibernateConnectionSourceSettings settings = new HibernateConnectionSourceFactory((GrailsBytecodeProvider) null, classes).buildSettings(ConnectionSource.DEFAULT,
                datastoreConfiguration)
        if (!settings.asyncBootstrap) {
            return null
        }
        BackgroundMappingContext background = BackgroundMappingContext.start(settings, applicationContext,
                Thread.currentThread().contextClassLoader, classes)
        HibernateMappingContextPreinitializer preinitializer = new HibernateMappingContextPreinitializer(applicationContext, background)
        beanFactory.registerSingleton(BEAN_NAME, preinitializer)
        if (beanFactory instanceof DefaultSingletonBeanRegistry) {
            ((DefaultSingletonBeanRegistry) beanFactory).registerDisposableBean(BEAN_NAME, preinitializer)
        }
        applicationContext.addApplicationListener(preinitializer)
        preinitializer
    }

    /**
     * Gives the mapping context up, and waits for its thread to end, when a bean that takes it is not the one
     * {@link HibernateDatastoreConfiguration} declares.
     */
    @Override
    void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        for (String name : REQUIRED_BEANS) {
            if (!declaredByConfiguration(beanFactory, name)) {
                LOG.debug('The mapping context built in the background is given up: the {} bean is not the one of {}', name,
                        HibernateDatastoreConfiguration.simpleName)
                backgroundMappingContext.close()
                return
            }
        }
    }

    @Override
    void onApplicationEvent(ContextRefreshedEvent event) {
        if (event.applicationContext.is(applicationContext)) {
            backgroundMappingContext.close()
        }
    }

    @Override
    void destroy() {
        backgroundMappingContext.close()
    }

    private static boolean declaredByConfiguration(ConfigurableListableBeanFactory beanFactory, String name) {
        if (!beanFactory.containsBeanDefinition(name) || beanFactory.containsSingleton(name)) {
            return false
        }
        BeanDefinition definition = beanFactory.getBeanDefinition(name)
        definition instanceof AnnotatedBeanDefinition &&
                ((AnnotatedBeanDefinition) definition).factoryMethodMetadata?.declaringClassName == HibernateDatastoreConfiguration.name
    }
}
