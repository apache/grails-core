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

import grails.core.DefaultGrailsApplication
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginClassFixtures
import org.springframework.core.env.StandardEnvironment
import spock.lang.Specification
import spock.lang.TempDir

class DefaultGrailsPluginManagerRegistryContractSpec extends Specification {

    @TempDir
    Path tempDir

    private final List<URLClassLoader> loaders = []

    void cleanup() {
        loaders.each { it.close() }
    }

    void 'discovery and the loaded registry share one order, whatever order the plugin classes come in'() {
        given:
        def pluginClasses = orderingPluginClasses()
        def expectedOrder = [
                'registryOrderingBefore',
                'registryOrderingRoot',
                'registryOrderingLeft',
                'registryOrderingRight',
                'registryOrderingJoin',
                'registryOrderingTail'
        ]

        when:
        def orders = [pluginClasses, pluginClasses.reverse(), pluginClasses.sort(false) { it.name }].collect { List<Class<?>> classes ->
            def discovery = createDiscovery(classes)
            def manager = createManager(discovery)
            [discovery.getPluginsInTopologicalOrder()*.name, manager.getAllPlugins()*.name]
        }

        then:
        orders.every { it == [expectedOrder, expectedOrder] }
    }

    void 'the loaded registry de-duplicates plugins and resolves each plugin consistently'() {
        given:
        def pluginClasses = orderingPluginClasses()
        def tailPluginClass = pluginClasses.find { it.name == 'RegistryOrderingTailGrailsPlugin' }
        def discovery = createDiscovery(pluginClasses + tailPluginClass)
        def manager = createManager(discovery)

        when:
        def allPlugins = manager.getAllPlugins()
        def expectedTailPlugin = allPlugins.find { it.name == 'registryOrderingTail' }
        def pluginByName = manager.getGrailsPlugin('registryOrderingTail')
        def pluginByClassName = manager.getGrailsPluginForClassName(tailPluginClass.name)
        def pluginByVersion = manager.getGrailsPlugin('registryOrderingTail', '1.0.0')

        then:
        allPlugins.count { it.name == 'registryOrderingTail' } == 1
        expectedTailPlugin != null
        manager.hasGrailsPlugin('registryOrderingTail')
        pluginByName != null
        pluginByClassName != null
        pluginByVersion != null
        pluginByName.is(expectedTailPlugin)
        pluginByClassName.is(expectedTailPlugin)
        pluginByVersion.is(expectedTailPlugin)
    }

    private static DefaultPluginDiscovery createDiscovery(List<Class<?>> pluginClasses) {
        def discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(new StandardEnvironment())
        discovery
    }

    private static DefaultGrailsPluginManager createManager(DefaultPluginDiscovery discovery) {
        def manager = new DefaultGrailsPluginManager(new DefaultGrailsApplication(), discovery)
        manager.loadPlugins()
        manager
    }

    /**
     * The ordering plugins, compiled into a root of their own with descriptors written by the compiler,
     * as a plugin jar does, so that each has the full descriptor and version.
     */
    private List<Class<?>> orderingPluginClasses() {
        Map<String, String> annotations = [
                RegistryOrderingTailGrailsPlugin  : "after = ['registryOrderingJoin']",
                RegistryOrderingJoinGrailsPlugin  : "after = ['registryOrderingLeft', 'registryOrderingRight']",
                RegistryOrderingRightGrailsPlugin : "after = ['registryOrderingRoot']",
                RegistryOrderingLeftGrailsPlugin  : "after = ['registryOrderingRoot']",
                RegistryOrderingRootGrailsPlugin  : '',
                RegistryOrderingBeforeGrailsPlugin: "before = ['registryOrderingRoot']"
        ]
        Path root = tempDir.resolve("ordering-${loaders.size()}")
        annotations.each { String className, String attributes ->
            PluginClassFixtures.compileVersioned(root, '1.0.0', "${className}.groovy",
                    "@grails.plugins.metadata.GrailsPluginDescriptor(${attributes}) class ${className} extends grails.plugins.Plugin { }")
        }
        URLClassLoader classLoader = PluginClassFixtures.loaderOver(root)
        loaders << classLoader
        annotations.keySet().collect { String className -> classLoader.loadClass(className) }
    }
}
