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

import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.support.ConversionServiceFactoryBean
import org.springframework.context.support.StaticMessageSource

import grails.config.Settings
import grails.core.support.proxy.DefaultProxyHandler
import grails.core.support.proxy.ProxyHandler
import grails.util.Holders
import org.grails.spring.context.support.GrailsPlaceholderConfigurer
import org.grails.spring.context.support.MapBasedSmartPropertyOverrideConfigurer
import org.grails.transaction.TransactionManagerPostProcessor
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties
import testing.included.IncludedMessageSource

/**
 * The beans {@link GrailsApplicationBuilder} registers stand in for framework beans an application has. Each is
 * registered only under a name nothing has registered yet, as an auto-configuration's
 * {@code @ConditionalOnMissingBean} backs off from an application's own bean, so no bean of a unit test's context is
 * defined twice.
 */
@RestoreSystemProperties
class HarnessStandInsSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
    }

    void "a unit test's context starts where a bean may not be defined twice"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'false')

        when:
        context = build(new GrailsApplicationBuilder())

        then:
        context.active
        !((DefaultListableBeanFactory) context.beanFactory).allowBeanDefinitionOverriding
    }

    void "where a bean may not be defined twice, the #beanName that #provider registered keeps its name"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'false')

        when:
        context = build(builder)

        then: 'the context starts, and the harness registered no bean of its own under the name'
        context.getBean(beanName).getClass() == beanClass

        where:
        provider                   | beanName        | beanClass             | builder
        'an included plugin'       | 'messageSource' | IncludedMessageSource | new GrailsApplicationBuilder(
                includePlugins: GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>)
        "the test's configuration" | 'proxyHandler'  | TestProxyHandler      | new GrailsApplicationBuilder(
                configurationClasses: [ProxyHandlerConfiguration] as Set<Class<?>>)
    }

    void "the harness registers #beanName, which nothing else registers"() {
        when:
        context = build(new GrailsApplicationBuilder())

        then:
        context.beanFactory.getBeanDefinition(beanName).beanClassName == beanClass.name

        where:
        beanName                                  | beanClass
        'proxyHandler'                            | DefaultProxyHandler
        'messageSource'                           | StaticMessageSource
        'conversionService'                       | ConversionServiceFactoryBean
        'transactionManagerAwarePostProcessor'    | TransactionManagerPostProcessor
        'grailsPlaceholderConfigurer'             | GrailsPlaceholderConfigurer
        'mapBasedSmartPropertyOverrideConfigurer' | MapBasedSmartPropertyOverrideConfigurer
    }

    @Configuration
    static class ProxyHandlerConfiguration {

        @Bean
        ProxyHandler proxyHandler() {
            new TestProxyHandler()
        }
    }

    private static ConfigurableApplicationContext build(GrailsApplicationBuilder builder) {
        (ConfigurableApplicationContext) builder.build().grailsApplication.mainContext
    }
}
