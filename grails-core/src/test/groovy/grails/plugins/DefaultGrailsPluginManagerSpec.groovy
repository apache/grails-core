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

import java.nio.file.Path

import ch.qos.logback.classic.Level
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.StandardEnvironment

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.plugins.event.ResourceChangeEvent
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginClassFixtures
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.plugins.PluginInfo
import org.apache.grails.core.plugins.PluginUtils
import org.apache.grails.core.testing.support.LogCapture

/**
 * Test suite for DefaultGrailsPluginManager
 */
class DefaultGrailsPluginManagerSpec extends Specification {

    @TempDir
    Path temp

    def "plugin manager can be created with application and discovery bean"() {
        given:
        def app = Mock(GrailsApplication)
        def discovery = Mock(PluginDiscovery)

        when:
        def manager = new DefaultGrailsPluginManager(app, discovery)

        then:
        manager != null
    }

    def "plugin manager can be created with just application"() {
        given:
        def app = Mock(GrailsApplication)
        def discovery = Mock(PluginDiscovery)

        when:
        def manager = new DefaultGrailsPluginManager(app, discovery)

        then:
        manager != null
    }

    @Unroll
    def "should return #pluginGrailsVersion as plugin grails version"() {
        given:
        def plugin = stubPluginWithGrailsVersion(pluginGrailsVersion)

        when:
        def version = plugin.getGrailsVersionRange()

        then:
        version == pluginGrailsVersion

        where:
        pluginGrailsVersion | _
        '3.3.10 > *'        | _
    }

    @Unroll
    def "it should check that plugin with grailsVersion=#pluginGrailsVersion is compatible with grails #grailsVersion"() {
        given:
        def plugin = stubPluginWithGrailsVersion(pluginGrailsVersion)

        when:
        def compatible = plugin.isGrailsVersionCompatible(grailsVersion)

        then:
        compatible == expectedCompatible

        where:
        grailsVersion    | pluginGrailsVersion        || expectedCompatible
        '1.0'            | '3.3.1 > *'                || false
        '2.5'            | '3.0.1'                    || false
        '3.0.0'          | '3.3.10 > *'               || false
        '3.3.10'         | '4.0.0 > *'                || false
        '4.0.1'          | '3.0.0.BUILD-SNAPSHOT > *' || true
        '4.0.1'          | '4.0.1'                    || true
        '4.0.1'          | '3.0.1'                    || false
        '4.0.1'          | '3.3.1 > *'                || true
        '4.0.1'          | '3.3.10 > *'               || true

        // Milestone, release candidate and snapshot versions on both the application and the plugin (#14058)
        '7.0.0-M2'       | '7.0.0-M1 > *'             || true
        '7.0.0-M1'       | '7.0.0-M2 > *'             || false
        '7.0.0-RC1'      | '7.0.0-M1 > *'             || true
        '7.0.0-M1'       | '7.0.0-RC1 > *'            || false
        '7.0.0'          | '7.0.0-RC1 > *'            || true
        '7.0.0-RC1'      | '7.0.0 > *'                || false
        '7.0.0-SNAPSHOT' | '7.0.0-SNAPSHOT > *'       || true
        '7.0.5-M1'       | '7.0.3 > *'                || true
        '7.0.0-M1'       | '7.0.0-M1'                 || true
        '7.0.0-M2'       | '7.0.0-M1'                 || false
    }

    def "per-plugin loaded messages are DEBUG and a single INFO summary reports the plugin order"() {
        given: 'a discovery bean with two plugins registered in reverse of their order'
        def alphaDir = temp.resolve('alpha')
        def betaDir = temp.resolve('beta')
        PluginClassFixtures.compileVersioned(alphaDir, '1.0.0', 'AlphaProbeGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class AlphaProbeGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        PluginClassFixtures.compileVersioned(betaDir, '2.0.0', 'BetaProbeGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor(after = ['alphaProbe'])
            class BetaProbeGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def loader = PluginClassFixtures.loaderOver(alphaDir, betaDir)
        def alphaClass = loader.loadClass('AlphaProbeGrailsPlugin')
        def betaClass = loader.loadClass('BetaProbeGrailsPlugin')
        def application = new DefaultGrailsApplication(mainContext: new GenericApplicationContext())
        def discovery = new DefaultPluginDiscovery([betaClass, alphaClass] as Class<?>[]).tap {
            loadPluginsFromClasspath = false
        }

        and: 'configure a logback appender to capture log messages'
        def logCapture = new LogCapture(DefaultGrailsPluginManager)

        when:
        discovery.init(new StandardEnvironment())
        def manager = new DefaultGrailsPluginManager(application, discovery).tap {
            loadPlugins()
        }

        then: 'both plugins are loaded'
        with(manager) {
            getGrailsPlugin('alphaProbe') != null
            getGrailsPlugin('betaProbe') != null
        }

        and: 'the per-plugin loaded-successfully messages are not emitted at INFO'
        def loadedEvents = logCapture.events.findAll {
            it.formattedMessage.contains('loaded successfully')
        }
        loadedEvents.size() == 2
        loadedEvents.every { it.level == Level.DEBUG }

        and: 'a single INFO summary line reports the plugins in order'
        def summaryLines = logCapture.events.findAll {
            it.formattedMessage.contains('Grails plugins in order')
        }
        summaryLines.size() == 1
        with(summaryLines[0]) {
            level == Level.INFO
            formattedMessage.contains('Loaded 2 Grails plugins in order: [alphaProbe (1.0.0), betaProbe (2.0.0)]')
        }

        cleanup:
        logCapture.close()
        loader?.close()
    }

    def "getPluginForClass resolves overlapping artefacts deterministically in favor of the later plugin"() {
        given: 'two plugins in topological order that both provide the same artefact class'
        def gcl = new GroovyClassLoader(getClass().classLoader)
        def sharedArtefact = gcl.parseClass('class SharedArtefact {}')
        def earlier = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(providedArtefacts = [${sharedArtefact.name}])
            class EarlierArtefactGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def later = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(after = ['earlierArtefact'], providedArtefacts = [${sharedArtefact.name}])
            class LaterArtefactGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def discovery = new DefaultPluginDiscovery([later, earlier] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(new StandardEnvironment())
        def application = new DefaultGrailsApplication(mainContext: new GenericApplicationContext())
        def pluginManager = new DefaultGrailsPluginManager(application, discovery)
        pluginManager.loadPlugins()

        expect: 'later plugin always wins regardless of registration order'
        pluginManager.getPluginForClass(sharedArtefact).name == 'laterArtefact'

        cleanup:
        gcl.close()
    }

    def "exposes findPlugin, getPluginOrder, capability lookup, observers, startup, and shutdown"() {
        given:
        def gcl = new GroovyClassLoader()
        def providerClass = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.PluginCapabilities
            import grails.plugins.event.PluginShutdownEvent
            import grails.plugins.event.PluginStartupEvent
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(provides = [PluginCapabilities.CACHING])
            class CacheProviderGrailsPlugin extends Plugin {
                boolean started = false
                boolean stopped = false

                @Override
                void onStartup(PluginStartupEvent event) { started = true }

                @Override
                void onShutdown(PluginShutdownEvent event) { stopped = true }
            }
        ''')
        def observerClass = gcl.parseClass('''
            import grails.plugins.Plugin
            import grails.plugins.PluginCapabilities
            import grails.plugins.event.ResourceChangeEvent
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor(requires = [PluginCapabilities.CACHING], observe = ['cacheProvider'])
            class CacheObserverGrailsPlugin extends Plugin {
                List<ResourceChangeEvent> observed = []

                @Override
                void onChange(ResourceChangeEvent event) {
                    observed << event
                }
            }
        ''')
        def discovery = new DefaultPluginDiscovery([observerClass, providerClass] as Class[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(new StandardEnvironment())
        def application = new DefaultGrailsApplication(mainContext: new GenericApplicationContext())
        def manager = new DefaultGrailsPluginManager(application, discovery)
        manager.loadPlugins()

        expect:
        manager.findPlugin('cacheProvider').present
        manager.findPlugin('missing').empty
        manager.getPluginOrder('cacheProvider') >= 0
        manager.getPluginOrder('cacheObserver') > manager.getPluginOrder('cacheProvider')
        manager.getPluginOrder('missing') == -1
        manager.hasCapability(PluginCapabilities.CACHING)
        !manager.hasCapability('non-existent')
        manager.getPluginsProviding(PluginCapabilities.CACHING)*.name == ['cacheProvider']
        manager.getGrailsPlugin('cacheProvider').providedCapabilities == [PluginCapabilities.CACHING]
        manager.getGrailsPlugin('cacheObserver').requiredCapabilities == [PluginCapabilities.CACHING]
        manager.getPluginObservers(manager.getGrailsPlugin('cacheProvider'))*.name == ['cacheObserver']

        when:
        def changeEvent = new ResourceChangeEvent('reloaded', manager.getGrailsPlugin('cacheProvider'), application, null, manager)
        manager.informObservers('cacheProvider', changeEvent)
        manager.onStartup([:])
        manager.shutdown()

        then:
        manager.getGrailsPlugin('cacheObserver').pluginInstance.observed == [changeEvent]
        manager.getGrailsPlugin('cacheProvider').pluginInstance.started
        manager.getGrailsPlugin('cacheProvider').pluginInstance.stopped

        cleanup:
        gcl.close()
    }

    private static PluginInfo stubPluginWithGrailsVersion(String grailsVersion) {
        def gcl = new GroovyClassLoader()
        PluginUtils.createPluginInfo(
                gcl.parseClass("""
                    @grails.plugins.metadata.GrailsPluginDescriptor(grailsVersion = '$grailsVersion')
                    class ACustomGrailsPlugin extends grails.plugins.Plugin { }
                """)
        )
    }
}
