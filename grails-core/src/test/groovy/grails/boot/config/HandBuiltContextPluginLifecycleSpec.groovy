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
package grails.boot.config

import java.util.concurrent.atomic.AtomicInteger

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.bootstrap.BootstrapRegistry
import org.springframework.boot.bootstrap.BootstrapRegistryInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.Environment

import grails.config.ConfigProperties
import grails.core.GrailsApplication
import grails.core.support.proxy.DefaultProxyHandler
import grails.plugins.ConditionalOnGrailsPlugin
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.util.Environment as GrailsEnvironment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.core.io.DefaultResourceLocator
import org.grails.plugins.CoreAutoConfiguration
import org.grails.plugins.CoreGrailsPlugin
import org.grails.spring.context.support.GrailsPlaceholderConfigurer

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Starts a Grails application whose context {@code GrailsApp} does not start, and shows that the plugin
 * lifecycle runs before Spring Boot reads the auto-configurations there too, once, as it does in an application
 * {@code GrailsApp} starts: a condition on a loaded plugin matches, an auto-configuration's
 * {@code @ConditionalOnMissingBean} sees the bean a plugin registers from its {@code beanRegistrar()}, and the core
 * plugin's beans are registered.
 */
class HandBuiltContextPluginLifecycleSpec extends Specification {

    private static final String GATED = HandBuiltGatedAutoConfiguration.name

    ConfigurableApplicationContext context
    ConfigurableApplicationContext parent

    void setup() {
        HandBuiltRegistrarGrailsPlugin.REGISTRATIONS.set(0)
    }

    void cleanup() {
        context?.close()
        parent?.close()
        Holders.clear()
        GrailsEnvironment.setInitializing(false)
    }

    @Unroll
    void 'the plugin lifecycle runs before the auto-configurations are read in #how'() {
        when:
        context = start.call()

        then: 'an auto-configuration conditional on a loaded plugin is read'
        context.getBean('handBuiltGate', HandBuiltGate)
        outcomes(GATED)*.match == [true]
        outcomes(GATED)*.message == ["@ConditionalOnGrailsPlugin 'handBuiltRegistrar' found loaded plugin handBuiltRegistrar"]

        and: 'the bean the plugin registers from its beanRegistrar() was there when the auto-configuration was read'
        context.getBeanNamesForType(HandBuiltGreeting) as List == ['pluginGreeting']
        context.getBean(HandBuiltGreeting).text == 'from the plugin'

        and: 'a configuration class the plugin registers is read'
        context.getBean('pluginConfigured', HandBuiltPluginConfigured)

        and: 'the core plugin registered its beans, the Grails application existing when its auto-configuration was read'
        context.getBean('classLoader') instanceof ClassLoader
        context.getBean('grailsConfigProperties') instanceof ConfigProperties
        context.getBean('grailsResourceLocator') instanceof DefaultResourceLocator
        context.getBean('propertySourcesPlaceholderConfigurer', PropertySourcesPlaceholderConfigurer) instanceof GrailsPlaceholderConfigurer
        context.getBean('proxyHandler').getClass() == DefaultProxyHandler

        and: 'the plugin lifecycle ran once, and the application post-processor took the Grails application it built'
        HandBuiltRegistrarGrailsPlugin.REGISTRATIONS.get() == 1
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == ['core', 'handBuiltRegistrar']
        context.getBean(GrailsApplicationPostProcessor).grailsApplication.is(context.getBean(GrailsApplication.APPLICATION_ID))

        where:
        how                                                                           | start
        'a context assembled by hand from the application class'                      | { -> startByHand(HandBuiltApplication) }
        'a context assembled by hand whose plugin discovery is a bean definition'     | { -> startByHandWithDiscoveryDefinition(HandBuiltApplication) }
        'a context assembled by hand that applies the plugin lifecycle initializer'   | { -> startByHandWithInitializer(HandBuiltApplication) }
        'a Spring Boot application whose configuration imports the application class' | { -> startSpringApplication(SpringBootApplicationImportingGrails) }
        'an application started as GrailsApp starts one, for comparison'              | { -> startAsGrailsAppDoes(HandBuiltApplication) }
    }

    @Unroll
    void 'a condition on a configuration class the application imports sees the plugins in #how: #seen'() {
        when:
        context = start.call()

        then: 'a condition on an @Bean method of the application sees the plugins however the context was started'
        context.containsBean('gatedBeanMethod')

        and: 'one on a configuration class the application imports is evaluated as Spring reads that class'
        context.containsBean('gatedConfigurationBean') == seen

        where:
        how                                                                         | start                                                                              || seen
        'an application started as GrailsApp starts one'                            | { -> startAsGrailsAppDoes(HandBuiltApplicationImportingGatedConfiguration) }       || true
        'a context assembled by hand that applies the plugin lifecycle initializer' | { -> startByHandWithInitializer(HandBuiltApplicationImportingGatedConfiguration) } || true
        'a context assembled by hand, where the lifecycle runs after that class'    | { -> startByHand(HandBuiltApplicationImportingGatedConfiguration) }                || false
    }

    void 'a context assembled by hand beneath a Grails application refuses to start as a second one, as GrailsApp does'() {
        given:
        parent = startByHand(HandBuiltApplication)

        when:
        AnnotationConfigApplicationContext child = new AnnotationConfigApplicationContext()
        context = child
        child.parent = parent
        child.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery(child.environment))
        child.register(HandBuiltApplication)
        child.refresh()

        then:
        IllegalStateException e = thrown()
        e.message.startsWith('A Grails application already exists in the parent hierarchy of this context.')
    }

    private List outcomes(String source) {
        ConditionEvaluationReport.get(context.beanFactory).conditionAndOutcomesBySource[source].collect { it.outcome }
    }

    private static DefaultPluginDiscovery discovery(ConfigurableEnvironment environment) {
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([CoreGrailsPlugin, HandBuiltRegistrarGrailsPlugin] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        if (environment != null) {
            discovery.init(environment)
        }
        discovery
    }

    /**
     * A context assembled by hand, as an application embedding Grails assembles one: the plugin discovery the
     * application builds, and the application class.
     */
    private static ConfigurableApplicationContext startByHand(Class<?> applicationClass) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = false
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery(context.environment))
        context.register(applicationClass)
        context.refresh()
        context
    }

    private static ConfigurableApplicationContext startByHandWithDiscoveryDefinition(Class<?> applicationClass) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = false
        DefaultPluginDiscovery discovery = discovery(context.environment)
        context.registerBean(PluginDiscovery.BEAN_NAME, PluginDiscovery, () -> discovery)
        context.register(applicationClass)
        context.refresh()
        context
    }

    /**
     * A context assembled by hand that applies the plugin lifecycle initializer itself, as {@code SpringApplication}
     * applies it, without the application class stashed as {@code GrailsApp} stashes it.
     */
    private static ConfigurableApplicationContext startByHandWithInitializer(Class<?> applicationClass) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = false
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery(context.environment))
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(applicationClass)
        context.refresh()
        context
    }

    /**
     * A Spring Boot application whose source is a configuration class of its own, not the Grails application class,
     * given the plugin discovery through its bootstrap registry.
     */
    private static ConfigurableApplicationContext startSpringApplication(Class<?> source) {
        SpringApplication application = new SpringApplication(source)
        application.webApplicationType = WebApplicationType.NONE
        DefaultPluginDiscovery discovery = discovery(null)
        application.addBootstrapRegistryInitializer({ BootstrapRegistry registry ->
            registry.register(PluginDiscovery, BootstrapRegistry.InstanceSupplier.of(discovery))
        } as BootstrapRegistryInitializer)
        application.run()
    }

    /**
     * Started as {@code GrailsApp} starts an application: the application class stashed as {@code GrailsApp}
     * stashes it, and the plugin lifecycle initializer applied, which {@code SpringApplication} applies.
     */
    private static ConfigurableApplicationContext startAsGrailsAppDoes(Class<?> applicationClass) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = false
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery(context.environment))
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [applicationClass] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(applicationClass)
        context.refresh()
        context
    }
}

class HandBuiltGreeting {

    final String text

    HandBuiltGreeting(String text) {
        this.text = text
    }
}

class HandBuiltGate {
}

/** Registers a greeting from its {@code beanRegistrar()}, and counts how often the lifecycle applies it. */
class HandBuiltRegistrarGrailsPlugin extends Plugin {

    static final AtomicInteger REGISTRATIONS = new AtomicInteger()

    def version = '1.0'
    def loadAfter = ['core']

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            REGISTRATIONS.incrementAndGet()
            registry.registerBean('pluginGreeting', HandBuiltGreeting) { BeanRegistry.Spec<HandBuiltGreeting> spec ->
                spec.supplier { BeanRegistry.SupplierContext supplierContext -> new HandBuiltGreeting('from the plugin') }
            }
            registry.registerBean('handBuiltPluginConfiguration', HandBuiltPluginConfiguration)
        } as BeanRegistrar
    }
}

class HandBuiltPluginConfigured {
}

/** A configuration class a plugin registers as a bean. */
@Configuration(proxyBeanMethods = false)
class HandBuiltPluginConfiguration {

    @Bean
    HandBuiltPluginConfigured pluginConfigured() {
        new HandBuiltPluginConfigured()
    }
}

@AutoConfiguration
@ConditionalOnGrailsPlugin('handBuiltRegistrar')
class HandBuiltGatedAutoConfiguration {

    @Bean
    HandBuiltGate handBuiltGate() {
        new HandBuiltGate()
    }
}

@AutoConfiguration
class HandBuiltFallbackAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    HandBuiltGreeting fallbackGreeting() {
        new HandBuiltGreeting('from the auto-configuration')
    }
}

@ImportAutoConfiguration([CoreAutoConfiguration, HandBuiltGatedAutoConfiguration, HandBuiltFallbackAutoConfiguration])
class HandBuiltApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

/** A configuration class of the application that is read only while a plugin is loaded. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnGrailsPlugin('handBuiltRegistrar')
class HandBuiltGatedConfiguration {

    @Bean
    HandBuiltGate gatedConfigurationBean() {
        new HandBuiltGate()
    }
}

@Import(HandBuiltGatedConfiguration)
class HandBuiltApplicationImportingGatedConfiguration extends GrailsAutoConfiguration {

    @Bean
    @ConditionalOnGrailsPlugin('handBuiltRegistrar')
    HandBuiltGate gatedBeanMethod() {
        new HandBuiltGate()
    }

    @Override
    Collection<Class> classes() {
        []
    }
}

/** The configuration class of a Spring Boot application that brings in the Grails application by importing it. */
@Configuration(proxyBeanMethods = false)
@Import(HandBuiltApplication)
class SpringBootApplicationImportingGrails {
}
