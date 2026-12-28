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
import org.apache.grails.web.layout.GrailsLayoutViewResolver
import org.apache.grails.web.layout.GrailsLayoutViewResolverPostProcessor
import org.apache.grails.web.layout.GroovyPageLayoutFinder

import org.springframework.beans.factory.BeanCreationException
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
        !definition.propertyValues.contains('enableNamespaceViewDefaults')
    }

    void "the registered resolver has namespace view defaults #description, and explicit false is warned about"() {
        given:
        GenericApplicationContext context = contextWithViewResolverParent(setting)
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        ScaffoldingViewResolver resolver = captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver', ScaffoldingViewResolver)
        }

        then:
        resolver.enableNamespaceViewDefaults == enabled
        warnings.size() == (enabled ? 0 : 1)
        enabled || warnings[0].formattedMessage.contains(
                'grails.scaffolding.enableNamespaceViewDefaults is explicitly false. Grails 10 removes this compatibility setting')

        cleanup:
        context.close()

        where:
        setting       | enabled
        null          | true
        'true'        | true
        Boolean.TRUE  | true
        ''            | true
        'false'       | false
        Boolean.FALSE | false

        description = setting == null ? 'on by default' : "${enabled ? 'on' : 'off'} when set to ${setting.inspect()}"
    }

    void "the inner resolver embedded by GrailsLayoutViewResolverPostProcessor follows the setting and warns on explicit false"() {
        given:
        GenericApplicationContext context = contextWithViewResolverParent('false')
        context.registerBeanDefinition('groovyPageLayoutFinder', new GenericBeanDefinition(beanClass: GroovyPageLayoutFinder))
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())
        context.addBeanFactoryPostProcessor(new GrailsLayoutViewResolverPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        GrailsLayoutViewResolver layoutResolver = captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver', GrailsLayoutViewResolver)
        }

        then:
        layoutResolver.innerViewResolver instanceof ScaffoldingViewResolver
        !(layoutResolver.innerViewResolver as ScaffoldingViewResolver).enableNamespaceViewDefaults
        warnings.size() == 1
        warnings[0].formattedMessage.contains(
                'grails.scaffolding.enableNamespaceViewDefaults is explicitly false. Grails 10 removes this compatibility setting')

        cleanup:
        context.close()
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
        GenericApplicationContext context = contextWithViewResolverParent(setting)
        new BeanBuilder().beans {
            jspViewResolver(ScaffoldingViewResolver, TemplateOverridePlugin) { bean ->
                bean.lazyInit = true
                bean.parent = 'abstractViewResolver'
            }
        }.registerBeans(context)
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        ScaffoldingViewResolver resolver = captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver', ScaffoldingViewResolver)
        }

        then: 'the plugin keeps its resolver, which follows the setting'
        context.getBeanDefinition('jspViewResolver').beanClassName == ScaffoldingViewResolver.name
        resolver.templateOverridePluginDescriptor == TemplateOverridePlugin
        resolver.enableNamespaceViewDefaults == enabled
        warnings.size() == (enabled ? 0 : 1)
        enabled || warnings[0].formattedMessage.contains(
                'grails.scaffolding.enableNamespaceViewDefaults is explicitly false. Grails 10 removes this compatibility setting')

        cleanup:
        context.close()

        where:
        setting | enabled
        null    | true
        'true'  | true
        'false' | false

        description = setting == null ? 'on by default' : "${enabled ? 'on' : 'off'} when set to ${setting}"
    }

    void "an existing resolver given by #description follows the setting"() {
        given:
        GenericApplicationContext context = contextWithViewResolverParent('false')
        context.registerBeanDefinition('scaffoldingResolverTemplate',
                new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true, parentName: 'abstractViewResolver'))
        context.registerAlias('scaffoldingResolverTemplate', 'scaffoldingResolverAlias')
        context.registerAlias('scaffoldingResolverAlias', 'scaffoldingResolverChainedAlias')
        context.registerBeanDefinition('resolverFactory', new GenericBeanDefinition(beanClass: ResolverFactory))
        context.registerBeanDefinition('jspViewResolver', definition)
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        ScaffoldingViewResolver resolver = captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver', ScaffoldingViewResolver)
        }

        then:
        !resolver.enableNamespaceViewDefaults
        warnings.size() == 1

        cleanup:
        context.close()

        where:
        description                     | definition
        'the name of a subclass'        | new GenericBeanDefinition(beanClassName: TemplateOverrideResolver.name)
        'a parent definition'           | new GenericBeanDefinition(parentName: 'scaffoldingResolverTemplate')
        'an aliased parent definition'  | new GenericBeanDefinition(parentName: 'scaffoldingResolverAlias')
        'a chained alias to its parent' | new GenericBeanDefinition(parentName: 'scaffoldingResolverChainedAlias')
        'a static factory method'       | new GenericBeanDefinition(beanClass: ResolverFactory, factoryMethodName: 'createDefault')
        'a factory bean method'         | new GenericBeanDefinition(factoryBeanName: 'resolverFactory', factoryMethodName: 'buildDefault')
    }

    void "an existing resolver that sets enableNamespaceViewDefaults #place keeps it"() {
        given:
        GenericApplicationContext context = contextWithViewResolverParent('false')
        if (parent != null) {
            context.registerBeanDefinition('settingParent', parent)
            context.registerAlias('settingParent', 'settingParentAlias')
        }
        context.registerBeanDefinition('resolverFactory', new GenericBeanDefinition(beanClass: ResolverFactory))
        context.registerBeanDefinition('jspViewResolver', definition)
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        ScaffoldingViewResolver resolver = captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver', ScaffoldingViewResolver)
        }

        then: 'the application setting does not apply to it, so it is not warned about'
        resolver.enableNamespaceViewDefaults == expected
        warnings.empty

        cleanup:
        context.close()

        where:
        place                   | parent                                                                                                      | definition                                                                                            | expected
        'itself'                | null                                                                                                        | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver))           | true
        'on its parent'         | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true)) | new GenericBeanDefinition(parentName: 'settingParent')                                                | true
        'on an aliased parent'  | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver, abstract: true)) | new GenericBeanDefinition(parentName: 'settingParentAlias')                                           | true
        'in a factory method'   | null                                                                                                        | new GenericBeanDefinition(beanClass: ResolverFactory, factoryMethodName: 'createWithTrue')            | true
        'in a factory bean'     | null                                                                                                        | new GenericBeanDefinition(factoryBeanName: 'resolverFactory', factoryMethodName: 'buildWithFalse')    | false
    }

    void "a resolver whose class turns namespace view defaults off keeps that #description"() {
        given:
        GenericApplicationContext context = contextWithViewResolverParent(setting)
        context.registerBeanDefinition('jspViewResolver', new GenericBeanDefinition(beanClass: OffByDefaultResolver))
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        ScaffoldingViewResolver resolver = captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver', ScaffoldingViewResolver)
        }

        then:
        !resolver.enableNamespaceViewDefaults
        warnings.empty

        cleanup:
        context.close()

        where:
        setting << [null, 'true', 'false']

        description = setting == null ? 'when the application does not set it' : "when the application sets it to ${setting}"
    }

    void "a BeanRegistrar's resolver #description"() {
        given: 'a plugin registers its resolver through beanRegistrar(), as Grails applies it'
        GenericApplicationContext context = contextWithViewResolverParent(setting)
        BeanRegistrar registrar = new TemplateOverrideRegistrar(supplied)
        new BeanRegistryAdapter(context.defaultListableBeanFactory, context.defaultListableBeanFactory,
                context.environment, registrar.getClass()).register(registrar)
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        ScaffoldingViewResolver resolver = captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver', ScaffoldingViewResolver)
        }

        then:
        resolver.enableNamespaceViewDefaults == enabled
        warnings.size() == warned

        cleanup:
        context.close()

        where:
        description                                                   | supplied  | setting | enabled | warned
        'built by its supplier keeps what the supplier sets to false' | false     | null    | false   | 0
        'built by its supplier keeps what the supplier sets to true'  | true      | 'false' | true    | 0
        'built by its supplier that sets nothing follows false'       | 'nothing' | 'false' | false   | 1
        'built by its supplier that sets nothing defaults to true'    | 'nothing' | null    | true    | 0
        'registered by class follows false'                           | null      | 'false' | false   | 1
    }

    void "an unparseable namespace view defaults property does not fail startup when jspViewResolver is #description"() {
        given:
        GenericApplicationContext context = contextWithViewResolverParent('not-a-boolean')
        context.registerBeanDefinition('jspViewResolver', definition)
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())

        when:
        List<ILoggingEvent> warnings = []
        captureResolverWarnings(warnings) {
            context.refresh()
            context.getBean('jspViewResolver')
        }

        then:
        noExceptionThrown()
        warnings.empty

        cleanup:
        context.close()

        where:
        description                   | definition
        'an unrelated view resolver'  | new GenericBeanDefinition(beanClass: InternalResourceViewResolver)
        'setting the property itself' | settingNamespaceViewDefaults(new GenericBeanDefinition(beanClass: ScaffoldingViewResolver))
        'setting it in constructor'   | new GenericBeanDefinition(beanClass: OffByDefaultResolver)
        'built with explicit value'   | new GenericBeanDefinition(beanClass: ResolverFactory, factoryMethodName: 'createWithTrue')
    }

    void "an unparseable namespace view defaults property fails when initializing an eligible ScaffoldingViewResolver"() {
        given:
        GenericApplicationContext context = contextWithViewResolverParent('not-a-boolean')
        context.addBeanFactoryPostProcessor(new ScaffoldingViewResolverDefinitionPostProcessor())
        context.refresh()

        when:
        context.getBean('jspViewResolver', ScaffoldingViewResolver)

        then:
        BeanCreationException e = thrown(BeanCreationException)
        e.cause instanceof ConversionFailedException

        cleanup:
        context.close()
    }

    void "runs before the SiteMesh 2 layout post-processor and the GSP default post-processor"() {
        expect: "grails-layout embeds this definition as its inner resolver, and the GSP default only registers when no definition exists"
        postProcessor.order < new GrailsLayoutViewResolverPostProcessor().order
        postProcessor.order < GroovyPagesPostProcessor.ORDER
    }

    private static GenericApplicationContext contextWithViewResolverParent(Object setting) {
        GenericApplicationContext context = new GenericApplicationContext()
        if (setting != null) {
            context.environment.propertySources.addFirst(
                    new MapPropertySource('test', ['grails.scaffolding.enableNamespaceViewDefaults': setting]))
        }
        context.registerBeanDefinition('abstractViewResolver', new GenericBeanDefinition(abstract: true))
        context
    }

    private static <T> T captureResolverWarnings(List<ILoggingEvent> target, Closure<T> action) {
        new LogCapture(ScaffoldingViewResolver, Level.WARN).withCloseable { LogCapture log ->
            T result = action.call()
            target.addAll(log.events)
            result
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

    /** Stands in for a @Bean method or factory bean creating a ScaffoldingViewResolver. */
    static class ResolverFactory {

        static ScaffoldingViewResolver createDefault() {
            new ScaffoldingViewResolver(TemplateOverridePlugin)
        }

        static ScaffoldingViewResolver createWithTrue() {
            ScaffoldingViewResolver resolver = new ScaffoldingViewResolver(TemplateOverridePlugin)
            resolver.enableNamespaceViewDefaults = true
            resolver
        }

        ScaffoldingViewResolver buildDefault() {
            new ScaffoldingViewResolver(TemplateOverridePlugin)
        }

        ScaffoldingViewResolver buildWithFalse() {
            ScaffoldingViewResolver resolver = new ScaffoldingViewResolver(TemplateOverridePlugin)
            resolver.enableNamespaceViewDefaults = false
            resolver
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
