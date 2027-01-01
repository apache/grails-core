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

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.springframework.beans.BeansException
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.PropertiesFactoryBean
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.boot.web.servlet.ServletRegistrationBean
import org.springframework.context.annotation.Lazy
import org.springframework.core.PriorityOrdered
import org.springframework.util.ClassUtils
import org.springframework.web.servlet.view.InternalResourceViewResolver

import grails.config.Config
import grails.core.GrailsApplication
import grails.gsp.PageRenderer
import grails.util.BuildSettings
import grails.util.Environment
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

/**
 * Registers the bean definitions GSP renders pages with: the template engine and the page locator
 * it reads pages through, the resource loaders behind them, the tag library lookup, the page
 * renderer, the abstract parent of the GSP view resolvers and the servlet that serves {@code .gsp}
 * requests.
 *
 * <p>The definitions carry what the {@link org.springframework.beans.factory.BeanRegistry} API has no
 * way to say: references to other beans by name, inner beans, an abstract parent definition and
 * children of another one, by-name autowiring and constructor arguments matched by type. Contributed
 * as definitions, they are also what an ahead-of-time image generates code for, so a start on
 * generated artifacts finds them already registered and keeps them.</p>
 *
 * <p>A definition already registered under one of these names wins and is left untouched. Every
 * plugin's {@code doWithSpring} beans are registered before this runs, whichever order the plugins
 * load in, so a plugin overriding one of these beans that way still does; so does any plugin's
 * {@code beanRegistrar()}. An application's own beans - {@code resources.groovy}, its
 * {@code doWithSpring} and its {@code beanRegistrar()} - are registered after this, and replace
 * these as they always have.</p>
 *
 * <p>Runs as a {@link PriorityOrdered} post-processor with the highest precedence, so the
 * definitions exist before the auto-configurations are read and a bean that backs off when one of
 * these names is taken - the core plugin's {@code grailsResourceLocator}, say - backs off.</p>
 *
 * @since 10.0
 */
@Slf4j
@CompileStatic
class GroovyPagesBeanDefinitionsPostProcessor implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

    private static final String JSP_TAG_LIBRARY_RESOLVER_CLASS = 'org.grails.gsp.jsp.TagLibraryResolverImpl'
    private static final String JSTL_CLASS = 'jakarta.servlet.jsp.jstl.core.Config'

    private static final String JSP_TAG_LIBRARY_RESOLVER = 'jspTagLibraryResolver'
    private static final String TAG_LIBRARY_LOOKUP = 'gspTagLibraryLookup'
    private static final String RESOURCE_LOADER = GroovyPageResourceLoader.BEAN_ID
    private static final String PAGE_LOCATOR = 'groovyPageLocator'
    private static final String RESOURCE_LOCATOR = 'grailsResourceLocator'
    private static final String TEMPLATE_ENGINE = GroovyPagesTemplateEngine.BEAN_ID
    private static final String TEMPLATE_ENGINE_ALIAS = 'groovyTemplateEngine'

    private final GrailsApplication grailsApplication
    private final boolean developmentMode

    /**
     * @param grailsApplication the application whose configuration the definitions are read from
     * @param developmentMode whether the application is being developed, as
     *        {@link GroovyPagesGrailsPlugin} decides it: pages are then read from the project and
     *        the pages compiled at build time are left alone
     */
    GroovyPagesBeanDefinitionsPostProcessor(GrailsApplication grailsApplication, boolean developmentMode) {
        this.grailsApplication = grailsApplication
        this.developmentMode = developmentMode
    }

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        Config config = grailsApplication.config
        Environment env = Environment.current
        boolean developing = developmentMode && env == Environment.DEVELOPMENT

        boolean enableReload = env.isReloadEnabled() ||
                config.getProperty(GroovyPagesTemplateEngine.CONFIG_PROPERTY_GSP_ENABLE_RELOAD, Boolean, false) ||
                developing
        boolean warDeployedWithReload = grailsApplication.warDeployed && enableReload
        long gspCacheTimeout = config.getProperty(GroovyPagesGrailsPlugin.GSP_RELOAD_INTERVAL, Long, developing ? 0L : 5000L)
        boolean enableCacheResources = !config.getProperty(GroovyPagesTemplateEngine.CONFIG_PROPERTY_DISABLE_CACHING_RESOURCES, Boolean, false)
        String viewsDir = config.getProperty(GroovyPagesGrailsPlugin.GSP_VIEWS_DIR, '')

        boolean resolveJspTagLibraries = ClassUtils.isPresent(JSP_TAG_LIBRARY_RESOLVER_CLASS, grailsApplication.classLoader)
        if (resolveJspTagLibraries) {
            register(registry, JSP_TAG_LIBRARY_RESOLVER, definitionOf(TagLibraryResolverImpl))
        }

        GenericBeanDefinition tagLibraryLookup = definitionOf(TagLibraryLookup)
        tagLibraryLookup.lazyInit = true
        register(registry, TAG_LIBRARY_LOOKUP, tagLibraryLookup)

        // Pages are read relative to the project while it is developed, rather than from
        // /WEB-INF as in a deployed application
        GenericBeanDefinition resourceLoader = null
        if (viewsDir) {
            log.info("Configuring GSP views directory as '{}'", viewsDir)
            resourceLoader = resourceLoaderOf('file:' + viewsDir)
        }
        else if (developmentMode) {
            resourceLoader = resourceLoaderOf('file:' + GroovyPagesGrailsPlugin.transformToValidLocation(BuildSettings.BASE_DIR.absolutePath))
            resourceLoader.lazyInit = true
        }
        else if (warDeployedWithReload && env.hasReloadLocation()) {
            resourceLoader = resourceLoaderOf('file:' + GroovyPagesGrailsPlugin.transformToValidLocation(env.reloadLocation))
        }
        if (resourceLoader != null) {
            register(registry, RESOURCE_LOADER, resourceLoader)
        }

        GenericBeanDefinition pageLocator = definitionOf(CachingGrailsConventionGroovyPageLocator)
        pageLocator.lazyInit = true
        if (resourceLoader != null) {
            pageLocator.propertyValues.add('resourceLoader', new RuntimeBeanReference(RESOURCE_LOADER))
        }
        // Where the pages compiled at build time are listed, attached anywhere they are the pages
        // that will be rendered: a deployed application, and one whose code is being written out.
        // The development mode answers no to the second, so an image is not built believing it has
        // to compile its pages -- which is the one thing it cannot do -- while a project on disk
        // still reads its pages from source and recompiles them as they are edited.
        //
        // The locations are named rather than resolved here, so what is written down is somewhere
        // to look and not a path on the machine that did the building.
        if (!developmentMode) {
            GenericBeanDefinition precompiledGspMap = definitionOf(PropertiesFactoryBean)
            precompiledGspMap.propertyValues.add('ignoreResourceNotFound', true)
            precompiledGspMap.propertyValues.add('locations', ['gsp/views.properties', 'classpath:gsp/views.properties'])
            pageLocator.propertyValues.add('precompiledGspMap', precompiledGspMap)
        }
        if (enableReload) {
            pageLocator.propertyValues.add('cacheTimeout', gspCacheTimeout)
        }
        pageLocator.propertyValues.add('reloadEnabled', enableReload)
        register(registry, PAGE_LOCATOR, pageLocator)

        GenericBeanDefinition resourceLocator = definitionOf(CachingGroovyPageStaticResourceLocator)
        resourceLocator.parentName = 'abstractGrailsResourceLocator'
        if (enableReload) {
            resourceLocator.propertyValues.add('cacheTimeout', gspCacheTimeout)
        }
        register(registry, RESOURCE_LOCATOR, resourceLocator)

        GenericBeanDefinition templateEngine = definitionOf(GroovyPagesTemplateEngine)
        templateEngine.propertyValues.add('classLoader', new RuntimeBeanReference('classLoader'))
        templateEngine.propertyValues.add('groovyPageLocator', new RuntimeBeanReference(PAGE_LOCATOR))
        if (enableReload) {
            templateEngine.propertyValues.add('reloadEnabled', enableReload)
        }
        templateEngine.propertyValues.add('tagLibraryLookup', new RuntimeBeanReference(TAG_LIBRARY_LOOKUP))
        if (resolveJspTagLibraries) {
            templateEngine.propertyValues.add('jspTagLibraryResolver', new RuntimeBeanReference(JSP_TAG_LIBRARY_RESOLVER))
        }
        templateEngine.propertyValues.add('cacheResources', enableCacheResources)
        register(registry, TEMPLATE_ENGINE, templateEngine)
        if (!isRegistered(registry, TEMPLATE_ENGINE_ALIAS)) {
            registry.registerAlias(TEMPLATE_ENGINE, TEMPLATE_ENGINE_ALIAS)
        }

        GenericBeanDefinition pageRenderer = definitionOf(PageRenderer)
        pageRenderer.lazyInit = true
        pageRenderer.constructorArgumentValues.addGenericArgumentValue(new RuntimeBeanReference(TEMPLATE_ENGINE))
        pageRenderer.propertyValues.add('groovyPageLocator', new RuntimeBeanReference(PAGE_LOCATOR))
        register(registry, 'groovyPageRenderer', pageRenderer)

        GenericBeanDefinition templateRenderer = definitionOf(GroovyPagesTemplateRenderer)
        templateRenderer.autowireMode = AbstractBeanDefinition.AUTOWIRE_BY_NAME
        if (enableReload) {
            templateRenderer.propertyValues.add('reloadEnabled', enableReload)
        }
        register(registry, 'groovyPagesTemplateRenderer', templateRenderer)

        GenericBeanDefinition uriService = definitionOf(DefaultGroovyPagesUriService)
        uriService.lazyInit = true
        register(registry, 'groovyPagesUriService', uriService)

        boolean jstlPresent = ClassUtils.isPresent(JSTL_CLASS, InternalResourceViewResolver.getClassLoader())
        GenericBeanDefinition abstractViewResolver = new GenericBeanDefinition()
        abstractViewResolver.setAbstract(true)
        abstractViewResolver.scope = BeanDefinition.SCOPE_SINGLETON
        abstractViewResolver.propertyValues.add('prefix', GrailsApplicationAttributes.PATH_TO_VIEWS)
        abstractViewResolver.propertyValues.add('suffix', jstlPresent ? GroovyPageViewResolver.JSP_SUFFIX : GroovyPageViewResolver.GSP_SUFFIX)
        abstractViewResolver.propertyValues.add('resolveJspView', jstlPresent)
        abstractViewResolver.propertyValues.add('templateEngine', new RuntimeBeanReference(TEMPLATE_ENGINE))
        abstractViewResolver.propertyValues.add('groovyPageLocator', new RuntimeBeanReference(PAGE_LOCATOR))
        if (enableReload) {
            abstractViewResolver.propertyValues.add('cacheTimeout', gspCacheTimeout)
        }
        register(registry, 'abstractViewResolver', abstractViewResolver)

        // Contributes a Spring MVC view resolver, unless one is defined
        register(registry, 'groovyPagesPostProcessor', definitionOf(GroovyPagesPostProcessor))

        GenericBeanDefinition stackTracePrinter = definitionOf(ErrorsViewStackTracePrinter)
        stackTracePrinter.constructorArgumentValues.addGenericArgumentValue(new RuntimeBeanReference(RESOURCE_LOCATOR))
        register(registry, 'errorsViewStackTracePrinter', stackTracePrinter)

        GenericBeanDefinition codecsSettings = definitionOf(FilteringCodecsByContentTypeSettings)
        codecsSettings.constructorArgumentValues.addGenericArgumentValue(new RuntimeBeanReference(GrailsApplication.APPLICATION_ID))
        register(registry, FilteringCodecsByContentTypeSettings.BEAN_NAME, codecsSettings)

        GenericBeanDefinition servlet = definitionOf(ServletRegistrationBean)
        servlet.constructorArgumentValues.addGenericArgumentValue(definitionOf(GroovyPagesServlet))
        servlet.constructorArgumentValues.addGenericArgumentValue('*.gsp')
        if (Environment.isDevelopmentMode()) {
            servlet.propertyValues.add('initParameters', [showSource: '1'])
        }
        register(registry, 'groovyPagesServlet', servlet)

        register(registry, 'grailsTagDateHelper', definitionOf(DefaultGrailsTagDateHelper))
    }

    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE
    }

    private static GenericBeanDefinition resourceLoaderOf(String baseResource) {
        GenericBeanDefinition resourceLoader = definitionOf(GroovyPageResourceLoader)
        resourceLoader.propertyValues.add('baseResource', baseResource)
        resourceLoader
    }

    /**
     * A singleton definition of the class, lazy only when the class asks to be. It is explicitly
     * eager otherwise: {@code spring.main.lazy-initialization} makes lazy every definition that
     * leaves the question open.
     */
    private static GenericBeanDefinition definitionOf(Class<?> beanClass) {
        GenericBeanDefinition definition = new GenericBeanDefinition()
        definition.beanClass = beanClass
        definition.scope = BeanDefinition.SCOPE_SINGLETON
        definition.lazyInit = beanClass.getAnnotation(Lazy) != null
        definition
    }

    private static void register(BeanDefinitionRegistry registry, String beanName, BeanDefinition definition) {
        if (isRegistered(registry, beanName)) {
            log.debug('Keeping the bean already registered as {}', beanName)
            return
        }
        registry.registerBeanDefinition(beanName, definition)
    }

    private static boolean isRegistered(BeanDefinitionRegistry registry, String beanName) {
        registry.containsBeanDefinition(beanName) || registry.isAlias(beanName)
    }
}
