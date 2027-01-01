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
package grails.plugin.springsecurity

import spock.lang.Specification

import org.springframework.core.env.StandardEnvironment

import grails.core.DefaultGrailsApplication
import grails.plugins.DefaultGrailsPluginManager
import org.apache.grails.core.plugins.DefaultPluginDiscovery

class SpringSecurityCoreGrailsPluginSpec extends Specification {

    void 'the plugin loads after the hibernate plugin'() {
        given: 'the plugins it loads after, the one that provides GORM declared after it and with a name that sorts after it'
        final pluginClassLoader = new GroovyClassLoader()
        final pluginClasses = [
                stubPlugin(pluginClassLoader, 'ControllersGrailsPlugin'),
                stubPlugin(pluginClassLoader, 'ServicesGrailsPlugin'),
                SpringSecurityCoreGrailsPlugin,
                stubPlugin(pluginClassLoader, 'TestHibernateGrailsPlugin', "provides = 'gorm'")
        ] as Class[]
        final pluginDiscovery = new DefaultPluginDiscovery(pluginClasses)
        pluginDiscovery.loadPluginsFromClasspath = false
        pluginDiscovery.init(new StandardEnvironment())
        final pluginManager = new DefaultGrailsPluginManager(new DefaultGrailsApplication(), pluginDiscovery)

        when:
        pluginManager.loadPlugins()

        then:
        pluginManager.allPlugins*.name == ['controllers', 'services', 'testHibernate', 'springSecurityCore']
    }

    private static Class<?> stubPlugin(GroovyClassLoader classLoader, String className, String attributes = '') {
        classLoader.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor($attributes)
            class $className extends grails.plugins.Plugin { }
        """)
    }
}
