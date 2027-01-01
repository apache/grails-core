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

import grails.config.Settings
import grails.core.support.proxy.ProxyHandler
import grails.util.Holders
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

/**
 * The {@code core} plugin registers its default {@code proxyHandler} only where no bean of that name is registered, so
 * the one a unit test's configuration declares is the bean the test gets, and the context starts where a bean may not
 * be defined twice.
 */
@RestoreSystemProperties
class ProxyHandlerStandInSpec extends Specification {

    ConfigurableApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
    }

    void "the proxyHandler the test's configuration declares is the one the context has, with bean definition overriding #mode"() {
        given:
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, overriding as String)

        when:
        context = (ConfigurableApplicationContext) new GrailsApplicationBuilder(
                configurationClasses: [ProxyHandlerConfiguration] as Set<Class<?>>).build().grailsApplication.mainContext

        then:
        ((DefaultListableBeanFactory) context.beanFactory).allowBeanDefinitionOverriding == overriding
        context.getBean('proxyHandler').getClass() == TestProxyHandler

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    @Configuration
    static class ProxyHandlerConfiguration {

        @Bean
        ProxyHandler proxyHandler() {
            new TestProxyHandler()
        }
    }
}
