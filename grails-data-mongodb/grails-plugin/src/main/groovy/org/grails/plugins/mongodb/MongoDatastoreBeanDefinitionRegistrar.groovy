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
package org.grails.plugins.mongodb

import groovy.transform.CompileStatic

import org.springframework.beans.factory.BeanClassLoaderAware
import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.type.AnnotationMetadata

import org.grails.datastore.gorm.plugin.support.DatastoreBeanDefinitions

/**
 * Registers the beans of {@link MongoDatastoreConfiguration} whose names are computed, one per data service, and the
 * names the datastore's beans have where no other datastore has taken them: {@code transactionManager}, an alias of
 * {@code mongoTransactionManager}, and, unless the datastore is secondary to GORM for Hibernate,
 * {@code grailsDomainClassMappingContext}, an alias of {@code mongoMappingContext}.
 *
 * <p>Each is registered only when the registry has no bean definition, singleton or alias under its name, so a bean
 * another plugin, GORM for Hibernate, whose auto-configuration is read before the one of GORM for MongoDB, or the
 * application registered under the name is the one the context keeps. The data services of a datastore secondary to
 * GORM for Hibernate are named after {@code mongo}, such as {@code mongoBookService}.</p>
 *
 * <p>Whether the datastore is secondary is read from the {@link MongoDatastoreSetup} singleton, when one is
 * registered; otherwise from the plugin manager of the Grails application.</p>
 *
 * @since 10.0
 */
@CompileStatic
class MongoDatastoreBeanDefinitionRegistrar implements ImportBeanDefinitionRegistrar, BeanClassLoaderAware {

    static final String MONGO_DATASTORE = 'mongoDatastore'

    private ClassLoader classLoader = MongoDatastoreBeanDefinitionRegistrar.classLoader

    @Override
    void setBeanClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader
    }

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        boolean secondary = isSecondary(registry)
        if (!secondary) {
            DatastoreBeanDefinitions.registerAliasIfMissing(registry, 'mongoMappingContext', 'grailsDomainClassMappingContext')
        }
        DatastoreBeanDefinitions.registerAliasIfMissing(registry, 'mongoTransactionManager', 'transactionManager')
        DatastoreBeanDefinitions.dataServices(classLoader, secondary ? MongoDatastoreSetup.DATASTORE_TYPE : null).each { String serviceName, Class<?> serviceClass ->
            DatastoreBeanDefinitions.registerIfMissing(registry, serviceName, DatastoreBeanDefinitions.dataService(MONGO_DATASTORE, serviceClass))
        }
    }

    /** Whether the datastore is secondary to GORM for Hibernate, as the setup registered for it, or the plugins, say. */
    protected boolean isSecondary(BeanDefinitionRegistry registry) {
        Object setup = registry instanceof SingletonBeanRegistry ? ((SingletonBeanRegistry) registry).getSingleton(MongoDatastoreSetup.BEAN_NAME) : null
        if (setup instanceof MongoDatastoreSetup) {
            return ((MongoDatastoreSetup) setup).secondary
        }
        DatastoreBeanDefinitions.isSecondaryToHibernate(registry)
    }
}
