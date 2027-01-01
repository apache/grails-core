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

import org.hibernate.dialect.H2Dialect

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins what Spring Boot's JDBC auto-configurations decide beside the data sources of the Hibernate 7 plugin, in
 * an application that has them on its class path and leaves out {@code DataSourceAutoConfiguration}, as the
 * {@code Application} class of a Grails application does, and which data source beans the context then has, in which
 * order, as in Grails 9.
 *
 * <p>The {@code dataSource_<name>} bean of each data source configured under {@code dataSources}, a default data
 * source configured there as {@code dataSource} among them, is registered by the plugin's auto-configuration, which
 * is read before these, and the {@code dataSource} bean of the default data source by the post-processor the plugin's
 * {@code beanRegistrar()} registers, once the configuration classes have been read. So the conditions of these
 * auto-configurations find the beans of the data sources configured under {@code dataSources}, and no other: with one,
 * it is the single candidate they look for, and they register their beans with it; with none, or more than one, they
 * register none.</p>
 */
class HibernateJdbcAutoConfigurationConditionsSpec extends Specification {

    static final String SINGLE = 'a single data source'
    static final String ADDITIONAL = 'an additional data source under dataSources'
    static final String BOTH_UNDER_DATA_SOURCES = 'the default and an additional data source under dataSources'

    static final String JDBC_TEMPLATE = JdbcTemplateAutoConfiguration.simpleName
    static final String JDBC_CLIENT = JdbcClientAutoConfiguration.simpleName
    static final String JDBC_TRANSACTION_MANAGER = DataSourceTransactionManagerAutoConfiguration.simpleName + '$JdbcTransactionManagerConfiguration'
    static final String DATA_SOURCE_INITIALIZATION = DataSourceInitializationAutoConfiguration.simpleName
    static final String TRANSACTION_TEMPLATE = TransactionAutoConfiguration.simpleName + '$TransactionTemplateConfiguration'

    static final Map<String, String> SOURCES = [
            (JDBC_TEMPLATE)             : JdbcTemplateAutoConfiguration.name,
            (JDBC_CLIENT)               : JdbcClientAutoConfiguration.name,
            (JDBC_TRANSACTION_MANAGER)  : DataSourceTransactionManagerAutoConfiguration.name + '$JdbcTransactionManagerConfiguration',
            (DATA_SOURCE_INITIALIZATION): DataSourceInitializationAutoConfiguration.name,
            (TRANSACTION_TEMPLATE)      : TransactionAutoConfiguration.name + '$TransactionTemplateConfiguration'
    ]

    /** The beans the auto-configurations register where their conditions match. */
    static final List<String> BOOT_BEANS = ['jdbcTemplate', 'namedParameterJdbcTemplate', 'jdbcClient', 'dataSourceScriptDatabaseInitializer']

    /** What each context had, read from a context started once for each shape of the configuration. */
    @Shared
    Map<String, Map<String, Object>> observations = [:]

    @Unroll
    void 'with #dataSources, #autoConfiguration matches #matches'() {
        expect:
        observed(dataSources).matched[autoConfiguration] == matches

        where:
        dataSources             | autoConfiguration          || matches
        SINGLE                  | JDBC_TEMPLATE              || false
        SINGLE                  | JDBC_CLIENT                || false
        SINGLE                  | JDBC_TRANSACTION_MANAGER   || false
        SINGLE                  | DATA_SOURCE_INITIALIZATION || false
        SINGLE                  | TRANSACTION_TEMPLATE       || true
        ADDITIONAL              | JDBC_TEMPLATE              || true
        ADDITIONAL              | JDBC_CLIENT                || true
        ADDITIONAL              | JDBC_TRANSACTION_MANAGER   || true
        ADDITIONAL              | DATA_SOURCE_INITIALIZATION || true
        ADDITIONAL              | TRANSACTION_TEMPLATE       || true
        BOTH_UNDER_DATA_SOURCES | JDBC_TEMPLATE              || false
        BOTH_UNDER_DATA_SOURCES | JDBC_CLIENT                || false
        BOTH_UNDER_DATA_SOURCES | JDBC_TRANSACTION_MANAGER   || false
        BOTH_UNDER_DATA_SOURCES | DATA_SOURCE_INITIALIZATION || false
        BOTH_UNDER_DATA_SOURCES | TRANSACTION_TEMPLATE       || true
    }

    @Unroll
    void 'with #dataSources, the data source beans are #names, in that order, none of them primary'() {
        expect:
        observed(dataSources).dataSources == names
        observed(dataSources).primary == []

        where:
        dataSources             || names
        SINGLE                  || ['dataSource']
        ADDITIONAL              || ['dataSource_books', 'dataSource']
        BOTH_UNDER_DATA_SOURCES || ['dataSource_dataSource', 'dataSource_books', 'dataSource']
    }

    @Unroll
    void 'with #dataSources, the context has #beans of the beans of these auto-configurations'() {
        expect:
        observed(dataSources).bootBeans == beans

        where:
        dataSources             || beans
        SINGLE                  || []
        ADDITIONAL              || BOOT_BEANS
        BOTH_UNDER_DATA_SOURCES || []
    }

    private Map<String, Object> observed(String dataSources) {
        if (!observations.containsKey(dataSources)) {
            observations.put(dataSources, observe(dataSources))
        }
        observations.get(dataSources)
    }

    private static Map<String, Object> observe(String dataSources) {
        ConfigurableApplicationContext context = HibernatePluginContexts.start([HibernateGrailsPlugin], JdbcConditionsApplication,
                settings(dataSources), false)
        try {
            ConfigurableListableBeanFactory beanFactory = context.beanFactory
            ConditionEvaluationReport report = ConditionEvaluationReport.get(beanFactory)
            List<String> names = beanFactory.getBeanNamesForType(DataSource, true, false).toList()
            [
                    matched    : SOURCES.collectEntries { String name, String source ->
                        [(name): report.conditionAndOutcomesBySource[source]?.fullMatch]
                    },
                    dataSources: names,
                    primary    : names.findAll { beanFactory.containsBeanDefinition(it) && beanFactory.getBeanDefinition(it).primary },
                    bootBeans  : BOOT_BEANS.findAll { context.containsBean(it) }
            ] as Map<String, Object>
        }
        finally {
            HibernatePluginContexts.close(context)
        }
    }

    private static Map<String, Object> settings(String dataSources) {
        String database = "jdbcConditions${dataSources.hashCode().abs()}"
        switch (dataSources) {
            case SINGLE:
                return HibernatePluginContexts.dataSourceSettings(database, false)
            case ADDITIONAL:
                return HibernatePluginContexts.dataSourceSettings(database, true)
            default:
                return [
                        'dataSources.dataSource.url'    : "jdbc:h2:mem:${database};LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1".toString(),
                        'dataSources.dataSource.dialect': H2Dialect.name,
                        'dataSources.books.url'         : "jdbc:h2:mem:${database}Books;LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1".toString(),
                        'hibernate.hbm2ddl.auto'        : 'create-drop'
                ] as Map<String, Object>
        }
    }
}

@ImportAutoConfiguration([JdbcTemplateAutoConfiguration, JdbcClientAutoConfiguration, DataSourceTransactionManagerAutoConfiguration,
        DataSourceInitializationAutoConfiguration, TransactionAutoConfiguration])
class JdbcConditionsApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [JdbcConditionsBook]
    }
}

@Entity
class JdbcConditionsBook {

    String title
}
