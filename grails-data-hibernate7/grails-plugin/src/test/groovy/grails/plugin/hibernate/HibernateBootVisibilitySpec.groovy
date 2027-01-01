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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.AbstractTransactionManagementConfiguration
import org.springframework.transaction.support.TransactionTemplate

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.plugins.Plugin
import org.grails.orm.hibernate.HibernateDatastore

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins what Spring Boot's JDBC and transaction auto-configurations make of the beans the Hibernate 7 plugin registers,
 * in an application that has them on its class path, such as one that depends on {@code spring-boot-starter-jdbc}:
 * which {@code dataSource} the context has, whether Boot's {@code jdbcTemplate}, its transaction manager and its
 * transaction management configuration exist, and what they are built from.
 *
 * <p>The plugin's auto-configuration is read before Boot's, so Boot's conditions see the beans it registers: an
 * additional data source's {@code dataSource_books} and the {@code transactionManager}. The default {@code dataSource}
 * of the datastore is registered as before, by the post-processor the plugin's {@code beanRegistrar()} registers, which
 * runs after the configuration classes, auto-configurations included, are read, so Boot's conditions do not see it:
 * with a single data source Boot registers a {@code dataSource} of its own, the post-processor then leaves the name
 * alone, and Boot's {@code jdbcTemplate} uses Boot's data source. With an additional data source Boot sees
 * {@code dataSource_books} and backs off from a data source of its own, the post-processor registers the datastore's
 * {@code dataSource}, and the {@code jdbcTemplate}, whose condition saw one candidate, is given the datastore's
 * {@code dataSource} by its parameter name.</p>
 */
class HibernateBootVisibilitySpec extends Specification {

    static final String BOOT = 'Boot\'s own data source'
    static final String DATASTORE = 'the datastore\'s'

    ConfigurableApplicationContext context

    void cleanup() {
        HibernatePluginContexts.close(context)
    }

    @Unroll
    void 'books data source #withBooks: dataSource is #dataSource, jdbcTemplate exists #jdbcTemplate, Boot transaction manager #bootTransactionManager, transaction management #transactionManagement'() {
        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin], BootVisibilityApplication,
                HibernatePluginContexts.dataSourceSettings("bootVisibility${withBooks}", withBooks), false)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)

        then: 'the dataSource bean is Boot\'s own, or the datastore\'s'
        (context.getBean('dataSource').is(datastore.dataSource) ? DATASTORE : BOOT) == dataSource

        and: 'Boot\'s jdbcTemplate exists, and uses the dataSource bean'
        context.containsBean('jdbcTemplate') == jdbcTemplate
        !jdbcTemplate || context.getBean('jdbcTemplate', JdbcTemplate).dataSource.is(context.getBean('dataSource'))

        and: 'Boot\'s transaction manager backs off from the datastore\'s'
        context.getBean('transactionManager').is(datastore.transactionManager)
        (context.getBeanNamesForType(PlatformTransactionManager).toList() - ['transactionManager', 'transactionManager_books']).isEmpty() == !bootTransactionManager

        and: 'Boot enables transaction management and a transaction template around the datastore\'s transaction manager'
        (context.getBeanNamesForType(AbstractTransactionManagementConfiguration).length > 0) == transactionManagement
        context.getBean(TransactionTemplate).transactionManager.is(datastore.transactionManager)

        and: 'the data sources of the context'
        context.getBeanNamesForType(DataSource).toList().toSet() == dataSourceNames as Set

        where:
        withBooks || dataSource | jdbcTemplate | bootTransactionManager | transactionManagement | dataSourceNames
        false     || BOOT       | true         | false                  | true                  | ['dataSource']
        true      || DATASTORE  | true         | false                  | true                  | ['dataSource', 'dataSource_books']
    }

    @Unroll
    void 'books data source #withBooks: the configuration classes are read before the default dataSource is registered'() {
        when:
        context = HibernatePluginContexts.start([HibernateGrailsPlugin, RegistrationProbeGrailsPlugin], VisibilityProbeApplication,
                HibernatePluginContexts.dataSourceSettings("bootVisibilityProbe${withBooks}", withBooks), false)
        RegistrationProbe probe = context.getBean(RegistrationProbe)

        then: 'once the configuration classes are read, the datastore\'s beans are defined and the default dataSource is not'
        probe.definedNames == ['hibernateDatastore', 'transactionManager'] + (withBooks ? ['dataSource_books'] : [])

        and: 'the post-processor registers it afterwards'
        context.getBean('dataSource').is(context.getBean('hibernateDatastore', HibernateDatastore).dataSource)

        where:
        withBooks << [false, true]
    }
}

/** Records which of the names are defined once the configuration classes have been read. */
class RegistrationProbe implements BeanDefinitionRegistryPostProcessor, Ordered {

    List<String> definedNames

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        definedNames = ['hibernateDatastore', 'transactionManager', 'dataSource', 'dataSource_books'].findAll { registry.containsBeanDefinition(it) }
    }

    @Override
    int getOrder() {
        // after the configuration class post-processor, which is PriorityOrdered, and before the post-processor that
        // registers the default dataSource, which runs at HIGHEST_PRECEDENCE + 100
        HIGHEST_PRECEDENCE
    }
}

class RegistrationProbeGrailsPlugin extends Plugin {

    def version = '1.0'

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean('registrationProbe', RegistrationProbe)
        } as BeanRegistrar
    }
}

class VisibilityProbeApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [BootVisibilityBook]
    }
}

@ImportAutoConfiguration([DataSourceAutoConfiguration, JdbcTemplateAutoConfiguration, DataSourceTransactionManagerAutoConfiguration,
        TransactionAutoConfiguration])
class BootVisibilityApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [BootVisibilityBook]
    }
}

@Entity
class BootVisibilityBook {

    String title
}
