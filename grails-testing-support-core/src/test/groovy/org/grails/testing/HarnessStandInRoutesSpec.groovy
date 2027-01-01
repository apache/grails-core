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
package org.grails.testing

import org.springframework.aop.support.AopUtils
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.annotation.Scope
import org.springframework.context.annotation.ScopedProxyMode
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.env.Environment
import org.springframework.core.type.AnnotationMetadata
import org.springframework.stereotype.Component

import grails.config.Settings
import grails.util.Holders
import org.grails.testing.standin.scanned.ScannedMessageSource
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

/**
 * A bean the test's configuration registers under the name of a bean {@link GrailsApplicationBuilder} stands in
 * for is the bean the context has, however the configuration declared it, and the context starts whether or not
 * it allows a bean definition to be overridden, as long as the test defines no name twice.
 */
@RestoreSystemProperties
class HarnessStandInRoutesSpec extends Specification implements GrailsUnitTest {

    Class<?> configuration

    @Override
    Set<Class<?>> getConfigurationClasses() {
        configuration ? [configuration] as Set<Class<?>> : [] as Set<Class<?>>
    }

    void cleanup() {
        // the harness keeps one context per test class, and each feature here needs its own
        cleanupGrailsApplication()
        Holders.clear()
    }

    void "the messageSource that the test's #route is the one the context has, with bean definition overriding #mode"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, overriding as String)
        configuration = configurationClass

        when:
        def bean = applicationContext.getBean('messageSource')

        then: 'the context started with the setting asked for'
        applicationContext.active
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding == overriding

        and: 'the bean is the test\'s, not the stand in'
        if (proxied) {
            assert AopUtils.isAopProxy(bean)
            assert applicationContext.getBean('scopedTarget.messageSource').getClass() == expected
        } else {
            assert bean.getClass() == expected
        }

        where:
        [route, configurationClass, expected, proxied, overriding] << routes().collectMany { List row ->
            [true, false].collect { Boolean allowed -> row + [allowed] }
        }
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a bean factory post processor of the test that registers messageSource replaces the stand in where overriding is allowed"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true')
        configuration = PostProcessorConfiguration

        expect: 'it runs after the stand ins are registered, so it replaces the stand in'
        applicationContext.getBean('messageSource').getClass() == RouteMessageSource
    }

    void "a bean factory post processor of the test that registers messageSource fails the start where overriding is disabled"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'false')
        configuration = PostProcessorConfiguration

        when:
        applicationContext

        then: 'it runs after the stand ins are registered, so it defines the name twice'
        Throwable failure = thrown()
        causes(failure).any { it.getClass().simpleName == 'BeanDefinitionOverrideException' }
    }

    private static List<List<Object>> routes() {
        [
                ['@ComponentScan', ComponentScanConfiguration, ScannedMessageSource, false],
                ['@Import of a configuration class with a @Bean method', ImportConfigurationConfiguration, RouteMessageSource, false],
                ['@Import of an ImportBeanDefinitionRegistrar', ImportRegistrarConfiguration, RouteMessageSource, false],
                ['@Import of a BeanRegistrar', ImportBeanRegistrarConfiguration, RouteMessageSource, false],
                ['scoped proxy @Bean method', ScopedProxyConfiguration, RouteMessageSource, true],
                ['nested component class', NestedComponentConfiguration, NestedComponentConfiguration.NestedMessageSource, false]
        ]
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> found = []
        for (Throwable cause = failure; cause != null && !found.contains(cause); cause = cause.cause) {
            found << cause
        }
        found
    }

    @Configuration
    @ComponentScan(basePackageClasses = ScannedMessageSource)
    static class ComponentScanConfiguration {
    }

    @Configuration
    static class MessageSourceConfiguration {

        @Bean
        RouteMessageSource messageSource() {
            new RouteMessageSource()
        }
    }

    @Configuration
    @Import(MessageSourceConfiguration)
    static class ImportConfigurationConfiguration {
    }

    static class MessageSourceRegistrar implements ImportBeanDefinitionRegistrar {

        @Override
        void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
            registry.registerBeanDefinition('messageSource', new RootBeanDefinition(RouteMessageSource))
        }
    }

    @Configuration
    @Import(MessageSourceRegistrar)
    static class ImportRegistrarConfiguration {
    }

    static class MessageSourceBeanRegistrar implements BeanRegistrar {

        @Override
        void register(BeanRegistry registry, Environment env) {
            registry.registerBean('messageSource', RouteMessageSource)
        }
    }

    @Configuration
    @Import(MessageSourceBeanRegistrar)
    static class ImportBeanRegistrarConfiguration {
    }

    @Configuration
    static class ScopedProxyConfiguration {

        @Bean
        @Scope(proxyMode = ScopedProxyMode.TARGET_CLASS)
        RouteMessageSource messageSource() {
            new RouteMessageSource()
        }
    }

    @Configuration
    static class NestedComponentConfiguration {

        @Component('messageSource')
        static class NestedMessageSource extends StaticMessageSource {
        }
    }

    @Configuration
    static class PostProcessorConfiguration {

        @Bean
        static BeanDefinitionRegistryPostProcessor messageSourceRegistrar() {
            new MessageSourcePostProcessor()
        }
    }

    static class MessageSourcePostProcessor implements BeanDefinitionRegistryPostProcessor {

        @Override
        void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
            registry.registerBeanDefinition('messageSource', new RootBeanDefinition(RouteMessageSource))
        }

        @Override
        void postProcessBeanFactory(org.springframework.beans.factory.config.ConfigurableListableBeanFactory beanFactory) {
        }
    }
}

class RouteMessageSource extends StaticMessageSource {
}
