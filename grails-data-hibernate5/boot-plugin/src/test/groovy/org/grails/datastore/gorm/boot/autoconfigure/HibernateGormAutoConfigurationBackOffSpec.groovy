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
package org.grails.datastore.gorm.boot.autoconfigure

import javax.sql.DataSource

import org.springframework.boot.autoconfigure.AutoConfigurationPackages
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.datasource.DriverManagerDataSource

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore

import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * The auto-configuration of GORM for Hibernate backs off when the context already has a {@link HibernateDatastore},
 * as a Grails application with the Hibernate plugin has, whose auto-configuration is read before it.
 */
class HibernateGormAutoConfigurationBackOffSpec extends Specification {

    @AutoCleanup
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()

    void 'backs off when the context already has a HibernateDatastore, as a Grails application with the Hibernate plugin does'() {
        given:
        AutoConfigurationPackages.register(context, 'org.grails.datastore.gorm.boot.autoconfigure')
        context.beanFactory.registerSingleton('dataSource',
                new DriverManagerDataSource('jdbc:h2:mem:hibernateGormAutoConfigurationBackOff;LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1', 'sa', ''))
        context.register(ExistingDatastoreConfiguration, BackOffAutoConfigurations)

        when:
        context.refresh()

        then: 'the context keeps the datastore it has, and the auto-configuration registers none of its beans'
        context.getBeanNamesForType(HibernateDatastore).toList() == ['existingHibernateDatastore']
        context.getBean(HibernateDatastore).is(context.getBean(ExistingDatastoreConfiguration).datastore)
        !context.containsBean('hibernateDatastore')
        !context.containsBean('sessionFactory')
        !context.containsBean('hibernateTransactionManager')
        context.getBeanNamesForType(DataSource).toList() == ['dataSource']
    }

    @Configuration
    static class ExistingDatastoreConfiguration {

        HibernateDatastore datastore

        @Bean(destroyMethod = 'close')
        HibernateDatastore existingHibernateDatastore() {
            datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                    'dataSource.url'        : 'jdbc:h2:mem:existingHibernateDatastore;LOCK_TIMEOUT=10000',
                    'hibernate.hbm2ddl.auto': 'create-drop'
            ]), [] as Class[])
            datastore
        }
    }

    /** Imports the auto-configuration as Spring Boot does, after the configuration classes of the application. */
    @ImportAutoConfiguration(HibernateGormAutoConfiguration)
    static class BackOffAutoConfigurations {
    }
}
