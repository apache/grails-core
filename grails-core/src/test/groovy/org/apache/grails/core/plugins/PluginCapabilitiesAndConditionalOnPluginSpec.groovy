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
package org.apache.grails.core.plugins

import spock.lang.Specification

import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.StandardEnvironment

import grails.core.DefaultGrailsApplication
import grails.plugins.DefaultGrailsPluginManager
import grails.plugins.PluginCapabilities
import grails.plugins.condition.ConditionalOnMissingPlugin
import grails.plugins.condition.ConditionalOnPlugin
import grails.plugins.exceptions.PluginException
import org.grails.plugins.CoreGrailsPlugin

/**
 * Verifies plugin capability contracts ({@code provides}/{@code requires}/{@code capability:} ordering)
 * and {@link ConditionalOnPlugin} / {@link ConditionalOnMissingPlugin} on both {@code Plugin} classes
 * and Spring {@code @Bean} methods.
 */
class PluginCapabilitiesAndConditionalOnPluginSpec extends Specification {

    def 'provides and requires satisfy capability dependencies and order consumers after providers'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def consumer = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['gorm'])
            class AuditCapGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def provider = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['gorm', 'datastore'])
            class MongoCapGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def afterCap = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(after = ['capability:gorm'])
            class AfterGormCapGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def beforeCap = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(before = ['capability:gorm'])
            class BeforeGormCapGrailsPlugin extends grails.plugins.Plugin {}
        ''')

        when:
        def discovery = directDiscovery(consumer, afterCap, provider, beforeCap)
        discovery.init(new StandardEnvironment())
        def order = discovery.pluginsInTopologicalOrder*.name

        then: 'beforeCap < provider < consumer & afterCap'
        order.indexOf('beforeGormCap') < order.indexOf('mongoCap')
        order.indexOf('mongoCap') < order.indexOf('auditCap')
        order.indexOf('mongoCap') < order.indexOf('afterGormCap')
        discovery.hasCapability('gorm')
        discovery.hasCapability('datastore')
        !discovery.hasCapability('search')
        discovery.findPluginsProviding('gorm')*.name == ['mongoCap']

        when: 'queried through GrailsPluginManager'
        def app = new DefaultGrailsApplication()
        def manager = new DefaultGrailsPluginManager(app, discovery)
        manager.loadPlugins()

        then:
        manager.hasCapability('gorm')
        manager.getPluginsProviding('gorm')*.name == ['mongoCap']

        cleanup:
        gcl.close()
    }

    def 'missing required capability fails discovery with a clear error'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def needy = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['search-engine'])
            class SearchConsumerGrailsPlugin extends grails.plugins.Plugin {}
        ''')

        when:
        directDiscovery(needy).init(new StandardEnvironment())

        then:
        PluginException e = thrown()
        e.message.contains('searchConsumer')
        e.message.contains('required capability [search-engine] is not provided by any active plugin')

        cleanup:
        gcl.close()
    }

    def '@ConditionalOnPlugin and @ConditionalOnMissingPlugin gate Plugin classes during discovery'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def base = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['web'])
            class BaseWebGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def needsBase = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(after = ['baseWeb'])
            @grails.plugins.condition.ConditionalOnPlugin('baseWeb')
            class WebAddonGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def needsWebCap = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.plugins.condition.ConditionalOnPlugin(capabilities = ['web'])
            class WebCapAddonGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def needsAbsent = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.plugins.condition.ConditionalOnPlugin('notInstalled')
            class AbsentAddonGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def fallbackWhenNoCache = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.plugins.condition.ConditionalOnMissingPlugin(capabilities = ['cache'])
            class DefaultCacheFallbackGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def skippedWhenWebPresent = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.plugins.condition.ConditionalOnMissingPlugin('baseWeb')
            class NonWebFallbackGrailsPlugin extends grails.plugins.Plugin {}
        ''')

        when:
        def discovery = directDiscovery(base, needsBase, needsWebCap, needsAbsent, fallbackWhenNoCache, skippedWhenWebPresent)
        discovery.init(new StandardEnvironment())
        def active = discovery.pluginsInTopologicalOrder*.name

        then:
        active.contains('baseWeb')
        active.contains('webAddon')
        active.contains('webCapAddon')
        active.contains('defaultCacheFallback')
        !active.contains('absentAddon')
        !active.contains('nonWebFallback')

        cleanup:
        gcl.close()
    }

    def '@ConditionalOnPlugin and @ConditionalOnMissingPlugin gate Spring @Bean methods'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def gorm = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['gorm'])
            class GormProviderGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        def discovery = directDiscovery(gorm)
        discovery.init(new StandardEnvironment())

        when:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        ctx.register(PluginConditionalBeansConfig)
        ctx.refresh()

        then:
        ctx.containsBean('gormOnlyBean')
        ctx.containsBean('gormCapabilityBean')
        ctx.containsBean('noSecurityFallbackBean')
        !ctx.containsBean('missingPluginBean')
        !ctx.containsBean('whenNoGormBean')

        cleanup:
        ctx?.close()
        gcl.close()
    }

    def 'CoreGrailsPlugin provides the canonical core capability and all PluginCapabilities constants are unique kebab-case'() {
        when:
        def discovery = directDiscovery(CoreGrailsPlugin)
        discovery.init(new StandardEnvironment())
        def values = PluginCapabilities.declaredFields
                .findAll { it.type == String && java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name != 'CAPABILITY_PREFIX' }
                .collect { (String) it.get(null) }

        then:
        PluginCapabilities.CAPABILITY_PREFIX == 'capability:'
        discovery.hasCapability(PluginCapabilities.CORE)
        discovery.findPluginsProviding(PluginCapabilities.CORE)*.name == ['core']
        !values.isEmpty()
        values.every { it ==~ /[a-z0-9]+(-[a-z0-9]+)*/ }
        values.size() == values.toSet().size()
    }

    def 'chained @ConditionalOnMissingPlugin and @ConditionalOnPlugin converge to the same result regardless of classpath order'() {
        given: 'a falls back when b is missing, while b requires a plugin that is not installed'
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def pluginA = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnMissingPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @ConditionalOnMissingPlugin('beta')
            class AlphaGrailsPlugin extends Plugin {}
        ''')
        def pluginB = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @ConditionalOnPlugin('notInstalled')
            class BetaGrailsPlugin extends Plugin {}
        ''')

        when: 'discovered with alpha first, then beta first'
        def alphaFirst = directDiscovery(pluginA, pluginB)
        alphaFirst.init(new StandardEnvironment())
        def betaFirst = directDiscovery(pluginB, pluginA)
        betaFirst.init(new StandardEnvironment())

        then: 'alpha loads and beta is excluded in both orders'
        alphaFirst.pluginsInTopologicalOrder*.name == ['alpha']
        betaFirst.pluginsInTopologicalOrder*.name == ['alpha']

        cleanup:
        gcl.close()
    }

    def 'oscillating @ConditionalOnMissingPlugin cycle fails fast with PluginException'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def pluginA = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnMissingPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @ConditionalOnMissingPlugin('cycleBeta')
            class CycleAlphaGrailsPlugin extends Plugin {}
        ''')
        def pluginB = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnMissingPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @ConditionalOnMissingPlugin('cycleAlpha')
            class CycleBetaGrailsPlugin extends Plugin {}
        ''')
        def discovery = directDiscovery(pluginA, pluginB)

        when:
        discovery.init(new StandardEnvironment())

        then:
        def e = thrown(PluginException)
        e.message.contains('cycleAlpha')
        e.message.contains('cycleBeta')

        cleanup:
        gcl.close()
    }

    def 'evicted plugins are treated as absent by @ConditionalOnPlugin, @ConditionalOnMissingPlugin, and requires'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def target = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(provides = ['custom-cache'])
            class TargetCacheGrailsPlugin extends Plugin {}
        ''')
        def evictor = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(evict = ['targetCache'])
            class EvictingCacheGrailsPlugin extends Plugin {}
        ''')
        def whenMissing = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnMissingPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @ConditionalOnMissingPlugin('targetCache')
            class FallbackAfterEvictGrailsPlugin extends Plugin {}
        ''')
        def whenPresent = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @ConditionalOnPlugin('targetCache')
            class ExtensionForTargetGrailsPlugin extends Plugin {}
        ''')
        def consumer = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(requires = ['custom-cache'])
            class CacheConsumerGrailsPlugin extends Plugin {}
        ''')

        when: 'targetCache is evicted without any capability consumer'
        def discovery = directDiscovery(whenMissing, target, evictor, whenPresent)
        discovery.init(new StandardEnvironment())

        then: 'fallback activates and target extension is excluded'
        discovery.pluginsInTopologicalOrder*.name == ['evictingCache', 'fallbackAfterEvict']

        when: 'a plugin requires the capability of the evicted provider'
        def failing = directDiscovery(target, evictor, consumer)
        failing.init(new StandardEnvironment())

        then: 'discovery fails because no active plugin provides custom-cache'
        def e = thrown(PluginException)
        e.message.contains('custom-cache')

        cleanup:
        gcl.close()
    }

    def 'evicting plugin that becomes inactive via @ConditionalOnPlugin on its own eviction target fails fast'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def victim = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            class VictimTargetGrailsPlugin extends Plugin {}
        ''')
        def evictor = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(evict = ['victimTarget'])
            @ConditionalOnPlugin('victimTarget')
            class SelfNegatingEvictorGrailsPlugin extends Plugin {}
        ''')
        def discovery = directDiscovery(victim, evictor)

        when:
        discovery.init(new StandardEnvironment())

        then:
        def e = thrown(PluginException)
        e.message.contains('selfNegatingEvictor')
        e.message.contains('Circular')

        cleanup:
        gcl.close()
    }

    def 'evicting plugin that becomes inactive transitively through @ConditionalOnMissingPlugin fails fast'() {
        given:
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def target = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            class TransitiveTargetGrailsPlugin extends Plugin {}
        ''')
        def fallback = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnMissingPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            @ConditionalOnMissingPlugin('transitiveTarget')
            class TransitiveFallbackGrailsPlugin extends Plugin {}
        ''')
        def evictor = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.condition.ConditionalOnMissingPlugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(evict = ['transitiveTarget'])
            @ConditionalOnMissingPlugin('transitiveFallback')
            class TransitiveEvictorGrailsPlugin extends Plugin {}
        ''')
        def discovery = directDiscovery(target, fallback, evictor)

        when:
        discovery.init(new StandardEnvironment())

        then:
        def e = thrown(PluginException)
        e.message.contains('transitiveEvictor')
        e.message.contains('Circular')

        cleanup:
        gcl.close()
    }

    private static DefaultPluginDiscovery directDiscovery(Class<?>... classes) {
        new DefaultPluginDiscovery(classes).tap {
            loadPluginsFromClasspath = false
        }
    }

    @Configuration
    static class PluginConditionalBeansConfig {

        @Bean
        @ConditionalOnPlugin('gormProvider')
        String gormOnlyBean() { 'gorm-plugin' }

        @Bean
        @ConditionalOnPlugin(capabilities = 'gorm')
        String gormCapabilityBean() { 'gorm-cap' }

        @Bean
        @ConditionalOnPlugin('nonExistentPlugin')
        String missingPluginBean() { 'missing' }

        @Bean
        @ConditionalOnMissingPlugin('springSecurityCore')
        String noSecurityFallbackBean() { 'fallback' }

        @Bean
        @ConditionalOnMissingPlugin(capabilities = 'gorm')
        String whenNoGormBean() { 'no-gorm' }
    }
}
