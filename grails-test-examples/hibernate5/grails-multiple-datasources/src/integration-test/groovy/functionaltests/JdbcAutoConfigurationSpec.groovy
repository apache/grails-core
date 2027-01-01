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
package functionaltests

import javax.sql.DataSource

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.context.ConfigurableApplicationContext

import datasources.Application
import grails.testing.mixin.integration.Integration
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins what Spring Boot's JDBC auto-configurations decide beside the data sources of GORM for Hibernate 5 in an
 * application with a default and an additional data source under {@code dataSources}, and with Spring Boot's JDBC,
 * health and metrics modules on its class path, and which data source beans it has, as in Grails 9.
 *
 * <p>The data source beans, {@code dataSource} of the default data source and {@code dataSource_secondary} of the
 * additional one, are registered once the configuration classes, auto-configurations included, have been read, the
 * default data source first, so the conditions of these auto-configurations find no {@code DataSource}, and they
 * register none of their beans. The default data source, configured under {@code dataSources} as {@code dataSource},
 * has no bean of its own.</p>
 */
@Integration(applicationClass = Application)
class JdbcAutoConfigurationSpec extends Specification {

    static final String JDBC = 'org.springframework.boot.jdbc.autoconfigure.'

    @Autowired
    ConfigurableApplicationContext applicationContext

    void 'the Application class leaves out Spring Boot\'s data source auto-configuration'() {
        expect:
        report().exclusions.contains(JDBC + 'DataSourceAutoConfiguration')
    }

    @Unroll
    void '#autoConfiguration matches #matches'() {
        expect:
        report().conditionAndOutcomesBySource[JDBC + autoConfiguration].fullMatch == matches

        where:
        autoConfiguration                                                           || matches
        'JdbcTemplateAutoConfiguration'                                             || false
        'JdbcClientAutoConfiguration'                                               || false
        'DataSourceTransactionManagerAutoConfiguration$JdbcTransactionManagerConfiguration' || false
        'DataSourceInitializationAutoConfiguration'                                 || false
        'health.DataSourceHealthContributorAutoConfiguration'                       || false
        'metrics.DataSourcePoolMetricsAutoConfiguration'                            || false
    }

    void 'the data source beans are those of Grails 9, the default data source first, none of them primary'() {
        given:
        ConfigurableListableBeanFactory beanFactory = applicationContext.beanFactory
        List<String> names = beanFactory.getBeanNamesForType(DataSource, true, false).toList()

        expect:
        names == ['dataSource', 'dataSource_secondary']
        names.findAll { beanFactory.getBeanDefinition(it).primary } == []
    }

    void 'the auto-configurations register the beans they registered in Grails 9'() {
        expect:
        ['jdbcTemplate', 'namedParameterJdbcTemplate', 'jdbcClient', 'dataSourceScriptDatabaseInitializer', 'hikariDataSourceMeterBinder',
         'dbHealthContributor'].findAll { applicationContext.containsBean(it) } == []
    }

    private ConditionEvaluationReport report() {
        ConditionEvaluationReport.get(applicationContext.beanFactory)
    }
}
