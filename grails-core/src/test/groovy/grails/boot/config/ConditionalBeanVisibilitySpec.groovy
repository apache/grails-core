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
package grails.boot.config

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionOverrideException
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.core.PriorityOrdered
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.type.AnnotationMetadata

import grails.compiler.beans.GrailsBeans
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.util.Environment as GrailsEnvironment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Shows when the conditions of a plugin's {@code beans} block are evaluated, and so which beans a
 * {@code conditionalOnMissingBeanName()} sees, by starting an application through the plugin lifecycle
 * with one bean of the same name registered from each place a bean can come from.
 *
 * <p>The block compiles to an auto-configuration, whose conditions Spring evaluates as it reads that
 * auto-configuration: after every plugin's {@code doWithSpring} and {@code beanRegistrar()}, after the
 * post-processors that run before the configuration classes are read, after the application's own
 * configuration classes and after the auto-configurations read before it. What registers later - the
 * application's {@code doWithSpring}, where {@code resources.groovy} is read, its {@code beanRegistrar()},
 * and the auto-configurations read after it - replaces the bean of the block instead, which a context that
 * does not allow a bean definition to be replaced refuses.</p>
 *
 * <p>A post-processor that registers a bean only when its name is free, as a plugin's registrar can
 * register one, is compared with the block.</p>
 */
class ConditionalBeanVisibilitySpec extends Specification {

    private static final Map<String, Object> WITHOUT_BEANS_BLOCK = ['visibility.beansBlock': 'false']

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        GrailsEnvironment.setInitializing(false)
    }

    @Unroll
    void 'conditionalOnMissingBeanName() of a beans block sees a bean from #source: #sees'() {
        when: 'an application that does not allow a bean definition to be replaced starts'
        Throwable failure = null
        try {
            context = start(plugins, application, properties, false)
        }
        catch (BeansException e) {
            failure = e
        }

        then: 'it starts with the other bean when the block saw it, and refuses the replacement when it did not'
        sees ? failure == null : rootCause(failure) instanceof BeanDefinitionOverrideException
        !sees || context.getBean('contested', VisibilityMarker).source == source

        when: 'an application that allows it starts'
        context?.close()
        context = start(plugins, application, properties, true)

        then: 'the other bean is the one it gets either way'
        context.getBean('contested', VisibilityMarker).source == source

        where:
        source                                             | plugins                                                      | application                    | properties                              || sees
        'the doWithSpring of a plugin loaded before'       | [EarlierDoWithSpringGrailsPlugin, VisibilityGrailsPlugin]     | VisibilityApplication          | [:]                                     || true
        'the doWithSpring of a plugin loaded after'        | [VisibilityGrailsPlugin, LaterDoWithSpringGrailsPlugin]       | VisibilityApplication          | [:]                                     || true
        'the beanRegistrar() of a plugin loaded before'    | [EarlierRegistrarGrailsPlugin, VisibilityGrailsPlugin]        | VisibilityApplication          | [:]                                     || true
        'the beanRegistrar() of a plugin loaded after'     | [VisibilityGrailsPlugin, LaterRegistrarGrailsPlugin]          | VisibilityApplication          | [:]                                     || true
        'a post-processor a plugin\'s registrar registers' | [VisibilityGrailsPlugin, PostProcessorRegistrarGrailsPlugin]  | VisibilityApplication          | [:]                                     || true
        'an @Bean method of the application'               | [VisibilityGrailsPlugin]                                      | BeanMethodVisibilityApplication | [:]                                    || true
        'an auto-configuration read before it'             | [VisibilityGrailsPlugin]                                      | VisibilityApplication          | ['visibility.autoConfiguration': 'before'] || true
        'an auto-configuration read after it'              | [VisibilityGrailsPlugin]                                      | VisibilityApplication          | ['visibility.autoConfiguration': 'after']  || false
        'the doWithSpring of the application'              | [VisibilityGrailsPlugin]                                      | DoWithSpringVisibilityApplication | [:]                                  || false
        'the beanRegistrar() of the application'           | [VisibilityGrailsPlugin]                                      | RegistrarVisibilityApplication | [:]                                     || false
    }

    void 'the plugins that register the other bean load where the table says'() {
        when:
        context = start([EarlierRegistrarGrailsPlugin, VisibilityGrailsPlugin, LaterRegistrarGrailsPlugin], VisibilityApplication,
                [:], true)

        then:
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name ==
                ['earlierRegistrar', 'visibility', 'laterRegistrar']
    }

    void 'with nothing else of its name the bean of the block is registered'() {
        when:
        context = start([VisibilityGrailsPlugin], VisibilityApplication, [:], false)

        then:
        context.getBean('contested', VisibilityMarker).source == 'the beans block'
    }

    @Unroll
    void 'a post-processor that registers its bean only when the name is free, against #source'() {
        when: 'an application that does not allow a bean definition to be replaced starts'
        Throwable failure = null
        try {
            context = start([SkipIfDefinedGrailsPlugin] + plugins, application, WITHOUT_BEANS_BLOCK, false)
        }
        catch (BeansException e) {
            failure = e
        }

        then:
        (failure == null) == starts

        when: 'an application that allows it starts'
        context?.close()
        context = start([SkipIfDefinedGrailsPlugin] + plugins, application, WITHOUT_BEANS_BLOCK, true)

        then:
        context.getBean('contested', VisibilityMarker).source == winner

        where:
        source                                          | plugins                        | application                       || starts | winner
        'the beanRegistrar() of a plugin loaded after'  | [LaterSkipRegistrarGrailsPlugin] | VisibilityApplication            || true   | 'the beanRegistrar() of a plugin loaded after'
        'the doWithSpring of the application'           | []                             | DoWithSpringVisibilityApplication || false  | 'the doWithSpring of the application'
    }

    @Unroll
    void 'a bean registered before the configuration classes are read keeps out an @Bean method of the application: #source'() {
        when: 'an application that does not allow a bean definition to be replaced starts'
        Throwable failure = null
        try {
            context = start(plugins, BeanMethodVisibilityApplication, WITHOUT_BEANS_BLOCK, false)
        }
        catch (BeansException e) {
            failure = e
        }

        then: 'it refuses the @Bean method'
        rootCause(failure) instanceof BeanDefinitionOverrideException

        when: 'an application that allows a bean definition to be replaced starts'
        context = start(plugins, BeanMethodVisibilityApplication, WITHOUT_BEANS_BLOCK, true)

        then: 'Spring skips the @Bean method, and the bean registered first is the one the application gets'
        context.getBean('contested', VisibilityMarker).source == source

        where:
        source                                          | plugins
        'a post-processor that skips a defined name'    | [SkipIfDefinedGrailsPlugin]
        'the doWithSpring of a plugin loaded before'    | [EarlierDoWithSpringGrailsPlugin]
        'the beanRegistrar() of a plugin loaded before' | [EarlierRegistrarGrailsPlugin]
    }

    void 'the beans block of a plugin that grails.plugin.excludes leaves out still registers its bean'() {
        when:
        context = start([EarlierRegistrarGrailsPlugin, VisibilityGrailsPlugin], VisibilityApplication,
                ['grails.plugin.excludes': 'visibility,earlierRegistrar'], false)

        then: 'neither plugin is loaded, so the bean of the registrar is not registered'
        context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager).allPlugins*.name == []

        and: 'the auto-configuration the block compiles to is read all the same'
        context.getBean('contested', VisibilityMarker).source == 'the beans block'
    }

    /**
     * Starts an application with the given plugins the way a Grails application starts: plugin discovery promoted,
     * the application class stashed as {@code GrailsApp} stashes it, and the plugin lifecycle initializer applied.
     */
    private static AnnotationConfigApplicationContext start(List<Class> pluginClasses, Class application,
                                                            Map<String, Object> properties, boolean allowBeanDefinitionOverriding) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = allowBeanDefinitionOverriding
        context.environment.propertySources.addFirst(new MapPropertySource('visibility', properties))
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [application] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(application)
        try {
            context.refresh()
        }
        catch (BeansException e) {
            Holders.clear()
            GrailsEnvironment.setInitializing(false)
            throw e
        }
        context
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause?.cause != null && !cause.cause.is(cause)) {
            cause = cause.cause
        }
        cause
    }
}

class VisibilityMarker {

    final String source

    VisibilityMarker(String source) {
        this.source = source
    }
}

@GrailsBeans
@AutoConfiguration
@ConditionalOnProperty(name = 'visibility.beansBlock', havingValue = 'true', matchIfMissing = true)
class VisibilityGrailsPlugin extends Plugin {

    def version = '1.0'

    def beans = {
        bean('contested', VisibilityMarker).conditionalOnMissingBeanName() {
            new VisibilityMarker('the beans block')
        }
    }
}

/**
 * Imports the auto-configuration the beans block compiles to, and the auto-configuration that defines the
 * same bean read before or after it, in that order, deferred as Spring Boot defers its auto-configurations.
 */
class VisibilityAutoConfigurations implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        [BeforeVisibilityAutoConfiguration.name, 'grails.boot.config.VisibilityAutoConfiguration',
         AfterVisibilityAutoConfiguration.name] as String[]
    }
}

@AutoConfiguration
@ConditionalOnProperty(name = 'visibility.autoConfiguration', havingValue = 'before')
class BeforeVisibilityAutoConfiguration {

    @Bean
    VisibilityMarker contested() {
        new VisibilityMarker('an auto-configuration read before it')
    }
}

@AutoConfiguration
@ConditionalOnProperty(name = 'visibility.autoConfiguration', havingValue = 'after')
class AfterVisibilityAutoConfiguration {

    @Bean
    VisibilityMarker contested() {
        new VisibilityMarker('an auto-configuration read after it')
    }
}

abstract class VisibilityApplicationBase extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

@Import(VisibilityAutoConfigurations)
class VisibilityApplication extends VisibilityApplicationBase {
}

@Import(VisibilityAutoConfigurations)
class BeanMethodVisibilityApplication extends VisibilityApplicationBase {

    @Bean
    VisibilityMarker contested() {
        new VisibilityMarker('an @Bean method of the application')
    }
}

@Import(VisibilityAutoConfigurations)
class DoWithSpringVisibilityApplication extends VisibilityApplicationBase {

    @Override
    Closure doWithSpring() {
        { ->
            contested(VisibilityMarker, 'the doWithSpring of the application')
        }
    }
}

@Import(VisibilityAutoConfigurations)
class RegistrarVisibilityApplication extends VisibilityApplicationBase {

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean('contested', VisibilityMarker) {
                it.supplier { new VisibilityMarker('the beanRegistrar() of the application') }
            }
        } as BeanRegistrar
    }
}

class EarlierDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['visibility']

    @Override
    Closure doWithSpring() {
        { ->
            contested(VisibilityMarker, 'the doWithSpring of a plugin loaded before')
        }
    }
}

class LaterDoWithSpringGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['visibility']

    @Override
    Closure doWithSpring() {
        { ->
            contested(VisibilityMarker, 'the doWithSpring of a plugin loaded after')
        }
    }
}

class EarlierRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['visibility']

    @Override
    BeanRegistrar beanRegistrar() {
        VisibilityRegistrars.registering('the beanRegistrar() of a plugin loaded before')
    }
}

class LaterRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['visibility']

    @Override
    BeanRegistrar beanRegistrar() {
        VisibilityRegistrars.registering('the beanRegistrar() of a plugin loaded after')
    }
}

class LaterSkipRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['skipIfDefined']

    @Override
    BeanRegistrar beanRegistrar() {
        VisibilityRegistrars.registering('the beanRegistrar() of a plugin loaded after')
    }
}

class PostProcessorRegistrarGrailsPlugin extends Plugin {

    def version = '1.0'

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean('visibilityPostProcessor', VisibilityPostProcessor) {
                it.infrastructure().supplier { new VisibilityPostProcessor('a post-processor a plugin\'s registrar registers', false) }
            }
        } as BeanRegistrar
    }
}

class SkipIfDefinedGrailsPlugin extends Plugin {

    def version = '1.0'

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean('skipIfDefinedPostProcessor', VisibilityPostProcessor) {
                it.infrastructure().supplier { new VisibilityPostProcessor('a post-processor that skips a defined name', true) }
            }
        } as BeanRegistrar
    }
}

class VisibilityRegistrars {

    static BeanRegistrar registering(String source) {
        { BeanRegistry registry, Environment environment ->
            registry.registerBean('contested', VisibilityMarker) {
                it.supplier { new VisibilityMarker(source) }
            }
        } as BeanRegistrar
    }
}

/** Registers the bean before Spring reads the configuration classes, as the bean definitions post-processors do. */
class VisibilityPostProcessor implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

    private final String source
    private final boolean skipIfDefined

    VisibilityPostProcessor(String source, boolean skipIfDefined) {
        this.source = source
        this.skipIfDefined = skipIfDefined
    }

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        if (skipIfDefined && registry.containsBeanDefinition('contested')) {
            return
        }
        GenericBeanDefinition definition = new GenericBeanDefinition()
        definition.beanClass = VisibilityMarker
        definition.constructorArgumentValues.addGenericArgumentValue(source)
        registry.registerBeanDefinition('contested', definition)
    }

    @Override
    int getOrder() {
        HIGHEST_PRECEDENCE
    }
}
