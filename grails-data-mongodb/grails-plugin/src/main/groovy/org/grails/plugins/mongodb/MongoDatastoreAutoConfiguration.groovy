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

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigureOrder
import org.springframework.context.annotation.Import
import org.springframework.core.Ordered

import grails.plugins.ConditionalOnGrailsPlugin

/**
 * Registers the beans of GORM for MongoDB in a Grails application that loads the {@code mongodb} plugin, from
 * {@link MongoDatastoreConfiguration}.
 *
 * <p>Spring Boot reads it after the application's own configuration classes, so each bean is registered only when no
 * plugin and no configuration class of the application has registered a bean of its name. It is read after the
 * auto-configuration of GORM for Hibernate, so that in an application with both GORM for Hibernate keeps the names
 * both register, such as {@code transactionManager} and {@code grailsDatastoreEventPublisher}, and before every other
 * auto-configuration, whatever its class name, so that their conditions on these beans see them: it has the highest
 * order, and it names the auto-configurations that decide on a bean of their own by what these beans are, Spring
 * Boot's MongoDB client, transaction and JDBC transaction manager auto-configurations, the core and domain class
 * auto-configurations of Grails, and the Spring Boot and Spring Data auto-configurations of GORM for MongoDB, to be
 * read before them whatever order they declare.</p>
 *
 * @since 10.0
 */
@CompileStatic
@AutoConfigureOrder(Ordered.HIGHEST_PRECEDENCE)
@AutoConfiguration(afterName = 'org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration', beforeName = [
        'org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration',
        'org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration',
        'org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration',
        'org.grails.plugins.CoreAutoConfiguration',
        'org.grails.plugins.domain.DomainClassAutoConfiguration',
        'org.grails.datastore.gorm.mongodb.boot.autoconfigure.MongoDbGormAutoConfiguration',
        'org.grails.datastore.gorm.mongodb.springdata.SpringDataMongoGormAutoConfiguration'
])
@ConditionalOnGrailsPlugin('mongodb')
@Import(MongoDatastoreConfiguration)
class MongoDatastoreAutoConfiguration {}
