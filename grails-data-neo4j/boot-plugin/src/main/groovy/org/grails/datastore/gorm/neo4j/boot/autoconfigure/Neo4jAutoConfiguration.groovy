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
package org.grails.datastore.gorm.neo4j.boot.autoconfigure

import groovy.transform.CompileStatic
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.Neo4jDatastoreTransactionManager
import org.grails.datastore.gorm.utils.ClasspathEntityScanner
import org.grails.datastore.mapping.services.Service
import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurationPackages
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.ResourceLoaderAware
import org.springframework.context.annotation.Bean
import org.springframework.core.io.ResourceLoader

import java.beans.Introspector

/**
 * Auto configuration for GORM for Neo4j
 *
 * <p>Spring Boot finds it in {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports},
 * so an application with this module on its classpath gets a {@link Neo4jDatastore} without importing anything.</p>
 *
 * <p>It backs off when the context already has a {@link Neo4jDatastore}, such as the one the GORM for Neo4j plugin
 * registers in a Grails application, whose auto-configuration is read before this one.</p>
 *
 * <p>The datastore is given the {@code neo4jAutoTimestampEventListenerFactory} bean, which creates the auto-timestamp
 * listener of each of its connections: the application's bean of that name, or a
 * {@link DefaultAutoTimestampEventListenerFactory} when it declares none.</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@CompileStatic
@AutoConfiguration(before = DispatcherServletAutoConfiguration, afterName = 'org.grails.datastore.gorm.neo4j.Neo4jDatastoreAutoConfiguration')
@ConditionalOnMissingBean(Neo4jDatastore)
class Neo4jAutoConfiguration implements BeanFactoryAware, ResourceLoaderAware, ApplicationContextAware {

    BeanFactory beanFactory

    ResourceLoader resourceLoader

    ConfigurableApplicationContext applicationContext

    /**
     * The factory of the auto-timestamp listeners of the datastore, unless the application declares a bean of this
     * name.
     *
     * @since 10.0
     */
    @Bean
    @ConditionalOnMissingBean(name = 'neo4jAutoTimestampEventListenerFactory')
    DefaultAutoTimestampEventListenerFactory neo4jAutoTimestampEventListenerFactory() {
        new DefaultAutoTimestampEventListenerFactory()
    }

    @Bean
    Neo4jDatastore neo4jDatastore(
            @Qualifier('neo4jAutoTimestampEventListenerFactory') AutoTimestampEventListenerFactory autoTimestampEventListenerFactory) {
        List<String> packageNames = AutoConfigurationPackages.get(beanFactory)
        List<Package> packages = []
        for (name in packageNames) {
            Package pkg = Package.getPackage(name)
            if (pkg != null) {
                packages.add(pkg)
            }
        }

        ConfigurableApplicationContext context = applicationContext
        Neo4jDatastore datastore = new Neo4jDatastore(
                context.getEnvironment(),
                new ConfigurableApplicationContextEventPublisher(context),
                autoTimestampEventListenerFactory,
                new ClasspathEntityScanner().scan(packages as Package[])
        )

        for (Service service in datastore.getServices()) {
            Class serviceClass = service.getClass()
            grails.gorm.services.Service ann = serviceClass.getAnnotation(grails.gorm.services.Service)
            String serviceName = ann?.name()
            if (serviceName == null) {
                serviceName = Introspector.decapitalize(serviceClass.simpleName)
            }
            if (!context.containsBean(serviceName)) {
                context.beanFactory.registerSingleton(
                        serviceName,
                        service
                )
            }
        }
        return datastore
    }

    @Bean
    Neo4jDatastoreTransactionManager neo4jDatastoreTransactionManager(@Qualifier('neo4jDatastore') Neo4jDatastore neo4jDatastore) {
        return neo4jDatastore.getTransactionManager()
    }

    @Override
    void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        if (!(applicationContext instanceof ConfigurableApplicationContext)) {
            throw new IllegalArgumentException('Neo4jAutoConfiguration requires an instance of ConfigurableApplicationContext')
        }
        this.applicationContext = (ConfigurableApplicationContext)applicationContext
    }
}
