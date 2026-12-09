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
package grails.plugin.scaffolding

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent

import org.apache.grails.core.testing.support.LogCapture
import org.apache.grails.web.layout.GrailsLayoutViewResolverPostProcessor

import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.web.servlet.view.InternalResourceViewResolver

import org.grails.plugins.web.GroovyPagesPostProcessor

import spock.lang.Specification

class ScaffoldingViewResolverDefinitionPostProcessorSpec extends Specification {

    ScaffoldingViewResolverDefinitionPostProcessor postProcessor = new ScaffoldingViewResolverDefinitionPostProcessor()

    void "registers the scaffolding view resolver definition with the GSP parent template"() {
        given:
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory()
        postProcessor.environment = new StandardEnvironment()

        when:
        postProcessor.postProcessBeanDefinitionRegistry(registry)
        BeanDefinition definition = registry.getBeanDefinition('jspViewResolver')

        then:
        definition.beanClassName == ScaffoldingViewResolver.name
        definition.parentName == 'abstractViewResolver'
        definition.lazyInit
        definition.propertyValues.contains('enableReload')
        definition.propertyValues.getPropertyValue('enableNamespaceViewDefaults').value == true
    }

    void "namespace view defaults are #description, and explicit false is warned about"() {
        given:
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory()
        StandardEnvironment environment = new StandardEnvironment()
        if (setting != null) {
            environment.propertySources.addFirst(
                    new MapPropertySource('test', ['grails.scaffolding.enableNamespaceViewDefaults': setting]))
        }
        postProcessor.environment = environment

        when:
        List<ILoggingEvent> warnings = new LogCapture(ScaffoldingViewResolverDefinitionPostProcessor, Level.WARN)
                .withCloseable { LogCapture log ->
                    postProcessor.postProcessBeanDefinitionRegistry(registry)
                    new ArrayList<ILoggingEvent>(log.events)
                }

        then:
        registry.getBeanDefinition('jspViewResolver')
                .propertyValues.getPropertyValue('enableNamespaceViewDefaults').value == enabled
        warnings.size() == (enabled ? 0 : 1)
        enabled || warnings[0].formattedMessage.contains(
                'grails.scaffolding.enableNamespaceViewDefaults is explicitly false. Grails 10 removes this compatibility setting')

        where:
        setting | enabled
        null    | true
        'true'  | true
        'false' | false

        description = setting == null ? 'on by default' : "${enabled ? 'on' : 'off'} when set to ${setting}"
    }

    void "an existing jspViewResolver definition wins"() {
        given:
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory()
        registry.registerBeanDefinition('jspViewResolver',
                new GenericBeanDefinition(beanClass: InternalResourceViewResolver))
        postProcessor.environment = new StandardEnvironment()

        when:
        postProcessor.postProcessBeanDefinitionRegistry(registry)

        then:
        registry.getBeanDefinition('jspViewResolver').beanClassName == InternalResourceViewResolver.name
    }

    void "runs before the SiteMesh 2 layout post-processor and the GSP default post-processor"() {
        expect: "grails-layout embeds this definition as its inner resolver, and the GSP default only registers when no definition exists"
        postProcessor.order < new GrailsLayoutViewResolverPostProcessor().order
        postProcessor.order < GroovyPagesPostProcessor.ORDER
    }
}
