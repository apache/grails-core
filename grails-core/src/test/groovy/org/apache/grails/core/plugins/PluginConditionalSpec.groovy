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
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.grails.core.plugins

import java.lang.annotation.ElementType
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.Specification
import spock.lang.TempDir

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.type.AnnotatedTypeMetadata

import grails.plugins.Plugin
import grails.plugins.exceptions.PluginException

class PluginConditionalSpec extends Specification {

    @TempDir
    File tempDir

    def 'activates and deactivates a plugin via @ConditionalOnProperty'() {
        given:
        def pluginClass = parsePlugin('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty

            @GrailsPluginDescriptor
            @ConditionalOnProperty(name = 'my.feature.enabled', havingValue = 'true')
            class PropertyGatedGrailsPlugin extends Plugin {}
        ''')
        def enabledEnv = new StandardEnvironment()
        enabledEnv.propertySources.addFirst(new MapPropertySource('test', ['my.feature.enabled': 'true']))
        def disabledEnv = new StandardEnvironment()

        when:
        def enabledDiscovery = discoverDirect(enabledEnv, pluginClass)
        def disabledDiscovery = discoverDirect(disabledEnv, pluginClass)

        then:
        enabledDiscovery.pluginsInTopologicalOrder*.name == ['propertyGated']
        disabledDiscovery.pluginsInTopologicalOrder.isEmpty()
    }

    def 'activates a plugin only when its @Profile is active'() {
        given:
        def pluginClass = parsePlugin('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.context.annotation.Profile

            @GrailsPluginDescriptor
            @Profile('cloud')
            class CloudProfileGrailsPlugin extends Plugin {}
        ''')
        def activeEnv = new StandardEnvironment()
        activeEnv.setActiveProfiles('cloud')
        def inactiveEnv = new StandardEnvironment()

        when:
        def activeDiscovery = discoverDirect(activeEnv, pluginClass)
        def inactiveDiscovery = discoverDirect(inactiveEnv, pluginClass)

        then:
        activeDiscovery.pluginsInTopologicalOrder*.name == ['cloudProfile']
        inactiveDiscovery.pluginsInTopologicalOrder.isEmpty()
    }

    def 'supports @ConditionalOnClass, @ConditionalOnMissingClass, @ConditionalOnResource, @ConditionalOnExpression, and custom @Conditional'() {
        given:
        def gcl = new GroovyClassLoader(Plugin.classLoader)
        def presentClass = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnClass

            @GrailsPluginDescriptor
            @ConditionalOnClass(String)
            class PresentClassGrailsPlugin extends Plugin {}
        ''')
        def missingClass = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass

            @GrailsPluginDescriptor
            @ConditionalOnMissingClass('com.example.NonExistentOptionalLibrary')
            class MissingClassGrailsPlugin extends Plugin {}
        ''')
        def absentClassGuard = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnClass

            @GrailsPluginDescriptor
            @ConditionalOnClass(name = 'com.example.NonExistentOptionalLibrary')
            class AbsentClassGuardGrailsPlugin extends Plugin {}
        ''')
        def resourceGated = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnResource

            @GrailsPluginDescriptor
            @ConditionalOnResource(resources = 'classpath:META-INF/spring.factories')
            class ResourceGatedGrailsPlugin extends Plugin {}
        ''')
        def expressionGated = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression

            @GrailsPluginDescriptor
            @ConditionalOnExpression('\\\'${custom.mode:slow}\\\' == \\\'fast\\\'')
            class ExpressionGatedGrailsPlugin extends Plugin {}
        ''')
        def customCondition = gcl.parseClass("""
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.context.annotation.Conditional

            @GrailsPluginDescriptor
            @Conditional(${FastModeCondition.name})
            class CustomConditionGrailsPlugin extends Plugin {}
        """)

        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('test', ['custom.mode': 'fast']))

        when:
        def discovery = discoverDirect(
                env,
                presentClass,
                missingClass,
                absentClassGuard,
                resourceGated,
                expressionGated,
                customCondition
        )

        then:
        discovery.pluginsInTopologicalOrder*.name == [
                'customCondition',
                'expressionGated',
                'missingClass',
                'presentClass',
                'resourceGated'
        ]

        cleanup:
        gcl.close()
    }

    def 'evaluates @ConditionalOnClass on bytecode without loading a plugin that references a missing optional dependency'() {
        given: 'an optional library compiled in its own directory'
        File optionalDir = new File(tempDir, 'optional')
        File optionalSrc = new File(tempDir, 'src-optional/com/example/OptionalDep.groovy')
        optionalSrc.parentFile.mkdirs()
        optionalSrc.text = 'package com.example\nclass OptionalDep {}\n'
        compileGroovy(optionalDir, [optionalSrc], [])

        and: 'a plugin class whose field/method signatures reference OptionalDep, guarded by @ConditionalOnClass'
        File pluginDir = new File(tempDir, 'plugin')
        File pluginSrc = new File(tempDir, 'src-plugin/com/example/OptionalDepGrailsPlugin.groovy')
        pluginSrc.parentFile.mkdirs()
        pluginSrc.text = '''
            package com.example
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnClass

            @GrailsPluginDescriptor
            @ConditionalOnClass(name = 'com.example.OptionalDep')
            class OptionalDepGrailsPlugin extends Plugin {
                OptionalDep helper(OptionalDep input) { input }
            }
        '''
        compileGroovy(pluginDir, [pluginSrc], [optionalDir])

        and: 'a runtime classloader with the plugin classes ONLY (OptionalDep absent) and one with both'
        def withoutOptional = new URLClassLoader([pluginDir.toURI().toURL()] as URL[], Plugin.classLoader)
        def withOptional = new URLClassLoader([pluginDir.toURI().toURL(), optionalDir.toURI().toURL()] as URL[], Plugin.classLoader)

        when: 'discovery runs without OptionalDep on the classpath'
        def withoutPlugins = withContextClassLoader(withoutOptional) {
            def discovery = new DefaultPluginDiscovery()
            discovery.setClasspathPluginsRequired(false)
            discovery.init(new StandardEnvironment())
            discovery.pluginsInTopologicalOrder*.name
        }

        and: 'discovery runs with OptionalDep on the classpath'
        def withPlugins = withContextClassLoader(withOptional) {
            def discovery = new DefaultPluginDiscovery()
            discovery.setClasspathPluginsRequired(false)
            discovery.init(new StandardEnvironment())
            discovery.pluginsInTopologicalOrder*.name
        }

        then: 'without OptionalDep the plugin is cleanly skipped without LinkageError; with it the plugin loads'
        !withoutPlugins.contains('optionalDep')
        withPlugins.contains('optionalDep')

        cleanup:
        withoutOptional?.close()
        withOptional?.close()
    }

    def 'reports a clear dependency failure when a required plugin is disabled by @Conditional'() {
        given:
        def gcl = new GroovyClassLoader(Plugin.classLoader)
        def gated = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty

            @GrailsPluginDescriptor
            @ConditionalOnProperty(name = 'my.feature.enabled', havingValue = 'true')
            class PropertyGatedGrailsPlugin extends Plugin {}
        ''')
        def dependent = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(dependsOn = ['propertyGated'])
            class DependentOnPropertyGatedGrailsPlugin extends Plugin {}
        ''')

        when:
        discoverDirect(new StandardEnvironment(), gated, dependent)

        then:
        def e = thrown(PluginException)
        e.message.contains('dependentOnPropertyGated')
        e.message.contains('propertyGated')
        e.message.contains('@Conditional')

        cleanup:
        gcl.close()
    }

    def 'rejects composed bean-level REGISTER_BEAN conditions at discovery time with a clear error'() {
        given:
        def composed = parsePlugin("""
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @${CustomBeanCondition.name}
            class ComposedBeanConditionGrailsPlugin extends Plugin {}
        """)

        when:
        discoverDirect(new StandardEnvironment(), composed)

        then:
        def e = thrown(PluginException)
        e.message.contains('composedBeanCondition')
        e.message.contains('bean-level condition')
        e.message.contains('beans block or @AutoConfiguration')
    }

    def 'GrailsPluginAutoConfigurationFilter suppresses the beans sibling @AutoConfiguration of a @Conditional-disabled plugin'() {
        given: 'a compiled @ConditionalOnProperty plugin with a beans sibling auto-configuration in its own directory'
        File pluginDir = new File(tempDir, 'auto-filter-plugin')
        File pluginSrc = new File(tempDir, 'src-filter/com/example/GatedBeansGrailsPlugin.groovy')
        pluginSrc.parentFile.mkdirs()
        pluginSrc.text = '''
            package com.example
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty

            @GrailsPluginDescriptor
            @ConditionalOnProperty(name = 'my.feature.enabled', havingValue = 'true')
            class GatedBeansGrailsPlugin extends Plugin {}
        '''
        compileGroovy(pluginDir, [pluginSrc], [])
        writeDescriptor(pluginDir, 'gatedBeans', """
            {
                "schemaVersion": 1,
                "name": "gatedBeans",
                "class": "com.example.GatedBeansGrailsPlugin",
                "autoConfiguration": "${GatedBeansSiblingAutoConfiguration.name}"
            }
        """)
        File imports = new File(pluginDir, 'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
        imports.parentFile.mkdirs()
        imports.text = "${GatedBeansSiblingAutoConfiguration.name}\n"

        def loader = new URLClassLoader([pluginDir.toURI().toURL()] as URL[], Plugin.classLoader)

        when: 'a Spring Boot context starts with the property disabled'
        boolean presentWhenDisabled = withContextClassLoader(loader) {
            def env = new StandardEnvironment()
            def discovery = new DefaultPluginDiscovery()
            discovery.setClasspathPluginsRequired(false)
            discovery.init(env)
            def ctx = new AnnotationConfigApplicationContext()
            ctx.classLoader = loader
            ctx.environment = env
            ctx.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
            ctx.register(AutoConfigTestApp)
            try {
                ctx.refresh()
                ctx.containsBean('gatedBeansMarker')
            } finally {
                ctx.close()
            }
        }

        and: 'a Spring Boot context starts with the property enabled'
        boolean presentWhenEnabled = withContextClassLoader(loader) {
            def env = new StandardEnvironment()
            env.propertySources.addFirst(new MapPropertySource('test', ['my.feature.enabled': 'true']))
            def discovery = new DefaultPluginDiscovery()
            discovery.setClasspathPluginsRequired(false)
            discovery.init(env)
            def ctx = new AnnotationConfigApplicationContext()
            ctx.classLoader = loader
            ctx.environment = env
            ctx.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
            ctx.register(AutoConfigTestApp)
            try {
                ctx.refresh()
                ctx.containsBean('gatedBeansMarker')
            } finally {
                ctx.close()
            }
        }

        then:
        !presentWhenDisabled
        presentWhenEnabled

        cleanup:
        loader?.close()
    }

    def 'a plugin with both a compiled beans block and @ConditionalOnProperty deactivates BOTH the plugin and its generated sibling'() {
        given: 'a real compiled plugin declaring both @ConditionalOnProperty and a beans block'
        File pluginDir = new File(tempDir, 'compiled-gated-beans')
        File pluginSrc = new File(tempDir, 'src-compiled-gated/com/example/RealGatedGrailsPlugin.groovy')
        pluginSrc.parentFile.mkdirs()
        pluginSrc.text = '''
            package com.example
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.AutoConfiguration
            import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty

            @AutoConfiguration
            @GrailsPluginDescriptor
            @ConditionalOnProperty(name = 'real.gated.enabled', havingValue = 'true')
            class RealGatedGrailsPlugin extends Plugin {
                def beans = {
                    bean('realGatedBean', String) { 'real-active' }
                }
            }
        '''
        compileGroovy(pluginDir, [pluginSrc], [])
        def loader = new URLClassLoader([pluginDir.toURI().toURL()] as URL[], Plugin.classLoader)

        when: 'evaluated with property absent'
        def disabledResult = withContextClassLoader(loader) {
            def env = new StandardEnvironment()
            def discovery = new DefaultPluginDiscovery()
            discovery.setClasspathPluginsRequired(false)
            discovery.init(env)
            def ctx = new AnnotationConfigApplicationContext()
            ctx.classLoader = loader
            ctx.environment = env
            ctx.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
            ctx.register(AutoConfigTestApp)
            try {
                ctx.refresh()
                [plugins: discovery.pluginsInTopologicalOrder*.name, hasBean: ctx.containsBean('realGatedBean')]
            } finally {
                ctx.close()
            }
        }

        and: 'evaluated with property enabled'
        def enabledResult = withContextClassLoader(loader) {
            def env = new StandardEnvironment()
            env.propertySources.addFirst(new MapPropertySource('test', ['real.gated.enabled': 'true']))
            def discovery = new DefaultPluginDiscovery()
            discovery.setClasspathPluginsRequired(false)
            discovery.init(env)
            def ctx = new AnnotationConfigApplicationContext()
            ctx.classLoader = loader
            ctx.environment = env
            ctx.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
            ctx.register(AutoConfigTestApp)
            try {
                ctx.refresh()
                [plugins: discovery.pluginsInTopologicalOrder*.name, hasBean: ctx.containsBean('realGatedBean')]
            } finally {
                ctx.close()
            }
        }

        then: 'when disabled, neither the plugin nor its generated auto-configuration bean loads'
        !disabledResult.plugins.contains('realGated')
        !disabledResult.hasBean

        and: 'when enabled, both the plugin and its generated auto-configuration bean load'
        enabledResult.plugins.contains('realGated')
        enabledResult.hasBean

        cleanup:
        loader?.close()
    }

    def 'excludes sibling auto-configurations for filtered, environment-excluded, and evicted plugins'() {
        given: 'three compiled plugins with beans blocks: one excluded by filter, one by environment, one evicted'
        File pluginDir = new File(tempDir, 'inactive-siblings')
        File filteredSrc = new File(tempDir, 'src-inactive/com/example/FilteredBeansGrailsPlugin.groovy')
        File envSrc = new File(tempDir, 'src-inactive/com/example/EnvExcludedBeansGrailsPlugin.groovy')
        File evictedSrc = new File(tempDir, 'src-inactive/com/example/EvictedBeansGrailsPlugin.groovy')
        File evictorSrc = new File(tempDir, 'src-inactive/com/example/EvictorBeansGrailsPlugin.groovy')
        [filteredSrc, envSrc, evictedSrc, evictorSrc].each { it.parentFile.mkdirs() }

        filteredSrc.text = '''
            package com.example
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @AutoConfiguration
            @GrailsPluginDescriptor
            class FilteredBeansGrailsPlugin extends Plugin {
                def beans = { bean('filteredPluginBean', String) { 'filtered' } }
            }
        '''
        envSrc.text = """
            package com.example
            import grails.compiler.beans.ConditionalOnGrailsEnv
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @AutoConfiguration
            @GrailsPluginDescriptor
            @ConditionalOnGrailsEnv(exclude = ['${grails.util.Environment.current.name}'])
            class EnvExcludedBeansGrailsPlugin extends Plugin {
                def beans = { bean('envExcludedPluginBean', String) { 'env' } }
            }
        """
        evictedSrc.text = '''
            package com.example
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @AutoConfiguration
            @GrailsPluginDescriptor
            class EvictedBeansGrailsPlugin extends Plugin {
                def beans = { bean('evictedPluginBean', String) { 'evicted' } }
            }
        '''
        evictorSrc.text = '''
            package com.example
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.AutoConfiguration

            @AutoConfiguration
            @GrailsPluginDescriptor(evict = ['evictedBeans'])
            class EvictorBeansGrailsPlugin extends Plugin {
                def beans = { bean('evictorPluginBean', String) { 'evictor' } }
            }
        '''
        compileGroovy(pluginDir, [filteredSrc, envSrc, evictedSrc, evictorSrc], [])
        def loader = new URLClassLoader([pluginDir.toURI().toURL()] as URL[], Plugin.classLoader)

        when: 'a context starts with filteredBeans excluded via grails.plugin.excludes'
        def result = withContextClassLoader(loader) {
            def env = new StandardEnvironment()
            env.propertySources.addFirst(new MapPropertySource('test', ['grails.plugin.excludes': 'filteredBeans']))
            def discovery = new DefaultPluginDiscovery()
            discovery.setClasspathPluginsRequired(false)
            discovery.init(env)
            def ctx = new AnnotationConfigApplicationContext()
            ctx.classLoader = loader
            ctx.environment = env
            ctx.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
            ctx.register(AutoConfigTestApp)
            try {
                ctx.refresh()
                [
                        excludedAutoConfigs: discovery.excludedAutoConfigurations,
                        hasFiltered        : ctx.containsBean('filteredPluginBean'),
                        hasEnvExcluded     : ctx.containsBean('envExcludedPluginBean'),
                        hasEvicted         : ctx.containsBean('evictedPluginBean'),
                        hasEvictor         : ctx.containsBean('evictorPluginBean')
                ]
            } finally {
                ctx.close()
            }
        }

        then: 'none of the inactive plugins register their sibling beans, while the active evictor does'
        !result.hasFiltered
        !result.hasEnvExcluded
        !result.hasEvicted
        result.hasEvictor
        result.excludedAutoConfigs.containsAll([
                'com.example.FilteredBeansAutoConfiguration',
                'com.example.EnvExcludedBeansAutoConfiguration',
                'com.example.EvictedBeansAutoConfiguration'
        ])

        cleanup:
        loader?.close()
    }

    private static Class<?> parsePlugin(String source) {
        new GroovyClassLoader(Plugin.classLoader).parseClass(source)
    }

    private static DefaultPluginDiscovery discoverDirect(StandardEnvironment env, Class<?>... pluginClasses) {
        def discovery = new DefaultPluginDiscovery(pluginClasses)
        discovery.setLoadPluginsFromClasspath(false)
        discovery.init(env)
        discovery
    }

    private static <T> T withContextClassLoader(ClassLoader loader, Closure<T> action) {
        ClassLoader previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader
        try {
            return action.call()
        } finally {
            Thread.currentThread().contextClassLoader = previous
        }
    }

    private static void writeDescriptor(File root, String name, String content) {
        File imports = new File(root, PluginUtils.PLUGINS_IMPORTS_PATH)
        imports.parentFile.mkdirs()
        imports.setText("${name}\n", 'UTF-8')
        File descriptor = new File(root, PluginUtils.getPluginDescriptorPath(name))
        descriptor.parentFile.mkdirs()
        descriptor.setText(content.stripIndent(), 'UTF-8')
    }

    private static void compileGroovy(File outputDir, List<File> sources, List<File> extraClasspath) {
        outputDir.mkdirs()
        CompilerConfiguration config = new CompilerConfiguration()
        config.targetDirectory = outputDir
        GroovyClassLoader gcl = new GroovyClassLoader(Plugin.classLoader)
        extraClasspath.each { gcl.addURL(it.toURI().toURL()) }
        try {
            CompilationUnit unit = new CompilationUnit(config, null, gcl)
            sources.each { unit.addSource(it) }
            unit.compile()
        } finally {
            gcl.close()
        }
    }

    static class FastModeCondition implements Condition {
        @Override
        boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            'fast' == context.environment.getProperty('custom.mode')
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @ConditionalOnBean(String)
    @interface CustomBeanCondition {}

    @AutoConfiguration
    static class GatedBeansSiblingAutoConfiguration {
        @Bean
        String gatedBeansMarker() {
            'active'
        }
    }

    @Configuration
    @EnableAutoConfiguration
    static class AutoConfigTestApp {}
}
