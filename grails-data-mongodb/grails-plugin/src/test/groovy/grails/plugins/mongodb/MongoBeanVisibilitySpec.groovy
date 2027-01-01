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
package grails.plugins.mongodb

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

import com.example.mongovisibility.EarlyMongoVisibilityAutoConfiguration
import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.zzz.mongovisibility.LateMongoVisibilityAutoConfiguration

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Pins which code that looks for the beans of the Mongo plugin while the application context is set up sees them: a
 * condition on the names {@code mongoTransactionManager} and {@code transactionManager}, which is an alias of it, and on the
 * types {@code PlatformTransactionManager} and {@code MongoDatastore}.
 *
 * <p>The plugin's auto-configuration registers the beans after every plugin's {@code doWithSpring} and
 * {@code beanRegistrar()} and after the application's own configuration classes, and before every other
 * auto-configuration, whatever its class name, so an auto-configuration of a library sees the beans, and provides no
 * transaction manager of its own where it provides one only when the context has none. A post-processor that runs
 * after the configuration classes are read sees them; the application's configuration classes, the plugins'
 * {@code doWithSpring} and {@code beanRegistrar()}, and a {@code PriorityOrdered} post-processor, which runs before
 * the configuration classes are read, do not, as for the Hibernate plugin.</p>
 */
class MongoBeanVisibilitySpec extends Specification {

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
    static final Set<String> DATASTORE = ['name:mongoTransactionManager', 'name:transactionManager', 'type:PlatformTransactionManager',
                                          'type:MongoDatastore'] as Set
    static final Set<String> NOTHING = [] as Set

    /** The nested configuration of an observing configuration class that each condition registers. */
    static final Map<String, String> CONDITIONS = [
            'name:mongoTransactionManager'           : 'OnMongoTransactionManagerName',
            'name:transactionManager'        : 'OnTransactionManagerName',
            'type:PlatformTransactionManager': 'OnPlatformTransactionManagerType',
            'type:MongoDatastore'             : 'OnMongoDatastoreType'
    ]

    @Shared
    Map<String, Object> observations

    @Unroll
    void '#observer sees #seen'() {
        expect:
        observed()[observer] == seen

        where:
        observer                  || seen
        EARLY_AUTO_CONFIGURATION  || DATASTORE
        LATE_AUTO_CONFIGURATION   || DATASTORE
        APPLICATION_CONFIGURATION || NOTHING
        DO_WITH_SPRING_BEFORE     || NOTHING
        DO_WITH_SPRING_AFTER      || NOTHING
        REGISTRAR_BEFORE          || NOTHING
        REGISTRAR_AFTER           || NOTHING
        PRIORITY_ORDERED          || NOTHING
        ORDERED                   || DATASTORE
        UNORDERED                 || DATASTORE
        FACTORY_POST_PROCESSOR    || DATASTORE
    }

    void 'the auto-configurations of the libraries provide no transaction manager of their own'() {
        expect:
        observed().transactionManagers == ['mongoTransactionManager'] as Set
    }

    void 'the observing plugins load before and after the Mongo plugin'() {
        expect:
        observed().plugins == ['mongoVisibilityEarlier', 'mongodb', 'mongoVisibilityLater']
    }

    private Map<String, Object> observed() {
        if (observations == null) {
            observations = observe()
        }
        observations
    }

    private static Map<String, Object> observe() {
        ConfigurableApplicationContext context = MongoPluginContexts.start(
                [MongodbGrailsPlugin, MongoVisibilityEarlierGrailsPlugin, MongoVisibilityLaterGrailsPlugin], MongoVisibilityApplication,
                MongoPluginContexts.databaseSettings('beanVisibility'), false)
        try {
            GrailsPluginManager pluginManager = context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager)
            MongoVisibilityEarlierGrailsPlugin earlier = (MongoVisibilityEarlierGrailsPlugin) pluginManager.getGrailsPlugin('mongoVisibilityEarlier').instance
            MongoVisibilityLaterGrailsPlugin later = (MongoVisibilityLaterGrailsPlugin) pluginManager.getGrailsPlugin('mongoVisibilityLater').instance
            [
                    (EARLY_AUTO_CONFIGURATION) : conditionsMatched(context, EarlyMongoVisibilityAutoConfiguration),
                    (LATE_AUTO_CONFIGURATION)  : conditionsMatched(context, LateMongoVisibilityAutoConfiguration),
                    (APPLICATION_CONFIGURATION): conditionsMatched(context, MongoVisibilityApplicationConfiguration),
                    (DO_WITH_SPRING_BEFORE)    : earlier.doWithSpringSaw,
                    (DO_WITH_SPRING_AFTER)     : later.doWithSpringSaw,
                    (REGISTRAR_BEFORE)         : earlier.registrarSaw,
                    (REGISTRAR_AFTER)          : later.registrarSaw,
                    (PRIORITY_ORDERED)         : context.getBean(MongoVisibilityPriorityOrderedPostProcessor).saw,
                    (ORDERED)                  : context.getBean(MongoVisibilityOrderedPostProcessor).saw,
                    (UNORDERED)                : context.getBean(MongoVisibilityPostProcessor).saw,
                    (FACTORY_POST_PROCESSOR)   : context.getBean(MongoVisibilityFactoryPostProcessor).saw,
                    transactionManagers        : context.getBeanNamesForType(PlatformTransactionManager) as Set,
                    plugins                    : pluginManager.allPlugins*.name
            ] as Map<String, Object>
        }
        finally {
            MongoPluginContexts.close(context)
        }
    }

    /** The conditions of the observing configuration class whose nested configuration is registered. */
    private static Set<String> conditionsMatched(ConfigurableApplicationContext context, Class observer) {
        CONDITIONS.findAll { String seen, String nested ->
            context.containsBeanDefinition("${observer.name}\$${nested}".toString())
        }.keySet()
    }
}

/** What the bean factory has of the beans of the Mongo plugin: a name, or an alias, it contains, a type it has a definition of. */
class MongoVisibilityObservation {

    static Set<String> of(Object beanFactory) {
        ConfigurableListableBeanFactory factory = beanFactory instanceof ConfigurableApplicationContext ?
                ((ConfigurableApplicationContext) beanFactory).beanFactory : (ConfigurableListableBeanFactory) beanFactory
        Set<String> seen = [] as Set
        ['mongoTransactionManager', 'transactionManager'].each { String name ->
            if (factory.containsBean(name)) {
                seen << "name:${name}".toString()
            }
        }
        [PlatformTransactionManager: PlatformTransactionManager, MongoDatastore: MongoDatastore].each { String name, Class type ->
            if (factory.getBeanNamesForType(type, true, false).length > 0) {
                seen << "type:${name}".toString()
            }
        }
        seen
    }
}

/** Runs before the configuration classes are read, the configuration class post-processor being ordered last. */
class MongoVisibilityPriorityOrderedPostProcessor implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

    Set<String> saw

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        saw = MongoVisibilityObservation.of(registry)
    }

    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE
    }
}

/** Runs after the configuration classes are read. */
class MongoVisibilityOrderedPostProcessor implements BeanDefinitionRegistryPostProcessor, Ordered {

    Set<String> saw

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        saw = MongoVisibilityObservation.of(registry)
    }

    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE
    }
}

/** Runs after the ordered registry post-processors. */
class MongoVisibilityPostProcessor implements BeanDefinitionRegistryPostProcessor {

    Set<String> saw

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        saw = MongoVisibilityObservation.of(registry)
    }
}

/** Runs after every registry post-processor. */
class MongoVisibilityFactoryPostProcessor implements BeanFactoryPostProcessor {

    Set<String> saw

    @Override
    void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        saw = MongoVisibilityObservation.of(beanFactory)
    }
}

/** Records what it sees from its {@code doWithSpring} and its {@code beanRegistrar()}, loading before the Mongo plugin. */
class MongoVisibilityEarlierGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['mongodb']

    Set<String> doWithSpringSaw
    Set<String> registrarSaw

    @Override
    Closure doWithSpring() {
        { ->
            doWithSpringSaw = MongoVisibilityObservation.of(applicationContext)
        }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registrarSaw = MongoVisibilityObservation.of(applicationContext)
        } as BeanRegistrar
    }
}

/**
 * Records what it sees from its {@code doWithSpring} and its {@code beanRegistrar()}, loading after the Mongo plugin,
 * and registers the observing post-processors.
 */
class MongoVisibilityLaterGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['mongodb']

    Set<String> doWithSpringSaw
    Set<String> registrarSaw

    @Override
    Closure doWithSpring() {
        { ->
            doWithSpringSaw = MongoVisibilityObservation.of(applicationContext)
        }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registrarSaw = MongoVisibilityObservation.of(applicationContext)
            registry.registerBean('mongoVisibilityPriorityOrderedPostProcessor', MongoVisibilityPriorityOrderedPostProcessor)
            registry.registerBean('mongoVisibilityOrderedPostProcessor', MongoVisibilityOrderedPostProcessor)
            registry.registerBean('mongoVisibilityPostProcessor', MongoVisibilityPostProcessor)
            registry.registerBean('mongoVisibilityFactoryPostProcessor', MongoVisibilityFactoryPostProcessor)
        } as BeanRegistrar
    }
}

@ImportAutoConfiguration([EarlyMongoVisibilityAutoConfiguration, LateMongoVisibilityAutoConfiguration])
@Import(MongoVisibilityApplicationConfiguration)
class MongoVisibilityApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [MongoVisibilityBook]
    }
}

/** A configuration class of the application: each nested configuration is registered when its condition matches. */
@Configuration(proxyBeanMethods = false)
class MongoVisibilityApplicationConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'mongoTransactionManager')
    static class OnMongoTransactionManagerName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(name = 'transactionManager')
    static class OnTransactionManagerName {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(PlatformTransactionManager)
    static class OnPlatformTransactionManagerType {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(MongoDatastore)
    static class OnMongoDatastoreType {
    }
}

@Entity
class MongoVisibilityBook {

    String title
}
