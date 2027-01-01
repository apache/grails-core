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
package com.example.mongovisibility

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus

import org.grails.datastore.mapping.mongo.MongoDatastore

/**
 * An auto-configuration of a library, whose class name sorts before those of Grails and which declares no order: each nested configuration is
 * registered when its condition sees a bean the Mongo plugin registers, and it provides a transaction manager of its
 * own when the context has none.
 */
@AutoConfiguration
class EarlyMongoVisibilityAutoConfiguration {

    static final String TRANSACTION_MANAGER = 'earlyVisibilityTransactionManager'

    @Bean(TRANSACTION_MANAGER)
    @ConditionalOnMissingBean(PlatformTransactionManager)
    PlatformTransactionManager visibilityTransactionManager() {
        new UnusedTransactionManager()
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'mongoTransactionManager')
    static class OnMongoTransactionManagerName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'transactionManager')
    static class OnTransactionManagerName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(PlatformTransactionManager)
    static class OnPlatformTransactionManagerType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(MongoDatastore)
    static class OnMongoDatastoreType {
    }

    /** A transaction manager that is only ever registered, never asked for a transaction. */
    static class UnusedTransactionManager extends AbstractPlatformTransactionManager {

        @Override
        protected Object doGetTransaction() {
            new Object()
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
