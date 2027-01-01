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

import java.nio.file.Files
import java.nio.file.Path

import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.util.ClassUtils

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.gsp.io.CachingGroovyPageStaticResourceLocator
import org.grails.plugins.CoreAutoConfiguration
import org.grails.plugins.CoreGrailsPlugin
import org.grails.plugins.codecs.CodecsConfiguration
import org.grails.plugins.web.taglib.ApplicationTagLib
import org.grails.plugins.web.taglib.FormTagLib
import org.grails.spring.RuntimeSpringConfigUtilities
import org.grails.taglib.TagLibraryLookup
import org.grails.web.mapping.DefaultLinkGenerator
import org.grails.web.pages.DefaultGroovyPagesUriService
import spock.lang.Specification
import spock.lang.TempDir

/**
 * Starts the GSP plugin the way an application starts it - plugin discovery, the early registration
 * phase, then the configuration classes - and covers how its beans meet the beans of other plugins
 * and of the application.
 */
class GroovyPagesGrailsPluginLifecycleSpec extends Specification {

    @TempDir
    Path temporaryDirectory

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        RuntimeSpringConfigUtilities.reset()
    }

    void 'the GSP beans are registered once, so an application that allows no bean to be redefined starts'() {
        given:
            context = grailsContext(false)

        when:
            context.refresh()

        then:
            context.getBean('groovyPagesTemplateEngine') instanceof GroovyPagesTemplateEngine
            context.getBean('groovyTemplateEngine').is(context.getBean('groovyPagesTemplateEngine'))

        and: 'the resource locator is the one GSP contributes, which the core plugin backs off from'
            context.getBean('grailsResourceLocator') instanceof CachingGroovyPageStaticResourceLocator
    }

    void 'the GSP beans and the tag libraries start in an application that allows no circular references'() {
        given: 'every tag library is given the tag library lookup, which looks the tag libraries up'
            context = grailsContext(true)
            context.allowCircularReferences = false

        when:
            context.refresh()

        then:
            TagLibraryLookup lookup = context.getBean('gspTagLibraryLookup', TagLibraryLookup)
            ApplicationTagLib applicationTagLib = context.getBean(ApplicationTagLib.name, ApplicationTagLib)
            lookup.lookupTagLibrary('g', 'createLink').is(applicationTagLib)
            applicationTagLib.tagLibraryLookup.is(lookup)

        and: 'the tag libraries were created while the application started, not when a tag was first used'
            context.beanFactory.containsSingleton(FormTagLib.name)
    }

    void 'a tag library reloaded while the application is developed replaces the one the lookup hands out'() {
        given:
            context = grailsContext(true)
            context.allowCircularReferences = false
            context.refresh()
            TagLibraryLookup lookup = context.getBean('gspTagLibraryLookup', TagLibraryLookup)
            Object started = lookup.lookupTagLibrary('g', 'createLink')

        when: 'the GSP plugin is told the tag library changed, as the development reloading tells it'
            context.getBean(GrailsPluginManager).getGrailsPlugin('groovyPages').notifyOfEvent(GrailsPlugin.EVENT_ON_CHANGE, ApplicationTagLib)

        then: 'the tag library bean was created again, and is the one looked up'
            Object reloaded = context.getBean(ApplicationTagLib.name)
            !reloaded.is(started)
            lookup.lookupTagLibrary('g', 'createLink').is(reloaded)
            reloaded.tagLibraryLookup.is(lookup)
    }

    void 'a plugin overriding GSP beans from doWithSpring keeps them, declaring #loadOrder'() {
        given:
            context = grailsContext(allowOverriding, overridingPlugin(loadOrder))

        when:
            context.refresh()

        then:
            context.getBean('grailsTagDateHelper') instanceof OverridingTagDateHelper
            context.getBean('groovyPagesUriService') instanceof OverridingUriService

        and: 'the beans it did not override are those of the GSP plugin'
            context.getBean('groovyPagesTemplateEngine') instanceof GroovyPagesTemplateEngine

        where:
            loadOrder    | allowOverriding
            'loadAfter'  | true
            'loadAfter'  | false
            'loadBefore' | true
            'loadBefore' | false
    }

    void 'an application overriding a GSP bean in resources.groovy replaces it'() {
        given: 'a resources.groovy declaring a bean under a name the GSP plugin uses'
            Path resources = temporaryDirectory.resolve('resources.groovy')
            Files.writeString(resources, """
beans = {
    grailsTagDateHelper(${OverridingTagDateHelper.name})
}
""")
            context = grailsContext(true)
            context.resourceLoader = new ResourcesGroovyLoader(resources)
            context.register(GspLifecycleApplication)

        when:
            context.refresh()

        then:
            context.getBean('grailsTagDateHelper') instanceof OverridingTagDateHelper
    }

    /**
     * A plugin overriding two of the GSP beans from {@code doWithSpring}, loaded after or before the GSP
     * plugin. It is compiled here rather than with the specification, which would make a plugin
     * descriptor of it.
     */
    private static Class<?> overridingPlugin(String loadOrder) {
        new GroovyClassLoader(GroovyPagesGrailsPluginLifecycleSpec.classLoader).parseClass("""
class GspOverriding${loadOrder.capitalize()}GrailsPlugin extends ${Plugin.name} {

    def version = '1.0'
    def ${loadOrder} = ['groovyPages']

    Closure doWithSpring() {
        { ->
            grailsTagDateHelper(${OverridingTagDateHelper.name})
            groovyPagesUriService(${OverridingUriService.name})
        }
    }
}
""")
    }

    /**
     * A context set up as a Grails application is before it starts: the plugins discovered, the
     * application class recorded, the early registration phase installed, and the configurations of
     * the core plugin's beans block and of the codecs registered as auto-configurations would be. The
     * link generator the URL mappings plugin would contribute, which the GSP tag libraries are given,
     * is there as well.
     */
    private static AnnotationConfigApplicationContext grailsContext(boolean allowOverriding, Class<?>... otherPlugins) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = allowOverriding
        context.register(CoreAutoConfiguration, CodecsConfiguration)
        context.beanFactory.registerSingleton('grailsLinkGenerator', new DefaultLinkGenerator('http://localhost:8080'))

        // the plugins GSP depends on; the i18n plugin is only on the runtime class path of these specifications
        Class<?> i18nPlugin = ClassUtils.forName('org.grails.plugins.i18n.I18nGrailsPlugin', GroovyPagesGrailsPluginLifecycleSpec.classLoader)
        List<Class<?>> pluginClasses = [CoreGrailsPlugin, i18nPlugin, GroovyPagesGrailsPlugin]
        pluginClasses.addAll(otherPlugins)
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [GspLifecycleApplication] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context
    }

    /** Hands out a resources.groovy of the specification's own, where an application keeps its own on the class path. */
    static class ResourcesGroovyLoader extends DefaultResourceLoader {

        private final Path resources

        ResourcesGroovyLoader(Path resources) {
            this.resources = resources
        }

        @Override
        Resource getResource(String location) {
            location == RuntimeSpringConfigUtilities.SPRING_RESOURCES_GROOVY ? new FileSystemResource(resources) : super.getResource(location)
        }
    }
}

/** The application class of the specification, which brings no artefacts of its own. */
class GspLifecycleApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

class OverridingTagDateHelper extends DefaultGrailsTagDateHelper {
}

class OverridingUriService extends DefaultGroovyPagesUriService {
}
