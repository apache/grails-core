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

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigureOrder
import org.springframework.context.annotation.Import
import org.springframework.core.Ordered

import grails.plugins.ConditionalOnGrailsPlugin

/**
 * Registers the beans of GORM for Hibernate in a Grails application that loads the {@code hibernate} plugin, from
 * {@link HibernateDatastoreConfiguration}.
 *
 * <p>Spring Boot reads it after the application's own configuration classes, so each bean is registered only when
 * no plugin and no configuration class of the application has registered a bean of its name. It is read before
 * every other auto-configuration, whatever its class name, so that their conditions on these beans see them: it has
 * the highest order, and it names the auto-configurations that decide on a bean of their own by what these beans
 * are, Spring Boot's data source and transaction auto-configurations, the core and domain class auto-configurations
 * of Grails, and the Spring Data auto-configuration of GORM for MongoDB, to be read before them whatever order they
 * declare. Only an auto-configuration that declares itself to be read before this one, or one of the highest order
 * whose class name sorts before this one's, is read before it.</p>
 *
 * <p>The data source beans, {@code dataSource} of the default data source and {@code dataSource_<name>} of each
 * additional one, are registered by the plugin's {@code beanRegistrar()}, through a post-processor that registers them
 * after the configuration classes are read, so that the conditions of Spring Boot's JDBC auto-configurations see none
 * of them, as in Grails 9.</p>
 *
 * @since 10.0
 */
@CompileStatic
@AutoConfigureOrder(Ordered.HIGHEST_PRECEDENCE)
@AutoConfiguration(beforeName = [
        'org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration',
        'org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration',
        'org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration',
        'org.grails.plugins.CoreAutoConfiguration',
        'org.grails.plugins.domain.DomainClassAutoConfiguration',
        'org.grails.datastore.gorm.mongodb.springdata.SpringDataMongoGormAutoConfiguration'
])
@ConditionalOnGrailsPlugin('hibernate')
@Import(HibernateDatastoreConfiguration)
class HibernateDatastoreAutoConfiguration {}
