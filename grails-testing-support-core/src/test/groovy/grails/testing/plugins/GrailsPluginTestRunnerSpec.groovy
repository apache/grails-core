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
package grails.testing.plugins

import spock.lang.Specification

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.context.annotation.Bean

import grails.plugins.exceptions.PluginException
import grails.util.Environment

class GrailsPluginTestRunnerSpec extends Specification {

    static class OptionalExternalMarker {
    }

    @AutoConfiguration
    static class RunnerAutoConfig {
        @Bean
        String autoConfiguredGreeting() {
            'hello-from-autoconfig'
        }
    }

    private final GrailsPluginTestRunner baseRunner = new GrailsPluginTestRunner()

    void 'runs plugins in topological order with capabilities, registrars, autoConfigurations, and ConditionEvaluationReport'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> providerPlugin = gcl.parseClass("""
            import org.springframework.beans.factory.BeanRegistrar
            @grails.plugins.metadata.GrailsPluginDescriptor(
                provides = ['search'],
                autoConfigurations = [${RunnerAutoConfig.name}])
            class SearchProviderGrailsPlugin extends grails.plugins.Plugin {
                @Override
                BeanRegistrar beanRegistrar() {
                    return { registry, env ->
                        registry.registerBean('searchEngine', String, { spec -> spec.supplier { 'lucene' } })
                    } as BeanRegistrar
                }
            }
        """)
        Class<?> consumerPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['search'])
            class SearchAuditGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> propGatedPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
                name = 'runner.extra.enabled', havingValue = 'true')
            class ExtraFeatureGrailsPlugin extends grails.plugins.Plugin {}
        ''')

        def runner = baseRunner.withPlugins(consumerPlugin, providerPlugin, propGatedPlugin)

        expect: 'without property, extraFeature is excluded and active plugins run in order'
        runner.run { ctx ->
            assert ctx.hasStarted()
            assert ctx.pluginNames == ['searchProvider', 'searchAudit']
            assert ctx.hasPlugin('searchProvider')
            assert !ctx.hasPlugin('extraFeature')
            assert ctx.hasCapability('search')
            assert ctx.getPluginsProviding('search')*.name == ['searchProvider']
            assert ctx.containsBean('searchEngine')
            assert ctx.getBean('searchEngine', String) == 'lucene'
            assert ctx.getBean('autoConfiguredGreeting', String) == 'hello-from-autoconfig'
            assert ctx.excludedPlugins*.name() == ['extraFeature']
            assert ctx.conditionEvaluationReport.conditionAndOutcomesBySource[providerPlugin.name].fullMatch
            assert !ctx.conditionEvaluationReport.conditionAndOutcomesBySource[propGatedPlugin.name].fullMatch
        }

        and: 'with property enabled, immutable runner activates extraFeature without mutating base runner'
        runner.withPropertyValues('runner.extra.enabled=true').run { ctx ->
            assert ctx.hasStarted()
            assert ctx.hasPlugin('extraFeature')
            assert ctx.excludedPlugins.isEmpty()
        }

        cleanup:
        gcl.close()
    }

    void 'supports withEnvironment, withFilteredClasses, and @ConditionalOnPlugin'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> devOnlyPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.compiler.beans.ConditionalOnGrailsEnv('development')
            class DevToolsRunnerGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> classGatedPlugin = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor
            @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(${OptionalExternalMarker.name})
            class OptionalClassRunnerGrailsPlugin extends grails.plugins.Plugin {}
        """)
        Class<?> pluginGatedPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.plugins.condition.ConditionalOnPlugin('optionalClassRunner')
            class DependentOnOptionalGrailsPlugin extends grails.plugins.Plugin {}
        ''')

        def runner = baseRunner.withPlugins(devOnlyPlugin, classGatedPlugin, pluginGatedPlugin)
        Environment envBefore = Environment.current

        expect: 'development environment enables devOnly and present class enables optional + dependent'
        runner.withEnvironment(Environment.DEVELOPMENT).run { ctx ->
            assert ctx.hasStarted()
            assert ctx.hasPlugin('devToolsRunner')
            assert ctx.hasPlugin('optionalClassRunner')
            assert ctx.hasPlugin('dependentOnOptional')
        }

        and: 'production environment excludes devOnly and FilteredClassLoader cascades @ConditionalOnPlugin exclusion'
        runner.withEnvironment(Environment.PRODUCTION)
                .withFilteredClasses(OptionalExternalMarker)
                .run { ctx ->
                    assert ctx.hasStarted()
                    assert !ctx.hasPlugin('devToolsRunner')
                    assert !ctx.hasPlugin('optionalClassRunner')
                    assert !ctx.hasPlugin('dependentOnOptional')
                }

        and: 'original Grails Environment is restored after run'
        Environment.current == envBefore

        cleanup:
        gcl.close()
    }

    void 'captures startup failures and runs shutdown hooks on teardown'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> missingDepPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['nonexistent-cap'])
            class BrokenConsumerGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        List<String> shutdownLog = []
        Class<?> trackingPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class ShutdownTrackingGrailsPlugin extends grails.plugins.Plugin {
                static List<String> log
                @Override
                void onShutdown(grails.plugins.event.PluginShutdownEvent event) {
                    log << event.plugin().name
                }
            }
        ''')
        trackingPlugin.log = shutdownLog

        when: 'a plugin with an unmet capability runs'
        baseRunner.withPlugins(missingDepPlugin).run { ctx ->
            assert !ctx.hasStarted()
            assert ctx.startupFailure instanceof PluginException
            assert ctx.startupFailure.message.contains('nonexistent-cap')
        }

        and: 'a healthy plugin completes run'
        baseRunner.withPlugins(trackingPlugin).run { ctx ->
            assert ctx.hasStarted()
            assert shutdownLog.isEmpty()
        }

        then: 'shutdown hook fired during teardown'
        shutdownLog == ['shutdownTracking']

        cleanup:
        gcl.close()
    }

    void 'grails.plugin.includes pulls in required capability providers and their dependencies'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> basePlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class CatalogSupportGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> providerPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['catalog'], dependsOn = ['catalogSupport'])
            class CatalogProviderRunnerGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> consumerPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['catalog'])
            class CatalogConsumerRunnerGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> extraPlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class UnselectedRunnerGrailsPlugin extends grails.plugins.Plugin {}
        ''')

        expect:
        baseRunner.withPlugins(consumerPlugin, providerPlugin, basePlugin, extraPlugin)
                .withPropertyValues('grails.plugin.includes=catalogConsumerRunner')
                .run { ctx ->
                    assert ctx.hasStarted()
                    assert ctx.pluginNames == ['catalogSupport', 'catalogProviderRunner', 'catalogConsumerRunner']
                    assert !ctx.hasPlugin('unselectedRunner')
                }

        cleanup:
        gcl.close()
    }

    void 'compiled plugin with a generated beans block registers its beans in both direct and classpath modes'() {
        given: 'a compiled plugin declaring a beans block whose descriptor records its generated auto-configuration'
        File root = File.createTempDir('beans-probe', '')
        def configuration = new org.codehaus.groovy.control.CompilerConfiguration(targetDirectory: root)
        def unit = new org.codehaus.groovy.control.CompilationUnit(
                configuration, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource('BeansProbe.groovy', '''
            package demo
            @grails.compiler.beans.GrailsBeans
            @org.springframework.boot.autoconfigure.AutoConfiguration
            @grails.plugins.metadata.GrailsPluginDescriptor
            class BeansProbe extends grails.plugins.Plugin {
                def beans = {
                    bean('greeting', String) { 'hello-from-beans-block' }
                }
            }
        ''')
        unit.compile()
        URLClassLoader loader = new URLClassLoader([root.toURI().toURL()] as URL[], getClass().classLoader)
        Class<?> beansProbe = loader.loadClass('demo.BeansProbe')

        expect: 'direct plugin registration loads the compiled descriptor and registers its generated beans'
        baseRunner.withClassLoader(loader)
                .withPlugins(beansProbe)
                .run { ctx ->
                    assert ctx.hasStarted()
                    assert ctx.hasPlugin('beansProbe')
                    assert ctx.containsBean('greeting')
                    assert ctx.getBean('greeting', String) == 'hello-from-beans-block'
                }

        and: 'classpath discovery with grails.plugin.includes registers the same generated beans'
        baseRunner.withClassLoader(loader)
                .withClasspathPlugins(true)
                .withPropertyValues('grails.plugin.includes=beansProbe')
                .run { ctx ->
                    assert ctx.hasStarted()
                    assert ctx.hasPlugin('beansProbe')
                    assert ctx.containsBean('greeting')
                    assert ctx.getBean('greeting', String) == 'hello-from-beans-block'
                }

        cleanup:
        loader?.close()
        root.deleteDir()
    }

    static class FirstWinnerBean {
    }

    static class SecondWinnerBean {
    }

    static class HighestPrecedenceWinnerPostProcessor
            implements org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor,
                    org.springframework.core.PriorityOrdered {

        private final Class<?> beanType

        HighestPrecedenceWinnerPostProcessor(Class<?> beanType) {
            this.beanType = beanType
        }

        @Override
        int getOrder() {
            org.springframework.core.Ordered.HIGHEST_PRECEDENCE
        }

        @Override
        void postProcessBeanDefinitionRegistry(org.springframework.beans.factory.support.BeanDefinitionRegistry registry) {
            registry.registerBeanDefinition('winner',
                    new org.springframework.beans.factory.support.RootBeanDefinition(beanType))
        }

        @Override
        void postProcessBeanFactory(org.springframework.beans.factory.config.ConfigurableListableBeanFactory beanFactory) {
        }
    }

    void 'later plugin direct registration wins over earlier plugin PriorityOrdered registry post-processor, matching application startup'() {
        given: 'first installs a HIGHEST_PRECEDENCE post-processor defining winner, and second (after first) registers winner directly'
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> firstPlugin = gcl.parseClass("""
            import org.springframework.beans.factory.BeanRegistrar
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'first')
            class FirstDeferredRunnerGrailsPlugin extends grails.plugins.Plugin {
                @Override
                BeanRegistrar beanRegistrar() {
                    return { registry, env ->
                        registry.registerBean('firstWinnerPostProcessor', ${HighestPrecedenceWinnerPostProcessor.name}) { spec ->
                            spec.infrastructure().supplier {
                                new ${HighestPrecedenceWinnerPostProcessor.name}(${FirstWinnerBean.name})
                            }
                        }
                    } as BeanRegistrar
                }
            }
        """)
        Class<?> secondPlugin = gcl.parseClass("""
            import org.springframework.beans.factory.BeanRegistrar
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'second', after = ['first'])
            class SecondDirectRunnerGrailsPlugin extends grails.plugins.Plugin {
                @Override
                BeanRegistrar beanRegistrar() {
                    return { registry, env ->
                        registry.registerBean('winner', ${SecondWinnerBean.name})
                    } as BeanRegistrar
                }
            }
        """)

        expect: 'GrailsPluginTestRunner picks SecondWinnerBean regardless of plugin registration order'
        baseRunner.withPlugins(firstPlugin, secondPlugin).run { ctx ->
            assert ctx.hasStarted()
            assert ctx.pluginNames == ['first', 'second']
            assert ctx.getBean('winner', Object) instanceof SecondWinnerBean
        }
        baseRunner.withPlugins(secondPlugin, firstPlugin).run { ctx ->
            assert ctx.hasStarted()
            assert ctx.pluginNames == ['first', 'second']
            assert ctx.getBean('winner', Object) instanceof SecondWinnerBean
        }

        and: 'a Grails application context initialized through GrailsPluginLifecycleInitializer picks the same winner'
        def appCtx = new org.springframework.context.annotation.AnnotationConfigApplicationContext()
        try {
            def discovery = new org.apache.grails.core.plugins.DefaultPluginDiscovery(
                    [firstPlugin, secondPlugin] as Class<?>[])
            discovery.loadPluginsFromClasspath = false
            discovery.init(appCtx.environment)
            appCtx.beanFactory.registerSingleton(org.apache.grails.core.plugins.PluginDiscovery.BEAN_NAME, discovery)
            appCtx.beanFactory.registerSingleton(
                    grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                    [AppLifecycleMarker] as Class<?>[])
            new grails.boot.config.GrailsPluginLifecycleInitializer().initialize(appCtx)
            appCtx.refresh()
            assert appCtx.getBean('winner') instanceof SecondWinnerBean
        }
        finally {
            appCtx.close()
            grails.util.Holders.clear()
            Environment.setInitializing(false)
        }

        cleanup:
        gcl.close()
    }

    static class AppLifecycleMarker extends grails.boot.config.GrailsAutoConfiguration {
    }
}
