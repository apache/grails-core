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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.config.PropertiesFactoryBean
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.web.servlet.ServletRegistrationBean
import org.springframework.core.env.StandardEnvironment

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.gsp.PageRenderer
import grails.util.BuildSettings
import grails.util.Environment
import org.grails.config.PropertySourcesConfig
import org.grails.gsp.GroovyPageResourceLoader
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.gsp.io.CachingGroovyPageStaticResourceLocator
import org.grails.gsp.jsp.TagLibraryResolverImpl
import org.grails.taglib.TagLibraryLookup
import org.grails.web.errors.ErrorsViewStackTracePrinter
import org.grails.web.gsp.GroovyPagesTemplateRenderer
import org.grails.web.gsp.io.CachingGrailsConventionGroovyPageLocator
import org.grails.web.pages.DefaultGroovyPagesUriService
import org.grails.web.pages.FilteringCodecsByContentTypeSettings
import org.grails.web.pages.GroovyPagesServlet
import org.grails.web.servlet.view.GroovyPageViewResolver
import org.grails.web.util.GrailsApplicationAttributes
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

/**
 * Covers the bean definitions the GSP plugin contributes through {@code beanRegistrar()}: what each
 * one is, how the beans refer to one another, and how the configuration of the application shapes
 * them.
 *
 * <p>The application runs as a production one unless a feature says otherwise, so that whether
 * pages are reloaded is decided by the configuration each feature gives and not by the project the
 * specification happens to run in.</p>
 */
@RestoreSystemProperties
class GroovyPagesGrailsPluginBeansSpec extends Specification {

    private static final List<String> BEAN_NAMES = [
            'jspTagLibraryResolver', 'gspTagLibraryLookup', 'groovyPageLocator', 'grailsResourceLocator',
            'groovyPagesTemplateEngine', 'groovyPageRenderer', 'groovyPagesTemplateRenderer',
            'groovyPagesUriService', 'abstractViewResolver', 'groovyPagesPostProcessor',
            'errorsViewStackTracePrinter', 'filteringCodecsByContentTypeSettings', 'groovyPagesServlet',
            'grailsTagDateHelper']

    void setup() {
        System.setProperty(Environment.KEY, Environment.PRODUCTION.name)
    }

    void 'the #beanName bean is a #beanClass.simpleName'() {
        when:
            BeanDefinition definition = beansFor().getBeanDefinition(beanName)

        then:
            definition.beanClassName == beanClass.name
            definition.isLazyInit() == lazy
            definition.singleton

        and: 'eager unless it is lazy, so that a context made lazy throughout leaves it as it is'
            ((AbstractBeanDefinition) definition).getLazyInit() != null

        where:
            beanName                                | beanClass                                || lazy
            'jspTagLibraryResolver'                 | TagLibraryResolverImpl                   || false
            'gspTagLibraryLookup'                   | TagLibraryLookup                         || true
            'groovyPageLocator'                     | CachingGrailsConventionGroovyPageLocator || true
            'grailsResourceLocator'                 | CachingGroovyPageStaticResourceLocator   || false
            'groovyPagesTemplateEngine'             | GroovyPagesTemplateEngine                || false
            'groovyPageRenderer'                    | PageRenderer                             || true
            'groovyPagesTemplateRenderer'           | GroovyPagesTemplateRenderer              || false
            'groovyPagesUriService'                 | DefaultGroovyPagesUriService             || true
            'groovyPagesPostProcessor'              | GroovyPagesPostProcessor                 || false
            'errorsViewStackTracePrinter'           | ErrorsViewStackTracePrinter              || false
            'filteringCodecsByContentTypeSettings'  | FilteringCodecsByContentTypeSettings     || false
            'groovyPagesServlet'                    | ServletRegistrationBean                  || false
            'grailsTagDateHelper'                   | DefaultGrailsTagDateHelper               || false
    }

    void 'the template engine also answers to groovyTemplateEngine'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor()

        then:
            beanFactory.getAliases('groovyPagesTemplateEngine') as List == ['groovyTemplateEngine']
    }

    void 'the template engine is given its collaborators by name'() {
        when:
            BeanDefinition engine = beansFor().getBeanDefinition('groovyPagesTemplateEngine')

        then:
            referenceName(engine, 'classLoader') == 'classLoader'
            referenceName(engine, 'groovyPageLocator') == 'groovyPageLocator'
            referenceName(engine, 'tagLibraryLookup') == 'gspTagLibraryLookup'
            referenceName(engine, 'jspTagLibraryResolver') == 'jspTagLibraryResolver'
            engine.propertyValues.getPropertyValue('cacheResources').value == true
    }

    void 'the beans built from another bean are given it as a constructor argument'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor()

        then:
            constructorReference(beanFactory.getBeanDefinition('groovyPageRenderer')) == 'groovyPagesTemplateEngine'
            referenceName(beanFactory.getBeanDefinition('groovyPageRenderer'), 'groovyPageLocator') == 'groovyPageLocator'
            constructorReference(beanFactory.getBeanDefinition('errorsViewStackTracePrinter')) == 'grailsResourceLocator'
            constructorReference(beanFactory.getBeanDefinition('filteringCodecsByContentTypeSettings')) == GrailsApplication.APPLICATION_ID
    }

    void 'the template renderer is autowired by name'() {
        when:
            AbstractBeanDefinition renderer = (AbstractBeanDefinition) beansFor().getBeanDefinition('groovyPagesTemplateRenderer')

        then:
            renderer.autowireMode == AbstractBeanDefinition.AUTOWIRE_BY_NAME
    }

    void 'the resource locator inherits its search locations from the core plugin'() {
        when:
            BeanDefinition locator = beansFor().getBeanDefinition('grailsResourceLocator')

        then:
            locator.parentName == 'abstractGrailsResourceLocator'
    }

    void 'the view resolvers inherit their configuration from an abstract parent'() {
        when:
            AbstractBeanDefinition parent = (AbstractBeanDefinition) beansFor().getBeanDefinition('abstractViewResolver')

        then: 'which is never created itself'
            parent.abstract
            parent.beanClassName == null

        and:
            parent.propertyValues.getPropertyValue('prefix').value == GrailsApplicationAttributes.PATH_TO_VIEWS
            parent.propertyValues.getPropertyValue('suffix').value == GroovyPageViewResolver.JSP_SUFFIX
            parent.propertyValues.getPropertyValue('resolveJspView').value == true
            referenceName(parent, 'templateEngine') == 'groovyPagesTemplateEngine'
            referenceName(parent, 'groovyPageLocator') == 'groovyPageLocator'
    }

    void 'the servlet serves the requests for GSP pages'() {
        when:
            BeanDefinition servlet = beansFor().getBeanDefinition('groovyPagesServlet')
            List<ConstructorArgumentValues.ValueHolder> arguments = servlet.constructorArgumentValues.genericArgumentValues

        then:
            arguments.size() == 2
            ((BeanDefinition) arguments[0].value).beanClassName == GroovyPagesServlet.name
            arguments[1].value == '*.gsp'
    }

    void 'reloading puts a cache timeout on what reads pages and resolves views'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor(
                    (GroovyPagesTemplateEngine.CONFIG_PROPERTY_GSP_ENABLE_RELOAD): true,
                    (GroovyPagesGrailsPlugin.GSP_RELOAD_INTERVAL): 1234)

        then:
            value(beanFactory, 'groovyPageLocator', 'cacheTimeout') == 1234L
            value(beanFactory, 'groovyPageLocator', 'reloadEnabled') == true
            value(beanFactory, 'grailsResourceLocator', 'cacheTimeout') == 1234L
            value(beanFactory, 'abstractViewResolver', 'cacheTimeout') == 1234L
            value(beanFactory, 'groovyPagesTemplateEngine', 'reloadEnabled') == true
            value(beanFactory, 'groovyPagesTemplateRenderer', 'reloadEnabled') == true
    }

    void 'without reloading nothing is given a cache timeout'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor()

        then:
            value(beanFactory, 'groovyPageLocator', 'reloadEnabled') == false
            !beanFactory.getBeanDefinition('groovyPageLocator').propertyValues.contains('cacheTimeout')
            !beanFactory.getBeanDefinition('grailsResourceLocator').propertyValues.contains('cacheTimeout')
            !beanFactory.getBeanDefinition('abstractViewResolver').propertyValues.contains('cacheTimeout')
            !beanFactory.getBeanDefinition('groovyPagesTemplateEngine').propertyValues.contains('reloadEnabled')
            !beanFactory.getBeanDefinition('groovyPagesTemplateRenderer').propertyValues.contains('reloadEnabled')
    }

    void 'the template engine can be told not to cache resources'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor(
                    (GroovyPagesTemplateEngine.CONFIG_PROPERTY_DISABLE_CACHING_RESOURCES): true)

        then:
            value(beanFactory, 'groovyPagesTemplateEngine', 'cacheResources') == false
    }

    void 'a deployed application reads its pages through the default resource loader'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor()

        then:
            !beanFactory.containsBeanDefinition(GroovyPageResourceLoader.BEAN_ID)
            !beanFactory.getBeanDefinition('groovyPageLocator').propertyValues.contains('resourceLoader')

        and: 'and the pages compiled at build time'
            BeanDefinition precompiled = (BeanDefinition) value(beanFactory, 'groovyPageLocator', 'precompiledGspMap')
            precompiled.beanClassName == PropertiesFactoryBean.name
            precompiled.propertyValues.getPropertyValue('ignoreResourceNotFound').value == true
            precompiled.propertyValues.getPropertyValue('locations').value == ['gsp/views.properties', 'classpath:gsp/views.properties']
    }

    void 'pages are read from a configured views directory'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor((GroovyPagesGrailsPlugin.GSP_VIEWS_DIR): '/srv/views')
            BeanDefinition resourceLoader = beanFactory.getBeanDefinition(GroovyPageResourceLoader.BEAN_ID)

        then:
            resourceLoader.beanClassName == GroovyPageResourceLoader.name
            resourceLoader.propertyValues.getPropertyValue('baseResource').value == 'file:/srv/views'
            !resourceLoader.isLazyInit()
            referenceName(beanFactory.getBeanDefinition('groovyPageLocator'), 'resourceLoader') == GroovyPageResourceLoader.BEAN_ID
    }

    void 'pages are read from the project while it is developed'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor([:], true)
            BeanDefinition resourceLoader = beanFactory.getBeanDefinition(GroovyPageResourceLoader.BEAN_ID)

        then:
            resourceLoader.propertyValues.getPropertyValue('baseResource').value ==
                    'file:' + GroovyPagesGrailsPlugin.transformToValidLocation(BuildSettings.BASE_DIR.absolutePath)
            resourceLoader.isLazyInit()
            referenceName(beanFactory.getBeanDefinition('groovyPageLocator'), 'resourceLoader') == GroovyPageResourceLoader.BEAN_ID

        and: 'and not from what an earlier build compiled'
            !beanFactory.getBeanDefinition('groovyPageLocator').propertyValues.contains('precompiledGspMap')
    }

    void 'no JSP tag library resolver is registered without JSP support'() {
        given:
            GrailsApplication application = new DefaultGrailsApplication(new JspHidingClassLoader(getClass().classLoader))

        when:
            DefaultListableBeanFactory beanFactory = beansFor([:], false, application)

        then:
            !beanFactory.containsBeanDefinition('jspTagLibraryResolver')
            !beanFactory.getBeanDefinition('groovyPagesTemplateEngine').propertyValues.contains('jspTagLibraryResolver')
    }

    void 'a bean already registered as #beanName is kept'() {
        given: 'what a plugin registered from doWithSpring, which runs before the registrars'
            RootBeanDefinition existing = new RootBeanDefinition(Object)

        when:
            DefaultListableBeanFactory beanFactory = beansFor([:], false, null) {
                it.registerBeanDefinition(beanName, existing)
            }

        then:
            beanFactory.getBeanDefinition(beanName).is(existing)

        where:
            beanName << BEAN_NAMES
    }

    void 'a name an alias already answers to is left to the alias'() {
        when:
            DefaultListableBeanFactory beanFactory = beansFor([:], false, null) {
                it.registerBeanDefinition('myTemplateEngine', new RootBeanDefinition(Object))
                it.registerAlias('myTemplateEngine', 'groovyTemplateEngine')
            }

        then:
            beanFactory.getAliases('myTemplateEngine') as List == ['groovyTemplateEngine']
            !(beanFactory.getAliases('groovyPagesTemplateEngine') as List).contains('groovyTemplateEngine')
    }

    private static Object value(DefaultListableBeanFactory beanFactory, String beanName, String propertyName) {
        beanFactory.getBeanDefinition(beanName).propertyValues.getPropertyValue(propertyName)?.value
    }

    private static String referenceName(BeanDefinition definition, String propertyName) {
        ((RuntimeBeanReference) definition.propertyValues.getPropertyValue(propertyName).value).beanName
    }

    private static String constructorReference(BeanDefinition definition) {
        List<ConstructorArgumentValues.ValueHolder> arguments = definition.constructorArgumentValues.genericArgumentValues
        assert arguments.size() == 1
        ((RuntimeBeanReference) arguments[0].value).beanName
    }

    /**
     * Applies the plugin's registrar to a bean factory, then the post-processors it registered, the
     * way an application's context does before it reads its configuration classes.
     */
    private DefaultListableBeanFactory beansFor(Map<String, Object> config = [:], boolean developmentMode = false,
                                                GrailsApplication application = null, Closure<?> before = null) {
        GrailsApplication grailsApplication = application ?: new DefaultGrailsApplication()
        grailsApplication.config = new PropertySourcesConfig(config)
        grailsApplication.initialise()
        DevelopmentModePlugin plugin = new DevelopmentModePlugin(developmentMode: developmentMode)
        plugin.grailsApplication = grailsApplication

        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory()
        before?.call(beanFactory)
        BeanRegistrar registrar = plugin.beanRegistrar()
        new BeanRegistryAdapter(beanFactory, beanFactory, new StandardEnvironment(), registrar.getClass()).register(registrar)
        beanFactory.getBeansOfType(BeanDefinitionRegistryPostProcessor).values()*.postProcessBeanDefinitionRegistry(beanFactory)
        beanFactory
    }

    /** A plugin told whether the application is being developed, which only a run can otherwise answer. */
    static class DevelopmentModePlugin extends GroovyPagesGrailsPlugin {

        boolean developmentMode

        @Override
        protected boolean isDevelopmentMode() {
            developmentMode
        }
    }

    /** Stands in for an application without JSP support, which the plugin detects through its class loader. */
    static class JspHidingClassLoader extends ClassLoader {

        JspHidingClassLoader(ClassLoader parent) {
            super(parent)
        }

        @Override
        Class<?> loadClass(String name) throws ClassNotFoundException {
            if (name.startsWith('org.grails.gsp.jsp.')) {
                throw new ClassNotFoundException(name)
            }
            super.loadClass(name)
        }
    }
}
