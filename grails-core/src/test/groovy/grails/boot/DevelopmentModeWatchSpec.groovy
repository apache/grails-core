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
package grails.boot

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.plugins.GrailsPluginManager
import grails.util.Environment
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.springframework.boot.WebApplicationType
import org.springframework.boot.bootstrap.BootstrapRegistry
import org.springframework.boot.bootstrap.BootstrapRegistryInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration
import spock.lang.Specification
import spock.util.concurrent.PollingConditions
import spock.util.environment.RestoreSystemProperties

/**
 * @author Anders Aaberg
 */
@RestoreSystemProperties
class DevelopmentModeWatchSpec extends Specification {

    void "test root watchPattern"() {
        setup:
        System.setProperty(Environment.KEY, Environment.DEVELOPMENT.getName())
        System.setProperty("base.dir", ".")
        GrailsApp app = new GrailsApp(GrailsTestConfigurationClass.class)
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([watchedResourcesPluginClass] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        app.addBootstrapRegistryInitializer(new BootstrapRegistryInitializer() {
            @Override
            void initialize(BootstrapRegistry registry) {
                registry.register(PluginDiscovery, BootstrapRegistry.InstanceSupplier.of(discovery))
            }
        })
        ConfigurableApplicationContext context = app.run()
        GrailsPluginManager pluginManager = context.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager)
        def plugin = pluginManager.getGrailsPlugin('watchedResources').pluginInstance

        when:
        File watchedFile = new File('testWatchedFile.properties')
        watchedFile.createNewFile()
        watchedFile.write 'foo.bar=baz'

        then:
        new PollingConditions(timeout: 10).eventually {
            assert plugin.fileIsChanged.endsWith('testWatchedFile.properties')
        }

        cleanup:
        GrailsApp.setDevelopmentModeActive(false)
        context?.close()
        if(watchedFile != null) {
            watchedFile.delete()
        }
    }

    void "in a hierarchy the development watch belongs to the Grails application, not to a plain parent"() {
        setup:
        System.setProperty(Environment.KEY, Environment.DEVELOPMENT.getName())
        System.setProperty("base.dir", ".")
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([watchedResourcesPluginClass] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        GrailsAppBuilder parentBuilder = new GrailsAppBuilder(GrailsTestConfigurationClass)
        GrailsAppBuilder childBuilder = parentBuilder.child(WatchedResourcesApplication)
                .web(WebApplicationType.NONE)
                .addBootstrapRegistryInitializer(new BootstrapRegistryInitializer() {
                    @Override
                    void initialize(BootstrapRegistry registry) {
                        registry.register(PluginDiscovery, BootstrapRegistry.InstanceSupplier.of(discovery))
                    }
                })

        when: 'the hierarchy starts with reloading enabled, the parent first'
        ConfigurableApplicationContext child = childBuilder.run()
        ConfigurableApplicationContext parent = parentBuilder.context()
        GrailsPluginManager pluginManager = child.getBean(GrailsPluginManager.BEAN_NAME, GrailsPluginManager)
        def plugin = pluginManager.getGrailsPlugin('watchedResources').pluginInstance

        then: 'the parent, which has no plugin manager of its own, started without a watch to install'
        parent.isActive()
        !parent.beanFactory.containsSingleton(GrailsEarlyPluginRegistrationPostProcessor.EARLY_REGISTRATION_COMPLETE_BEAN_NAME)

        and: 'the child, which has, is watching'
        GrailsApp.isDevelopmentModeActive()

        when:
        File watchedFile = new File('testWatchedHierarchyFile.properties')
        watchedFile.createNewFile()
        watchedFile.write 'foo.bar=baz'

        then:
        new PollingConditions(timeout: 10).eventually {
            assert plugin.fileIsChanged.endsWith('testWatchedHierarchyFile.properties')
        }

        cleanup:
        GrailsApp.setDevelopmentModeActive(false)
        child?.close()
        parent?.close()
        if (watchedFile != null) {
            watchedFile.delete()
        }
    }

    /** A plugin compiled at run time, so that the test class path does not list it as a plugin of its own. */
    private static Class<?> getWatchedResourcesPluginClass() {
        new GroovyClassLoader(DevelopmentModeWatchSpec.classLoader).parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(watchedResources = ['file:./**/*.properties'])
            class WatchedResourcesGrailsPlugin extends grails.plugins.Plugin {
                String fileIsChanged = ""

                void onChange(grails.plugins.event.ResourceChangeEvent event) {
                    fileIsChanged = event.source().path.toString()
                }
            }
        ''')
    }
}

class WatchedResourcesApplication extends GrailsAutoConfiguration {
}

@Configuration
class GrailsTestConfigurationClass {
}
