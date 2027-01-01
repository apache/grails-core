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
package grails.boot

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.web.context.support.StandardServletEnvironment

import grails.artefact.Artefact
import grails.boot.config.GrailsAutoConfiguration
import grails.config.ConfigProperties
import grails.core.support.proxy.ProxyHandler
import grails.plugins.ConditionalOnGrailsPlugin
import grails.web.Controller
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext
import org.springframework.context.annotation.Bean
import spock.lang.Specification

import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.core.io.DefaultResourceLocator
import org.grails.spring.context.support.GrailsPlaceholderConfigurer

/**
 * Created by graemerocher on 28/05/14.
 */
class EmbeddedContainerWithGrailsSpec extends Specification {

    AnnotationConfigServletWebServerApplicationContext context

    void cleanup() {
        context.close()
    }

    void "Test that you can load Grails in an embedded server config"() {
        when: "An embedded server config is created"
        startEmbedded()

        then: "The context is valid"
        context != null
        new URL("http://localhost:${context.webServer.port}/foo/bar").text == 'hello world'
        new URL("http://localhost:${context.webServer.port}/foos").text == 'all foos'
    }

    void "The plugin lifecycle runs before the auto-configurations are read in an embedded server config"() {
        when:
        startEmbedded()

        then: 'an auto-configuration conditional on a loaded plugin is read'
        context.containsBean('controllersPluginGate')
        ConditionEvaluationReport.get(context.beanFactory)
                .conditionAndOutcomesBySource[ControllersPluginGateAutoConfiguration.name]*.outcome*.match == [true]

        and: 'the core plugin registered its beans, the Grails application existing when its auto-configuration was read'
        context.getBean('classLoader') instanceof ClassLoader
        context.getBean('grailsConfigProperties') instanceof ConfigProperties
        context.getBean('grailsResourceLocator') instanceof DefaultResourceLocator
        context.getBean(PropertySourcesPlaceholderConfigurer) instanceof GrailsPlaceholderConfigurer
        context.getBean('proxyHandler') instanceof ProxyHandler
    }

    private void startEmbedded() {
        ConfigurableEnvironment env = new StandardServletEnvironment()
        PluginDiscovery pluginDiscovery = new DefaultPluginDiscovery()
        pluginDiscovery.init(env)

        this.context = new AnnotationConfigServletWebServerApplicationContext()
        // simulate spring's environment setup
        this.context.setEnvironment(env)
        // simulate what the bootstrap registry would do
        this.context.registerBean(PluginDiscovery.BEAN_NAME, PluginDiscovery, () -> pluginDiscovery)
        // mark the application for actual load
        this.context.register(Application)
        // load it
        this.context.refresh()
    }

    @EnableAutoConfiguration
    @ImportAutoConfiguration(ControllersPluginGateAutoConfiguration)
    static class Application extends GrailsAutoConfiguration {

        @Bean
        ConfigurableServletWebServerFactory webServerFactory() {
            new TomcatServletWebServerFactory(0)
        }
    }

    @AutoConfiguration
    @ConditionalOnGrailsPlugin('controllers')
    static class ControllersPluginGateAutoConfiguration {

        @Bean
        String controllersPluginGate() {
            'read while the controllers plugin is loaded'
        }
    }

}

@Controller
class FooController {

    def bar() {
        render "hello world"
    }

    def list() {
        render "all foos"
    }

    def closure = {}
}

@Artefact('UrlMappings')
class UrlMappings {

    static mappings = {
        "/$controller/$action?/$id?(.$format)?"()
        "/foos"(controller: 'foo', action: "list")
    }
}
