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
 * Pins what Spring Boot's JDBC auto-configurations decide beside the data sources of GORM for Hibernate 7 in an
 * application with a default and an additional data source under {@code dataSources}, and with Spring Boot's JDBC,
 * health and metrics modules on its class path, and which data source beans it has, as in Grails 9.
 *
 * <p>The {@code dataSource_<name>} bean of each data source under {@code dataSources}, the default data source
 * configured there as {@code dataSource} among them, is registered before these auto-configurations are read, and the
 * {@code dataSource} bean of the default data source once they have been, so their conditions find two data sources,
 * {@code dataSource_dataSource} and {@code dataSource_secondary}: those that need a single candidate register none of
 * their beans, and the health contributor and the pool metrics, which need one or more, register theirs.</p>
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
        'health.DataSourceHealthContributorAutoConfiguration'                       || true
        'metrics.DataSourcePoolMetricsAutoConfiguration'                            || true
    }

    void 'the data source beans are those of Grails 9, the default data source last, none of them primary'() {
        given:
        ConfigurableListableBeanFactory beanFactory = applicationContext.beanFactory
        List<String> names = beanFactory.getBeanNamesForType(DataSource, true, false).toList()

        expect:
        names == ['dataSource_dataSource', 'dataSource_secondary', 'dataSource']
        names.findAll { beanFactory.getBeanDefinition(it).primary } == []
    }

    void 'the auto-configurations register the beans they registered in Grails 9'() {
        expect:
        ['jdbcTemplate', 'namedParameterJdbcTemplate', 'jdbcClient', 'dataSourceScriptDatabaseInitializer', 'hikariDataSourceMeterBinder',
         'dbHealthContributor'].findAll { applicationContext.containsBean(it) } == ['hikariDataSourceMeterBinder', 'dbHealthContributor']
    }

    private ConditionEvaluationReport report() {
        ConditionEvaluationReport.get(applicationContext.beanFactory)
    }
}
