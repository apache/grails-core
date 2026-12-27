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
package org.grails.plugins.web

import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.aot.generate.NameGenerator
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.PropertiesFactoryBean
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.context.support.GenericApplicationContext
import org.springframework.javapoet.ClassName

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.core.DefaultGrailsApplication
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.plugins.CoreGrailsPlugin
import spock.lang.Specification

/**
 * Covers when the manifest of pages compiled at build time is attached to the page locator.
 *
 * <p>Attached, the locator reads its pages from what was compiled. That is right for a deployed
 * application and for one whose code is being written out -- an image cannot compile a page at all
 * -- and wrong for a project on disk, where editing a page has to take effect without a restart.
 * A manifest left on the classpath by an earlier build, or shipped inside a plugin, must not turn
 * that off.</p>
 */
class GroovyPagesGrailsPluginPrecompiledSpec extends Specification {

    private static final String LOCATOR = 'groovyPageLocator'

    void 'AOT generation preserves a later registrar override of the groovyPages page locator'() {
        given:
        def context = new GenericApplicationContext()
        def override = new GroovyClassLoader(getClass().classLoader).parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(after = ['groovyPages'])
            class LocatorOverrideGrailsPlugin extends grails.plugins.Plugin {
                org.springframework.beans.factory.BeanRegistrar beanRegistrar() {
                    { registry, environment ->
                        registry.registerBean('groovyPageLocator', org.grails.web.gsp.io.CachingGrailsConventionGroovyPageLocator) {
                            it.primary()
                        }
                    } as org.springframework.beans.factory.BeanRegistrar
                }
            }
        ''')
        def discovery = new DefaultPluginDiscovery([override, GroovyPagesGrailsPlugin, CoreGrailsPlugin] as Class[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [LocatorApplication] as Class[])
        new GrailsPluginLifecycleInitializer().initialize(context)

        when:
        def generation = new DefaultGenerationContext(
                new NameGenerator(ClassName.get('example', 'LocatorApplication')), new InMemoryGeneratedFiles())
        new ApplicationContextAotGenerator().processAheadOfTime(context, generation)
        generation.writeGeneratedContent()

        then:
        context.containsBeanDefinition('groovyPagesTemplateEngine')
        context.getBeanDefinition(LOCATOR).primary

        cleanup:
        context.close()
        Holders.clear()
        Environment.setInitializing(false)
    }

    static class LocatorApplication extends GrailsAutoConfiguration {
    }

    private AbstractBeanDefinition locatorFrom(boolean developmentMode) {
        def application = new DefaultGrailsApplication()
        application.initialise()
        def plugin = new Plugin(developmentMode: developmentMode, grailsApplication: application)
        def context = new GenericApplicationContext()
        def registrar = plugin.beanRegistrar()
        new BeanRegistryAdapter(context, context.beanFactory, context.environment, registrar.getClass()).register(registrar)
        // what Spring does with the post-processor the registrar registered, before it reads the configuration classes
        context.beanFactory.getBean('groovyPagesBeanDefinitionsPostProcessor', BeanDefinitionRegistryPostProcessor)
                .postProcessBeanDefinitionRegistry(context)
        (AbstractBeanDefinition) context.getBeanDefinition(LOCATOR)
    }

    private static boolean readsPrecompiledPages(AbstractBeanDefinition locator) {
        locator.propertyValues.contains('precompiledGspMap')
    }

    void 'a deployed application reads the pages compiled at build time'() {
        when:
            AbstractBeanDefinition locator = locatorFrom(false)

        then:
            readsPrecompiledPages(locator)

        and: 'from the manifests a build writes, wherever they are, and without failing when there is none'
            BeanDefinition manifest = (BeanDefinition) locator.propertyValues.get('precompiledGspMap')
            manifest.beanClassName == PropertiesFactoryBean.name
            manifest.propertyValues.get('ignoreResourceNotFound') == true
            manifest.propertyValues.get('locations') == ['gsp/views.properties', 'classpath:gsp/views.properties']
    }

    void 'a project on disk does not, whatever manifest is on its classpath'() {
        expect: 'a manifest left by an earlier build, or shipped inside a plugin, would otherwise ' +
                'stop a page being reloaded as it is edited'
            !readsPrecompiledPages(locatorFrom(true))
    }

    /** A plugin told what its surroundings are, which only a run can otherwise answer. */
    static class Plugin extends GroovyPagesGrailsPlugin {

        boolean developmentMode

        @Override
        protected boolean isDevelopmentMode() {
            developmentMode
        }
    }
}
