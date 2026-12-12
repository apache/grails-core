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
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.web.servlet.view.InternalResourceViewResolver

import grails.spring.BeanBuilder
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
        !registry.getBeanDefinition('jspViewResolver').propertyValues.contains('enableNamespaceViewDefaults')
    }

    void "a template override plugin's resolver is #description, and explicit false is warned about"() {
        given: 'a plugin registers its resolver as the constructor documentation shows'
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        new BeanBuilder().beans {
            jspViewResolver(ScaffoldingViewResolver, TemplateOverridePlugin) { bean ->
                bean.lazyInit = true
                bean.parent = 'abstractViewResolver'
            }
        }.registerBeans(registry)
        postProcessor.environment = environmentWith(setting)

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)
        ScaffoldingViewResolver resolver = registry.getBean('jspViewResolver', ScaffoldingViewResolver)

        then: 'the plugin keeps its resolver, which follows the setting'
        registry.getBeanDefinition('jspViewResolver').beanClassName == ScaffoldingViewResolver.name
        resolver.templateOverridePluginDescriptor == TemplateOverridePlugin
        resolver.enableNamespaceViewDefaults == enabled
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

    void "an existing resolver given by #description follows the setting"() {
        given:
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        registry.registerBeanDefinition('scaffoldingResolverTemplate',
                new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true, parentName: 'abstractViewResolver'))
        registry.registerBeanDefinition('jspViewResolver', definition)
        postProcessor.environment = environmentWith('false')

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)

        then:
        !registry.getBean('jspViewResolver', ScaffoldingViewResolver).enableNamespaceViewDefaults
        warnings.size() == 1

        where:
        description              | definition
        'the name of a subclass' | new GenericBeanDefinition(beanClassName: TemplateOverrideResolver.name)
        'a parent definition'    | new GenericBeanDefinition(parentName: 'scaffoldingResolverTemplate')
    }

    void "an existing resolver that sets enableNamespaceViewDefaults #place keeps it"() {
        given:
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        if (parent != null) {
            registry.registerBeanDefinition('settingParent', parent)
        }
        registry.registerBeanDefinition('jspViewResolver', definition)
        postProcessor.environment = environmentWith('false')

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)

        then: 'the application setting does not apply to it, so it is not warned about'
        registry.getBean('jspViewResolver', ScaffoldingViewResolver).enableNamespaceViewDefaults
        !(parent != null && registry.getBeanDefinition('jspViewResolver').propertyValues.contains('enableNamespaceViewDefaults'))
        warnings.empty

        where:
        place           | parent                                       | definition
        'itself'        | null                                         | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver))
        'on its parent' | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true)) | new GenericBeanDefinition(parentName: 'settingParent')
    }

    void "an existing definition #description is left as it is"() {
        given:
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        registry.registerBeanDefinition('jspViewResolver', definition)
        postProcessor.environment = environmentWith('false')

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)

        then:
        !registry.getBeanDefinition('jspViewResolver').propertyValues.contains('enableNamespaceViewDefaults')
        warnings.empty

        where:
        description                               | definition
        'of a class that is not on the classpath' | new GenericBeanDefinition(beanClassName: 'com.example.MissingViewResolver')
        'built by a factory method'               | new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, factoryMethodName: 'create')
        'built by a factory bean'                 | new GenericBeanDefinition(factoryBeanName: 'resolverFactory', factoryMethodName: 'create')
        'without a class'                         | new GenericBeanDefinition(parentName: 'missingParent')
    }

    void "runs before the SiteMesh 2 layout post-processor and the GSP default post-processor"() {
        expect: "grails-layout embeds this definition as its inner resolver, and the GSP default only registers when no definition exists"
        postProcessor.order < new GrailsLayoutViewResolverPostProcessor().order
        postProcessor.order < GroovyPagesPostProcessor.ORDER
    }

    private DefaultListableBeanFactory registryWithViewResolverParent() {
        DefaultListableBeanFactory registry = new DefaultListableBeanFactory()
        // the GSP plugin's abstract parent of the view resolvers, which sets nothing that matters here
        registry.registerBeanDefinition('abstractViewResolver', new GenericBeanDefinition(abstract: true))
        registry
    }

    private static StandardEnvironment environmentWith(String setting) {
        StandardEnvironment environment = new StandardEnvironment()
        if (setting != null) {
            environment.propertySources.addFirst(
                    new MapPropertySource('test', ['grails.scaffolding.enableNamespaceViewDefaults': setting]))
        }
        environment
    }

    private List<ILoggingEvent> postProcessWithWarnings(DefaultListableBeanFactory registry) {
        new LogCapture(ScaffoldingViewResolverDefinitionPostProcessor, Level.WARN).withCloseable { LogCapture log ->
            postProcessor.postProcessBeanDefinitionRegistry(registry)
            new ArrayList<ILoggingEvent>(log.events)
        }
    }

    private static AbstractBeanDefinition settingNamespaceViewDefaults(AbstractBeanDefinition definition) {
        definition.propertyValues.add('enableNamespaceViewDefaults', true)
        definition
    }

    /** Stands in for the plugin descriptor of a template override plugin. */
    static class TemplateOverridePlugin {
    }

    /** A plugin's own scaffolding resolver. */
    static class TemplateOverrideResolver extends ScaffoldingViewResolver {
    }
}
