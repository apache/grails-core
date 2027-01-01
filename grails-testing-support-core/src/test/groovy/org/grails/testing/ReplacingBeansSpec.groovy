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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.ConfigurableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.MessageSource
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DependsOn
import org.springframework.context.annotation.FilterType
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.context.support.StaticMessageSource
import org.springframework.core.env.Environment
import org.springframework.core.type.AnnotationMetadata
import org.springframework.stereotype.Component

import grails.config.Settings
import grails.core.support.proxy.DefaultProxyHandler
import grails.util.Holders
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties
import testing.included.IncludedMessageSource
import testing.included.RegisteredGreeting

class TestMessageSource extends StaticMessageSource {
}

class TestProxyHandler extends DefaultProxyHandler {
}

class ReplacingHarnessDefaultsSpec extends Specification implements GrailsUnitTest {

    def beans = {
        bean('messageSource', TestMessageSource)
        bean('proxyHandler', TestProxyHandler)
    }

    void "a beans block replaces a bean the harness provides, as an application's replaces a framework default"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
    }

    void "a beans block replaces the framework's default proxy handler, as an application's does"() {
        expect:
        applicationContext.getBean('proxyHandler') instanceof TestProxyHandler
    }
}

class IncludedPluginHarnessDefaultOverBeansBlockSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    def beans = {
        bean('messageSource', TestMessageSource)
    }

    void "a beans block does not replace a harness default an included plugin registers too"() {
        expect:
        applicationContext.getBean('messageSource') instanceof IncludedMessageSource
    }
}

class InheritedBeanOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class MessagesConfiguration extends InheritedHarnessDefaultBeans {
    }

    void "a bean of a method the test's configuration class inherits replaces a bean the harness provides, as one it declares"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
    }
}

class InheritedStaticBeanOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class MessagesConfiguration extends InheritedStaticHarnessDefaultBeans {
    }

    void "a bean of a static method the test's configuration class inherits replaces a bean the harness provides"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
    }
}

class NestedComponentOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class ComponentsConfiguration {

        @Component('messageSource')
        static class NestedMessageSource extends StaticMessageSource {
        }
    }

    void "a component class nested in the test's configuration class replaces a harness stand-in, matching Spring Boot"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ComponentsConfiguration.NestedMessageSource
    }
}

class NestedComponentScanOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @ComponentScan(
            basePackageClasses = ScannedMessageSource,
            useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ScannedMessageSource)
    )
    static class ScanningConfiguration {
    }

    void "a @ComponentScan on a nested configuration replaces a harness stand-in, matching Spring Boot"() {
        expect:
        applicationContext.getBean('messageSource') instanceof ScannedMessageSource
    }
}

@Configuration
class NestedImportedMessageSourceConfiguration {

    @Bean
    TestMessageSource messageSource() {
        new TestMessageSource()
    }
}

class NestedImportOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(NestedImportedMessageSourceConfiguration)
    static class ImportingConfiguration {
    }

    void "a configuration imported by a nested configuration replaces a harness stand-in, matching Spring Boot"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
    }
}

class NestedImportedMessageSourceRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('messageSource', new RootBeanDefinition(TestMessageSource))
    }
}

class NestedImportRegistrarOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(NestedImportedMessageSourceRegistrar)
    static class ImportingRegistrarConfiguration {
    }

    void "an ImportBeanDefinitionRegistrar imported by a nested configuration replaces a harness stand-in"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
    }
}

class NestedImportedMessageSourceBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment environment) {
        registry.registerBean('messageSource', TestMessageSource)
    }
}

class NestedImportBeanRegistrarOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    @Import(NestedImportedMessageSourceBeanRegistrar)
    static class ImportingBeanRegistrarConfiguration {
    }

    void "a BeanRegistrar imported by a nested configuration replaces a harness stand-in"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
    }
}

class AliasedMessageSourceOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class AliasedMessageSourceConfiguration {

        @Bean(['customMessages', 'messageSource'])
        MessageSource customMessages() {
            new TestMessageSource()
        }
    }

    void "a bean aliased to a harness stand-in name keeps the stand-in from overwriting it"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
        applicationContext.getBean('messageSource').is(applicationContext.getBean('customMessages'))
    }
}

class DependsOnMessageSourceSpec extends Specification implements GrailsUnitTest {

    @Configuration
    static class DependentConfiguration {

        @Bean
        @DependsOn('messageSource')
        String dependentBean(MessageSource messageSource) {
            messageSource.class.simpleName
        }
    }

    void "a @DependsOn('messageSource') declaration still receives the harness StaticMessageSource stand-in"() {
        expect:
        applicationContext.getBean('messageSource').getClass() == StaticMessageSource
        applicationContext.getBean('dependentBean') == 'StaticMessageSource'
    }
}

class EmptySpecForNoOverriding extends Specification implements GrailsUnitTest {
}

class NestedMessageSourceSpecForNoOverriding extends Specification implements GrailsUnitTest {

    @Configuration
    static class MessagesConfiguration {

        @Bean
        MessageSource messageSource() {
            new TestMessageSource()
        }
    }
}

@RestoreSystemProperties
class NoBeanDefinitionOverridingUnitTestSpec extends Specification {

    void "a unit test context starts with bean definition overriding disabled (#description)"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'false')
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder(
                testClass: specClass,
                configurationClasses: configClasses as Set<Class<?>>
        )

        when:
        builder.build()
        ConfigurableApplicationContext context = (ConfigurableApplicationContext) builder.grailsApplication.mainContext

        then:
        context.active
        !context.beanFactory.allowBeanDefinitionOverriding
        expectedMessageSourceClass.isInstance(context.getBean('messageSource'))

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()

        where:
        description                  | specClass                              | configClasses                                                  | expectedMessageSourceClass
        'empty spec'                 | EmptySpecForNoOverriding               | []                                                             | StaticMessageSource
        'nested @Bean messageSource' | NestedMessageSourceSpecForNoOverriding | [NestedMessageSourceSpecForNoOverriding.MessagesConfiguration] | TestMessageSource
    }

    void "a manually registered messageSource singleton survives harness registration with bean definition overriding disabled"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'false')
        TestMessageSource manualSingleton = new TestMessageSource()
        GrailsApplicationBuilder builder = new GrailsApplicationBuilder() {
            @Override
            protected void prepareContext(ConfigurableApplicationContext applicationContext,
                    ConfigurableBeanFactory beanFactory) {
                super.prepareContext(applicationContext, beanFactory)
                beanFactory.registerSingleton('messageSource', manualSingleton)
            }
        }
        builder.testClass = EmptySpecForNoOverriding
        builder.configurationClasses = [] as Set<Class<?>>

        when:
        builder.build()
        ConfigurableApplicationContext context = (ConfigurableApplicationContext) builder.grailsApplication.mainContext

        then:
        context.active
        !context.beanFactory.allowBeanDefinitionOverriding
        context.getBean('messageSource').is(manualSingleton)

        cleanup:
        if (builder.grailsApplication?.mainContext instanceof Closeable) {
            ((Closeable) builder.grailsApplication.mainContext).close()
        }
        Holders.clear()
    }
}

abstract class InheritedHarnessDefaultBeans {

    @Bean
    MessageSource messageSource() {
        new TestMessageSource()
    }
}

abstract class InheritedStaticHarnessDefaultBeans {

    @Bean
    static MessageSource messageSource() {
        new TestMessageSource()
    }
}

class BeanRegistrarOverPluginStandInSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            registry.registerBean('messageSource', TestMessageSource)
        } as BeanRegistrar
    }

    void "the test's beanRegistrar() replaces a harness default an included plugin registers too"() {
        expect:
        applicationContext.getBean('messageSource') instanceof TestMessageSource
    }
}

class IncludedPluginBeanOverHarnessDefaultSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    void "an included plugin's bean wins over the harness default of the same name, as over a framework default at boot"() {
        expect:
        applicationContext.getBean('messageSource') instanceof IncludedMessageSource
    }
}

class IncludedPluginBeanOverBeansBlockSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    def beans = {
        bean('registeredGreeting', RegisteredGreeting) {
            new RegisteredGreeting(text: 'from the test')
        }
    }

    void "an included plugin's bean wins over a beans block bean of the same name, as it does over an application's at boot"() {
        expect:
        applicationContext.getBean('registeredGreeting', RegisteredGreeting).text == 'from the plugin'
    }
}

class BeanRegistrarOverIncludedPluginBeanSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            registry.registerBean('registeredGreeting', RegisteredGreeting) { BeanRegistry.Spec<RegisteredGreeting> spec ->
                spec.supplier { new RegisteredGreeting(text: 'from the test') }
            }
        } as BeanRegistrar
    }

    void "the test's beanRegistrar() replaces an included plugin's bean"() {
        expect:
        applicationContext.getBean('registeredGreeting', RegisteredGreeting).text == 'from the test'
    }
}

class DoWithSpringOverIncludedPluginBeanSpec extends Specification implements GrailsUnitTest {

    Set<String> getIncludePlugins() {
        GrailsApplicationBuilder.DEFAULT_INCLUDED_PLUGINS + ['includedBeans'] as Set<String>
    }

    Closure doWithSpring() {
        { ->
            registeredGreeting(RegisteredGreeting) {
                text = 'from the test'
            }
        }
    }

    void "the test's doWithSpring() replaces an included plugin's bean, as an application's does"() {
        expect:
        applicationContext.getBean('registeredGreeting', RegisteredGreeting).text == 'from the test'
    }
}
