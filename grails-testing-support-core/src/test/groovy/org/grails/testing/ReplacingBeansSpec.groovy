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
import org.springframework.context.MessageSource
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.support.StaticMessageSource
import org.springframework.stereotype.Component
import org.springframework.core.env.Environment

import grails.core.support.proxy.DefaultProxyHandler
import spock.lang.Specification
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

    void 'a component class nested in the test\'s configuration class is kept, and the harness registers no bean of its own under its name'() {
        expect:
        applicationContext.getBean('messageSource').getClass() == ComponentsConfiguration.NestedMessageSource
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
