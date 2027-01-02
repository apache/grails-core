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
import org.springframework.core.env.PropertySource

import grails.boot.config.GrailsApplicationPostProcessor
import grails.config.Config
import grails.core.DefaultGrailsApplication
import grails.plugins.GrailsPlugin
import grails.util.Environment

/**
 * The {@code plugin.groovy} beside the plugin class, where the jar or the classes directory of a plugin holds it, is read
 * when the plugin is created: it is evaluated once, and its {@code dataSource} and {@code hibernate} settings are left out
 * of the configuration of the plugin, and so of the configuration of the application.
 */
@RestoreSystemProperties
class PluginGroovyConfigurationSpec extends Specification {

    private static final String PLUGIN_CLASS = 'pluginconfig.ConfiguredGrailsPlugin'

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

    void 'plugin.groovy is evaluated once when the plugin is created'() {
        given:
        String evaluations = "plugin.groovy.evaluations.${UUID.randomUUID()}"

        when:
        PropertySource<?> config = pluginConfiguration("""
sample.evaluations = Integer.getInteger('${evaluations}', 0) + 1
System.setProperty('${evaluations}', sample.evaluations as String)
""")

        then: 'the script ran once and the configuration holds the value of that run'
        [Integer.getInteger(evaluations), config.getProperty('sample.evaluations')] == [1, 1]
    }

    void 'plugin.groovy with #script gives #key the value #expected'() {
        when:
        PropertySource<?> config = pluginConfiguration(script)

        then:
        config.getProperty(key) == expected

        where:
        script                                                                       | key                         | expected
        "sample.list = ['a', 'b']"                                                   | 'sample.list'               | ['a', 'b']
        "sample.list = ['a']; sample.list << 'b'"                                    | 'sample.list'               | ['a', 'b']
        "sample { nested { inner { value = 'x' } } }"                                | 'sample.nested.inner.value' | 'x'
        'sample.map = [a: 1, b: [c: 2]]'                                             | 'sample.map.b.c'            | 2
        "environments { test { sample.environment = 'test' } }"                      | 'sample.environment'        | 'test'
        "sample.value = 'default'; environments { test { sample.value = 'test' } }" | 'sample.value'              | 'test'
    }

    void 'a closure in plugin.groovy is kept as a closure'() {
        when:
        PropertySource<?> config = pluginConfiguration("sample.closure = { -> 'called' }")

        then:
        config.getProperty('sample.closure') instanceof Closure
        ((Closure) config.getProperty('sample.closure')).call() == 'called'
    }

    void 'plugin.groovy with #script leaves #key out of the configuration of the plugin'() {
        when:
        PropertySource<?> config = pluginConfiguration("""
${script}
sample.kept = 'kept'
""")

        then:
        !config.containsProperty(key)
        config.getProperty('sample.kept') == 'kept'

        where:
        script                                                                  | key
        "dataSource { url = 'jdbc:h2:mem:pluginDb' }"                           | 'dataSource.url'
        "dataSource.url = 'jdbc:h2:mem:pluginDb'"                               | 'dataSource.url'
        'hibernate { cache { queries = true } }'                                | 'hibernate.cache.queries'
        "environments { test { dataSource { url = 'jdbc:h2:mem:pluginDb' } } }" | 'dataSource.url'
        'environments { test { hibernate { cache { queries = true } } } }'      | 'hibernate.cache.queries'
    }

    void 'the dataSource and hibernate settings of plugin.groovy do not reach the configuration of the application'() {
        given:
        MockGrailsPluginManager pluginManager = new MockGrailsPluginManager()
        pluginManager.registerMockPlugin(plugin("""
dataSource {
    url = 'jdbc:h2:mem:pluginDb'
    pooled = false
}
hibernate {
    cache {
        queries = true
    }
}
sample.kept = 'kept'
"""))
        applicationContext = new GenericApplicationContext()
        applicationContext.beanFactory.registerSingleton('grailsPluginManager', pluginManager)
        applicationContext.refresh()

        when:
        Config config = new GrailsApplicationPostProcessor(null, applicationContext).grailsApplication.config

        then:
        config.getProperty('sample.kept') == 'kept'
        config.getProperty('dataSource.url') == null
        config.getProperty('dataSource.pooled') == null
        config.getProperty('hibernate.cache.queries') == null
    }

    private PropertySource<?> pluginConfiguration(String script) {
        PropertySource<?> config = plugin(script).propertySource
        assert config != null
        config
    }

    private GrailsPlugin plugin(String script) {
        new File(pluginDirectory, 'plugin.groovy').text = script
        new DefaultGrailsPlugin(compilePluginClass(), new DefaultGrailsApplication())
    }

    private Class<?> compilePluginClass() {
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: pluginDirectory))
        unit.addSource('ConfiguredGrailsPlugin.groovy', '''
package pluginconfig

class ConfiguredGrailsPlugin {
    def version = '1.0'
}
''')
        unit.compile(Phases.OUTPUT)
        pluginClassLoader = new URLClassLoader([pluginDirectory.toURI().toURL()] as URL[], getClass().classLoader)
        pluginClassLoader.loadClass(PLUGIN_CLASS)
    }
}
