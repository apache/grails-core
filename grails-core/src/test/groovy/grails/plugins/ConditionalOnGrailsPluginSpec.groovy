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
package grails.plugins

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.core.env.MapPropertySource
import org.springframework.core.type.AnnotationMetadata

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.compiler.beans.GrailsBeans
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Starts applications through the plugin lifecycle with plugins whose {@code beans} blocks carry
 * {@link ConditionalOnGrailsPlugin}, and shows that a block registers its beans only when its plugin is
 * loaded and enabled, that the plugin manager is there when Spring Boot reads the block, and that a
 * context without a plugin manager starts without the beans.
 */
class ConditionalOnGrailsPluginSpec extends Specification {

    private static final String GATED = 'grails.plugins.GatedAutoConfiguration'
    private static final String ENVIRONMENT_GATED = 'grails.plugins.EnvironmentGatedAutoConfiguration'

    AnnotationConfigApplicationContext context
    AnnotationConfigApplicationContext parent

    void cleanup() {
        context?.close()
        parent?.close()
        Holders.clear()
        Environment.setInitializing(false)
    }

    void 'the annotation moves from the plugin descriptor onto the auto-configuration the beans block compiles to'() {
        expect:
        Class.forName(GATED).getAnnotation(ConditionalOnGrailsPlugin).value() == 'gated'
        GatedGrailsPlugin.getAnnotation(ConditionalOnGrailsPlugin) == null
    }

    void 'the beans of a loaded plugin are registered, and the condition report says why'() {
        when:
        context = start([GatedGrailsPlugin], [:])

        then: 'the plugin manager was there when Spring Boot read the auto-configuration'
        context.getBean('gatedGreeting', GatedGreeting).text == 'from the gated plugin'

        and:
        outcomes(GATED)*.match == [true]
        outcomes(GATED)*.message == ["@ConditionalOnGrailsPlugin 'gated' found loaded plugin gated"]
    }

    void 'the plugin may be named with hyphens, as a dependency names it'() {
        when:
        context = start([HyphenNamedGrailsPlugin], [:])

        then:
        context.getBean('hyphenNamedGreeting', GatedGreeting).text == 'named with hyphens'
    }

    @Unroll
    void 'the beans of a plugin that #reason are not registered, and the application starts'() {
        when:
        context = start(plugins, properties)

        then:
        !context.containsBean(beanName)
        context.getBean('plainGreeting', GatedGreeting).text == 'unconditional'

        and:
        outcomes(autoConfiguration)*.match == [false]
        outcomes(autoConfiguration)*.message == ["@ConditionalOnGrailsPlugin '${pluginName}' ${because}".toString()]

        where:
        reason                                     | plugins                                | properties                          | autoConfiguration | beanName                   | pluginName         || because
        'grails.plugin.excludes leaves out'        | [GatedGrailsPlugin]                    | ['grails.plugin.excludes': 'gated'] | GATED             | 'gatedGreeting'            | 'gated'            || NOT_LOADED
        'grails.plugin.includes does not name'     | [GatedGrailsPlugin, PlainGrailsPlugin] | ['grails.plugin.includes': 'plain'] | GATED             | 'gatedGreeting'            | 'gated'            || NOT_LOADED
        'is not on the class path'                 | [PlainGrailsPlugin]                    | [:]                                 | GATED             | 'gatedGreeting'            | 'gated'            || NOT_LOADED
        'does not support the current environment' | [EnvironmentGatedGrailsPlugin]         | [:]                                 | ENVIRONMENT_GATED | 'environmentGatedGreeting' | 'environmentGated' || NOT_LOADED
    }

    void 'the plugin lifecycle leaves out the beans of a plugin in an environment it does not support, as the condition does'() {
        when:
        context = start([EnvironmentGatedGrailsPlugin], [:])

        then: 'plugin discovery does not load the plugin, so its doWithSpring does not run'
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).getGrailsPlugin('environmentGated') == null
        !context.containsBean('doWithSpringGreeting')

        and:
        !context.containsBean('environmentGatedGreeting')
    }

    void 'a context without a plugin manager starts without the beans'() {
        given: 'a Spring Boot application using a Grails module, which has no plugin lifecycle'
        context = new AnnotationConfigApplicationContext()
        context.register(PlainApplication)

        when:
        context.refresh()

        then:
        !context.containsBean('gatedGreeting')
        context.getBean('plainGreeting', GatedGreeting).text == 'unconditional'

        and:
        outcomes(GATED)*.message == ["@ConditionalOnGrailsPlugin 'gated' the context has no Grails plugin manager"]
    }

    void 'a context whose parent holds the plugin manager does not register the beans'() {
        given: 'the Grails application in the parent'
        parent = start([GatedGrailsPlugin], [:])

        when:
        context = new AnnotationConfigApplicationContext()
        context.parent = parent
        context.register(PlainApplication)
        context.refresh()

        then:
        context.containsBean(GrailsPluginManager.BEAN_NAME)
        !context.containsLocalBean('gatedGreeting')
        parent.containsLocalBean('gatedGreeting')
    }

    @Unroll
    void 'a bean of the block can be made conditional on another plugin with annotate(): #plugins.simpleName'() {
        when:
        context = start(plugins, [:])

        then:
        context.containsBean('withPlainGreeting') == registered

        where:
        plugins                                || registered
        [GatedGrailsPlugin, PlainGrailsPlugin] || true
        [GatedGrailsPlugin]                    || false
    }

    private static final String NOT_LOADED = 'no plugin of that name is loaded: it is not on the class path, it is ' +
            'disabled, its environments leave out the current environment, it failed to load, or ' +
            'grails.plugin.excludes or grails.plugin.includes leaves it out'

    private List outcomes(String source) {
        ConditionEvaluationReport.get(context.beanFactory).conditionAndOutcomesBySource[source].collect { it.outcome }
    }

    /**
     * Starts an application with the given plugins the way a Grails application starts: plugin discovery promoted,
     * the application class stashed as {@code GrailsApp} stashes it, and the plugin lifecycle initializer applied.
     */
    private static AnnotationConfigApplicationContext start(List<Class> pluginClasses, Map<String, Object> properties) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('gated', properties))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [GatedApplication] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(GatedApplication)
        try {
            context.refresh()
        }
        catch (RuntimeException e) {
            Holders.clear()
            Environment.setInitializing(false)
            throw e
        }
        context
    }
}

class GatedGreeting {

    final String text

    GatedGreeting(String text) {
        this.text = text
    }
}

@GrailsBeans
@AutoConfiguration
@ConditionalOnGrailsPlugin('gated')
class GatedGrailsPlugin extends Plugin {

    def version = '1.0'

    def beans = {
        bean('gatedGreeting', GatedGreeting) {
            new GatedGreeting('from the gated plugin')
        }
        bean('withPlainGreeting', GatedGreeting).annotate(ConditionalOnGrailsPlugin, value: 'plain') {
            new GatedGreeting('with the plain plugin')
        }
    }
}

@GrailsBeans
@AutoConfiguration
@ConditionalOnGrailsPlugin('hyphen-named')
class HyphenNamedGrailsPlugin extends Plugin {

    def version = '1.0'

    def beans = {
        bean('hyphenNamedGreeting', GatedGreeting) {
            new GatedGreeting('named with hyphens')
        }
    }
}

/** Loaded, in no environment that exists. */
@GrailsBeans
@AutoConfiguration
@ConditionalOnGrailsPlugin('environmentGated')
class EnvironmentGatedGrailsPlugin extends Plugin {

    def version = '1.0'
    def environments = ['an-environment-that-does-not-exist']

    def beans = {
        bean('environmentGatedGreeting', GatedGreeting) {
            new GatedGreeting('from the environment gated plugin')
        }
    }

    @Override
    Closure doWithSpring() {
        { ->
            doWithSpringGreeting(GatedGreeting, 'from doWithSpring')
        }
    }
}

class PlainGrailsPlugin extends Plugin {

    def version = '1.0'
}

/** Reads the gated auto-configurations, deferred, as Spring Boot reads its auto-configurations. */
class GatedAutoConfigurations implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        ['grails.plugins.GatedAutoConfiguration', 'grails.plugins.HyphenNamedAutoConfiguration',
         'grails.plugins.EnvironmentGatedAutoConfiguration', PlainAutoConfiguration.name] as String[]
    }
}

@AutoConfiguration
class PlainAutoConfiguration {

    @Bean
    GatedGreeting plainGreeting() {
        new GatedGreeting('unconditional')
    }
}

@Import(GatedAutoConfigurations)
class GatedApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

/** A plain Spring Boot application: no Grails application class, so no plugin lifecycle. */
@Import(GatedAutoConfigurations)
class PlainApplication {
}
