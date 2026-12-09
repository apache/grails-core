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

import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.support.GenericApplicationContext
import org.springframework.mock.env.MockEnvironment

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.core.DefaultGrailsApplication
import grails.plugins.DefaultGrailsPluginManager
import grails.plugins.GrailsPluginManager
import grails.plugins.Plugin
import grails.plugins.metadata.GrailsPluginDescriptor
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.actuate.GrailsPluginsEndpoint
import org.apache.grails.core.actuate.GrailsPluginsEndpointAutoConfiguration

class GrailsPluginObservabilitySpec extends Specification {

    @AutoConfiguration
    static class ObservabilityAutoConfig {
    }

    @GrailsPluginDescriptor(provides = ['observability-cap'])
    static class ActiveObservabilityGrailsPlugin extends Plugin {
    }

    @GrailsPluginDescriptor(requires = ['observability-cap'],
            autoConfigurations = [ObservabilityAutoConfig])
    static class DependentObservabilityGrailsPlugin extends Plugin {
    }

    @GrailsPluginDescriptor
    @ConditionalOnProperty(name = 'obs.feature.enabled', havingValue = 'true')
    static class ConditionalExcludedGrailsPlugin extends Plugin {
    }

    @GrailsPluginDescriptor(evict = ['evictedTarget'])
    static class EvictingObservabilityGrailsPlugin extends Plugin {
    }

    @GrailsPluginDescriptor
    static class EvictedTargetGrailsPlugin extends Plugin {
    }

    @GrailsPluginDescriptor
    static class FilteredObservabilityGrailsPlugin extends Plugin {
    }

    private static DefaultPluginDiscovery discover(List<Class<?>> pluginClasses, MockEnvironment env = new MockEnvironment()) {
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(env)
        return discovery
    }

    void 'PluginConditionEvaluationReporter records active and excluded plugins in ConditionEvaluationReport'() {
        given:
        MockEnvironment env = new MockEnvironment()
                .withProperty('grails.plugin.excludes', 'filteredObservability')
        DefaultPluginDiscovery discovery = discover([
                ActiveObservabilityGrailsPlugin,
                DependentObservabilityGrailsPlugin,
                ConditionalExcludedGrailsPlugin,
                EvictingObservabilityGrailsPlugin,
                EvictedTargetGrailsPlugin,
                FilteredObservabilityGrailsPlugin
        ], env)
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory()

        when:
        PluginConditionEvaluationReporter.record(beanFactory, discovery)
        ConditionEvaluationReport report = ConditionEvaluationReport.get(beanFactory)
        def outcomes = report.conditionAndOutcomesBySource

        then: 'active plugins are recorded as full matches'
        outcomes[ActiveObservabilityGrailsPlugin.name].fullMatch
        outcomes[ActiveObservabilityGrailsPlugin.name].iterator().next().outcome.message.contains('activeObservability')
        outcomes[DependentObservabilityGrailsPlugin.name].fullMatch

        and: 'excluded plugins are recorded as non-matches with category and reason'
        !outcomes[ConditionalExcludedGrailsPlugin.name].fullMatch
        outcomes[ConditionalExcludedGrailsPlugin.name].iterator().next().outcome.message.contains('conditional')

        !outcomes[EvictedTargetGrailsPlugin.name].fullMatch
        outcomes[EvictedTargetGrailsPlugin.name].iterator().next().outcome.message.contains('evicted')
        outcomes[EvictedTargetGrailsPlugin.name].iterator().next().outcome.message.contains('evictingObservability')

        !outcomes[FilteredObservabilityGrailsPlugin.name].fullMatch
        outcomes[FilteredObservabilityGrailsPlugin.name].iterator().next().outcome.message.contains('filtered')
    }

    void 'GrailsPluginsEndpoint returns active plugins in order, capabilities, and excluded reasons'() {
        given:
        MockEnvironment env = new MockEnvironment()
                .withProperty('grails.plugin.excludes', 'filteredObservability')
        DefaultPluginDiscovery discovery = discover([
                DependentObservabilityGrailsPlugin,
                ActiveObservabilityGrailsPlugin,
                ConditionalExcludedGrailsPlugin,
                FilteredObservabilityGrailsPlugin
        ], env)
        DefaultGrailsApplication app = new DefaultGrailsApplication()
        DefaultGrailsPluginManager pluginManager = new DefaultGrailsPluginManager(app, discovery)
        pluginManager.loadPlugins()
        GrailsPluginsEndpoint endpoint = new GrailsPluginsEndpoint(pluginManager, discovery)

        when:
        GrailsPluginsEndpoint.PluginsReport report = endpoint.plugins()

        then: 'active plugins preserve topological order with metadata'
        report.active()*.name() == ['activeObservability', 'dependentObservability']
        report.active()*.order() == [1, 2]
        report.active()[0].provides() == ['observability-cap']
        report.active()[1].requires() == ['observability-cap']
        report.active()[1].autoConfigurations() == [ObservabilityAutoConfig.name]

        and: 'capabilities map lists providers'
        report.capabilities() == ['observability-cap': ['activeObservability']]

        and: 'excluded plugins capture category and reason'
        report.excluded().size() == 2
        report.excluded().find { it.name() == 'conditionalExcluded' }.category() == 'conditional'
        report.excluded().find { it.name() == 'filteredObservability' }.category() == 'filtered'
    }

    void 'GrailsPluginsEndpointAutoConfiguration registers endpoint when GrailsPluginManager is present'() {
        given:
        DefaultPluginDiscovery discovery = discover([ActiveObservabilityGrailsPlugin])
        DefaultGrailsApplication app = new DefaultGrailsApplication()
        DefaultGrailsPluginManager pluginManager = new DefaultGrailsPluginManager(app, discovery)
        pluginManager.loadPlugins()

        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(GrailsPluginsEndpointAutoConfiguration))
                .withPropertyValues('management.endpoints.web.exposure.include=grailsplugins')

        expect: 'endpoint is registered when pluginManager bean is present'
        runner.withBean(GrailsPluginManager, { pluginManager })
                .withBean(PluginDiscovery, { discovery })
                .run { context ->
                    assert context.containsBean('grailsPluginsEndpoint')
                    GrailsPluginsEndpoint ep = context.getBean(GrailsPluginsEndpoint)
                    assert ep.plugins().active()*.name() == ['activeObservability']
                }

        and: 'endpoint backs off when GrailsPluginManager bean is absent'
        runner.run { context ->
            assert !context.containsBean('grailsPluginsEndpoint')
        }
    }

    void 'GrailsEarlyPluginRegistrationPostProcessor records ApplicationStartup steps and condition report'() {
        given:
        DefaultPluginDiscovery discovery = discover([
                ActiveObservabilityGrailsPlugin,
                ConditionalExcludedGrailsPlugin
        ])
        BufferingApplicationStartup startup = new BufferingApplicationStartup(64)

        GenericApplicationContext ctx = new GenericApplicationContext()
        ctx.setApplicationStartup(startup)
        ctx.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        ctx.beanFactory.registerSingleton(
                GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [] as Class<?>[])

        GrailsEarlyPluginRegistrationPostProcessor postProcessor = new GrailsEarlyPluginRegistrationPostProcessor(ctx)

        when:
        postProcessor.postProcessBeanDefinitionRegistry(ctx.beanFactory)

        then: 'ApplicationStartup captured plugin load and registrar steps'
        def stepNames = startup.bufferedTimeline.events.collect { it.startupStep.name }
        stepNames.contains('grails.plugins.load')
        stepNames.contains('grails.plugins.registrars')

        and: 'ConditionEvaluationReport was populated'
        ConditionEvaluationReport report = ConditionEvaluationReport.get(ctx.beanFactory)
        report.conditionAndOutcomesBySource[ActiveObservabilityGrailsPlugin.name].fullMatch
        !report.conditionAndOutcomesBySource[ConditionalExcludedGrailsPlugin.name].fullMatch

        cleanup:
        Environment.setInitializing(false)
        Holders.setPluginManager(null)
        Holders.setGrailsApplication(null)
        Holders.setConfig(null)
        ctx?.close()
    }
}
