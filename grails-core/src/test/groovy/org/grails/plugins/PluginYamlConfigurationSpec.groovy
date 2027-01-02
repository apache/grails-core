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
package org.grails.plugins

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.Phases
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.env.PropertySource
import org.springframework.core.io.ByteArrayResource

import grails.boot.config.GrailsApplicationPostProcessor
import grails.config.Config
import grails.core.DefaultGrailsApplication
import grails.plugins.GrailsPlugin
import grails.util.Environment
import org.grails.config.yaml.YamlPropertySourceLoader

/**
 * The {@code plugin.yml} beside the plugin class, where the jar or the classes directory of a plugin holds it, is read
 * when the plugin is created: its {@code dataSource} and {@code hibernate} settings, with everything under them, are left
 * out of the configuration of the plugin, and so of the configuration of the application.
 */
@RestoreSystemProperties
class PluginYamlConfigurationSpec extends Specification {

    private static final String PLUGIN_CLASS = 'pluginyamlconfig.ConfiguredGrailsPlugin'

    @TempDir
    File pluginDirectory

    URLClassLoader pluginClassLoader

    GenericApplicationContext applicationContext

    void setup() {
        System.setProperty(Environment.KEY, Environment.TEST.name)
        Environment.reset()
    }

    void cleanup() {
        applicationContext?.close()
        Environment.setInitializing(false)
        pluginClassLoader?.close()
        Environment.reset()
    }

    void 'plugin.yml with #description leaves #key out of the configuration of the plugin'() {
        when:
        PropertySource<?> config = pluginConfiguration(yaml + '''
---
sample:
    kept: kept
''')

        then:
        !config.containsProperty(key)
        config.getProperty(key) == null
        namesUnder(config, 'dataSource').empty
        namesUnder(config, 'hibernate').empty
        config.getProperty('sample.kept') == 'kept'

        where:
        description                       | yaml                                                                                                  | key
        'a top-level value'               | 'dataSource: pluginDataSource'                                                                        | 'dataSource'
        'a nested block'                  | 'dataSource:\n    url: jdbc:h2:mem:pluginDb\n    pooled: false'                                       | 'dataSource.url'
        'a dotted key'                    | 'dataSource.url: jdbc:h2:mem:pluginDb'                                                                | 'dataSource.url'
        'a deeply nested block'           | 'hibernate:\n    cache:\n        region:\n            factory_class: PluginRegionFactory'             | 'hibernate.cache.region.factory_class'
        'a list under the key'            | 'hibernate:\n    packagesToScan:\n        - plugin.one\n        - plugin.two'                         | 'hibernate.packagesToScan[0]'
        'a list as the value'             | 'dataSource:\n    - one\n    - two'                                                                   | 'dataSource[1]'
        'an environments block'           | 'environments:\n    test:\n        dataSource:\n            url: jdbc:h2:mem:pluginDb'                | 'dataSource.url'
        'a list in an environments block' | 'environments:\n    test:\n        hibernate:\n            packagesToScan:\n                - plugin' | 'hibernate.packagesToScan[0]'
        'a later document'                | 'sample:\n    first: first\n---\nhibernate:\n    cache:\n        queries: true'                       | 'hibernate.cache.queries'
        'an environments document'        | 'sample:\n    first: first\n---\nenvironments:\n    test:\n        hibernate.cache.queries: true'     | 'hibernate.cache.queries'
    }

    void 'plugin.yml keeps #key, which is not under an ignored key'() {
        when:
        PropertySource<?> config = pluginConfiguration(yaml)

        then:
        config.getProperty(key) == expected

        where:
        yaml                                                                 | key                              | expected
        'dataSourceName: plugin'                                             | 'dataSourceName'                 | 'plugin'
        'dataSources:\n    other:\n        url: jdbc:h2:mem:other'           | 'dataSources.other.url'          | 'jdbc:h2:mem:other'
        'hibernateSearch:\n    enabled: true'                                | 'hibernateSearch.enabled'        | true
        'sample:\n    dataSource:\n        url: jdbc:h2:mem:sample'          | 'sample.dataSource.url'          | 'jdbc:h2:mem:sample'
        'grails:\n    hibernate:\n        cache:\n            queries: true' | 'grails.hibernate.cache.queries' | true
    }

    void 'the dataSource and hibernate settings of plugin.yml do not reach the configuration of the application'() {
        given:
        MockGrailsPluginManager pluginManager = new MockGrailsPluginManager()
        pluginManager.registerMockPlugin(plugin('''
dataSource:
    url: jdbc:h2:mem:pluginDb
    pooled: false
hibernate:
    cache:
        queries: true
environments:
    test:
        dataSource:
            dbCreate: create-drop
sample:
    kept: kept
'''))
        applicationContext = new GenericApplicationContext()
        applicationContext.environment.propertySources.addLast(new YamlPropertySourceLoader().load('application.yml', new ByteArrayResource('''
dataSource:
    url: jdbc:h2:mem:applicationDb
hibernate:
    format_sql: true
'''.bytes)).first())
        applicationContext.beanFactory.registerSingleton('grailsPluginManager', pluginManager)
        applicationContext.refresh()

        when:
        Config config = new GrailsApplicationPostProcessor(null, applicationContext).grailsApplication.config

        then: 'the settings of the plugin are left out'
        config.getProperty('sample.kept') == 'kept'
        config.getProperty('dataSource.pooled') == null
        config.getProperty('dataSource.dbCreate') == null
        config.getProperty('hibernate.cache.queries') == null

        and: 'the settings of the application are kept'
        config.getProperty('dataSource.url') == 'jdbc:h2:mem:applicationDb'
        config.getProperty('hibernate.format_sql', Boolean)
    }

    private PropertySource<?> pluginConfiguration(String yaml) {
        PropertySource<?> config = plugin(yaml).propertySource
        assert config != null
        config
    }

    private static List<String> namesUnder(PropertySource<?> config, String key) {
        ((EnumerablePropertySource<?>) config).propertyNames.findAll { String name ->
            name == key || name.startsWith("${key}.") || name.startsWith("${key}[")
        }
    }

    private GrailsPlugin plugin(String yaml) {
        new File(pluginDirectory, 'plugin.yml').text = yaml
        new DefaultGrailsPlugin(compilePluginClass(), new DefaultGrailsApplication())
    }

    private Class<?> compilePluginClass() {
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: pluginDirectory))
        unit.addSource('ConfiguredGrailsPlugin.groovy', '''
package pluginyamlconfig

class ConfiguredGrailsPlugin {
    def version = '1.0'
}
''')
        unit.compile(Phases.OUTPUT)
        pluginClassLoader = new URLClassLoader([pluginDirectory.toURI().toURL()] as URL[], getClass().classLoader)
        pluginClassLoader.loadClass(PLUGIN_CLASS)
    }
}
