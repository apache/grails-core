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
package org.grails.datastore.gorm.boot.autoconfigure.datasources

import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfigurationPackage
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.logging.LoggingSystem
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.boot.autoconfigure.HibernateGormAutoConfiguration
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A data source an application declares under {@code dataSources} is one of the datastore's in a Spring Boot
 * application, beside the default one Spring Boot builds, and an entity mapped to it is stored in its database.
 */
@RestoreSystemProperties
class HibernateGormAutoConfigurationDataSourcesSpec extends Specification {

    static final String DEFAULT_URL = 'jdbc:h2:mem:bootDefaultDataSource;DB_CLOSE_DELAY=-1'

    static final String OTHER_URL = 'jdbc:h2:mem:bootOtherDataSource;DB_CLOSE_DELAY=-1'

    static final String USERNAME = 'sa'

    static final String PASSWORD = 'secret'

    @AutoCleanup
    ConfigurableApplicationContext context

    void setup() {
        // the test classpath has two SLF4J bindings, which Spring Boot's Logback logging system refuses
        System.setProperty(LoggingSystem.SYSTEM_PROPERTY, LoggingSystem.NONE)
    }

    void 'a data source under dataSources is the datastore\'s'() {
        when:
        context = new SpringApplicationBuilder(DataSourcesApplication)
                .web(WebApplicationType.NONE)
                .run("--spring.datasource.url=${DEFAULT_URL}".toString(),
                        "--spring.datasource.username=${USERNAME}".toString(),
                        "--spring.datasource.password=${PASSWORD}".toString(),
                        '--hibernate.hbm2ddl.auto=create-drop',
                        "--dataSources.other.url=${OTHER_URL}".toString(),
                        "--dataSources.other.username=${USERNAME}".toString(),
                        "--dataSources.other.password=${PASSWORD}".toString(),
                        '--dataSources.other.dbCreate=create-drop')
        HibernateDatastore datastore = context.getBean(HibernateDatastore)

        then: 'the datastore has the data source, to the database it names'
        datastore.connectionSources.getConnectionSource('other')?.settings?.dataSource?.url == OTHER_URL

        when: 'an entity mapped to the data source is saved'
        OtherDataSourceThing.withTransaction {
            new OtherDataSourceThing(name: 'other').save(flush: true, failOnError: true)
        }

        then: 'it is stored in the database of that data source, and the default one has no table for it'
        OtherDataSourceThing.withTransaction { OtherDataSourceThing.count() } == 1
        rows(OTHER_URL) == 1
        rows(DEFAULT_URL) == null
    }

    /**
     * @return the rows of the entity's table, or {@code null} when the database has no such table
     */
    private static Integer rows(String url) {
        Connection connection = DriverManager.getConnection(url, USERNAME, PASSWORD)
        try {
            ResultSet tables = connection.metaData.getTables(null, null, 'OTHER_DATA_SOURCE_THING', null)
            if (!tables.next()) {
                return null
            }
            ResultSet count = connection.createStatement().executeQuery('select count(*) from other_data_source_thing')
            count.next()
            count.getInt(1)
        }
        finally {
            connection.close()
        }
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration([DataSourceAutoConfiguration, HibernateGormAutoConfiguration])
    static class DataSourcesApplication {
    }
}

@Entity
class OtherDataSourceThing {

    String name

    static mapping = {
        datasource 'other'
    }
}
