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
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.core.Ordered
import org.springframework.core.ResolvableType

import org.grails.datastore.gorm.bootstrap.support.InstanceFactoryBean
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.grailsversion.GrailsVersion
import org.grails.orm.hibernate.GrailsHibernateTransactionManager
import org.grails.orm.hibernate.support.internal.HibernateDataSourceProductTypeAotProcessor

/**
 * Registers {@link InstanceFactoryBean} definitions for Hibernate connection sources, exposing
 * their product types on each definition so Spring can match both broad interfaces and specific
 * subtypes without eagerly instantiating the factory beans or {@code hibernateDatastore}.
 *
 * <p>Additional connections always expose {@link SessionFactoryImplementor} and
 * {@link GrailsHibernateTransactionManager}. For registrar-created {@link DataSource} beans, the
 * declared product type is derived from the effective {@code DataSourceConnectionSourceFactory}
 * proxy and builder settings when the framework-owned or direct standard factory is in use, and
 * falls back conservatively to {@link DataSource} for user {@code @Bean} factory methods,
 * custom suppliers, and custom factory subclasses unless explicitly overridden. Ahead-of-time
 * generated contexts recompute these product types against the runtime environment before eager
 * dependency resolution.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.6
 */
@CompileStatic
class HibernateDatastoreConnectionSourcesRegistrar implements BeanDefinitionRegistryPostProcessor, Ordered {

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
                Class<? extends DataSource> dataSourceType = HibernateDataSourceProductTypeAotProcessor
                        .resolveDataSourceType(registry, null, dataSourceName)
                def dataSourceBean = new RootBeanDefinition()
                dataSourceBean.setBeanClass(InstanceFactoryBean)
                def args = new ConstructorArgumentValues()
                String spel = "#{dataSourceConnectionSourceFactory.create('$dataSourceName', environment).source}".toString()
                args.addGenericArgumentValue(spel)
                dataSourceBean.setConstructorArgumentValues(
                        args
                )
                HibernateDataSourceProductTypeAotProcessor.applyDataSourceProductType(dataSourceBean, dataSourceType)
                dataSourceBean.setAttribute(
                        HibernateDataSourceProductTypeAotProcessor.DATA_SOURCE_NAME_ATTRIBUTE,
                        dataSourceName
                )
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
}
