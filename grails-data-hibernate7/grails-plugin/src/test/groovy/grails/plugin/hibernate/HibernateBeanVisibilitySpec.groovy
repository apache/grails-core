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

import org.hibernate.SessionFactory

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.core.Ordered
import org.springframework.core.PriorityOrdered
import org.springframework.core.env.Environment
import org.springframework.transaction.PlatformTransactionManager

import com.example.visibility.EarlyVisibilityAutoConfiguration
import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import org.grails.orm.hibernate.HibernateDatastore
import org.zzz.visibility.LateVisibilityAutoConfiguration

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins which code that looks for the beans of the Hibernate plugin while the application context is set up sees them:
 * a condition on the names {@code sessionFactory} and {@code transactionManager}, and on the types
 * {@code SessionFactory}, {@code PlatformTransactionManager}, {@code HibernateDatastore} and {@code DataSource}.
 *
 * <p>The plugin's auto-configuration registers the beans after every plugin's {@code doWithSpring} and
 * {@code beanRegistrar()} and after the application's own configuration classes. Spring Boot sorts it among the other
 * auto-configurations by class name where neither declares an order, so an auto-configuration of a library whose
 * class name sorts after it sees the beans, and one whose class name sorts before it does not, and provides a
 * transaction manager of its own where it provides one when the context has none. A post-processor that runs after
 * the configuration classes are read sees them; the application's configuration classes, the plugins'
 * {@code doWithSpring} and {@code beanRegistrar()}, and a {@code PriorityOrdered} post-processor, which runs before
 * the configuration classes are read, do not.</p>
 *
 * <p>The {@code dataSource} of the default data source is registered by a post-processor after the configuration
 * classes are read, so no configuration class sees a {@code DataSource} in an application with a single data source;
 * with an additional data source, its {@code dataSource_books} is registered with the other beans.</p>
 */
class HibernateBeanVisibilitySpec extends Specification {

    static final String EARLY_AUTO_CONFIGURATION = 'an auto-configuration whose class name sorts first'
    static final String LATE_AUTO_CONFIGURATION = 'an auto-configuration whose class name sorts last'
    static final String APPLICATION_CONFIGURATION = 'a configuration class of the application'
    static final String DO_WITH_SPRING_BEFORE = 'the doWithSpring of a plugin loaded before'
    static final String DO_WITH_SPRING_AFTER = 'the doWithSpring of a plugin loaded after'
    static final String REGISTRAR_BEFORE = 'the beanRegistrar() of a plugin loaded before'
    static final String REGISTRAR_AFTER = 'the beanRegistrar() of a plugin loaded after'
    static final String PRIORITY_ORDERED = 'a PriorityOrdered registry post-processor'
    static final String ORDERED = 'an Ordered registry post-processor'
    static final String UNORDERED = 'a registry post-processor'
    static final String FACTORY_POST_PROCESSOR = 'a bean factory post-processor'

    /** The beans of the datastore, by name and by type. */
    static final Set<String> DATASTORE = ['name:sessionFactory', 'name:transactionManager', 'type:SessionFactory',
                                          'type:PlatformTransactionManager', 'type:HibernateDatastore'] as Set
    static final Set<String> DATA_SOURCE = ['type:DataSource'] as Set
    static final Set<String> NOTHING = [] as Set

    /** The nested configuration of an observing configuration class that each condition registers. */
    static final Map<String, String> CONDITIONS = [
            'name:sessionFactory'            : 'OnSessionFactoryName',
            'name:transactionManager'        : 'OnTransactionManagerName',
            'type:SessionFactory'            : 'OnSessionFactoryType',
            'type:PlatformTransactionManager': 'OnPlatformTransactionManagerType',
            'type:HibernateDatastore'        : 'OnHibernateDatastoreType',
            'type:DataSource'                : 'OnDataSourceType'
    ]

    /** What each observer saw, with and without an additional data source, read from a context started once for each. */
    @Shared
    Map<Boolean, Map<String, Object>> observations = [:]

    @Unroll
    void 'with an additional data source #withBooks, #observer sees #seen'() {
        expect:
        observed(withBooks)[observer] == seen

        where:
        observer                  | withBooks || seen
        EARLY_AUTO_CONFIGURATION  | false     || NOTHING
        EARLY_AUTO_CONFIGURATION  | true      || NOTHING
        LATE_AUTO_CONFIGURATION   | false     || DATASTORE
        LATE_AUTO_CONFIGURATION   | true      || DATASTORE + DATA_SOURCE
        APPLICATION_CONFIGURATION | false     || NOTHING
        APPLICATION_CONFIGURATION | true      || NOTHING
        DO_WITH_SPRING_BEFORE     | false     || NOTHING
        DO_WITH_SPRING_BEFORE     | true      || NOTHING
        DO_WITH_SPRING_AFTER      | false     || NOTHING
        DO_WITH_SPRING_AFTER      | true      || NOTHING
        REGISTRAR_BEFORE          | false     || NOTHING
        REGISTRAR_BEFORE          | true      || NOTHING
        REGISTRAR_AFTER           | false     || NOTHING
        REGISTRAR_AFTER           | true      || NOTHING
        PRIORITY_ORDERED          | false     || NOTHING
        PRIORITY_ORDERED          | true      || NOTHING
        ORDERED                   | false     || DATASTORE
        ORDERED                   | true      || DATASTORE + DATA_SOURCE
        UNORDERED                 | false     || DATASTORE + DATA_SOURCE
        UNORDERED                 | true      || DATASTORE + DATA_SOURCE
        FACTORY_POST_PROCESSOR    | false     || DATASTORE + DATA_SOURCE
        FACTORY_POST_PROCESSOR    | true      || DATASTORE + DATA_SOURCE
    }

    @Unroll
    void 'with an additional data source #withBooks, the context has the transaction managers #transactionManagers'() {
        expect: 'the auto-configuration whose class name sorts first provides one only when the context has none'
        observed(withBooks).transactionManagers == transactionManagers as Set

        where:
        withBooks || transactionManagers
        false     || ['transactionManager', EarlyVisibilityAutoConfiguration.TRANSACTION_MANAGER]
        true      || ['transactionManager', 'transactionManager_books', EarlyVisibilityAutoConfiguration.TRANSACTION_MANAGER]
    }

    void 'the observing plugins load before and after the Hibernate plugin'() {
        expect:
        observed(false).plugins == ['visibilityEarlier', 'hibernate', 'visibilityLater']
    }

    private Map<String, Object> observed(boolean withBooks) {
        if (!observations.containsKey(withBooks)) {
            observations.put(withBooks, observe(withBooks))
        }
        observations.get(withBooks)
    }

    private static Map<String, Object> observe(boolean withBooks) {
        ConfigurableApplicationContext context = HibernatePluginContexts.start(
                [HibernateGrailsPlugin, VisibilityEarlierGrailsPlugin, VisibilityLaterGrailsPlugin], VisibilityApplication,
                HibernatePluginContexts.dataSourceSettings("beanVisibility${withBooks}", withBooks), false)
        try {
            GrailsPluginManager pluginManager = context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager)
            VisibilityEarlierGrailsPlugin earlier = (VisibilityEarlierGrailsPlugin) pluginManager.getGrailsPlugin('visibilityEarlier').instance
            VisibilityLaterGrailsPlugin later = (VisibilityLaterGrailsPlugin) pluginManager.getGrailsPlugin('visibilityLater').instance
            [
                    (EARLY_AUTO_CONFIGURATION) : conditionsMatched(context, EarlyVisibilityAutoConfiguration),
                    (LATE_AUTO_CONFIGURATION)  : conditionsMatched(context, LateVisibilityAutoConfiguration),
                    (APPLICATION_CONFIGURATION): conditionsMatched(context, VisibilityApplicationConfiguration),
                    (DO_WITH_SPRING_BEFORE)    : earlier.doWithSpringSaw,
                    (DO_WITH_SPRING_AFTER)     : later.doWithSpringSaw,
                    (REGISTRAR_BEFORE)         : earlier.registrarSaw,
                    (REGISTRAR_AFTER)          : later.registrarSaw,
                    (PRIORITY_ORDERED)         : context.getBean(VisibilityPriorityOrderedPostProcessor).saw,
                    (ORDERED)                  : context.getBean(VisibilityOrderedPostProcessor).saw,
                    (UNORDERED)                : context.getBean(VisibilityPostProcessor).saw,
                    (FACTORY_POST_PROCESSOR)   : context.getBean(VisibilityFactoryPostProcessor).saw,
                    transactionManagers        : context.getBeanNamesForType(PlatformTransactionManager) as Set,
                    plugins                    : pluginManager.allPlugins*.name
            ] as Map<String, Object>
        }
        finally {
            HibernatePluginContexts.close(context)
        }
    }

    /** The conditions of the observing configuration class whose nested configuration is registered. */
    private static Set<String> conditionsMatched(ConfigurableApplicationContext context, Class observer) {
        CONDITIONS.findAll { String seen, String nested ->
            context.containsBeanDefinition("${observer.name}\$${nested}".toString())
        }.keySet()
    }
}

/**
 * What the bean factory has of the beans of the Hibernate plugin: a name is seen when the factory both contains a bean
 * and a bean definition of it, a type when the factory has a bean definition of it.
 */
class VisibilityObservation {

    static Set<String> of(Object beanFactory) {
        ConfigurableListableBeanFactory factory = beanFactory instanceof ConfigurableApplicationContext ?
                ((ConfigurableApplicationContext) beanFactory).beanFactory : (ConfigurableListableBeanFactory) beanFactory
        Set<String> seen = [] as Set
        ['sessionFactory', 'transactionManager'].each { String name ->
            boolean bean = factory.containsBean(name)
            boolean definition = factory.containsBeanDefinition(name)
            if (bean != definition) {
                seen << "containsBean and containsBeanDefinition differ:${name}".toString()
            }
            else if (bean) {
                seen << "name:${name}".toString()
            }
        }
        [SessionFactory: SessionFactory, PlatformTransactionManager: PlatformTransactionManager,
         HibernateDatastore: HibernateDatastore, DataSource: DataSource].each { String name, Class type ->
            if (factory.getBeanNamesForType(type, true, false).length > 0) {
                seen << "type:${name}".toString()
            }
        }
        seen
    }
}

/** Runs before the configuration classes are read, the configuration class post-processor being ordered last. */
class VisibilityPriorityOrderedPostProcessor implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

    Set<String> saw

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        saw = VisibilityObservation.of(registry)
    }

    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE
    }
}

/** Runs after the configuration classes are read, and before the post-processor that registers the default dataSource. */
class VisibilityOrderedPostProcessor implements BeanDefinitionRegistryPostProcessor, Ordered {

    Set<String> saw

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        saw = VisibilityObservation.of(registry)
    }

    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE
    }
}

/** Runs after the ordered registry post-processors. */
class VisibilityPostProcessor implements BeanDefinitionRegistryPostProcessor {

    Set<String> saw

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        saw = VisibilityObservation.of(registry)
    }
}

/** Runs after every registry post-processor. */
class VisibilityFactoryPostProcessor implements BeanFactoryPostProcessor {

    Set<String> saw

    @Override
    void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        saw = VisibilityObservation.of(beanFactory)
    }
}

/** Records what it sees from its {@code doWithSpring} and its {@code beanRegistrar()}, loading before the Hibernate plugin. */
class VisibilityEarlierGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['hibernate']

    Set<String> doWithSpringSaw
    Set<String> registrarSaw

    @Override
    Closure doWithSpring() {
        { ->
            doWithSpringSaw = VisibilityObservation.of(applicationContext)
        }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registrarSaw = VisibilityObservation.of(applicationContext)
        } as BeanRegistrar
    }
}

/**
 * Records what it sees from its {@code doWithSpring} and its {@code beanRegistrar()}, loading after the Hibernate
 * plugin, and registers the observing post-processors.
 */
class VisibilityLaterGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['hibernate']

    Set<String> doWithSpringSaw
    Set<String> registrarSaw

    @Override
    Closure doWithSpring() {
        { ->
            doWithSpringSaw = VisibilityObservation.of(applicationContext)
        }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registrarSaw = VisibilityObservation.of(applicationContext)
            registry.registerBean('visibilityPriorityOrderedPostProcessor', VisibilityPriorityOrderedPostProcessor)
            registry.registerBean('visibilityOrderedPostProcessor', VisibilityOrderedPostProcessor)
            registry.registerBean('visibilityPostProcessor', VisibilityPostProcessor)
            registry.registerBean('visibilityFactoryPostProcessor', VisibilityFactoryPostProcessor)
        } as BeanRegistrar
    }
}

@ImportAutoConfiguration([EarlyVisibilityAutoConfiguration, LateVisibilityAutoConfiguration])
@Import(VisibilityApplicationConfiguration)
class VisibilityApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [VisibilityBook]
    }
}

/** A configuration class of the application: each nested configuration is registered when its condition matches. */
@Configuration(proxyBeanMethods = false)
class VisibilityApplicationConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'sessionFactory')
    static class OnSessionFactoryName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'transactionManager')
    static class OnTransactionManagerName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(SessionFactory)
    static class OnSessionFactoryType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(PlatformTransactionManager)
    static class OnPlatformTransactionManagerType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(HibernateDatastore)
    static class OnHibernateDatastoreType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(DataSource)
    static class OnDataSourceType {
    }
}

@Entity
class VisibilityBook {

    String title
}
