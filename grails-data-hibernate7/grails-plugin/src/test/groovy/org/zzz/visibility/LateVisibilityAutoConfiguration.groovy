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
package org.zzz.visibility

import javax.sql.DataSource

import org.hibernate.SessionFactory

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager

import org.grails.orm.hibernate.HibernateDatastore

/**
 * An auto-configuration of a library, whose class name sorts after those of Grails and which declares no order: each
 * nested configuration is registered when its condition sees a bean the Hibernate plugin registers.
 */
@AutoConfiguration
class LateVisibilityAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'sessionFactory')
    static class OnSessionFactoryName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'transactionManager')
    static class OnTransactionManagerName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(SessionFactory)
    static class OnSessionFactoryType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(PlatformTransactionManager)
    static class OnPlatformTransactionManagerType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(HibernateDatastore)
    static class OnHibernateDatastoreType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(DataSource)
    static class OnDataSourceType {
    }
}
