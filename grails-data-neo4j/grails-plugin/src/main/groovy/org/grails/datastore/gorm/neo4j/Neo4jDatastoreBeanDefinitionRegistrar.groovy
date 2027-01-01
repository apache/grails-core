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
package org.grails.datastore.gorm.neo4j

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanClassLoaderAware
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.type.AnnotationMetadata

import org.grails.datastore.gorm.plugin.support.DatastoreBeanDefinitions

/**
 * Registers the beans of {@link Neo4jDatastoreConfiguration} whose names are computed, one per data service, and the
 * names the datastore's beans have where no other datastore has taken them: {@code transactionManager}, an alias of
 * {@code neo4jTransactionManager}, and, unless the datastore is secondary to GORM for Hibernate,
 * {@code grailsDomainClassMappingContext}, an alias of {@code neo4jMappingContext}.
 *
 * <p>Each is registered only when the registry has no bean definition, singleton or alias under its name, so a bean
 * another plugin, GORM for Hibernate, whose auto-configuration is read before the one of GORM for Neo4j, or the
 * application registered under the name is the one the context keeps. The data services of a datastore secondary to
 * GORM for Hibernate are named after {@code neo4j}, such as {@code neo4jBookService}.</p>
 *
 * <p>Whether the datastore is secondary is read from the {@link Neo4jDatastoreSetup} singleton, when one is
 * registered; otherwise from the plugin manager of the Grails application.</p>
 *
 * @since 10.0
 */
@CompileStatic
class Neo4jDatastoreBeanDefinitionRegistrar implements ImportBeanDefinitionRegistrar, BeanClassLoaderAware {

    static final String NEO4J_DATASTORE = 'neo4jDatastore'

    private ClassLoader classLoader = Neo4jDatastoreBeanDefinitionRegistrar.classLoader

    @Override
    void setBeanClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        boolean secondary = isSecondary(registry)
        DatastoreBeanDefinitions.dataServices(classLoader, secondary ? Neo4jDatastoreSetup.DATASTORE_TYPE : null).each { String serviceName, Class<?> serviceClass ->
            DatastoreBeanDefinitions.registerIfMissing(registry, serviceName, DatastoreBeanDefinitions.dataService(NEO4J_DATASTORE, serviceClass))
        }
        if (!secondary) {
            DatastoreBeanDefinitions.registerAliasIfMissing(registry, 'neo4jMappingContext', 'grailsDomainClassMappingContext')
        }
        DatastoreBeanDefinitions.registerAliasIfMissing(registry, 'neo4jTransactionManager', 'transactionManager')
    }

    /** Whether the datastore is secondary to GORM for Hibernate, as the setup registered for it, or the plugins, say. */
    protected boolean isSecondary(BeanDefinitionRegistry registry) {
        Object setup = registry instanceof SingletonBeanRegistry ? ((SingletonBeanRegistry) registry).getSingleton(Neo4jDatastoreSetup.BEAN_NAME) : null
        if (setup instanceof Neo4jDatastoreSetup) {
            return ((Neo4jDatastoreSetup) setup).secondary
        }
        DatastoreBeanDefinitions.isSecondaryToHibernate(registry)
    }
}
