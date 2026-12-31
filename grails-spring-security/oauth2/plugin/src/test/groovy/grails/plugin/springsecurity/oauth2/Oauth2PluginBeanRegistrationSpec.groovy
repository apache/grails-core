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
package grails.plugin.springsecurity.oauth2

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.security.authentication.TestingAuthenticationProvider
import spock.lang.Specification

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Starts the core and OAuth2 plugins through the plugin lifecycle an application starts with.
 */
class Oauth2PluginBeanRegistrationSpec extends Specification {

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the OAuth2 plugin loads its configuration and keeps what plugins registered from doWithSpring'() {
        when: 'an application starts with both plugins and one that registers a provider from doWithSpring'
        start([:], [RegisteringSecurityGrailsPlugin])

        then: 'the OAuth2 defaults are loaded and its endpoints are open'
        SpringSecurityUtils.securityConfig.oauth2.active
        SpringSecurityUtils.securityConfig.controllerAnnotations.staticRules.contains([pattern: '/oauth2/**', access: ['permitAll']])

        and: 'the provider registered from doWithSpring is still registered'
        SpringSecurityUtils.providerNames.first() == 'registeringAuthenticationProvider'
        definedBy('userDetailsService') == 'springSecurityCore'
    }

    private void start(Map<String, Object> securityConfig, List<Class> extraPlugins = []) {
        context = new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = false
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        def discovery = new DefaultPluginDiscovery(([SpringSecurityCoreGrailsPlugin, SpringSecurityOauth2GrailsPlugin] + extraPlugins) as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [Oauth2PluginBeanRegistrationSpec] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.refresh()
    }

    private definition(String beanName) {
        context.beanFactory.getBeanDefinition(beanName)
    }

    private String definedBy(String beanName) {
        definition(beanName).getAttribute(SpringSecurityBeanDefinitionsPostProcessor.DEFINED_BY_ATTRIBUTE)
    }

    /** Registers the bean definitions and creates no beans, many of which need GORM or services the plugins have. */
    static class DefinitionsOnlyApplicationContext extends AnnotationConfigApplicationContext {

        @Override
        protected void finishBeanFactoryInitialization(ConfigurableListableBeanFactory beanFactory) {
            beanFactory.freezeConfiguration()
        }
    }
}

class RegisteringSecurityGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityCore']

    @Override
    Closure doWithSpring() {
        { ->
            SpringSecurityUtils.registerProvider 'registeringAuthenticationProvider'
            registeringAuthenticationProvider(TestingAuthenticationProvider)
        }
    }
}
