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
package grails.plugin.hibernate

import javax.sql.DataSource

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.AbstractTransactionManagementConfiguration

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration

import spock.lang.Specification
import spock.lang.Unroll

/**
 * What Spring Boot's JDBC and transaction auto-configurations make of {@link HibernateDatastoreConfiguration} read
 * before them, as an auto-configuration ordered before {@code DataSourceAutoConfiguration},
 * {@code DataSourceTransactionManagerAutoConfiguration} and {@code TransactionAutoConfiguration} is read, to compare
 * with {@link HibernateBootVisibilitySpec}.
 *
 * <p>Its registrar registers the datastore's default {@code dataSource} while the configuration classes are read, so
 * Boot's conditions see it, and Boot backs off from a data source of its own. With a single data source Boot's
 * {@code jdbcTemplate} is built on the datastore's default {@code dataSource}; with an additional one its condition
 * sees two candidates and there is no {@code jdbcTemplate}. With the plugin it is the other way round: with a single
 * data source the {@code jdbcTemplate} is built on a data source of Boot's own, and with an additional one on the
 * datastore's default {@code dataSource}.</p>
 */
class HibernateDatastoreConfigurationBootVisibilitySpec extends Specification {

    static final String BOOT = HibernateBootVisibilitySpec.BOOT
    static final String DATASTORE = HibernateBootVisibilitySpec.DATASTORE

    ConfigurableApplicationContext context

    void cleanup() {
        HibernatePluginContexts.close(context)
    }

    @Unroll
    void 'books data source #withBooks: dataSource is #dataSource, jdbcTemplate exists #jdbcTemplate, Boot transaction manager #bootTransactionManager, transaction management #transactionManagement'() {
        when:
        context = HibernatePluginContexts.start([], ConfigurationBootVisibilityApplication,
                HibernatePluginContexts.dataSourceSettings("configurationBootVisibility${withBooks}", withBooks), false)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then:
        (context.getBean('dataSource').is(datastore.dataSource) ? DATASTORE : BOOT) == dataSource
        context.containsBean('jdbcTemplate') == jdbcTemplate
        !jdbcTemplate || context.getBean('jdbcTemplate', JdbcTemplate).dataSource.is(context.getBean('dataSource'))
        context.getBean('transactionManager').is(datastore.transactionManager)
        (context.getBeanNamesForType(PlatformTransactionManager).toList() - ['transactionManager', 'transactionManager_books']).isEmpty() == !bootTransactionManager
        (context.getBeanNamesForType(AbstractTransactionManagementConfiguration).length > 0) == transactionManagement
        context.getBeanNamesForType(DataSource).toList().toSet() == dataSourceNames as Set

        where:
        withBooks || dataSource | jdbcTemplate | bootTransactionManager | transactionManagement | dataSourceNames
        false     || DATASTORE  | true         | false                  | true                  | ['dataSource']
        true      || DATASTORE  | false        | false                  | true                  | ['dataSource', 'dataSource_books']
    }
}

/** Reads the configuration as an auto-configuration ordered before Spring Boot's JDBC and transaction auto-configurations. */
@AutoConfiguration(before = [DataSourceAutoConfiguration, DataSourceTransactionManagerAutoConfiguration, TransactionAutoConfiguration])
@Import(HibernateDatastoreConfiguration)
class HibernateDatastoreBeforeBootAutoConfiguration {
}

@ImportAutoConfiguration([HibernateDatastoreBeforeBootAutoConfiguration, DataSourceAutoConfiguration, JdbcTemplateAutoConfiguration,
        DataSourceTransactionManagerAutoConfiguration, TransactionAutoConfiguration])
class ConfigurationBootVisibilityApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [ConfigurationBootVisibilityBook]
    }
}

@Entity
class ConfigurationBootVisibilityBook {

    String title
}
