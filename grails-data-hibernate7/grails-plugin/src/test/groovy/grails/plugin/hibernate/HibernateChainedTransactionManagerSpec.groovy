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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.ListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import org.springframework.transaction.PlatformTransactionManager

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.plugins.Plugin
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugins.CoreGrailsPlugin
import org.grails.plugins.datasource.DataSourceGrailsPlugin
import org.grails.transaction.ChainedTransactionManager

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins what the chained transaction manager makes of the Hibernate 7 transaction managers when
 * {@code grails.transaction.chainedTransactionManager.enabled} is set, with the data source plugin registering its
 * post-processor as an application does.
 *
 * <p>It renames {@code transactionManager} to {@code $primaryTransactionManager} and puts a
 * {@link ChainedTransactionManager} under the name only when it counts more than one transaction manager that takes
 * part, and it counts them by type without creating anything. The transaction manager of an additional data source,
 * {@code transactionManager_books}, is a factory bean that is not created yet, and Spring does not read the type of
 * what such a factory bean makes when it is asked not to create anything, so it is not counted and nothing is
 * chained, whether or not the data source is transactional.</p>
 */
class HibernateChainedTransactionManagerSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        HibernatePluginContexts.close(context)
    }

    @Unroll
    void 'books data source #withBooks, books transactional #booksTransactional, overriding allowed #allowOverriding: transactionManager chained #chained'() {
        given:
        Map<String, Object> properties = HibernatePluginContexts.dataSourceSettings(
                "chained${withBooks}${booksTransactional}${allowOverriding}", withBooks)
        properties.put('grails.transaction.chainedTransactionManager.enabled', 'true')
        if (booksTransactional != null) {
            properties.put('dataSources.books.transactional', booksTransactional.toString())
        }

        when:
        context = HibernatePluginContexts.start([CoreGrailsPlugin, DataSourceGrailsPlugin, HibernateGrailsPlugin, ChainedProbeGrailsPlugin],
                ChainedApplication, properties, allowOverriding)
        HibernateDatastore datastore = context.getBean('hibernateDatastore', HibernateDatastore)
        PlatformTransactionManager transactionManager = context.getBean('transactionManager', PlatformTransactionManager)
        ChainedProbe probe = context.getBean(ChainedProbe)

        then: 'the post-processor is registered, and the transaction manager of each data source is defined when it runs'
        context.containsBean('chainedTransactionManagerPostProcessor')
        probe.definedNames == expectedDefinedNames

        and: 'what it counts as transaction managers without creating anything'
        probe.transactionManagerNames == countedNames

        and:
        (transactionManager instanceof ChainedTransactionManager) == chained

        and: 'a chained transaction manager is primary and chains the datastore\'s, renamed, and the books data source\'s'
        !chained || context.beanFactory.getMergedBeanDefinition('transactionManager').primary
        !chained || ((ChainedTransactionManager) transactionManager).transactionManagers ==
                [datastore.transactionManager, datastore.getDatastoreForConnection('books').transactionManager]
        !chained || context.getBean('$primaryTransactionManager').is(datastore.transactionManager)
        !chained || !context.beanFactory.getMergedBeanDefinition('$primaryTransactionManager').primary

        and: 'otherwise the datastore\'s keeps the name'
        chained || transactionManager.is(datastore.transactionManager)
        chained || !context.containsBean('$primaryTransactionManager')

        where:
        withBooks | booksTransactional | allowOverriding || expectedDefinedNames                               | countedNames           | chained
        false     | null               | true            || ['transactionManager']                             | ['transactionManager'] | false
        true      | null               | true            || ['transactionManager', 'transactionManager_books'] | ['transactionManager'] | false
        true      | null               | false           || ['transactionManager', 'transactionManager_books'] | ['transactionManager'] | false
        true      | true               | true            || ['transactionManager', 'transactionManager_books'] | ['transactionManager'] | false
        true      | false              | true            || ['transactionManager', 'transactionManager_books'] | ['transactionManager'] | false
    }
}

/** Records, right after the chained transaction manager's post-processor has run, what it saw. */
class ChainedProbe implements BeanDefinitionRegistryPostProcessor, Ordered {

    List<String> definedNames
    List<String> transactionManagerNames

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        definedNames = ['transactionManager', 'transactionManager_books'].findAll { registry.containsBeanDefinition(it) }
        transactionManagerNames = ((ListableBeanFactory) registry).getBeanNamesForType(PlatformTransactionManager, false, false).toList()
    }

    @Override
    int getOrder() {
        // the chained transaction manager's post-processor runs at HIGHEST_PRECEDENCE + 200
        HIGHEST_PRECEDENCE + 201
    }
}

class ChainedProbeGrailsPlugin extends Plugin {

    def version = '1.0'

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean('chainedProbe', ChainedProbe)
        } as BeanRegistrar
    }
}

class ChainedApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [ChainedBook]
    }
}

@Entity
class ChainedBook {

    String title
}
