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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.convert.ConversionFailedException
import org.springframework.core.env.Environment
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
        registry.registerAlias('scaffoldingResolverTemplate', 'scaffoldingResolverAlias')
        registry.registerAlias('scaffoldingResolverAlias', 'scaffoldingResolverChainedAlias')
        registry.registerBeanDefinition('jspViewResolver', definition)
        postProcessor.environment = environmentWith('false')

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)

        then:
        !registry.getBean('jspViewResolver', ScaffoldingViewResolver).enableNamespaceViewDefaults
        warnings.size() == 1

        where:
        description                       | definition
        'the name of a subclass'          | new GenericBeanDefinition(beanClassName: TemplateOverrideResolver.name)
        'a parent definition'             | new GenericBeanDefinition(parentName: 'scaffoldingResolverTemplate')
        'an aliased parent definition'    | new GenericBeanDefinition(parentName: 'scaffoldingResolverAlias')
        'a chained alias to its parent'   | new GenericBeanDefinition(parentName: 'scaffoldingResolverChainedAlias')
    }

    void "an existing resolver registered in a GenericApplicationContext follows the setting through an aliased parent"() {
        given:
        GenericApplicationContext context = new GenericApplicationContext()
        context.registerBeanDefinition('abstractViewResolver', new GenericBeanDefinition(abstract: true))
        context.registerBeanDefinition('scaffoldingResolverTemplate',
                new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true, parentName: 'abstractViewResolver'))
        context.registerAlias('scaffoldingResolverTemplate', 'scaffoldingResolverAlias')
        context.registerBeanDefinition('jspViewResolver', new GenericBeanDefinition(parentName: 'scaffoldingResolverAlias'))
        postProcessor.environment = environmentWith('false')

        when:
        List<ILoggingEvent> warnings = new LogCapture(ScaffoldingViewResolverDefinitionPostProcessor, Level.WARN)
                .withCloseable { LogCapture log ->
                    postProcessor.postProcessBeanDefinitionRegistry(context)
                    new ArrayList<ILoggingEvent>(log.events)
                }
        context.refresh()

        then:
        !context.getBean('jspViewResolver', ScaffoldingViewResolver).enableNamespaceViewDefaults
        warnings.size() == 1

        cleanup:
        context.close()
    }

    void "an existing resolver that sets enableNamespaceViewDefaults #place keeps it"() {
        given:
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        if (parent != null) {
            registry.registerBeanDefinition('settingParent', parent)
            registry.registerAlias('settingParent', 'settingParentAlias')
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
        place                      | parent                                                                                                      | definition
        'itself'                   | null                                                                                                        | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver))
        'on its parent'            | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true)) | new GenericBeanDefinition(parentName: 'settingParent')
        'on an aliased parent'     | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true)) | new GenericBeanDefinition(parentName: 'settingParentAlias')
    }

    void "a resolver whose class turns namespace view defaults off keeps that #description"() {
        given:
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        registry.registerBeanDefinition('jspViewResolver', new GenericBeanDefinition(beanClass: OffByDefaultResolver))
        postProcessor.environment = environmentWith(setting)

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)

        then:
        registry.getBean('jspViewResolver', ScaffoldingViewResolver).enableNamespaceViewDefaults == enabled
        warnings.size() == (setting == 'false' ? 1 : 0)

        where:
        setting | enabled
        null    | false
        'true'  | true
        'false' | false

        description = setting == null ? 'when the application does not set it' : "unless the application sets it to ${setting}"
    }

    void "a BeanRegistrar's resolver #description"() {
        given: 'a plugin registers its resolver through beanRegistrar(), as Grails applies it'
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        BeanRegistrar registrar = new TemplateOverrideRegistrar(supplied)
        new BeanRegistryAdapter(registry, registry, new StandardEnvironment(), registrar.getClass()).register(registrar)
        postProcessor.environment = environmentWith(setting)

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)

        then:
        registry.getBean('jspViewResolver', ScaffoldingViewResolver).enableNamespaceViewDefaults == enabled
        warnings.size() == warned

        where:
        description                                                        | supplied  | setting | enabled | warned
        'built by its supplier keeps what the supplier sets to false'      | false     | null    | false   | 0
        'built by its supplier keeps what the supplier sets to true'       | true      | 'false' | true    | 0
        'built by its supplier that sets nothing keeps the field default'  | 'nothing' | 'false' | true    | 0
        'registered by class follows the setting'                          | null      | 'false' | false   | 1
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

    void "an unparseable namespace view defaults property does not fail startup when jspViewResolver is #description"() {
        given:
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        registry.registerBeanDefinition('jspViewResolver', definition)
        postProcessor.environment = environmentWith('not-a-boolean')

        when:
        List<ILoggingEvent> warnings = postProcessWithWarnings(registry)

        then:
        noExceptionThrown()
        warnings.empty

        where:
        description                        | definition
        'an unrelated view resolver'       | new GenericBeanDefinition(beanClass: InternalResourceViewResolver)
        'built by a factory method'        | new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, factoryMethodName: 'create')
        'built by a factory bean'          | new GenericBeanDefinition(factoryBeanName: 'resolverFactory', factoryMethodName: 'create')
        'setting the property itself'      | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver))
        'of a class not on the classpath'  | new GenericBeanDefinition(beanClassName: 'com.example.MissingViewResolver')
    }

    void "an unparseable namespace view defaults property still fails for an eligible ScaffoldingViewResolver"() {
        given:
        DefaultListableBeanFactory registry = registryWithViewResolverParent()
        registry.registerBeanDefinition('jspViewResolver', new GenericBeanDefinition(beanClass: ScaffoldingViewResolver))
        postProcessor.environment = environmentWith('not-a-boolean')

        when:
        postProcessor.postProcessBeanDefinitionRegistry(registry)

        then:
        thrown(ConversionFailedException)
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

    /** A scaffolding resolver whose class turns namespace view defaults off. */
    static class OffByDefaultResolver extends ScaffoldingViewResolver {
        OffByDefaultResolver() {
            enableNamespaceViewDefaults = false
        }
    }

    /**
     * A template override plugin's beanRegistrar(): with a supplier that sets
     * enableNamespaceViewDefaults to {@code supplied}, or to nothing for 'nothing', or registered by
     * class only for {@code null}.
     */
    static class TemplateOverrideRegistrar implements BeanRegistrar {

        final Object supplied

        TemplateOverrideRegistrar(Object supplied) {
            this.supplied = supplied
        }

        @Override
        void register(BeanRegistry beans, Environment env) {
            if (supplied == null) {
                beans.registerBean('jspViewResolver', ScaffoldingViewResolver)
                return
            }
            beans.registerBean('jspViewResolver', ScaffoldingViewResolver) { BeanRegistry.Spec<ScaffoldingViewResolver> spec ->
                spec.supplier { BeanRegistry.SupplierContext context ->
                    ScaffoldingViewResolver resolver = new ScaffoldingViewResolver(TemplateOverridePlugin)
                    if (supplied != 'nothing') {
                        resolver.enableNamespaceViewDefaults = supplied as boolean
                    }
                    resolver
                }
            }
        }
    }

    /** A plugin's own scaffolding resolver. */
    static class TemplateOverrideResolver extends ScaffoldingViewResolver {
    }
}
